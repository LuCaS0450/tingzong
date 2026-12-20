package cn.musicpilgrimage.app.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Generates a crisp, denoised architectural outline bitmap from a reference image:
 * 1) Downscales to a clean optical working grid (max 420px on longest side)
 * 2) Applies a 3x3 Gaussian pre-smoothing kernel to suppress film grain and foliage noise
 * 3) Extracts Sobel gradient magnitude with adaptive percentile thresholding
 * 4) Renders warm-ivory architectural contours on transparent background
 */
internal object OpticalEdgeOutline {
    private const val MAX_DIM = 420
    private const val EDGE_R = 248
    private const val EDGE_G = 246
    private const val EDGE_B = 240

    suspend fun extractFromDrawable(drawable: Drawable): Bitmap? = withContext(Dispatchers.Default) {
        val source = drawableToBitmap(drawable) ?: return@withContext null
        try {
            extractFromBitmap(source)
        } finally {
            if (drawable !is BitmapDrawable || source !== drawable.bitmap) {
                source.recycle()
            }
        }
    }

    internal fun extractFromBitmap(source: Bitmap): Bitmap? {
        val sw = source.width
        val sh = source.height
        if (sw < 4 || sh < 4) return null

        val scale = min(1f, MAX_DIM.toFloat() / maxOf(sw, sh).toFloat())
        val w = (sw * scale).roundToInt().coerceAtLeast(4)
        val h = (sh * scale).roundToInt().coerceAtLeast(4)
        val scaled = if (w == sw && h == sh) source else Bitmap.createScaledBitmap(source, w, h, true)

        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== source) scaled.recycle()

        val luma = FloatArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }

        // 3x3 Gaussian blur [1 2 1; 2 4 2; 1 2 1] / 16 to suppress sensor/JPEG noise
        val smooth = FloatArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            val up = row - w
            val dn = row + w
            for (x in 1 until w - 1) {
                smooth[row + x] = (
                    luma[up + x - 1] + 2f * luma[up + x] + luma[up + x + 1] +
                    2f * luma[row + x - 1] + 4f * luma[row + x] + 2f * luma[row + x + 1] +
                    luma[dn + x - 1] + 2f * luma[dn + x] + luma[dn + x + 1]
                ) / 16f
            }
        }

        // Sobel gradient magnitude
        val mag = FloatArray(w * h)
        var maxMag = 1f
        val histogram = IntArray(256)
        for (y in 1 until h - 1) {
            val row = y * w
            val up = row - w
            val dn = row + w
            for (x in 1 until w - 1) {
                val gx = -smooth[up + x - 1] + smooth[up + x + 1] -
                    2f * smooth[row + x - 1] + 2f * smooth[row + x + 1] -
                    smooth[dn + x - 1] + smooth[dn + x + 1]
                val gy = -smooth[up + x - 1] - 2f * smooth[up + x] - smooth[up + x + 1] +
                    smooth[dn + x - 1] + 2f * smooth[dn + x] + smooth[dn + x + 1]
                val m = hypot(gx.toDouble(), gy.toDouble()).toFloat()
                mag[row + x] = m
                if (m > maxMag) maxMag = m
                val bin = (m / 4f).toInt().coerceIn(0, 255)
                histogram[bin]++
            }
        }

        // Adaptive threshold around top ~14% strongest architectural edges
        val interiorCount = (w - 2) * (h - 2)
        val targetKeep = (interiorCount * 0.14f).toInt().coerceAtLeast(1)
        var acc = 0
        var lowBin = 14
        for (b in 255 downTo 0) {
            acc += histogram[b]
            if (acc >= targetKeep) {
                lowBin = b
                break
            }
        }
        val lowThresh = (lowBin * 4f).coerceIn(34f, 128f)
        val highThresh = (lowThresh * 2.15f).coerceAtMost(maxMag.coerceAtLeast(lowThresh + 1f))

        val outPixels = IntArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val m = mag[row + x]
                if (m < lowThresh) continue
                val norm = ((m - lowThresh) / (highThresh - lowThresh)).coerceIn(0f, 1f)
                val alpha = (norm * 238f).roundToInt().coerceIn(0, 240)
                if (alpha > 12) {
                    outPixels[row + x] = Color.argb(alpha, EDGE_R, EDGE_G, EDGE_B)
                }
            }
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, w, 0, 0, w, h)
        }
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap? {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val bmp = drawable.bitmap
            if (bmp.config != Bitmap.Config.HARDWARE) return bmp
            return bmp.copy(Bitmap.Config.ARGB_8888, false)
        }
        val w = drawable.intrinsicWidth.coerceAtLeast(1)
        val h = drawable.intrinsicHeight.coerceAtLeast(1)
        val scale = min(1f, MAX_DIM.toFloat() / maxOf(w, h).toFloat())
        val bw = (w * scale).roundToInt().coerceAtLeast(4)
        val bh = (h * scale).roundToInt().coerceAtLeast(4)
        val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        drawable.setBounds(0, 0, bw, bh)
        drawable.draw(canvas)
        return bitmap
    }
}
