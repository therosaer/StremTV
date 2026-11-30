package dev.stremtv.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import kotlin.concurrent.thread
import kotlin.coroutines.coroutineContext

/**
 * Streams a torrent directly: libtorrent downloads the chosen file sequentially (front pieces first) into the cache dir,
 * and a tiny loopback HTTP server with Range support feeds ExoPlayer from the partially-downloaded file,
 * blocking reads until the pieces they need have arrived.
 */
class TorrentEngine(private val context: Context) {

    class Session(val url: String, val handle: TorrentHandle, val fileName: String) {
        val peers: Int get() = runCatching { handle.status().numPeers() }.getOrDefault(0)
        val downSpeed: Int get() = runCatching { handle.status().downloadRate() }.getOrDefault(0)
        val progress: Float get() = runCatching { handle.status().progress() }.getOrDefault(0f)
    }

    private var sm: SessionManager? = null
    private var server: ServerSocket? = null
    private var current: Active? = null
    private val dir = File(context.cacheDir, "torrents")

    private class Active(val hash: String, val handle: TorrentHandle, val info: TorrentInfo, val fileIdx: Int, val file: File) {
        val pieceLen = info.pieceLength().toLong()
        val fileOff = info.files().fileOffset(fileIdx)
        val fileSize = info.files().fileSize(fileIdx)
        val firstPiece = (fileOff / pieceLen).toInt()
        val lastPiece = ((fileOff + fileSize - 1) / pieceLen).toInt()
        /** Urgent (deadline) window: ~8 MB regardless of piece size. Too many urgent pieces split bandwidth and delay the first one. */
        val window = (8L * 1024 * 1024 / pieceLen).toInt().coerceIn(3, 12)
        /** Bumped by every new HTTP request: only the newest one (the player's current position) steers piece priorities. */
        val gen = java.util.concurrent.atomic.AtomicInteger()
        @Volatile var focus = -1
    }

