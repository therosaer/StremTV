package dev.stremtv.data

import android.text.Html
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class Manifest(
    val id: String = "",
    val name: String = "",
    val version: String = "",
    val description: String? = null,
    val logo: String? = null,
    val resources: List<JsonElement> = emptyList(),
    val types: List<String> = emptyList(),
    val catalogs: List<CatalogDef> = emptyList(),
)

@Serializable
data class CatalogDef(
    val type: String = "",
    val id: String = "",
    val name: String? = null,
    val extra: List<ExtraDef> = emptyList(),
)

@Serializable
data class ExtraDef(val name: String = "", val isRequired: Boolean = false)

@Serializable
data class Addon(val transportUrl: String, val manifest: Manifest) {
    /** Base URL without the trailing /manifest.json. */
    val baseUrl: String get() = transportUrl.substringBefore("?").removeSuffix("/manifest.json").trimEnd('/')

    fun supports(resource: String, type: String): Boolean = manifest.resources.any { r ->
        val s = r.toString()
        // Resource is either "stream" or {"name":"stream","types":[...]}.
        s.contains("\"$resource\"") && (!s.startsWith("{") || s.contains("\"$type\""))
    }
}

@Serializable
data class MetaPreview(
    val id: String,
    val type: String = "",
    val name: String = "",
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: String? = null,
    val genres: List<String>? = null,
)

@Serializable
data class CatalogResponse(val metas: List<MetaPreview> = emptyList())

@Serializable
data class Video(
    val id: String,
    val title: String? = null,
    val name: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val thumbnail: String? = null,
    val overview: String? = null,
    val released: String? = null,
) {
    val label: String get() = title ?: name ?: "Episode ${episode ?: ""}"
}

@Serializable
data class Meta(
    val id: String,
    val type: String = "",
    val name: String = "",
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val runtime: String? = null,
    val imdbRating: String? = null,
    val genres: List<String>? = null,
    val cast: List<String>? = null,
    val director: List<String>? = null,
    val videos: List<Video> = emptyList(),
)

@Serializable
data class MetaResponse(val meta: Meta)

@Serializable
data class Stream(
    val url: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val sources: List<String> = emptyList(),
    val name: String? = null,
    val title: String? = null,
    val description: String? = null,
    val behaviorHints: BehaviorHints? = null,
) {
    val display: String get() = listOfNotNull(name, title ?: description).joinToString(" — ").ifBlank { "Stream" }
}

@Serializable
data class BehaviorHints(
    val notWebReady: Boolean = false,
    val filename: String? = null,
)

@Serializable
data class StreamResponse(val streams: List<Stream> = emptyList())

data class CatalogRow(val title: String, val items: List<MetaPreview>, val source: String = "")

/** A library entry as stored by Stremio. [raw] is preserved so sync writes never drop unknown fields. */
data class LibraryItem(
    val id: String,
    val name: String,
    val type: String,
    val poster: String?,
    val timeOffset: Long,
    val duration: Long,
    val videoId: String?,
    val mtime: String,
    /** Removed from the library. Combined with [temp] this is "watched but never added" (still shown in Continue Watching). */
    val removed: Boolean,
    val temp: Boolean,
    val raw: kotlinx.serialization.json.JsonObject,
)

@Serializable
data class SubtitleItem(val id: String = "", val url: String = "", val lang: String = "")

@Serializable
data class SubtitlesResponse(val subtitles: List<SubtitleItem> = emptyList())

/** A subtitle from an addon, tagged with the addon's name. */
data class AddonSubtitle(val addon: String, val item: SubtitleItem)

/** Addons sometimes ship HTML-escaped text ("O&apos;Dea", "&amp;"); decode entities and strip stray tags for display. */
fun String.unescapeHtml(): String =
    if ('&' in this || '<' in this) Html.fromHtml(this, Html.FROM_HTML_MODE_COMPACT).toString().trim() else this

fun MetaPreview.clean() = copy(name = name.unescapeHtml(), description = description?.unescapeHtml())

fun Meta.clean() = copy(
    name = name.unescapeHtml(),
    description = description?.unescapeHtml(),
    cast = cast?.map { it.unescapeHtml() },
    director = director?.map { it.unescapeHtml() },
    genres = genres?.map { it.unescapeHtml() },
    videos = videos.map { it.copy(title = it.title?.unescapeHtml(), name = it.name?.unescapeHtml(), overview = it.overview?.unescapeHtml()) },
)
