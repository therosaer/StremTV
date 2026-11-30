package dev.stremtv

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import dev.stremtv.data.Repository
import dev.stremtv.data.buildHttpClient

class StremApp : Application(), ImageLoaderFactory {
    val torrents by lazy { dev.stremtv.data.TorrentEngine(this) }
    val http by lazy { buildHttpClient(cacheDir) }
    val repository by lazy { Repository(this, http) }

    override fun onCreate() {
        super.onCreate()
        torrents.warmUp()   // bring up libtorrent + DHT now, not on the first play
    }

    // One shared image pipeline: reuses the OkHttp client, bounded RAM, big disk cache, no hardware-bitmap churn on TV GPUs.
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(http)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.20).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("img")).maxSizeBytes(250L * 1024 * 1024).build() }
        .diskCachePolicy(CachePolicy.ENABLED)
        .respectCacheHeaders(false)
        .build()
}
