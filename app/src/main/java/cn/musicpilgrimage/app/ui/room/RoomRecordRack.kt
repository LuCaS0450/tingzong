package cn.musicpilgrimage.app.ui.room

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.BlurMaskFilter
import android.graphics.Matrix
import android.graphics.Rect as AndroidRect
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

internal object RackImages {
    private val images = ConcurrentHashMap<String, ImageBitmap>()
    fun cached(key: String) = images[key]

    fun load(context: Context, name: String): ImageBitmap = loadAsset(context, "design/music-space/$name")

    @Synchronized fun loadAsset(context: Context, path: String, rgb565: Boolean = false): ImageBitmap =
        images.getOrPut(path) {
            val opts = BitmapFactory.Options().apply {
                if (rgb565) inPreferredConfig = Bitmap.Config.RGB_565
            }
            requireNotNull(context.assets.open(path).use { BitmapFactory.decodeStream(it, null, opts) }).asImageBitmap()
        }

    @Synchronized fun loadRegion(
        context: Context,
        path: String,
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        rgb565: Boolean = true,
    ): ImageBitmap {
        val key = "$path:$left,$top,$width,$height"
        return images.getOrPut(key) {
            val rect = AndroidRect(left, top, left + width, top + height)
            val opts = BitmapFactory.Options().apply {
                if (rgb565) inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bitmap = context.assets.open(path).use { stream ->
                val decoder = requireNotNull(BitmapRegionDecoder.newInstance(stream, false))
                try {
                    decoder.decodeRegion(rect, opts)
                } finally {
                    decoder.recycle()
                }
            }
            requireNotNull(bitmap).asImageBitmap()
        }
    }

    @Synchronized fun trimMemory() {
        images.clear()
    }
}

@Composable
internal fun rememberRoomTexture(key: String, cached: ImageBitmap?, decode: () -> ImageBitmap?): ImageBitmap? {
    if (cached != null) return cached
    return produceState<ImageBitmap?>(null, key) {
        value = withContext(Dispatchers.IO) { decode() }
    }.value
}

/** Approved A canvas: match the world's 480 CSS-pixel tile and 60% warm-white coat. */
@Composable internal fun RoomShelfWall(modifier:Modifier,content:@Composable BoxScope.()->Unit={}) {
    val context=LocalContext.current
    val path="design/swiss-world/canvas-warm-white.webp"
    val image=rememberRoomTexture(path,RackImages.cached(path)){RackImages.loadAsset(context,path,rgb565=true)}
    Box(modifier.drawWithCache {
        if (image == null) return@drawWithCache onDrawBehind { drawRect(Color(0xFFF1EFE9)) }
        val shader=ImageShader(image,TileMode.Repeated,TileMode.Repeated)
        val wall=ShaderBrush(shader)
        val tile=480.dp.toPx()
        shader.setLocalMatrix(Matrix().apply{setScale(tile/image.width,tile/image.height)})
        onDrawBehind {
            drawRect(wall)
            drawRect(Color(0xFFEEEDE7),alpha=.6f)
        }
    },content=content)
}

/** Geometry and satin-metal shading follow the approved 338px-wide front-end rack. */
@Composable internal fun RoomRecordRack(modifier:Modifier,bearings:List<Float>) {
    val context=LocalContext.current
    // Decode only the exact 1678x60 wood plank strip instead of the full multi-megapixel PNG.
    val path="design/music-space/shelf-natural.png"
    val key="$path:48,634,1678,60"
    val wood=rememberRoomTexture(key,RackImages.cached(key)){RackImages.loadRegion(context,path,48,634,1678,60,rgb565=true)}
    Spacer(modifier.drawWithCache {
        val u=size.width/338f
        val pad=ceil(24f*u).toInt()
        val shadowScale = 0.5f
        val shadowW = (ceil((size.width + pad * 2f) * shadowScale).toInt()).coerceAtLeast(1)
        val shadowH = (ceil((size.height + pad * 2f) * shadowScale).toInt()).coerceAtLeast(1)
        val shadowDstW = ceil(size.width).toInt() + pad * 2
        val shadowDstH = ceil(size.height).toInt() + pad * 2
        val shadowImage=RoomShadowCache.image("rack2:${size.width.roundToInt()}x${size.height.roundToInt()}:$bearings") {
            val bitmap=Bitmap.createBitmap(shadowW,shadowH,Bitmap.Config.ARGB_8888)
            val canvas=AndroidCanvas(bitmap)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.scale(shadowScale, shadowScale)
            canvas.translate(pad.toFloat(),pad.toFloat())
            paint.color=android.graphics.Color.argb(44,35,43,36)
            paint.maskFilter=BlurMaskFilter((1.5f*u).coerceAtLeast(0.5f),BlurMaskFilter.Blur.NORMAL)
            canvas.drawRoundRect(8f*u,2f*u,13f*u,size.height,2.5f*u,2.5f*u,paint)
            canvas.drawRoundRect(size.width-11f*u,2f*u,size.width-6f*u,size.height,2.5f*u,2.5f*u,paint)
            paint.color=android.graphics.Color.argb(64,51,41,30)
            paint.maskFilter=BlurMaskFilter((6f*u).coerceAtLeast(0.5f),BlurMaskFilter.Blur.NORMAL)
            for(bearing in bearings) {
                canvas.drawRect(2f*u,(bearing+5f)*u,size.width+2f*u,(bearing+19f)*u,paint)
            }
            bitmap.asImageBitmap()
        }
        val postHeight=size.height-3.5f*u
        val postXs = floatArrayOf(7f*u, size.width-12f*u)
        val postBrushes = Array(2) { i ->
            val x = postXs[i]
            Brush.horizontalGradient(
                0f to Color(0xFF6A7476),.19f to Color(0xFFAFB8BA),.35f to Color(0xFFDCE1E1),
                .58f to Color(0xFFBCC3C4),.81f to Color(0xFF919B9E),1f to Color(0xFF6D777A),
                startX=x,endX=x+5f*u
            )
        }
        val capBrushes = Array(2) { i ->
            val x = postXs[i]
            Brush.radialGradient(
                listOf(Color(0xFFE4E8E3),Color(0xFFABB5B0),Color(0xFF7C8783)),
                center=Offset(x+1.5f*u,postHeight-u),radius=5f*u
            )
        }
        val plankHeightPx = (14f*u).roundToInt().coerceAtLeast(1)
        val plankWidthPx = size.width.roundToInt().coerceAtLeast(1)
        val rivetXs = floatArrayOf(5f*u, size.width-5f*u)
        val rivetBrushes = bearings.map { bearing ->
            val y = bearing * u
            Array(2) { idx ->
                val x = rivetXs[idx]
                Brush.radialGradient(
                    listOf(Color(0xFFE5E8E4),Color(0xFFADB6B3),Color(0xFF727D7B)),
                    center=Offset(x-.5f*u,y+10.5f*u),radius=2.5f*u
                )
            }
        }
        val topHighlight = Color(0xFFE9BD83).copy(alpha=.4f)
        val bottomEdge = Color(0xFF4C2E1E).copy(alpha=.5f)
        val postCorner = CornerRadius(2.5f*u)
        val postSize = Size(5f*u, postHeight)
        onDrawBehind {
            drawImage(
                shadowImage,
                dstOffset = IntOffset(-pad, -pad),
                dstSize = IntSize(shadowDstW, shadowDstH),
                filterQuality = FilterQuality.Low,
            )
            for (i in 0..1) {
                val x = postXs[i]
                drawRoundRect(postBrushes[i], topLeft=Offset(x,0f), size=postSize, cornerRadius=postCorner)
                drawCircle(capBrushes[i], radius=3.5f*u, center=Offset(x+2.5f*u,postHeight))
            }
            for (bIdx in bearings.indices) {
                val y = bearings[bIdx] * u
                if (wood != null) drawImage(
                    wood,
                    dstOffset = IntOffset(0, y.roundToInt()),
                    dstSize = IntSize(plankWidthPx, plankHeightPx),
                ) else drawRect(Color(0xFFC69C72), Offset(0f,y), Size(plankWidthPx.toFloat(),plankHeightPx.toFloat()))
                drawLine(topHighlight, Offset(0f,y), Offset(size.width,y), .6f*u)
                drawLine(bottomEdge, Offset(0f,y+14f*u), Offset(size.width,y+14f*u), .6f*u)
                val pair = rivetBrushes[bIdx]
                drawCircle(pair[0], radius=1.65f*u, center=Offset(rivetXs[0], y+11f*u))
                drawCircle(pair[1], radius=1.65f*u, center=Offset(rivetXs[1], y+11f*u))
            }
        }
    })
}