    /**
     * Libtorrent tuned for streaming rather than bulk downloading: connect to peers aggressively, give up on slow
     * peers / blocks quickly so a stalled request is re-issued to someone faster, and announce everywhere at once.
     */
    private fun ensureSession(): SessionManager = sm ?: SessionManager().also {
        val sp = SettingsPack().apply {
            connectionsLimit(100)
            activeDownloads(1)
            maxQueuedDiskBytes(8 * 1024 * 1024)
            maxPeerlistSize(2000)
            setDhtBootstrapNodes(
                "router.bittorrent.com:6881,dht.transmissionbt.com:6881,router.utorrent.com:6881," +
                    "dht.libtorrent.org:25401,dht.aelitis.com:6881"
            )
            setInteger(settings_pack.int_types.connection_speed.swigValue(), 60)          // new connections / second (default 30)
            setInteger(settings_pack.int_types.torrent_connect_boost.swigValue(), 80)     // burst on torrent start (default 30)
            setInteger(settings_pack.int_types.peer_connect_timeout.swigValue(), 7)       // default 15
            setInteger(settings_pack.int_types.handshake_timeout.swigValue(), 7)          // default 10
            setInteger(settings_pack.int_types.request_timeout.swigValue(), 8)            // default 50: re-request a slow block fast
            setInteger(settings_pack.int_types.piece_timeout.swigValue(), 8)              // default 20
            setInteger(settings_pack.int_types.min_reconnect_time.swigValue(), 10)
            setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true)
            setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
            setBoolean(settings_pack.bool_types.strict_end_game_mode.swigValue(), false)
        }
        it.start(SessionParams(sp))
        sm = it
    }

    /** Start libtorrent + DHT bootstrap in the background so the first play doesn't pay for a cold DHT. */
    fun warmUp() { thread(isDaemon = true, name = "torrent-warmup") { runCatching { ensureSession() } } }

    /** Status shown while the engine works before playback can start. */
    @Volatile var status: String = ""
        private set

    suspend fun open(infoHash: String, fileIdx: Int?, trackers: List<String>): Session = withContext(Dispatchers.IO) {
        stop()
        dir.deleteRecursively(); dir.mkdirs()
        val session = ensureSession()

        val tr = (trackers + DEFAULT_TRACKERS).distinct().joinToString("") { "&tr=" + URLEncoder.encode(it, "UTF-8") }
        val magnet = "magnet:?xt=urn:btih:$infoHash$tr"

        // Add the magnet itself as the downloading torrent. (Fetching metadata in a throw-away torrent and re-adding it
        // afterwards discards every peer connection made while waiting, and the swarm has to be found a second time.)
        status = "Finding peers…"
        val t0 = System.currentTimeMillis()
        fun lg(m: String) = Log.i("TorrentEngine", "+${System.currentTimeMillis() - t0}ms $m")
        session.download(magnet, dir, TorrentFlags.SEQUENTIAL_DOWNLOAD)
        val hash = Sha1Hash.parseHex(infoHash.lowercase())
        var handle: TorrentHandle? = null
        var ti: TorrentInfo? = null
        try {
            var lastKick = t0
            while (ti == null) {
                coroutineContext.ensureActive()
                if (handle == null) handle = session.find(hash)
                handle?.let { h ->
                    ti = runCatching { h.torrentFile() }.getOrNull()
                    if (ti == null) {
                        val st = runCatching { h.status() }.getOrNull()
                        status = "Finding peers… ${st?.numPeers() ?: 0} connected"
                        // Poke trackers/DHT again if nothing has come of the first announce.
                        if (System.currentTimeMillis() - lastKick > 12_000) {
                            lastKick = System.currentTimeMillis()
                            runCatching { h.forceReannounce(0, -1, TorrentHandle.IGNORE_MIN_INTERVAL) }
                            runCatching { h.forceDHTAnnounce() }
                        }
                    }
                }
                if (ti == null) {
                    if (System.currentTimeMillis() - t0 > 75_000) error("Couldn't fetch torrent metadata (no peers)")
                    delay(100)
                }
            }
        } catch (e: Throwable) {
            handle?.let { runCatching { session.remove(it) } }
            throw e
        }
        val info = ti!!
        val h = handle!!

        lg("metadata ready, pieceLen=${info.pieceLength()} peers=${runCatching { h.status().numPeers() }.getOrDefault(-1)}")
        val files = info.files()
        val idx = fileIdx?.takeIf { it in 0 until files.numFiles() } ?: (0 until files.numFiles())
            .filter { isVideo(files.filePath(it)) }
            .maxByOrNull { files.fileSize(it) } ?: run { runCatching { session.remove(h) }; error("No video file in torrent") }

        h.prioritizeFiles(Array(files.numFiles()) { if (it == idx) Priority.DEFAULT else Priority.IGNORE })

        val active = Active(infoHash.lowercase(), h, info, idx, File(dir, files.filePath(idx)))
        // Container header up front, plus the tail (MP4 moov / MKV cues) shortly after.
        prefetch(active, active.firstPiece, reset = true)
        lg("file idx=$idx size=${files.fileSize(idx)} window=${active.window}")
        current = active
        status = "Buffering…"
        Session("http://127.0.0.1:${startServer()}/video", h, files.filePath(idx).substringAfterLast('/'))
    }

    /**
     * Give the pieces the player needs next increasing urgency (staggered deadlines, earliest first). Libtorrent then
     * requests them from the fastest peers; everything beyond the window follows in sequential order.
     */
    private fun prefetch(a: Active, from: Int, reset: Boolean = false) {
        runCatching {
            if (reset) {
                a.handle.clearPieceDeadlines()
                // Sequential download starts at the first wanted piece: un-want everything behind the playhead (keeping the
                // tail for MP4 moov / MKV cues) so bandwidth isn't spent filling the start of the file after a seek / resume.
                val pr = Array(a.info.numPieces()) { Priority.IGNORE }
                for (q in (from - 1).coerceAtLeast(a.firstPiece)..a.lastPiece) pr[q] = Priority.DEFAULT
                for (q in (a.lastPiece - 2).coerceAtLeast(a.firstPiece)..a.lastPiece) pr[q] = Priority.DEFAULT
                a.handle.prioritizePieces(pr)
            }
            var set = 0
            var p = from.coerceAtLeast(a.firstPiece)
            val scanLimit = minOf(a.lastPiece, p + a.window * 4)
            while (set < a.window && p <= scanLimit) {
                if (!a.handle.havePiece(p)) { a.handle.setPieceDeadline(p, 150 + set * 250); set++ }
                p++
            }
            for (j in 0 until 2) {
                val t = a.lastPiece - j
                if (t >= from && !a.handle.havePiece(t)) a.handle.setPieceDeadline(t, 2500 + j * 500)
            }
            a.focus = from
        }
    }

    /** Stop only if [hash] is still the active torrent (a newer one may have replaced it). */
    fun stopIf(hash: String) { if (current?.hash == hash.lowercase()) stop() }

    fun stop() {
        current?.let { runCatching { sm?.remove(it.handle) } }
        current = null
    }

    fun shutdown() {
        stop()
        runCatching { server?.close() }; server = null
        runCatching { sm?.stop() }; sm = null
        dir.deleteRecursively()
    }

    // ---- loopback HTTP server -------------------------------------------------------------------------------------

    @Synchronized
    private fun startServer(): Int {
        server?.let { if (!it.isClosed) return it.localPort }
        val s = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        server = s
        thread(isDaemon = true, name = "torrent-http") {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { handle(c) }; runCatching { c.close() } }
            }
        }
        return s.localPort
    }

    private fun handle(sock: Socket) {
        val a = current ?: return
        val input = sock.getInputStream().bufferedReader()
        val request = input.readLine() ?: return
        var range: String? = null
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
        }
        val head = request.startsWith("HEAD")
        val total = a.info.files().fileSize(a.fileIdx)
        var start = 0L
        var end = total - 1
        range?.removePrefix("bytes=")?.let { r ->
            start = r.substringBefore('-').toLongOrNull() ?: 0L
            r.substringAfter('-').toLongOrNull()?.let { end = minOf(it, total - 1) }
        }
        if (start >= total) {
            sock.getOutputStream().write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\n\r\n".toByteArray())
            return
        }
        val out = sock.getOutputStream().buffered(64 * 1024)
        val partial = range != null
        out.write(
            ("HTTP/1.1 ${if (partial) "206 Partial Content" else "200 OK"}\r\n" +
                "Content-Type: ${mime(a.file.name)}\r\nAccept-Ranges: bytes\r\n" +
                "Content-Length: ${end - start + 1}\r\n" +
                (if (partial) "Content-Range: bytes $start-$end/$total\r\n" else "") +
                "Connection: close\r\n\r\n").toByteArray()
        )
        if (head) { out.flush(); return }

        val pl = a.pieceLen
        val fileOff = a.fileOff
        val myGen = a.gen.incrementAndGet()
        // A seek / new request far from the current look-ahead window: drop the old urgency, re-aim at the new position.
        val startPiece = ((fileOff + start) / pl).toInt()
        if (startPiece < a.focus || startPiece > a.focus + a.window) prefetch(a, startPiece, reset = true)

        var raf: RandomAccessFile? = null
        val buf = ByteArray(256 * 1024)
        var pos = start
        var lastPiece = -1
        var lastKick = 0L
        try {
            while (pos <= end && current === a) {
                val piece = ((fileOff + pos) / pl).toInt()
                if (piece != lastPiece) {
                    lastPiece = piece
                    if (a.gen.get() == myGen) prefetch(a, piece)
                    lastKick = System.currentTimeMillis()
                }
                if (!a.handle.havePiece(piece)) {
                    val w0 = System.currentTimeMillis()
                    while (current === a && !a.handle.havePiece(piece)) {
                        // A newer request has taken over (the player seeked / reopened): this socket is stale.
                        if (a.gen.get() != myGen) return
                        val now = System.currentTimeMillis()
                        if (now - lastKick > 2000) { prefetch(a, piece); lastKick = now }
                        Thread.sleep(40)
                    }
                    Log.i("TorrentEngine", "waited ${System.currentTimeMillis() - w0}ms for piece $piece (pos=$pos) peers=${runCatching { a.handle.status().numPeers() }.getOrDefault(-1)} rate=${runCatching { a.handle.status().downloadRate() / 1024 }.getOrDefault(-1)}KB/s")
                    if (current !== a) break
                }
                // Serve everything contiguous that's already on disk (up to the buffer size) in one read.
                var p = piece + 1
                var limit = (p * pl - fileOff)
                val cap = minOf(end + 1, pos + buf.size)
                while (limit < cap && p <= a.lastPiece && a.handle.havePiece(p)) { p++; limit = p * pl - fileOff }
                limit = limit.coerceAtMost(cap)
                if (raf == null) {
                    var tries = 0
                    while (!a.file.exists() && tries++ < 100) Thread.sleep(100)
                    raf = RandomAccessFile(a.file, "r")
                }
                raf.seek(pos)
                val read = raf.read(buf, 0, (limit - pos).toInt())
                if (read <= 0) { Thread.sleep(50); continue }
                out.write(buf, 0, read)
                pos += read
            }
            out.flush()
        } finally {
            runCatching { raf?.close() }
        }
    }

    private fun isVideo(p: String) = p.substringAfterLast('.').lowercase() in setOf("mkv", "mp4", "avi", "m4v", "mov", "webm", "ts")
    private fun mime(n: String) = when (n.substringAfterLast('.').lowercase()) {
        "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; "avi" -> "video/x-msvideo"; else -> "video/mp4"
    }

    companion object {
        private val DEFAULT_TRACKERS = listOf(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.tracker.cl:1337/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://open.stealth.si:80/announce",
            "udp://exodus.desync.com:6969/announce",
            "udp://tracker.openbittorrent.com:6969/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://explodie.org:6969/announce",
            "udp://tracker.moeking.me:6969/announce",
            "udp://tracker.dler.org:6969/announce",
            "udp://open.demonii.com:1337/announce",
            "udp://tracker1.bt.moack.co.kr:80/announce",
            "udp://tracker.tiny-vps.com:6969/announce",
            "udp://p4p.arenabg.com:1337/announce",
            "udp://retracker.lanta-net.ru:2710/announce",
            "https://tracker.tamersunion.org:443/announce",
        )
    }
}
