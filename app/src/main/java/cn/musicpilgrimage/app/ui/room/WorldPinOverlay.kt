package cn.musicpilgrimage.app.ui.room

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as GraphicsCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

private val RedEnamel = intArrayOf(189, 56, 43)
private val VisitedEnamel = intArrayOf(59, 68, 63)
private val IvoryEnamel = intArrayOf(245, 242, 234)
private val IvoryEdge = intArrayOf(196, 191, 178)

/**
 * Native overlay mounted directly above `MapView` inside the same host container.
 *
 * Splits sphere lighting into two independent hardware-composited layers so spinning the globe
 * never invalidates the static shading layer, never runs `canvas.clipPath`, and never allocates
 * shaders or triggers `onDraw()` per frame:
 * 1. [staticView]: grounded drop shadow + lower-right terminator + warm paper rim bounce (cached bitmap,
 *    only updated when zoom or sphere bounds change).
 * 2. [highlightClip] + [highlightSpot]: a sphere-sized `clipToOutline` oval container holding a single
 *    pre-baked silk highlight bitmap whose GPU RenderNode properties (`translationX/Y`, `rotation`,
 *    `scaleX`, `alpha`) update in <0.05ms as the camera longitude/latitude changes.
 */
internal class GlobeLightingView(context: Context) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val staticView = StaticShadingView(context)
    private val highlightClip = FrameLayout(context)
    private val highlightSpot = HighlightSpotView(context)

    private var bounds: GlobeBounds? = null
    private var zoom: Double = 0.0
    private var globeZoom: Double = 0.0
    private var overviewY: Float = 0f
    private var cameraLat: Double = InitialWorldLatitude
    private var cameraLon: Double = InitialWorldLongitude
    private var perspectiveK: Float = 0.28f
    private var visibleVisual: Boolean = false

    private var clipLeftPx: Int = Int.MIN_VALUE
    private var clipTopPx: Int = Int.MIN_VALUE
    private var clipDiameterPx: Int = 0
    private var spotSizePx: Int = 0

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        clipChildren = false
        clipToPadding = false

        addView(
            staticView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )

        highlightClip.isClickable = false
        highlightClip.isFocusable = false
        highlightClip.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        highlightClip.clipChildren = true
        highlightClip.clipToOutline = true
        highlightClip.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        highlightClip.visibility = GONE
        highlightClip.addView(highlightSpot, LayoutParams(0, 0))
        addView(highlightClip, LayoutParams(0, 0))
    }

    fun updateState(
        hasVisual: Boolean,
        bounds: GlobeBounds?,
        zoom: Double,
        globeZoom: Double,
        overviewY: Float,
        cameraLat: Double,
        cameraLon: Double,
        perspectiveK: Float,
    ) {
        val active = hasVisual && bounds != null && (zoom - globeZoom) < 0.25
        val activeBounds = if (active) bounds else null
        val staticChanged = visibleVisual != active ||
            this.bounds != activeBounds ||
            (active && (abs(this.zoom - zoom) > 1e-4 || abs(this.globeZoom - globeZoom) > 1e-4 || abs(this.overviewY - overviewY) > 0.5f))
        val cameraChanged = staticChanged ||
            (active && (
                abs(this.cameraLat - cameraLat) > 1e-3 ||
                    abs(this.cameraLon - cameraLon) > 1e-3 ||
                    abs(this.perspectiveK - perspectiveK) > 1e-4
                ))

        visibleVisual = active
        this.bounds = activeBounds
        this.zoom = zoom
        this.globeZoom = globeZoom
        this.overviewY = overviewY
        this.cameraLat = cameraLat
        this.cameraLon = cameraLon
        this.perspectiveK = perspectiveK

        if (staticChanged) {
            staticView.updateStatic(active, activeBounds, zoom, globeZoom, overviewY)
            syncHighlightContainerGeometry(activeBounds)
        }
        if (cameraChanged) {
            syncHighlightTransform(activeBounds)
        }
    }

    private fun syncHighlightContainerGeometry(b: GlobeBounds?) {
        if (b == null) {
            if (highlightClip.visibility != GONE) highlightClip.visibility = GONE
            return
        }
        val r = (b.radius - WorldMapMath.globeClipInsetPx(density) * 0.45f).coerceAtLeast(1f)
        val diameter = (r * 2f).roundToInt().coerceAtLeast(2)
        val left = (b.x - diameter * 0.5f).roundToInt()
        val top = (b.y - diameter * 0.5f).roundToInt()
        val desiredSpotSize = (r * 1.24f).roundToInt().coerceAtLeast(2)

        if (clipDiameterPx != diameter || spotSizePx != desiredSpotSize) {
            clipDiameterPx = diameter
            spotSizePx = desiredSpotSize
            clipLeftPx = left
            clipTopPx = top

            val clipLp = highlightClip.layoutParams as LayoutParams
            clipLp.width = diameter
            clipLp.height = diameter
            highlightClip.layoutParams = clipLp
            highlightClip.translationX = left.toFloat()
            highlightClip.translationY = top.toFloat()
            highlightClip.invalidateOutline()

            val spotLp = highlightSpot.layoutParams as LayoutParams
            spotLp.width = desiredSpotSize
            spotLp.height = desiredSpotSize
            highlightSpot.layoutParams = spotLp
            highlightSpot.pivotX = desiredSpotSize * 0.5f
            highlightSpot.pivotY = desiredSpotSize * 0.5f
        } else if (clipLeftPx != left || clipTopPx != top) {
            clipLeftPx = left
            clipTopPx = top
            highlightClip.translationX = left.toFloat()
            highlightClip.translationY = top.toFloat()
        }
    }

    private fun syncHighlightTransform(b: GlobeBounds?) {
        if (b == null || clipDiameterPx <= 0 || spotSizePx <= 0) {
            if (highlightClip.visibility != GONE) highlightClip.visibility = GONE
            return
        }
        if (highlightClip.visibility != VISIBLE) highlightClip.visibility = VISIBLE

        val deltaZoom = (zoom - globeZoom).coerceAtLeast(0.0).toFloat()
        val lightStrength = 1f - WorldMapMath.smoothstep(0f, 0.24f, deltaZoom)
        if (lightStrength <= 0.01f) {
            if (highlightSpot.alpha != 0f) highlightSpot.alpha = 0f
            return
        }
        val proj = WorldMapMath.projectGlobePoint(
            pointLat = WorldMapMath.GlobeHighlightAnchorLat,
            pointLon = WorldMapMath.GlobeHighlightAnchorLon,
            cameraLat = cameraLat,
            cameraLon = cameraLon,
            perspectiveK = perspectiveK,
        )
        if (proj.frontFacing <= 0.005f) {
            if (highlightSpot.alpha != 0f) highlightSpot.alpha = 0f
            return
        }
        val vis = lightStrength * WorldMapMath.smoothstep(0f, 0.56f, proj.frontFacing)
        if (vis <= 0.004f) {
            if (highlightSpot.alpha != 0f) highlightSpot.alpha = 0f
            return
        }

        val r = clipDiameterPx * 0.5f
        val localHx = r + proj.nx * r
        val localHy = r + proj.ny * r
        val radialDeg = Math.toDegrees(atan2(proj.ny.toDouble(), proj.nx.toDouble())).toFloat()
        val foreshorten = (0.24f + 0.76f * sqrt(proj.frontFacing)).coerceIn(0.24f, 1f)
        val halfSpot = spotSizePx * 0.5f

        // Pure RenderNode property updates: zero invalidate(), zero requestLayout(), zero onDraw().
        highlightSpot.translationX = localHx - halfSpot
        highlightSpot.translationY = localHy - halfSpot
        highlightSpot.rotation = radialDeg
        highlightSpot.scaleX = foreshorten
        highlightSpot.alpha = vis
    }

    fun release() {
        staticView.release()
        highlightSpot.release()
    }

    private inner class HighlightSpotView(context: Context) : View(context) {
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val destRect = Rect()
        private var bakedBitmap: Bitmap? = null

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        private fun ensureBakedBitmap(): Bitmap? {
            val existing = bakedBitmap
            if (existing != null && !existing.isRecycled) return existing
            val size = 160
            val bmp = runCatching { Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888) }.getOrNull()
                ?: return null
            val c = AndroidCanvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val cx = size * 0.5f
            val cy = size * 0.5f

            // Broad matte-ceramic silk sheen (fills full 1.24r diameter -> radius = 0.62r).
            p.shader = RadialGradient(
                cx,
                cy,
                cx,
                intArrayOf(
                    argb(0xFF, 0xFD, 0xF8, 0.13f),
                    argb(0xFF, 0xFD, 0xF8, 0.065f),
                    argb(0xFF, 0xFD, 0xF8, 0.018f),
                    0x00FFFDF8,
                ),
                floatArrayOf(0f, 0.42f, 0.74f, 1f),
                Shader.TileMode.CLAMP,
            )
            c.drawCircle(cx, cy, cx, p)

            // Soft inner specular core (radius = 0.27r -> 0.27 / 0.62 = 0.4355 of baked radius).
            val coreR = cx * (0.27f / 0.62f)
            p.shader = RadialGradient(
                cx,
                cy,
                coreR,
                intArrayOf(
                    argb(0xFF, 0xFE, 0xFB, 0.14f),
                    argb(0xFF, 0xFE, 0xFB, 0.055f),
                    0x00FFFEFB,
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
            c.drawCircle(cx, cy, coreR, p)
            bakedBitmap = bmp
            return bmp
        }

        override fun onDraw(canvas: AndroidCanvas) {
            val bmp = ensureBakedBitmap() ?: return
            destRect.set(0, 0, width, height)
            canvas.drawBitmap(bmp, null, destRect, bitmapPaint)
        }

        fun release() {
            bakedBitmap?.recycle()
            bakedBitmap = null
        }
    }

    private inner class StaticShadingView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val clipPath = AndroidPath()
        private var active: Boolean = false
        private var bounds: GlobeBounds? = null
        private var zoom: Double = 0.0
        private var globeZoom: Double = 0.0
        private var overviewY: Float = 0f
        private var cachedStaticBitmap: Bitmap? = null
        private var cachedLeft: Float = 0f
        private var cachedTop: Float = 0f
        private var cachedBounds: GlobeBounds? = null

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun updateStatic(
            active: Boolean,
            bounds: GlobeBounds?,
            zoom: Double,
            globeZoom: Double,
            overviewY: Float,
        ) {
            this.active = active
            this.bounds = bounds
            this.zoom = zoom
            this.globeZoom = globeZoom
            this.overviewY = overviewY
            visibility = if (active) VISIBLE else GONE
            if (active) invalidate()
        }

        fun release() {
            cachedStaticBitmap?.recycle()
            cachedStaticBitmap = null
            cachedBounds = null
        }

        override fun onDraw(canvas: AndroidCanvas) {
            val currentBounds = bounds ?: return
            if (!active) return
            val deltaZoom = (zoom - globeZoom).coerceAtLeast(0.0).toFloat()
            if (deltaZoom >= 0.25f) return

            val atOverview = deltaZoom < 0.005f && abs(currentBounds.y - overviewY) <= 0.5f
            if (atOverview) {
                val bitmap = ensureStaticCache(currentBounds)
                if (bitmap != null) {
                    canvas.drawBitmap(bitmap, cachedLeft, cachedTop, null)
                    return
                }
            }
            drawStaticGlobeShading(canvas, currentBounds, deltaZoom)
        }

        private fun ensureStaticCache(currentBounds: GlobeBounds): Bitmap? {
            val existing = cachedStaticBitmap
            if (existing != null && !existing.isRecycled && cachedBounds == currentBounds) {
                return existing
            }
            existing?.recycle()
            val padH = ceil(max(32f * density, currentBounds.radius * 0.28f))
            val padTop = ceil(16f * density)
            val padBottom = ceil(60f * density)
            val left = floor(currentBounds.x - currentBounds.radius - padH)
            val top = floor(currentBounds.y - currentBounds.radius - padTop)
            val width = ceil(2f * currentBounds.radius + 2f * padH + 2f).toInt().coerceAtLeast(1)
            val height = ceil(2f * currentBounds.radius + padTop + padBottom + 2f).toInt().coerceAtLeast(1)
            val bitmap = runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }.getOrNull()
                ?: return null
            val offscreen = AndroidCanvas(bitmap)
            drawStaticGlobeShading(
                offscreen,
                currentBounds.copy(x = currentBounds.x - left, y = currentBounds.y - top),
                deltaZoom = 0f,
            )
            cachedStaticBitmap = bitmap
            cachedLeft = left
            cachedTop = top
            cachedBounds = currentBounds
            return bitmap
        }

        private fun drawStaticGlobeShading(canvas: AndroidCanvas, b: GlobeBounds, deltaZoom: Float) {
            val r = (b.radius - WorldMapMath.globeClipInsetPx(density) * 0.45f).coerceAtLeast(1f)

            // 1. Soft diffuse floating ground shadow, gently offset bottom-right to match upper-left key light.
            val shadowAlpha = 1f - WorldMapMath.smoothstep(0f, 0.16f, deltaZoom)
            if (shadowAlpha > 0.01f) {
                drawEllipticalShadow(
                    canvas = canvas,
                    cx = b.x + r * 0.14f,
                    cy = b.y + r + 11f * density,
                    width = r * 1.56f,
                    height = 38f * density,
                    colors = intArrayOf(
                        argb(0x2A, 0x36, 0x3C, 0.13f * shadowAlpha),
                        argb(0x2A, 0x36, 0x3C, 0.06f * shadowAlpha),
                        argb(0x2A, 0x36, 0x3C, 0.018f * shadowAlpha),
                        0x00000000,
                    ),
                    stops = floatArrayOf(0f, 0.42f, 0.72f, 1f),
                )
                drawEllipticalShadow(
                    canvas = canvas,
                    cx = b.x + r * 0.11f,
                    cy = b.y + r + 8.5f * density,
                    width = r * 1.06f,
                    height = 20f * density,
                    colors = intArrayOf(
                        argb(0x20, 0x2B, 0x31, 0.17f * shadowAlpha),
                        argb(0x20, 0x2B, 0x31, 0.075f * shadowAlpha),
                        0x00000000,
                    ),
                    stops = floatArrayOf(0f, 0.52f, 1f),
                )
                drawEllipticalShadow(
                    canvas = canvas,
                    cx = b.x + r * 0.08f,
                    cy = b.y + r + 6.5f * density,
                    width = r * 0.60f,
                    height = 9.5f * density,
                    colors = intArrayOf(
                        argb(0x18, 0x22, 0x28, 0.15f * shadowAlpha),
                        argb(0x18, 0x22, 0x28, 0.05f * shadowAlpha),
                        0x00000000,
                    ),
                    stops = floatArrayOf(0f, 0.50f, 1f),
                )
            }

            // 2. Matte-ceramic spherical shading: soft cool-ocean terminator + warm paper bounce along lower rim.
            val lightStrength = 1f - WorldMapMath.smoothstep(0f, 0.24f, deltaZoom)
            if (lightStrength > 0.01f) {
                canvas.save()
                clipPath.reset()
                clipPath.addCircle(b.x, b.y, r, AndroidPath.Direction.CW)
                canvas.clipPath(clipPath)

                paint.shader = RadialGradient(
                    b.x - r * 0.42f,
                    b.y - r * 0.44f,
                    max(1f, r * 1.54f),
                    intArrayOf(
                        0x00000000,
                        0x00000000,
                        argb(0x12, 0x2A, 0x3A, 0.045f * lightStrength),
                        argb(0x10, 0x26, 0x36, 0.11f * lightStrength),
                        argb(0x0E, 0x22, 0x32, 0.17f * lightStrength),
                    ),
                    floatArrayOf(0f, 0.48f, 0.68f, 0.85f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(b.x, b.y, r, paint)

                paint.shader = RadialGradient(
                    b.x + r * 0.22f,
                    b.y + r * 0.78f,
                    max(1f, r * 0.62f),
                    intArrayOf(
                        argb(0xF7, 0xF6, 0xF2, 0.085f * lightStrength),
                        argb(0xF7, 0xF6, 0xF2, 0.032f * lightStrength),
                        0x00F7F6F2,
                    ),
                    floatArrayOf(0f, 0.46f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(b.x, b.y, r, paint)

                paint.shader = RadialGradient(
                    b.x,
                    b.y,
                    max(1f, r),
                    intArrayOf(
                        0x00000000,
                        0x00000000,
                        argb(0x10, 0x26, 0x34, 0.025f * lightStrength),
                        argb(0x0E, 0x22, 0x30, 0.055f * lightStrength),
                    ),
                    floatArrayOf(0f, 0.86f, 0.95f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(b.x, b.y, r, paint)

                paint.shader = null
                canvas.restore()
            }
        }

        private fun drawEllipticalShadow(
            canvas: AndroidCanvas,
            cx: Float,
            cy: Float,
            width: Float,
            height: Float,
            colors: IntArray,
            stops: FloatArray,
        ) {
            val radius = max(1f, width * 0.5f)
            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(1f, height / max(1f, width))
            paint.shader = RadialGradient(0f, 0f, radius, colors, stops, Shader.TileMode.CLAMP)
            canvas.drawCircle(0f, 0f, radius, paint)
            paint.shader = null
            canvas.restore()
        }
    }

    private fun argb(r: Int, g: Int, b: Int, alpha: Float): Int =
        android.graphics.Color.argb((alpha * 255f).roundToInt().coerceIn(0, 255), r, g, b)
}

internal fun renderWorldPinArtwork(
    density: Float,
    snapToStreet: Boolean,
    visited: Boolean = false,
    selected: Boolean = false,
    cluster: Boolean = false,
    showClusterText: Boolean = false,
): Bitmap {
    val bitmap = worldPinBitmap(density)
    val bitmapSize = bitmap.width
    val center = bitmapSize / 2f
    val zoom = if (snapToStreet) 11.0 else if (showClusterText) 3.0 else 1.0
    val pointRadius = if (snapToStreet) 6.4f else 5.0f
    val radius = if (cluster) 7.6f else if (selected) pointRadius + 2.4f else pointRadius
    val stem = if (snapToStreet) {
        if (cluster) 5.5f else if (selected) 16.5f else 11.5f
    } else {
        if (selected) 3.3f else 1.8f
    }
    val artwork = ProjectedPin(
        key = "", placeId = null, clusterId = null, name = "", pointCount = if (cluster) 2 else 0,
        visited = visited, isSelected = selected, x = center, y = center,
        hx = center, hy = center - stem * density, radius = radius, ratio = 1f, angle = 0f,
        face = 1f, stand = if (snapToStreet) 1f else 0f, opacity = 1f, light = 1f,
        highlight = 0f, lat = 0.0, lon = 0.0,
    )
    val countPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    CanvasDrawScope().draw(
        Density(density),
        LayoutDirection.Ltr,
        GraphicsCanvas(bitmap.asImageBitmap()),
        Size(bitmapSize.toFloat(), bitmapSize.toFloat()),
    ) {
        drawEnamelPin(artwork, zoom, density, countPaint, drawClusterCount = false)
    }
    return bitmap
}

private fun worldPinBitmap(density: Float): Bitmap {
    val size = (60f * density).roundToInt()
    return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
}

internal fun renderWorldSelectionRing(density: Float): Bitmap {
    val bitmap = worldPinBitmap(density)
    val center = bitmap.width / 2f
    val canvas = android.graphics.Canvas(bitmap)
    val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color(247, 246, 242).copy(alpha = 0.92f).toArgb()
        strokeWidth = 2.2f * density
    }
    canvas.drawCircle(center, center, 10.4f * density, ring)
    ring.color = shadedColor(RedEnamel, 1f, 0f, 0.92f).toArgb()
    ring.strokeWidth = 1.15f * density
    canvas.drawCircle(center, center, 9.1f * density, ring)
    return bitmap
}

/**
 * Map-aligned ground contact shadow projected onto the tangent plane of the 3D globe.
 * Stretches along the bottom-right direction to match the fixed top-left (315 deg) key light.
 */
internal fun renderWorldPinContactShadow(
    density: Float,
    cluster: Boolean = false,
    selected: Boolean = false,
): Bitmap {
    val bitmap = worldPinBitmap(density)
    val bitmapSize = bitmap.width
    val center = bitmapSize / 2f
    CanvasDrawScope().draw(
        Density(density),
        LayoutDirection.Ltr,
        GraphicsCanvas(bitmap.asImageBitmap()),
        Size(bitmapSize.toFloat(), bitmapSize.toFloat()),
    ) {
        val coreR = (if (selected) 5.6f else if (cluster) 5.2f else 3.8f) * density
        val castRx = (if (selected) 9.0f else if (cluster) 7.4f else 5.6f) * density
        val castRy = castRx * 0.60f
        val castOffset = (if (selected) 3.4f else if (cluster) 2.6f else 2.0f) * density

        // Directional cast shadow angled bottom-right from top-left key light.
        withTransform({
            translate(center + castOffset, center + castOffset * 1.06f)
            rotate(42f, pivot = Offset.Zero)
            scale(scaleX = 1f, scaleY = castRy / max(1f, castRx), pivot = Offset.Zero)
        }) {
            drawCircle(
                brush = Brush.radialGradient(
                    0f to Color(0xFF0A151B).copy(alpha = if (selected) 0.42f else 0.34f),
                    0.52f to Color(0xFF0D1B22).copy(alpha = if (selected) 0.18f else 0.14f),
                    1f to Color.Transparent,
                    center = Offset.Zero,
                    radius = castRx,
                ),
                radius = castRx,
                center = Offset.Zero,
            )
        }

        // Tighter ambient-occlusion contact pool right where the pin meets the globe surface.
        drawCircle(
            brush = Brush.radialGradient(
                0f to Color(0xFF071014).copy(alpha = if (selected) 0.54f else 0.46f),
                0.55f to Color(0xFF0A161B).copy(alpha = if (selected) 0.24f else 0.18f),
                1f to Color.Transparent,
                center = Offset(center + 0.6f * density, center + 0.7f * density),
                radius = coreR,
            ),
            radius = coreR,
            center = Offset(center + 0.6f * density, center + 0.7f * density),
        )
    }
    return bitmap
}

private fun DrawScope.drawEnamelPin(
    pin: ProjectedPin,
    zoom: Double,
    density: Float,
    countPaint: Paint,
    drawClusterCount: Boolean,
) {
    val opacity = pin.opacity
    val stand = pin.stand
    val isCluster = pin.pointCount > 0
    val isSelected = pin.isSelected
    val rPx = pin.radius * density
    val baseRgb = if (pin.visited) VisitedEnamel else RedEnamel

    // 1. Ground contact shadow aligned with sphere tangent ellipse.
    val shadowOffset = stand * (if (isSelected) 3.0f else 2.0f) * density
    val shadowR = ((if (isSelected) 4.8f else if (isCluster) 3.8f else 2.9f) + stand * 1.4f) * density
    val angleDeg = Math.toDegrees(pin.angle.toDouble()).toFloat()
    withTransform({
        translate(pin.x + shadowOffset * 0.85f, pin.y + shadowOffset * 0.55f)
        rotate(angleDeg, pivot = Offset.Zero)
        scale(pin.ratio, 1f, pivot = Offset.Zero)
    }) {
        drawCircle(
            brush = Brush.radialGradient(
                0f to Color(20, 28, 30).copy(alpha = 0.42f * opacity),
                0.55f to Color(20, 28, 30).copy(alpha = 0.16f * opacity),
                1f to Color.Transparent,
                center = Offset.Zero,
                radius = shadowR,
            ),
            radius = shadowR,
            center = Offset.Zero,
        )
    }

    // 2. Small metal washer for unselected street pins.
    if (!isSelected && stand > 0.15f) {
        val padR = (1.5f + 0.8f * stand) * density
        withTransform({
            translate(pin.x, pin.y)
            rotate(angleDeg, pivot = Offset.Zero)
            scale(pin.ratio, 1f, pivot = Offset.Zero)
        }) {
            drawCircle(
                color = Color(36, 43, 39).copy(alpha = 0.55f * opacity * stand),
                radius = padR,
                center = Offset.Zero,
            )
        }
    }

    // 3. Steel pin stem connecting exact coordinate (x, y) to enamel bead (hx, hy).
    val dx = pin.hx - pin.x
    val dy = pin.hy - pin.y
    val stemLen = kotlin.math.hypot(dx, dy)
    if (stemLen > 1.2f * density) {
        drawLine(
            color = Color(42, 48, 45).copy(alpha = 0.88f * opacity),
            start = Offset(pin.x, pin.y),
            end = Offset(pin.hx, pin.hy),
            strokeWidth = (if (isSelected) 1.85f else 1.4f) * density,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
        )
        val nx = -dy / stemLen * 0.38f * density
        val ny = dx / stemLen * 0.38f * density
        drawLine(
            color = Color.White.copy(alpha = 0.42f * opacity * pin.light),
            start = Offset(pin.x + nx, pin.y + ny),
            end = Offset(pin.hx + nx, pin.hy + ny),
            strokeWidth = 0.55f * density,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
        )
    }

    // 4. Spherical enamel bead head.
    val headCenter = Offset(pin.hx, pin.hy)
    drawCircle(
        color = Color(24, 30, 27).copy(alpha = 0.22f * opacity),
        radius = rPx + 0.4f * density,
        center = Offset(pin.hx + 0.5f * density, pin.hy + 1.1f * density),
    )

    val gradCenter = Offset(pin.hx - rPx * 0.36f, pin.hy - rPx * 0.40f)
    val beadBrush = if (isCluster) {
        Brush.radialGradient(
            0f to shadedColor(IvoryEnamel, pin.light * 1.04f, 38f * pin.highlight + 18f, opacity),
            0.52f to shadedColor(IvoryEnamel, pin.light, 10f * pin.highlight, opacity),
            1f to shadedColor(IvoryEdge, pin.light * 0.88f, 0f, opacity),
            center = gradCenter,
            radius = rPx * 1.15f,
        )
    } else {
        Brush.radialGradient(
            0f to shadedColor(baseRgb, pin.light * 1.12f, 72f * pin.light + 40f * pin.highlight, opacity),
            0.46f to shadedColor(baseRgb, pin.light, 18f * pin.highlight, opacity),
            1f to shadedColor(baseRgb, pin.light * 0.56f, 0f, opacity),
            center = gradCenter,
            radius = rPx * 1.15f,
        )
    }
    drawCircle(brush = beadBrush, radius = rPx, center = headCenter)

    when {
        isSelected -> {
            drawCircle(
                color = Color(247, 246, 242).copy(alpha = 0.96f * opacity),
                radius = rPx,
                center = headCenter,
                style = Stroke(1.65f * density),
            )
            drawCircle(
                color = Color(36, 43, 39).copy(alpha = 0.38f * opacity),
                radius = rPx + 1.1f * density,
                center = headCenter,
                style = Stroke(0.85f * density),
            )
        }
        isCluster -> {
            drawCircle(
                color = Color(36, 43, 39).copy(alpha = 0.46f * opacity),
                radius = rPx,
                center = headCenter,
                style = Stroke(1.15f * density),
            )
            val innerClusterR = max(1.5f * density, rPx - 2.1f * density)
            drawCircle(
                color = shadedColor(RedEnamel, pin.light, 0f, 0.58f * opacity),
                radius = innerClusterR,
                center = headCenter,
                style = Stroke(0.85f * density),
            )
        }
        else -> {
            drawCircle(
                color = Color(247, 246, 242).copy(alpha = 0.82f * opacity),
                radius = rPx,
                center = headCenter,
                style = Stroke(0.95f * density),
            )
            drawCircle(
                color = Color(24, 30, 27).copy(alpha = 0.28f * opacity),
                radius = rPx + 0.55f * density,
                center = headCenter,
                style = Stroke(0.55f * density),
            )
        }
    }

    // Specular enamel highlight dot.
    withTransform({
        translate(pin.hx - rPx * 0.33f, pin.hy - rPx * 0.37f)
        rotate(-39f, pivot = Offset.Zero)
    }) {
        val hw = rPx * 0.27f
        val hh = rPx * 0.16f
        drawOval(
            color = Color.White.copy(
                alpha = (if (isCluster) 0.68f else 0.54f) * opacity * (pin.light + 0.15f).coerceIn(0.5f, 1.1f)
            ),
            topLeft = Offset(-hw, -hh),
            size = Size(hw * 2f, hh * 2f),
        )
    }

    // 5. Cluster vermilion core (low zoom / near limb) transitioning to count numeral.
    if (isCluster) {
        val zoomShow = WorldMapMath.smoothstep(1.65f, 2.55f, zoom.toFloat())
        val limbShow = WorldMapMath.smoothstep(0.28f, 0.52f, pin.face)
        val numOpacity = zoomShow * limbShow
        if (numOpacity < 0.98f) {
            val coreAlpha = opacity * (1f - numOpacity * 0.92f)
            val coreR = WorldMapMath.mix(rPx * 0.36f, rPx * 0.22f, numOpacity)
            drawCircle(
                color = shadedColor(RedEnamel, pin.light, 0f, coreAlpha),
                radius = coreR,
                center = headCenter,
            )
        }
        if (drawClusterCount && numOpacity > 0.04f) {
            val fontScale = when {
                pin.pointCount >= 100 -> 0.78f
                pin.pointCount >= 10 -> 0.88f
                else -> 0.96f
            }
            countPaint.textSize = rPx * fontScale
            countPaint.color = android.graphics.Color.argb(
                (opacity * numOpacity * 255).roundToInt().coerceIn(0, 255),
                36,
                43,
                39,
            )
            val baseline = pin.hy - (countPaint.descent() + countPaint.ascent()) / 2f
            drawContext.canvas.nativeCanvas.drawText(pin.pointCount.toString(), pin.hx, baseline, countPaint)
        }
    }
}

private fun shadedColor(rgb: IntArray, scale: Float, add: Float, alpha: Float): Color {
    val r = (rgb[0] * scale + add).roundToInt().coerceIn(0, 255)
    val g = (rgb[1] * scale + add).roundToInt().coerceIn(0, 255)
    val b = (rgb[2] * scale + add).roundToInt().coerceIn(0, 255)
    return Color(r, g, b, (alpha * 255).roundToInt().coerceIn(0, 255))
}
