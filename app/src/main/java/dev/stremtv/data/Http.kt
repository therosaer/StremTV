package dev.stremtv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

val AppJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
}

fun buildHttpClient(cacheDir: File): OkHttpClient = OkHttpClient.Builder()
    .cache(Cache(File(cacheDir, "http"), 50L * 1024 * 1024))
    .connectTimeout(8, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    // Addon catalogs rarely change minute to minute; cache GETs for 10 min when the addon sets no policy.
    .addNetworkInterceptor { chain ->
        val res = chain.proceed(chain.request())
        if (chain.request().method == "GET" && res.header("Cache-Control") == null) {
            res.newBuilder().header("Cache-Control", "public, max-age=600").build()
        } else res
    }
    .build()

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

/** [timeoutMs] caps the whole call (connect, wait and body); without it only each connect/read step is limited. */
suspend fun OkHttpClient.getString(url: String, timeoutMs: Long = 0): String = withContext(Dispatchers.IO) {
    val call = newCall(Request.Builder().url(url).build())
    call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
    call.await().use { r ->
        if (!r.isSuccessful) throw IOException("HTTP ${r.code} for $url")
        r.readText()
    }
}

/** Body reads are blocking I/O; never run them on the caller's (possibly main) thread. */
suspend fun Response.readText(): String = withContext(Dispatchers.IO) { body?.string().orEmpty() }
