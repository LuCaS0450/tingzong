package cn.musicpilgrimage.app

import android.app.Application
import android.os.Build
import cn.musicpilgrimage.app.data.AppHttp
import cn.musicpilgrimage.app.data.AppServices
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.SvgDecoder
import java.util.concurrent.Executors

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

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient { AppHttp.shared }
            .components {
                if (Build.VERSION.SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
                add(SvgDecoder.Factory())
            }
            .crossfade(true)
            .build()
    }
}
