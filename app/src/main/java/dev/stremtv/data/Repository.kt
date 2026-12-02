package dev.stremtv.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.OkHttpClient

private val Context.store: DataStore<Preferences> by preferencesDataStore("stremtv")
private val KEY_AUTH = stringPreferencesKey("authKey")
private val KEY_ADDONS = stringPreferencesKey("addons")
private val KEY_EMAIL = stringPreferencesKey("email")

private val CINEMETA = "https://v3-cinemeta.strem.io/manifest.json"

/** Longest a single stream addon may take, start to finish. */
private const val STREAM_TIMEOUT_MS = 15_000L

/** One addon's answer to a stream search. */
class StreamBatch(val addon: String, val streams: List<Pair<String, Stream>>)

class Repository(private val context: Context, val http: OkHttpClient) {
    private val api = StremioApi(http)

    var authKey: String? = null
        private set

    private val _addons = MutableStateFlow<List<Addon>>(emptyList())
    val addons: StateFlow<List<Addon>> = _addons

    private val _library = MutableStateFlow<List<LibraryItem>>(emptyList())
    val library: StateFlow<List<LibraryItem>> = _library

    val isLoggedIn: Boolean get() = authKey != null

    /** Display name for the sidebar header: the part of the account email before the @. */
    var userName: String = "Guest"
        private set

    /** Restore session + cached addons instantly from disk, so the home screen never waits on the network. */
    suspend fun restore() {
        val prefs = context.store.data.first()
        authKey = prefs[KEY_AUTH]
        prefs[KEY_EMAIL]?.let { userName = it.substringBefore("@") }
        prefs[KEY_ADDONS]?.let {
            runCatching { AppJson.decodeFromString(ListSerializer(Addon.serializer()), it) }
                .onSuccess { list -> _addons.value = list }
        }
        if (_addons.value.isEmpty()) _addons.value = listOf(loadAddon(CINEMETA))
    }

    suspend fun login(email: String, password: String) {
        val key = api.login(email, password)
        authKey = key
        userName = email.substringBefore("@")
        context.store.edit { it[KEY_AUTH] = key; it[KEY_EMAIL] = email }
        refreshAccount()
    }

    suspend fun logout() {
        authKey?.let { api.logout(it) }
        authKey = null
        _library.value = emptyList()
        userName = "Guest"
        context.store.edit { it.remove(KEY_AUTH); it.remove(KEY_ADDONS); it.remove(KEY_EMAIL) }
        _addons.value = listOf(loadAddon(CINEMETA))
    }

    /** Pull addons + library from the account. Safe to call repeatedly. */
    suspend fun refreshAccount() {
        val key = authKey ?: return
        coroutineScope {
            val a = async { runCatching { api.addonCollection(key) }.getOrNull() }
            val l = async { runCatching { api.library(key) }.getOrNull() }
            a.await()?.takeIf { it.isNotEmpty() }?.let { list ->
                _addons.value = list
                context.store.edit {
                    it[KEY_ADDONS] = AppJson.encodeToString(ListSerializer(Addon.serializer()), list)
                }
            }
            l.await()?.let { _library.value = it }
        }
    }

    private suspend fun loadAddon(url: String): Addon =
        Addon(url, AppJson.decodeFromString(Manifest.serializer(), http.getString(url)))

    /**
     * Same rule as Stremio: anything with progress that is in the library, or was watched without being added
     * (removed + temp), excluding the "other" type. Newest first.
     */
    fun continueWatching(): List<LibraryItem> =
        _library.value.filter { it.type != "other" && (!it.removed || it.temp) && it.timeOffset > 0 }
            .sortedByDescending { it.mtime }
            .take(50)

    /**
     * Streams catalog rows as each addon responds (fast addons render first), with bounded concurrency
     * so a user with 30 addons doesn't open 30 sockets at once.
     */
    fun homeRows(): Flow<CatalogRow> = channelFlow {
        val gate = Semaphore(6)
        val defs = _addons.value.flatMap { addon ->
            addon.manifest.catalogs
                .filter { (it.type == "movie" || it.type == "series") && it.extra.none { e -> e.isRequired } }
                .map { addon to it }
        }
        defs.map { (addon, cat) ->
            async {
                gate.withPermit {
                    runCatching {
                        val json = http.getString("${addon.baseUrl}/catalog/${cat.type}/${cat.id}.json")
                        val metas = AppJson.decodeFromString(CatalogResponse.serializer(), json).metas
                        if (metas.isNotEmpty()) {
                            val title = "${cat.name ?: addon.manifest.name} · ${cat.type.replaceFirstChar { it.uppercase() }}"
                            send(CatalogRow(title, metas.take(30).map { it.clean().copy(type = it.type.ifBlank { cat.type }) }, addon.manifest.name))
                        }
                    }
                }
            }
        }.awaitAll()
    }

