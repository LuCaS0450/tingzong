package cn.musicpilgrimage.app

import android.app.Application
import android.content.ComponentCallbacks2
import cn.musicpilgrimage.app.data.AppHttp
import cn.musicpilgrimage.app.data.AppServices
import cn.musicpilgrimage.app.ui.room.RackImages
import cn.musicpilgrimage.app.ui.room.RoomShadowCache
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import java.io.File

class PilgrimageApplication : Application(), ImageLoaderFactory {
    val services by lazy { AppServices(this) }

    override fun onCreate() {
        super.onCreate()
        // Kick off bundled catalog streaming + auth init off the main thread before MainActivity.onCreate().
        Thread({ services }, "tingzong-warmup").apply {
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                RoomShadowCache.trimMemory(aggressive = true)
                RackImages.trimMemory()
                Coil.imageLoader(this).memoryCache?.clear()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                RoomShadowCache.trimMemory(aggressive = false)
            }
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient { AppHttp.shared }
            // User media assets use immutable UUID media_ids and both memory & disk caches are
            // cleared on signOut(), so skip server no-cache revalidation stalls on cached photos.
            .respectCacheHeaders(false)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.18)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "coil-image-cache"))
                    .maxSizeBytes(96L * 1024 * 1024)
                    .build()
            }
            .allowRgb565(true)
            .crossfade(true)
            .build()
    }
}
