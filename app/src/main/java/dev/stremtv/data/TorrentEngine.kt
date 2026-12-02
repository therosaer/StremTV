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
import org.libtorrent4j.swig.partial_piece_info_vector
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

    /** [probeUrl] serves the same bytes as [url], but reading it never moves the player's download position. */
    class Session(val url: String, val probeUrl: String, val handle: TorrentHandle, val fileName: String) {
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
        /** Largest urgent window in pieces; also how far ahead a new request may start and still count as "not a seek". */
        val maxWindow = piecesFor(MAX_WINDOW_BYTES)
        /** Start of the region where containers keep their index (MP4 moov / MKV cues). */
        val tailPiece = ((fileOff + fileSize - minOf(TAIL_BYTES, fileSize / 20).coerceAtLeast(1)) / pieceLen).toInt()
        /** Bumped by every new player request: only the newest one steers piece priorities. Probe requests never touch it. */
        val gen = java.util.concurrent.atomic.AtomicInteger()
        /** Playback position (piece) the wanted pieces and deadlines are aimed at. Guarded by this object's monitor. */
        var focus = firstPiece
        /** Everything from this piece on is wanted; what's before it is skipped. Guarded by this object's monitor. */
        var wantedFrom = firstPiece
        /** True while the deadlines point at the container index instead of [focus]. Guarded by this object's monitor. */
        var onIndex = false

        fun piecesFor(bytes: Long) = ((bytes + pieceLen - 1) / pieceLen).toInt().coerceIn(2, 64)
        fun isIndex(piece: Int) = piece >= tailPiece && piece > firstPiece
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
        fun lg(m: String) = Log.i(TAG, "+${System.currentTimeMillis() - t0}ms $m")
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
        // Container header first, then the last piece (MP4 moov / MKV cues) once the opening window is on its way.
        synchronized(active) {
            runCatching {
                aimAt(active, active.firstPiece)
                val (count, slotMs) = setDeadlines(active, active.firstPiece)
                if (!h.havePiece(active.lastPiece) && active.lastPiece >= active.firstPiece + count) {
                    h.setPieceDeadline(active.lastPiece, FIRST_DEADLINE_MS + count * slotMs)
                }
            }.onFailure { Log.w(TAG, "initial priorities failed", it) }
        }
        lg("file idx=$idx size=${files.fileSize(idx)} pieces=${active.firstPiece}..${active.lastPiece} index from ${active.tailPiece}")
        current = active
        status = "Buffering…"
        val base = "http://127.0.0.1:${startServer()}"
        Session("$base/video", "$base$PROBE_PATH", h, files.filePath(idx).substringAfterLast('/'))
    }

    /**
     * A new player request arrived. Decide whether it is a seek (re-aim everything), a detour to the container index
     * (make those pieces urgent, but keep the playback pieces wanted) or just a reconnect near the current position.
     */
    private fun beginRequest(a: Active, piece: Int): Int = synchronized(a) {
        val gen = a.gen.incrementAndGet()
        runCatching {
            if (a.isIndex(piece)) {
                Log.i(TAG, "request $gen: index read at piece $piece (playback stays at ${a.focus})")
                a.handle.clearPieceDeadlines()
                applyPriorities(a)
                a.onIndex = true
            } else {
                if (piece < a.focus || piece > a.focus + a.maxWindow) {
                    Log.i(TAG, "request $gen: priority reset, piece ${a.focus} -> $piece")
                    aimAt(a, piece)
                } else if (a.onIndex) {
                    Log.i(TAG, "request $gen: back from index to piece $piece")
                    a.handle.clearPieceDeadlines()
                    applyPriorities(a)
                }
                a.onIndex = false
                a.focus = piece
            }
            setDeadlines(a, piece)
        }.onFailure { Log.w(TAG, "request $gen: steering failed", it) }
        gen
    }

    /** Keep the urgent window moving with request [gen]. Does nothing once a newer player request has taken over. */
    private fun advance(a: Active, gen: Int, piece: Int) {
        synchronized(a) {
            if (a.gen.get() != gen) return
            runCatching {
                if (!a.onIndex) a.focus = piece
                setDeadlines(a, piece)
            }
        }
    }

    /**
     * Sequential download starts at the first wanted piece: un-want everything behind [from] (keeping the container
     * index) so bandwidth isn't spent filling the start of the file after a seek / resume. Call with [a] locked.
     */
    private fun aimAt(a: Active, from: Int) {
        a.handle.clearPieceDeadlines()
        a.wantedFrom = (from - 1).coerceAtLeast(a.firstPiece)
        applyPriorities(a)
    }

    /**
     * Must follow every removal of deadlines: libtorrent drops each affected piece to its *lowest* priority, so without
     * this the pieces playback needs next would be downloaded last. Call with [a] locked, before setting new deadlines.
     */
    private fun applyPriorities(a: Active) {
        val pr = Array(a.info.numPieces()) { Priority.IGNORE }
        for (q in a.wantedFrom..a.lastPiece) pr[q] = Priority.DEFAULT
        for (q in a.tailPiece..a.lastPiece) pr[q] = Priority.DEFAULT
        a.handle.prioritizePieces(pr)
    }

    /**
     * The piece at [from] is needed right now; the following ones get deadlines spaced by how long a piece takes at the
     * current speed. Unrealistically tight deadlines make libtorrent split bandwidth across all of them, which delays
     * the first. Beyond the window, sequential order applies. Returns the window (pieces) and the spacing (ms).
     */
    private fun setDeadlines(a: Active, from: Int): Pair<Int, Int> {
        val rate = a.handle.status().downloadPayloadRate().toLong().let { if (it <= 0) ASSUMED_RATE else it.coerceAtLeast(MIN_RATE) }
        val count = a.piecesFor((rate * WINDOW_SECONDS).coerceIn(MIN_WINDOW_BYTES, MAX_WINDOW_BYTES))
        val slotMs = (a.pieceLen * 1000 / rate).coerceIn(50, 10_000).toInt()
        var set = 0
        var p = from.coerceAtLeast(a.firstPiece)
        val scanLimit = minOf(a.lastPiece, p + count * 2)
        while (set < count && p <= scanLimit) {
            if (!a.handle.havePiece(p)) { a.handle.setPieceDeadline(p, FIRST_DEADLINE_MS + set * slotMs); set++ }
            p++
        }
        return count to slotMs
    }

    /** Block counts of a piece that is being downloaded. */
    private class Blocks(val piece: Int, val total: Int, val finished: Int, val writing: Int, val requested: Int) {
        /** Nothing left to ask for, only blocks some peer still owes us. */
        val stuck get() = requested > 0 && total - finished - writing - requested <= 0
        override fun toString() = "$finished done, $writing writing, $requested requested of $total"
    }

    /**
     * Pieces in progress. Reads the native list directly: TorrentHandle.getDownloadQueue() returns items that point into
     * a vector the garbage collector may free while they're still in use.
     */
    private fun downloading(a: Active): List<Blocks> {
        val v = partial_piece_info_vector()
        try {
            a.handle.swig().get_download_queue(v)
            return List(v.size) { i ->
                val q = v[i]
                Blocks(q.piece_index, q.blocks_in_piece, q.finished, q.writing, q.requested)
            }
        } finally {
            v.delete()
        }
    }

    /**
     * Take the last blocks of [piece] back from the slow peers holding them, so faster ones can be asked instead.
     *
     * Libtorrent only re-requests such blocks after its average time per urgent piece has passed. There is no average
     * until the first one completes (so that one can hang on a few blocks while later pieces finish), and one slow piece
     * then stretches the delay for all the next. There's no direct way to cancel a request, but when the first deadline
     * is added to an empty list, libtorrent cancels all requests for pieces without one. So: briefly give deadlines to
     * every other piece in progress, leave [piece] out, then make it urgent again. A cancelled block that still arrives
     * first is used.
     */
    private fun retryStuckBlocks(a: Active, gen: Int, piece: Int, blocks: Blocks) {
        synchronized(a) {
            if (current !== a || a.gen.get() != gen) return
            runCatching {
                val h = a.handle
                val others = downloading(a).map { it.piece }.filter { it != piece }.ifEmpty {
                    (a.wantedFrom..a.lastPiece).firstOrNull { it != piece && !h.havePiece(it) }?.let(::listOf).orEmpty()
                }
                if (others.isEmpty()) return
                Log.i(TAG, "request $gen: retrying stuck blocks of piece $piece ($blocks)")
                h.clearPieceDeadlines()
                others.forEach { h.setPieceDeadline(it, PROBE_DEADLINE_MS) }
                // The cancel is queued by the first deadline above. The first blocking call returns once it is queued, the
                // second once it has run; only then may this piece get its deadline back, or it would be spared too.
                h.havePiece(piece)
                h.havePiece(piece)
                h.setPieceDeadline(piece, FIRST_DEADLINE_MS)
                others.forEach { h.resetPieceDeadline(it) }
                applyPriorities(a)
                setDeadlines(a, piece)
            }.onFailure { Log.w(TAG, "request $gen: retry failed", it) }
        }
    }

    /** Is [piece] already inside the player's urgent range? A probe must not relax its deadline. Call with [a] locked. */
    private fun urgent(a: Active, piece: Int) =
        if (a.onIndex) a.isIndex(piece) else piece in a.focus..(a.focus + a.maxWindow)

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
        val probe = request.split(' ').getOrNull(1) == PROBE_PATH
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
        // Probes (subtitle hashing) are passengers: they neither move the download position nor replace the player's request.
        val myGen = if (probe) -1 else beginRequest(a, ((fileOff + start) / pl).toInt())
        val probeStart = System.currentTimeMillis()

        var raf: RandomAccessFile? = null
        val buf = ByteArray(256 * 1024)
        var pos = start
        var lastPiece = -1
        var lastKick = 0L
        try {
            while (pos <= end && current === a) {
                val piece = ((fileOff + pos) / pl).toInt()
                val have = a.handle.havePiece(piece)
                if (piece != lastPiece) {
                    lastPiece = piece
                    // Every call crosses into libtorrent, so don't re-aim for each small piece while catching up on finished ones.
                    val now = System.currentTimeMillis()
                    if (!probe && (!have || now - lastKick > 500)) { advance(a, myGen, piece); lastKick = now }
                }
                if (!have) {
                    val w0 = System.currentTimeMillis()
                    var lastCheck = w0
                    var lastTrace = w0
                    var stuckSince = 0L
                    while (current === a && !a.handle.havePiece(piece)) {
                        val now = System.currentTimeMillis()
                        if (probe) {
                            if (now - probeStart > PROBE_TIMEOUT_MS) { Log.i(TAG, "probe gave up on piece $piece"); return }
                            // Relaxed deadline: gets fetched, but never ahead of what the player is waiting for.
                            // Repeated because a seek clears all deadlines.
                            if (now - lastKick > 2000) {
                                synchronized(a) { runCatching { if (!urgent(a, piece)) a.handle.setPieceDeadline(piece, PROBE_DEADLINE_MS) } }
                                lastKick = now
                            }
                        } else {
                            // A newer request has taken over (the player seeked / reopened): this socket is stale.
                            if (a.gen.get() != myGen) {
                                Log.i(TAG, "request $myGen cancelled after ${now - w0}ms on piece $piece (now ${a.gen.get()})")
                                return
                            }
                            if (now - lastKick > 2000) { advance(a, myGen, piece); lastKick = now }
                            if (now - lastCheck >= 250) {
                                lastCheck = now
                                val b = runCatching { downloading(a) }.getOrNull()?.firstOrNull { it.piece == piece }
                                if (now - lastTrace >= 2000) {
                                    lastTrace = now
                                    Log.i(TAG, "request $myGen waiting ${now - w0}ms for piece $piece: ${b ?: "not started"}, rate=${runCatching { a.handle.status().downloadPayloadRate() / 1024 }.getOrDefault(-1)}KB/s")
                                }
                                when {
                                    b == null || !b.stuck -> stuckSince = 0L
                                    stuckSince == 0L -> stuckSince = now
                                    now - stuckSince >= STUCK_MS -> {
                                        retryStuckBlocks(a, myGen, piece, b)
                                        stuckSince = now + STUCK_MS   // give the new requests twice as long
                                    }
                                }
                            }
                        }
                        Thread.sleep(40)
                    }
                    Log.i(TAG, "${if (probe) "probe" else "request $myGen"} waited ${System.currentTimeMillis() - w0}ms for piece $piece (pos=$pos) peers=${runCatching { a.handle.status().numPeers() }.getOrDefault(-1)} rate=${runCatching { a.handle.status().downloadRate() / 1024 }.getOrDefault(-1)}KB/s")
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
        private const val TAG = "TorrentEngine"
        private const val PROBE_PATH = "/probe"
        private const val PROBE_TIMEOUT_MS = 15_000L
        private const val PROBE_DEADLINE_MS = 15_000
        private const val FIRST_DEADLINE_MS = 150
        /** How long a needed piece may have only unanswered requests left before they go to other peers. */
        private const val STUCK_MS = 1_500L
        /** Urgent window: what the current speed delivers in this many seconds, within the byte limits below. */
        private const val WINDOW_SECONDS = 4L
        private const val MIN_WINDOW_BYTES = 4L * 1024 * 1024
        private const val MAX_WINDOW_BYTES = 16L * 1024 * 1024
        /** Bytes per second to plan with until there is a measurement. */
        private const val ASSUMED_RATE = 1024L * 1024
        private const val MIN_RATE = 256L * 1024
        private const val TAIL_BYTES = 16L * 1024 * 1024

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