    suspend fun search(query: String): List<CatalogRow> = coroutineScope {
        val enc = java.net.URLEncoder.encode(query, "UTF-8")
        _addons.value.flatMap { addon ->
            addon.manifest.catalogs
                .filter { c -> c.extra.any { it.name == "search" } && (c.type == "movie" || c.type == "series") }
                .map { addon to it }
        }.map { (addon, cat) ->
            async {
                runCatching {
                    val json = http.getString("${addon.baseUrl}/catalog/${cat.type}/${cat.id}/search=$enc.json")
                    val metas = AppJson.decodeFromString(CatalogResponse.serializer(), json).metas
                    CatalogRow("${cat.name ?: cat.id} · ${cat.type}", metas.map { it.clean().copy(type = it.type.ifBlank { cat.type }) })
                }.getOrNull()
            }
        }.awaitAll().filterNotNull().filter { it.items.isNotEmpty() }
    }

    suspend fun meta(type: String, id: String): Meta {
        val addons = _addons.value.filter { it.supports("meta", type) }.ifEmpty { _addons.value }
        for (a in addons) {
            val m = runCatching {
                AppJson.decodeFromString(MetaResponse.serializer(), http.getString("${a.baseUrl}/meta/$type/$id.json")).meta
            }.getOrNull()
            if (m != null) return m.clean().copy(type = m.type.ifBlank { type })
        }
        error("No addon provided metadata")
    }

    /**
     * Query every stream addon in parallel and emit each one's answer as it arrives (an empty list if it failed or took
     * too long), so a slow addon never holds back the others. Direct (url) and torrent (infoHash) streams are returned.
     */
    fun streamBatches(type: String, videoId: String): Flow<StreamBatch> = channelFlow {
        val enc = videoId.replace(":", "%3A")
        _addons.value.filter { it.supports("stream", type) }.forEach { addon ->
            launch {
                val found = runCatching {
                    val json = http.getString("${addon.baseUrl}/stream/$type/$enc.json", STREAM_TIMEOUT_MS)
                    AppJson.decodeFromString(StreamResponse.serializer(), json).streams
                        .filter { !it.url.isNullOrBlank() || !it.infoHash.isNullOrBlank() }
                        .map { addon.manifest.name to it }
                }.getOrDefault(emptyList())
                send(StreamBatch(addon.manifest.name, found))
            }
        }
    }

    /** Every addon's streams in one list, once all have answered or timed out. */
    suspend fun streams(type: String, videoId: String): List<Pair<String, Stream>> =
        streamBatches(type, videoId).toList().flatMap { it.streams }

    /** Subtitles from every addon that declares the "subtitles" resource (OpenSubtitles etc.), as Stremio does. */
    suspend fun subtitles(type: String, videoId: String, extra: String? = null): List<AddonSubtitle> = coroutineScope {
        val enc = videoId.replace(":", "%3A") + (extra?.let { "/$it" } ?: "")
        _addons.value.filter { it.supports("subtitles", type) }.map { addon ->
            async {
                runCatching {
                    val json = http.getString("${addon.baseUrl}/subtitles/$type/$enc.json")
                    AppJson.decodeFromString(SubtitlesResponse.serializer(), json).subtitles
                        .filter { it.url.isNotBlank() }.take(80).map { AddonSubtitle(addon.manifest.name, it) }
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
    }

    suspend fun saveProgress(meta: MetaPreview, videoId: String?, positionMs: Long, durationMs: Long, videoOrder: List<String> = emptyList()) {
        val key = authKey ?: return
        val existing = _library.value.firstOrNull { it.id == meta.id }
        runCatching { api.saveProgress(key, existing, meta, videoId, positionMs, durationMs, videoOrder) }
        // Refresh local view of the library so Continue Watching updates immediately.
        runCatching { _library.value = api.library(key) }
    }
}
