package dev.stremtv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** OpenSubtitles-style file hash: size + 64-bit sums of the first and last 64 KB. Lets addons match the exact release. */
data class VideoHash(val hash: String, val size: Long)

suspend fun computeVideoHash(http: OkHttpClient, url: String): VideoHash? = withContext(Dispatchers.IO) {
    runCatching {
        val chunk = 65536L
        fun range(a: Long, b: Long): Pair<ByteArray, Long?> {
            val r = Request.Builder().url(url).header("Range", "bytes=$a-$b").build()
            http.newCall(r).execute().use { resp ->
                val total = resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                return resp.body!!.bytes() to total
            }
        }
        val (head, total) = range(0, chunk - 1)
        val size = total ?: return@runCatching null
        if (size < chunk * 2) return@runCatching null
        val (tail, _) = range(size - chunk, size - 1)
        var h = size
        for (buf in listOf(head, tail)) {
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            while (bb.remaining() >= 8) h += bb.long
        }
        VideoHash("%016x".format(h), size)
    }.getOrNull()
}

private val TS = Regex("(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})([,.])(\\d{3})")

/** Downloads an SRT/VTT subtitle and returns a local copy with every timestamp moved by [delayMs]. Null if unsupported. */
suspend fun shiftedSubtitle(http: OkHttpClient, cacheDir: File, url: String, delayMs: Long): File? = withContext(Dispatchers.IO) {
    runCatching {
        val lower = url.lowercase()
        val isVtt = lower.contains(".vtt")
        if (lower.contains(".ass") || lower.contains(".ssa")) return@runCatching null
        val text = http.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() }
        val out = text.lineSequence().joinToString("\n") { line ->
            if ("-->" !in line) line else TS.replace(line) { m ->
                val h = m.groupValues[1].ifEmpty { "0" }.toLong()
                var ms = ((h * 60 + m.groupValues[2].toLong()) * 60 + m.groupValues[3].toLong()) * 1000 + m.groupValues[5].toLong() + delayMs
                if (ms < 0) ms = 0
                val sep = m.groupValues[4]
                "%02d:%02d:%02d%s%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, sep, ms % 1000)
            }
        }
        val f = File(cacheDir, "sub_${url.hashCode()}_$delayMs" + if (isVtt) ".vtt" else ".srt")
        f.writeText(out); f
    }.getOrNull()
}
