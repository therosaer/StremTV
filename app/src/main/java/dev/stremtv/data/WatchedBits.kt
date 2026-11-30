package dev.stremtv.data

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Stremio's per-series watched marker: "anchorVideoId:anchorLength:base64(zlib(bitfield))".
 * Bit i is video i of the series' ordered video list; the anchor lets it survive the list changing.
 */
object WatchedBits {
    class Parsed(val anchorId: String, val anchorLen: Int, val bytes: ByteArray)

    fun parse(s: String): Parsed? = runCatching {
        val i2 = s.lastIndexOf(':'); val i1 = s.lastIndexOf(':', i2 - 1)
        val raw = Base64.decode(s.substring(i2 + 1), Base64.DEFAULT)
        val inf = Inflater(); inf.setInput(raw)
        val out = ByteArrayOutputStream(); val buf = ByteArray(1024)
        while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && inf.needsInput()) break; out.write(buf, 0, n) }
        Parsed(s.substring(0, i1), s.substring(i1 + 1, i2).toInt(), out.toByteArray())
    }.getOrNull()

    private fun bit(b: ByteArray, i: Int) = i >= 0 && i / 8 < b.size && (b[i / 8].toInt() shr (i % 8)) and 1 == 1

    /** Which of [videoIds] (the series' ordered video ids) are marked watched. */
    fun watchedSet(s: String?, videoIds: List<String>): Set<String> {
        val p = s?.let(::parse) ?: return emptySet()
        val a = videoIds.indexOf(p.anchorId)
        val shift = if (a >= 0) a - (p.anchorLen - 1) else 0
        return videoIds.filterIndexed { j, _ -> bit(p.bytes, j - shift) }.toSet()
    }

    fun encode(watched: Set<String>, videoIds: List<String>): String {
        val bytes = ByteArray((videoIds.size + 7) / 8)
        videoIds.forEachIndexed { i, id -> if (id in watched) bytes[i / 8] = (bytes[i / 8].toInt() or (1 shl (i % 8))).toByte() }
        val d = Deflater(); d.setInput(bytes); d.finish()
        val out = ByteArrayOutputStream(); val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        return "${videoIds.last()}:${videoIds.size}:" + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
