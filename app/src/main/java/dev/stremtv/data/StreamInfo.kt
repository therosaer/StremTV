package dev.stremtv.data

/** What we can tell about a stream from the text addons put in its name/title/description. */
data class StreamInfo(val res: String, val size: String?, val seeders: Int?, val hdr: Boolean, val rank: Int)

private val SIZE_RE = Regex("(\\d+(?:\\.\\d+)?)\\s?(GB|MB)", RegexOption.IGNORE_CASE)
private val SEED_RE = Regex("👤\\s?(\\d+)")
private val CAM_RE = Regex("\\b(cam|hdcam|ts|telesync)\\b")
private val SPLIT_RE = Regex("[^a-z0-9]+")

fun Stream.info(): StreamInfo {
    val t = listOfNotNull(name, title, description).joinToString(" ").lowercase()
    val (res, base) = when {
        "2160" in t || "4k" in t -> "4K" to 3
        "1080" in t -> "1080p" to 0
        "720" in t -> "720p" to 1
        else -> "SD" to 2
    }
    val hdr = "hdr" in t || "dovi" in t || "dv" in t.split(SPLIT_RE)
    val cam = if (CAM_RE.containsMatchIn(t)) 20 else 0
    val seeders = SEED_RE.find(listOfNotNull(name, title, description).joinToString(" "))?.groupValues?.get(1)?.toIntOrNull()
    val size = SIZE_RE.find(t)?.let { it.groupValues[1] + " " + it.groupValues[2].uppercase() }
    return StreamInfo(res, size, seeders, hdr, base * 10 + (if (hdr) 5 else 0) + cam)
}

/** Best first: SDR 1080p, then 720p, other, 4K; direct (debrid) links and well-seeded torrents ahead of weak ones. */
fun sortStreams(streams: List<Pair<String, Stream>>, preferAddon: String? = null, preferRes: String? = null): List<Pair<String, Stream>> =
    // Parse each stream's text once, not on every comparison: the list is re-sorted as each addon answers.
    streams.map { it to it.second.info() }.sortedWith(compareBy(
        { (p, i) -> if (preferAddon != null && p.first == preferAddon && preferRes != null && i.res == preferRes) 0 else 1 },
        { (_, i) -> i.rank },
        { (p, _) -> if (p.second.url != null) 0 else 1 },
        { (_, i) -> -(i.seeders ?: 0) },
    )).map { it.first }

/** The stream to auto-play, or null when nothing is clearly good enough (no 4K, torrents need a few seeders). */
fun pickBest(streams: List<Pair<String, Stream>>, preferAddon: String? = null, preferRes: String? = null): Pair<String, Stream>? =
    sortStreams(streams, preferAddon, preferRes).firstOrNull { (_, s) ->
        val i = s.info()
        i.rank < 20 && i.res != "4K" && (s.url != null || (i.seeders ?: 0) >= 3)
    }
