package dev.stremtv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant

/** Thin client for the (unofficial) api.strem.io account API: login, addon collection, library sync. */
class StremioApi(private val http: OkHttpClient) {

    private val base = "https://api.strem.io/api"

    private suspend fun call(method: String, body: JsonObject): JsonElement = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$base/$method")
            .post(AppJson.encodeToString(JsonObject.serializer(), body).toRequestBody("application/json".toMediaType()))
            .build()
        val text = http.newCall(req).await().use { it.readText() }
        val root = AppJson.parseToJsonElement(text).jsonObject
        root["error"]?.takeIf { it !is JsonNull }?.let { e ->
            val msg = (e as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: e.toString()
            throw IOException(msg)
        }
        root["result"] ?: JsonNull
    }

    suspend fun login(email: String, password: String): String {
        val res = call("login", buildJsonObject {
            put("type", "Login")
            put("email", email)
            put("password", password)
            put("facebook", false)
        })
        return res.jsonObject["authKey"]?.jsonPrimitive?.contentOrNull ?: throw IOException("No auth key returned")
    }

    suspend fun logout(authKey: String) {
        runCatching { call("logout", buildJsonObject { put("type", "Logout"); put("authKey", authKey) }) }
    }

    suspend fun addonCollection(authKey: String): List<Addon> {
        val res = call("addonCollectionGet", buildJsonObject {
            put("type", "AddonCollectionGet")
            put("authKey", authKey)
            put("update", true)
        })
        val arr = res.jsonObject["addons"]?.jsonArray ?: return emptyList()
        return AppJson.decodeFromJsonElement(ListSerializer(Addon.serializer()), arr)
    }

    suspend fun library(authKey: String): List<LibraryItem> {
        val res = call("datastoreGet", buildJsonObject {
            put("type", "DatastoreGet")
            put("authKey", authKey)
            put("collection", "libraryItem")
            put("ids", JsonArray(emptyList()))
            put("all", true)
        })
        return (res as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val state = o["state"] as? JsonObject
            LibraryItem(
                id = o["_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                type = o["type"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                poster = o["poster"]?.jsonPrimitive?.contentOrNull,
                timeOffset = state?.get("timeOffset")?.jsonPrimitive?.longOrNull ?: 0,
                duration = state?.get("duration")?.jsonPrimitive?.longOrNull ?: 0,
                videoId = state?.get("video_id")?.jsonPrimitive?.contentOrNull,
                mtime = o["_mtime"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                removed = o["removed"]?.jsonPrimitive?.booleanOrNull ?: false,
                temp = o["temp"]?.jsonPrimitive?.booleanOrNull ?: false,
                raw = o,
            )
        }
    }

    /** Writes playback progress back to the user's library so every Stremio client stays in sync. */
    suspend fun saveProgress(
        authKey: String,
        existing: LibraryItem?,
        meta: MetaPreview,
        videoId: String?,
        positionMs: Long,
        durationMs: Long,
        videoOrder: List<String> = emptyList(),
    ) {
        val now = Instant.now().toString()
        val oldState = (existing?.raw?.get("state") as? JsonObject) ?: JsonObject(emptyMap())
        // A movie watched to (almost) the end is "done": Stremio resets its offset so it leaves Continue Watching.
        val finishedMovie = meta.type == "movie" && durationMs > 0 && positionMs >= durationMs * 0.9
        val timesWatched = (oldState["timesWatched"]?.jsonPrimitive?.longOrNull ?: 0L) + if (finishedMovie) 1 else 0
        // Episodes watched past 90% are ticked in Stremio's per-series watched bitfield so every client shows them.
        val finishedEpisode = meta.type == "series" && videoId != null && durationMs > 0 && positionMs >= durationMs * 0.9 && videoId in videoOrder
        val watchedField: Map<String, JsonElement> = if (finishedEpisode && videoId != null) {
            val old = (oldState["watched"] as? JsonPrimitive)?.contentOrNull
            val set = WatchedBits.watchedSet(old, videoOrder) + videoId
            mapOf("watched" to JsonPrimitive(WatchedBits.encode(set, videoOrder)))
        } else emptyMap()
        val newState = JsonObject(oldState + watchedField + mapOf(
            "timeOffset" to JsonPrimitive(if (finishedMovie) 0L else positionMs),
            "duration" to JsonPrimitive(durationMs),
            "video_id" to (videoId?.let(::JsonPrimitive) ?: JsonNull),
            "lastWatched" to JsonPrimitive(now),
            "timesWatched" to JsonPrimitive(timesWatched),
        ))
        // Titles you watch without adding them to your library are stored as removed + temp, exactly like Stremio does;
        // never silently add things to the user's library.
        val base = existing?.raw ?: buildJsonObject {
            put("_id", meta.id)
            put("name", meta.name)
            put("type", meta.type)
            put("poster", meta.poster)
            put("posterShape", "poster")
            put("removed", true)
            put("temp", true)
            put("_ctime", now)
        }
        val item = JsonObject(base + mapOf("state" to newState, "_mtime" to JsonPrimitive(now)))
        call("datastorePut", buildJsonObject {
            put("type", "DatastorePut")
            put("authKey", authKey)
            put("collection", "libraryItem")
            put("changes", JsonArray(listOf(item)))
        })
    }
}
