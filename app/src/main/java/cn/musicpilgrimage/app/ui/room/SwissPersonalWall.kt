package cn.musicpilgrimage.app.ui.room

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix as AndroidMatrix
import android.graphics.Paint
import android.graphics.RadialGradient as AndroidRadialGradient
import android.graphics.Shader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import cn.musicpilgrimage.app.ui.LocalPhysicalMotion
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.roundToInt

@Composable internal fun SwissPersonalWall(
    profile: JSONObject?,
    signedIn: Boolean,
    avatar: String?,
    onLogin: () -> Unit,
    onTrips: () -> Unit,
    onRoute: (String) -> Unit,
) {
    LazyColumn(
        Modifier
            .fillMaxSize()
            .testTag("swiss-personal-wall"),
        contentPadding = PaddingValues(bottom = 14.dp),
    ) {
        item("identity") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = SwissTokens.ContentInset)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (signedIn) "编辑头像和昵称" else "登录",
                    ) {
                        if (signedIn) onRoute("edit-profile") else onLogin()
                    }
                    .padding(top = 2.dp, bottom = 12.dp)
                    .testTag("personal-identity"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                RoomAccountAvatar(avatar, Modifier.size(46.dp))
                val name = if (signedIn) profile?.optString("nickname")?.takeIf(String::isNotBlank) ?: "音乐旅人" else "欢迎来到听踪"
                Text(
                    name,
                    Modifier.weight(1f),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = RoomColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = RoomColors.Muted)
            }
            HorizontalDivider(
                Modifier.padding(horizontal = SwissTokens.ContentInset),
                thickness = 0.5.dp,
                color = RoomColors.Line,
            )
        }
        item("cabinet") { PersonalCabinet(onRoute) }
        item("actions") {
            Column(Modifier.padding(horizontal = SwissTokens.ContentInset, vertical = 4.dp)) {
                AccountLink("我的行程", Icons.Outlined.Route, last = true, compact = true, onClick = onTrips)
                if (signedIn) {
                    AccountLink("投稿", Icons.Outlined.EditLocationAlt, last = true, compact = true) { onRoute("submissions") }
                }
                AccountLink("设置", Icons.Outlined.Settings, last = true, compact = true) { onRoute("settings") }
            }
        }
    }
}

private data class PersonalDrawerSpec(
    val id: String,
    val label: String,
    val route: String,
    val pullDropU: Float,
    val pullScale: Float,
    val interiorLayers: Int,
    val tierBrightness: Float,
)

private val personalDrawers = listOf(
    PersonalDrawerSpec("songs", "歌曲", "archive/songs", pullDropU = 0f, pullScale = 1.026f, interiorLayers = 0, tierBrightness = 1.000f),
    PersonalDrawerSpec("releases", "专辑", "archive/releases", pullDropU = 4f, pullScale = 1.024f, interiorLayers = 1, tierBrightness = 0.994f),
    PersonalDrawerSpec("places", "地点", "archive/places", pullDropU = 8f, pullScale = 1.021f, interiorLayers = 2, tierBrightness = 0.988f),
    PersonalDrawerSpec("footprints", "足迹", "archive/footprints", pullDropU = 12f, pullScale = 1.018f, interiorLayers = 3, tierBrightness = 0.981f),
)

private object PersonalCabinetAssets {
    private const val VasePath = "design/music-space/cabinet-vase.webp"
    private const val LampPath = "design/music-space/cabinet-lamp.webp"
    private const val KnobPath = "design/music-space/cabinet-knob.webp"
    private const val LacquerPath = "design/music-space/cabinet-lacquer.jpg"
    private const val WoodPath = "design/music-space/shelf-natural.png"
    private const val WoodPlankKey = "$WoodPath:48,634,1678,60"
    private const val WoodLegKey = "$WoodPath:leg-rot90"

    @Composable
    fun vase(): ImageBitmap? {
        val context = LocalContext.current
        return rememberRoomTexture(VasePath, RackImages.cached(VasePath)) {
            runCatching { RackImages.loadAsset(context, VasePath) }.getOrNull()
        }
    }

    @Composable
    fun lamp(): ImageBitmap? {
        val context = LocalContext.current
        return rememberRoomTexture(LampPath, RackImages.cached(LampPath)) {
            runCatching { RackImages.loadAsset(context, LampPath) }.getOrNull()
        }
    }

    @Composable
    fun knob(): ImageBitmap? {
        val context = LocalContext.current
        return rememberRoomTexture(KnobPath, RackImages.cached(KnobPath)) {
            runCatching { RackImages.loadAsset(context, KnobPath) }.getOrNull()
        }
    }

    @Composable
    fun lacquer(): ImageBitmap? {
        val context = LocalContext.current
        return rememberRoomTexture(LacquerPath, RackImages.cached(LacquerPath)) {
            runCatching { RackImages.loadAsset(context, LacquerPath) }.getOrNull()
        }
    }

    @Composable
    fun woodPlank(): ImageBitmap? {
        val context = LocalContext.current
        return rememberRoomTexture(WoodPlankKey, RackImages.cached(WoodPlankKey)) {
            runCatching { RackImages.loadRegion(context, WoodPath, 48, 634, 1678, 60, rgb565 = true) }.getOrNull()
        }
    }

    @Composable
    fun woodLeg(): ImageBitmap? {
        val context = LocalContext.current
        return rememberRoomTexture(WoodLegKey, null) {
            runCatching {
                val strip = RackImages.loadRegion(context, WoodPath, 300, 634, 240, 60, rgb565 = true).asAndroidBitmap()
                val matrix = AndroidMatrix().apply { postRotate(90f) }
                Bitmap.createBitmap(strip, 0, 0, strip.width, strip.height, matrix, true).asImageBitmap()
            }.getOrNull()
        }
    }
}

/**
 * 1:1 native Jetpack Compose implementation of the approved Bauhaus physical personal cabinet
 * (360px -> 360dp rail width 332u, eye-level studio ceramic vase + lit brushed-silver conical lamp,
 * 4 warm-ivory satin-matte lacquer drawers with left label / right 11 o'clock brushed-aluminum knob,
 * true one-point perspective per-tier drawer pull with wooden/rail interior, and solid wood plinth).
 */
@Composable
private fun PersonalCabinet(onRoute: (String) -> Unit) {
    val vase = PersonalCabinetAssets.vase()
    val lamp = PersonalCabinetAssets.lamp()
    val knob = PersonalCabinetAssets.knob()
    val lacquer = PersonalCabinetAssets.lacquer()
    val woodPlank = PersonalCabinetAssets.woodPlank()
    val woodLeg = PersonalCabinetAssets.woodLeg()

    val motion = LocalPhysicalMotion.current
    val scope = rememberCoroutineScope()
    var navigatingDrawer by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (navigatingDrawer != null) {
            navigatingDrawer = null
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = SwissTokens.ObjectRailInset)
            .padding(top = 10.dp, bottom = 14.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        // 332u reference width matches 360dp - 2 * 14dp rail inset, scaling proportionally on wider screens.
        val cabinetWidth = maxWidth
        val u = cabinetWidth / 332f
        val ornamentsHeight = u * 88f
        val drawerHeight = u * 78f
        val seamHeight = 1.5.dp
        val bodyHeight = drawerHeight * 4 + seamHeight * 3
        val plinthWidth = u * 304f
        val plinthHeight = u * 38f

        Column(
            Modifier.width(cabinetWidth),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Top Ornaments sitting flush at bottom = 0.75dp (strictly on top of cabinet outer 0.75dp border)
            CabinetTopOrnaments(
                u = u,
                height = ornamentsHeight,
                vase = vase,
                lamp = lamp,
                modifier = Modifier
                    .width(cabinetWidth)
                    .height(ornamentsHeight)
                    .zIndex(6f),
            )

            // 2. Freestanding Matte-Satin Lacquer Cabinet Body + 4 Drawers
            Box(
                Modifier
                    .width(cabinetWidth)
                    .height(bodyHeight)
                    .zIndex(5f)
                    .cabinetFreestandingShadow(cornerRadius = 1.5.dp)
            ) {
                Column(Modifier.fillMaxSize()) {
                    personalDrawers.forEachIndexed { index, drawer ->
                        val isFirst = index == 0
                        val isLast = index == personalDrawers.lastIndex
                        CabinetDrawerSlot(
                            drawer = drawer,
                            u = u,
                            drawerHeight = drawerHeight,
                            isFirst = isFirst,
                            isLast = isLast,
                            lacquer = lacquer,
                            knob = knob,
                            navigating = navigatingDrawer == drawer.id,
                            motion = motion,
                            onOpen = {
                                if (navigatingDrawer == null) {
                                    navigatingDrawer = drawer.id
                                    scope.launch {
                                        if (motion) kotlinx.coroutines.delay(165L)
                                        onRoute(drawer.route)
                                    }
                                }
                            },
                        )
                        if (!isLast) {
                            CabinetDrawerSeam(seamHeight)
                        }
                    }
                }

                // Gentle 2700K lamp edge catch along the top rim (clipped strictly inside cabinet body)
                CabinetTopLightFx(
                    u = u,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(u * 10f)
                        .align(Alignment.TopCenter)
                        .zIndex(9f),
                )
            }

            // 3. Recessed Natural Wood Plinth Base (matching Record Rack real wood + original soft floor shadow)
            CabinetWoodPlinth(
                u = u,
                width = plinthWidth,
                height = plinthHeight,
                woodPlank = woodPlank,
                woodLeg = woodLeg,
                modifier = Modifier
                    .width(plinthWidth)
                    .height(plinthHeight)
                    .zIndex(3f),
            )
        }
    }
}

@Composable
private fun CabinetTopOrnaments(
    u: Dp,
    height: Dp,
    vase: ImageBitmap?,
    lamp: ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        // Left: Eye-level glazed persimmon ceramic vase (58u x 58u at x = 78u, flush on top of 0.75dp cabinet outline)
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .offset(x = u * 78f, y = (-0.75).dp)
                .size(u * 58f, u * 58f)
        ) {
            // Subtle feathered contact shadow tucked cleanly behind the flat foot ring
            Spacer(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = u * 14f, end = u * 7f)
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .drawBehind {
                        drawOval(
                            Brush.radialGradient(
                                0f to Color(0xFF26120A).copy(alpha = 0.24f),
                                0.58f to Color(0xFF26120A).copy(alpha = 0.08f),
                                1f to Color.Transparent,
                                center = Offset(size.width * 0.46f, size.height * 0.55f),
                                radius = size.width * 0.54f,
                            )
                        )
                    }
            )
            if (vase != null) {
                Image(
                    bitmap = vase,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    alignment = Alignment.BottomCenter,
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.High,
                )
            }
        }

        // Right: Eye-level lit brushed-silver conical table lamp (66u x 81u at x = 198u, flush on top of 0.75dp outline)
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .offset(x = u * 198f, y = (-0.75).dp)
                .size(u * 66f, u * 81f)
        ) {
            Spacer(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = u * 20f, end = u * 12f)
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .drawBehind {
                        drawOval(
                            Brush.radialGradient(
                                0f to Color(0xFF181A1C).copy(alpha = 0.24f),
                                0.58f to Color(0xFF181A1C).copy(alpha = 0.08f),
                                1f to Color.Transparent,
                                center = Offset(size.width * 0.46f, size.height * 0.55f),
                                radius = size.width * 0.54f,
                            )
                        )
                    }
            )
            if (lamp != null) {
                Image(
                    bitmap = lamp,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    alignment = Alignment.BottomCenter,
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.High,
                )
            }
        }
    }
}

@Composable
private fun CabinetTopLightFx(u: Dp, modifier: Modifier = Modifier) {
    Spacer(modifier.drawWithCache {
        val uPx = u.toPx()
        val lampRx = 52f * uPx
        val lampRy = 7f * uPx
        val lampCenter = Offset(231f * uPx, 0f)
        val lampBrush = Brush.radialGradient(
            0f to Color(0xFFFFE09C).copy(alpha = 0.11f),
            0.52f to Color(0xFFFFDA90).copy(alpha = 0.035f),
            1f to Color.Transparent,
            center = lampCenter,
            radius = lampRx,
        )
        onDrawBehind {
            clipRect(0f, 0f, size.width, size.height) {
                // True elliptical falloff (scaled Y axis) so alpha reaches 0 smoothly with ZERO hard arc edge.
                scale(scaleX = 1f, scaleY = lampRy / lampRx, pivot = lampCenter) {
                    drawCircle(
                        brush = lampBrush,
                        radius = lampRx,
                        center = lampCenter,
                    )
                }
            }
        }
    })
}

/**
 * Clean freestanding cabinet outline + strictly directional right/bottom subtle depth shadow
 * (ZERO shadow spilling onto the lit left or top walls, matching the approved Web reference).
 */
private fun Modifier.cabinetFreestandingShadow(cornerRadius: Dp): Modifier = drawWithCache {
    val rPx = cornerRadius.toPx()
    val strokePx = 0.75.dp.toPx()
    val pad = ceil(16.dp.toPx()).toInt()
    val w = ceil(size.width).toInt().coerceAtLeast(1)
    val h = ceil(size.height).toInt().coerceAtLeast(1)
    val scale = 0.5f
    val dstW = w + pad * 2
    val dstH = h + pad * 2
    val bmpW = ceil(dstW * scale).toInt().coerceAtLeast(1)
    val bmpH = ceil(dstH * scale).toInt().coerceAtLeast(1)
    val mask = RoomShadowCache.image("personal-cab-v18:$w:$h:$density") {
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        canvas.scale(scale, scale)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun layer(dx: Float, dy: Float, blur: Float, inset: Float, alpha: Int) {
            paint.color = android.graphics.Color.argb(alpha, 30, 29, 24)
            paint.maskFilter = BlurMaskFilter(blur.coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL)
            canvas.drawRoundRect(
                pad + dx + inset,
                pad + dy + inset,
                pad + dx + size.width - inset,
                pad + dy + size.height - inset,
                rPx,
                rPx,
                paint,
            )
        }
        // Negative spread (positive inset) guarantees blur + spread <= offset -> ZERO left/top spill!
        layer(4.dp.toPx(), 7.dp.toPx(), 9.dp.toPx(), 3.dp.toPx(), 20)
        layer(1.5.dp.toPx(), 2.5.dp.toPx(), 3.dp.toPx(), 1.dp.toPx(), 31)
        bitmap.asImageBitmap()
    }
    val outlineColor = Color(0xFF706A60).copy(alpha = 0.24f)
    onDrawBehind {
        drawImage(
            mask,
            dstOffset = IntOffset(-pad, -pad),
            dstSize = IntSize(dstW, dstH),
            filterQuality = FilterQuality.Low,
        )
        // Outer 0.75dp hairline border extending outward cleanly around the ivory case
        drawRoundRect(
            color = outlineColor,
            topLeft = Offset(-strokePx, -strokePx),
            size = Size(size.width + strokePx * 2f, size.height + strokePx * 2f),
            cornerRadius = CornerRadius(rPx + strokePx, rPx + strokePx),
        )
        // Light ivory base fill so anti-aliased corners NEVER bleed dark pixels
        drawRoundRect(
            color = Color(0xFFFAF8F3),
            cornerRadius = CornerRadius(rPx, rPx),
        )
    }
}

@Composable
private fun CabinetDrawerSeam(height: Dp) {
    Spacer(
        Modifier
            .fillMaxWidth()
            .height(height)
            .drawWithCache {
                val brush = Brush.horizontalGradient(
                    0f to Color(0xFF746E64).copy(alpha = 0.72f),
                    0.08f to Color(0xFF625C53).copy(alpha = 0.92f),
                    0.92f to Color(0xFF625C53).copy(alpha = 0.92f),
                    1f to Color(0xFF746E64).copy(alpha = 0.76f),
                )
                onDrawBehind { drawRect(brush) }
            }
    )
}

@Composable
private fun CabinetDrawerSlot(
    drawer: PersonalDrawerSpec,
    u: Dp,
    drawerHeight: Dp,
    isFirst: Boolean,
    isLast: Boolean,
    lacquer: ImageBitmap?,
    knob: ImageBitmap?,
    navigating: Boolean,
    motion: Boolean,
    onOpen: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val active = pressed || navigating
    val pullAnim = remember { Animatable(0f) }

    LaunchedEffect(active, motion) {
        val target = if (active) 1f else 0f
        if (motion) {
            pullAnim.animateTo(target, tween(durationMillis = 180, easing = FastOutSlowInEasing))
        } else {
            pullAnim.snapTo(target)
        }
    }

    val pull = pullAnim.value
    val elevated = active || pull > 0.001f
    val density = LocalDensity.current
    val pullDropPx = with(density) { (u * drawer.pullDropU).toPx() }

    val cornerShape = when {
        isFirst -> RoundedCornerShape(topStart = 1.5.dp, topEnd = 1.5.dp)
        isLast -> RoundedCornerShape(bottomStart = 1.5.dp, bottomEnd = 1.5.dp)
        else -> RoundedCornerShape(0.dp)
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(drawerHeight)
            .zIndex(if (elevated) 25f else 1f)
    ) {
        // Real wooden + brushed-aluminum slide rail drawer interior (strictly hidden when closed or on eye-level top drawer!)
        if (drawer.interiorLayers > 0 && pull > 0.01f) {
            DrawerInteriorCavity(
                u = u,
                layers = drawer.interiorLayers,
                alpha = (pull * 1.6f).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Movable warm-ivory satin-matte lacquer drawer face with cached Gaussian-blurred 11->5 o'clock pull shadow
        Box(
            Modifier
                .fillMaxSize()
                .drawerPullBlurredShadow(
                    pull = pull,
                    dropY = if (motion) pullDropPx * pull else 0f,
                    scale = if (motion) 1f + (drawer.pullScale - 1f) * pull else 1f,
                )
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    if (motion && pull > 0f) {
                        translationY = pullDropPx * pull
                        val s = 1f + (drawer.pullScale - 1f) * pull
                        scaleX = s
                        scaleY = s
                    }
                }
                .clip(if (pull > 0.05f) RoundedCornerShape(1.5.dp) else cornerShape)
                .drawerLacquerSurface(
                    lacquer = lacquer,
                    isFirst = isFirst,
                    isLast = isLast,
                    tierBrightness = drawer.tierBrightness,
                    pulled = pull > 0.05f,
                )
                .testTag("room-drawer-${drawer.id}")
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClickLabel = "打开${drawer.label}抽屉",
                    onClick = onOpen,
                )
                .padding(start = 24.dp, end = 26.dp),
        ) {
            Text(
                text = drawer.label,
                modifier = Modifier.align(Alignment.CenterStart),
                color = RoomColors.Ink,
                fontSize = 18.5.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.35.sp,
            )

            BrushedAluminumKnob(
                knob = knob,
                pullAmount = pull,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(21.dp),
            )
        }
    }
}

/**
 * Cached Gaussian-blurred 11->5 o'clock directional drop shadow beneath a pulled drawer face
 * (negative spread prevents any shadow spill onto the lit left edge).
 */
private fun Modifier.drawerPullBlurredShadow(
    pull: Float,
    dropY: Float,
    scale: Float,
): Modifier = drawWithCache {
    val rPx = 1.5.dp.toPx()
    val pad = ceil(26.dp.toPx()).toInt()
    val w = ceil(size.width).toInt().coerceAtLeast(1)
    val h = ceil(size.height).toInt().coerceAtLeast(1)
    val cacheScale = 0.5f
    val dstW = w + pad * 2
    val dstH = h + pad * 2
    val bmpW = ceil(dstW * cacheScale).toInt().coerceAtLeast(1)
    val bmpH = ceil(dstH * cacheScale).toInt().coerceAtLeast(1)
    val shadowBmp = RoomShadowCache.image("personal-drawer-pull-v18:$w:$h:$density") {
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        canvas.scale(cacheScale, cacheScale)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun layer(dx: Float, dy: Float, blur: Float, inset: Float, alpha: Int) {
            paint.color = android.graphics.Color.argb(alpha, 24, 22, 18)
            paint.maskFilter = BlurMaskFilter(blur.coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL)
            canvas.drawRoundRect(
                pad + dx + inset,
                pad + dy + inset,
                pad + dx + size.width - inset,
                pad + dy + size.height - inset,
                rPx,
                rPx,
                paint,
            )
        }
        layer(7.dp.toPx(), 11.dp.toPx(), 14.dp.toPx(), 4.dp.toPx(), 61)
        layer(2.5.dp.toPx(), 4.dp.toPx(), 5.dp.toPx(), 1.dp.toPx(), 61)
        layer(0f, 2.dp.toPx(), 3.dp.toPx(), 1.dp.toPx(), 46)
        bitmap.asImageBitmap()
    }
    onDrawBehind {
        if (pull > 0.01f) {
            val scaledW = (dstW * scale).roundToInt()
            val scaledH = (dstH * scale).roundToInt()
            val offsetX = ((size.width - scaledW) * 0.5f).roundToInt()
            val offsetY = (dropY - pad * scale).roundToInt()
            drawImage(
                shadowBmp,
                dstOffset = IntOffset(offsetX, offsetY),
                dstSize = IntSize(scaledW, scaledH),
                alpha = pull.coerceIn(0f, 1f),
                filterQuality = FilterQuality.Low,
            )
        }
    }
}

private fun Modifier.drawerLacquerSurface(
    lacquer: ImageBitmap?,
    isFirst: Boolean,
    isLast: Boolean,
    tierBrightness: Float,
    pulled: Boolean,
): Modifier = drawWithCache {
    val lacquerBrush = lacquer?.let { bmp ->
        val tilePx = 240.dp.toPx().coerceAtLeast(1f)
        val shader = ImageShader(bmp, TileMode.Repeated, TileMode.Repeated)
        shader.setLocalMatrix(AndroidMatrix().apply {
            setScale(tilePx / bmp.width.coerceAtLeast(1), tilePx / bmp.height.coerceAtLeast(1))
        })
        ShaderBrush(shader)
    }
    // Restrained 11 o'clock studio light wash (18% upper-left sheen keeps real tactile grain crisp!)
    val diagSheen = Brush.linearGradient(
        0f to Color(0xFFFFFEFA).copy(alpha = 0.18f),
        0.34f to Color(0xFFFFFDF8).copy(alpha = 0.06f),
        0.68f to Color(0xFFDCD6CA).copy(alpha = 0.05f),
        1f to Color(0xFFBCB5A9).copy(alpha = 0.24f),
        start = Offset.Zero,
        end = Offset(size.width * 0.92f, size.height * 1.15f),
    )
    val verticalVol = Brush.verticalGradient(
        0f to Color(0xFFFFFEFA).copy(alpha = 0.24f),
        0.14f to Color.Transparent,
        0.84f to Color.Transparent,
        1f to Color(0xFF888174).copy(alpha = 0.14f),
    )
    val stroke = 0.75.dp.toPx()
    val topStroke = if (isFirst || pulled) 1.dp.toPx() else stroke
    val botStroke = if (isLast || pulled) 1.5.dp.toPx() else stroke
    val topHighlight = Color(0xFFFFFEFA).copy(alpha = if (isFirst || pulled) 0.94f else 0.86f)
    val leftHighlight = Color(0xFFFFFEFA).copy(alpha = if (pulled) 0.78f else 0.68f)
    val rightEdge = Color(0xFF989184).copy(alpha = if (pulled) 0.44f else 0.40f)
    val botEdge = Color(0xFF847D71).copy(alpha = if (isLast || pulled) 0.42f else 0.28f)
    val tierDimAlpha = (1f - tierBrightness).coerceAtLeast(0f) * 0.9f

    onDrawBehind {
        if (lacquerBrush != null) {
            drawRect(lacquerBrush)
        } else {
            drawRect(Color(0xFFF4F0E7))
        }
        drawRect(diagSheen)
        drawRect(verticalVol)
        if (tierDimAlpha > 0.001f) {
            drawRect(Color(0xFF28241C).copy(alpha = tierDimAlpha))
        }
        // Knife-fine 0.75dp machined lacquer edges
        drawRect(topHighlight, topLeft = Offset.Zero, size = Size(size.width, topStroke))
        drawRect(leftHighlight, topLeft = Offset.Zero, size = Size(stroke, size.height))
        drawRect(rightEdge, topLeft = Offset(size.width - stroke, 0f), size = Size(stroke, size.height))
        drawRect(botEdge, topLeft = Offset(0f, size.height - botStroke), size = Size(size.width, botStroke))
    }
}

@Composable
private fun DrawerInteriorCavity(
    u: Dp,
    layers: Int,
    alpha: Float,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier
            .graphicsLayer { this.alpha = alpha }
            .drawWithCache {
                val uPx = u.toPx()
                val railW = 6f * uPx
                val woodW = 8f * uPx
                val innerLeft = railW + woodW
                val innerRight = (size.width - railW - woodW).coerceAtLeast(innerLeft + 1f)
                val innerW = innerRight - innerLeft

                val leftRailBrush = Brush.horizontalGradient(
                    0f to Color(0xFF565B60),
                    0.42f to Color(0xFF9CA3A9),
                    0.58f to Color(0xFFC6CCD2),
                    1f to Color(0xFF686E74),
                    startX = 0f,
                    endX = railW,
                )
                val rightRailBrush = Brush.horizontalGradient(
                    0f to Color(0xFF686E74),
                    0.42f to Color(0xFFC6CCD2),
                    0.58f to Color(0xFF9CA3A9),
                    1f to Color(0xFF565B60),
                    startX = size.width - railW,
                    endX = size.width,
                )
                val leftWoodBrush = Brush.horizontalGradient(
                    0f to Color(0xFF986239),
                    0.46f to Color(0xFFC89162),
                    0.78f to Color(0xFFB2784A),
                    1f to Color(0xFF774725),
                    startX = railW,
                    endX = innerLeft,
                )
                val rightWoodBrush = Brush.horizontalGradient(
                    0f to Color(0xFF774725),
                    0.24f to Color(0xFFB2784A),
                    0.56f to Color(0xFFC89162),
                    1f to Color(0xFF8C5730),
                    startX = innerRight,
                    endX = size.width - railW,
                )
                val boxInteriorBrush = Brush.verticalGradient(
                    0f to Color(0xFF49392A),
                    0.18f to Color(0xFF745D46),
                    0.42f to Color(0xFF997E62),
                    1f to Color(0xFF6A5642),
                )
                val topRecessShadow = Brush.verticalGradient(
                    0f to Color(0xFF160E08).copy(alpha = 0.56f),
                    1f to Color.Transparent,
                    startY = 0f,
                    endY = 5.dp.toPx(),
                )
                val backSheetBrush = Brush.verticalGradient(listOf(Color(0xFFCBC4B6), Color(0xFF9B9385)))
                val midSheetBrush = Brush.verticalGradient(listOf(Color(0xFFE5DFD3), Color(0xFFBDB5A6)))
                val frontSheetBrush = Brush.verticalGradient(listOf(Color(0xFFF4F0E8), Color(0xFFD8D1C4)))

                onDrawBehind {
                    // Warm wood interior box
                    drawRect(boxInteriorBrush, topLeft = Offset(innerLeft, 0f), size = Size(innerW, size.height))

                    // Archive divider sheets revealed progressively according to per-tier one-point perspective
                    val sheetH = 3.5f * uPx
                    when (layers) {
                        1 -> {
                            drawRect(
                                frontSheetBrush,
                                topLeft = Offset(innerLeft + 4f * uPx, 2f * uPx),
                                size = Size((innerW - 8f * uPx).coerceAtLeast(1f), 2.8f * uPx),
                                alpha = 0.72f,
                            )
                        }
                        2 -> {
                            drawRect(
                                midSheetBrush,
                                topLeft = Offset(innerLeft + 5f * uPx, 2.5f * uPx),
                                size = Size((innerW - 10f * uPx).coerceAtLeast(1f), sheetH),
                            )
                            drawRect(
                                frontSheetBrush,
                                topLeft = Offset(innerLeft + 3f * uPx, 5.5f * uPx),
                                size = Size((innerW - 6f * uPx).coerceAtLeast(1f), sheetH),
                            )
                        }
                        else -> {
                            drawRect(
                                backSheetBrush,
                                topLeft = Offset(innerLeft + 7f * uPx, 2.5f * uPx),
                                size = Size((innerW - 14f * uPx).coerceAtLeast(1f), sheetH),
                            )
                            drawRect(
                                midSheetBrush,
                                topLeft = Offset(innerLeft + 5f * uPx, 6f * uPx),
                                size = Size((innerW - 10f * uPx).coerceAtLeast(1f), sheetH),
                            )
                            drawRect(
                                frontSheetBrush,
                                topLeft = Offset(innerLeft + 3f * uPx, 9.5f * uPx),
                                size = Size((innerW - 6f * uPx).coerceAtLeast(1f), sheetH),
                            )
                        }
                    }

                    // Solid-wood drawer side walls
                    drawRect(leftWoodBrush, topLeft = Offset(railW, 0f), size = Size(woodW, size.height))
                    drawRect(rightWoodBrush, topLeft = Offset(innerRight, 0f), size = Size(woodW, size.height))

                    // Precision matte brushed-aluminum drawer slide rails
                    drawRect(leftRailBrush, topLeft = Offset.Zero, size = Size(railW, size.height))
                    drawRect(rightRailBrush, topLeft = Offset(size.width - railW, 0f), size = Size(railW, size.height))

                    // Carcass overhang recess shadow along top edge
                    drawRect(topRecessShadow, topLeft = Offset.Zero, size = Size(size.width, 5.dp.toPx()))
                }
            }
    )
}

@Composable
private fun BrushedAluminumKnob(
    knob: ImageBitmap?,
    pullAmount: Float,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        // Dual 11 o'clock -> 5 o'clock spherical hardware shadow projected onto the warm-ivory lacquer drawer
        Canvas(Modifier.matchParentSize()) {
            val shiftX = 1.5.dp.toPx() * pullAmount
            val shiftY = 2.dp.toPx() * pullAmount
            val farRadius = size.width * (0.58f + 0.04f * pullAmount)
            val farCenter = Offset(size.width * 0.5f + 5.5.dp.toPx() + shiftX, size.height * 0.5f + 7.5.dp.toPx() + shiftY)
            drawCircle(
                brush = Brush.radialGradient(
                    0f to Color(0xFF201E1A).copy(alpha = 0.34f),
                    0.52f to Color(0xFF201E1A).copy(alpha = 0.16f),
                    0.82f to Color(0xFF201E1A).copy(alpha = 0.04f),
                    1f to Color.Transparent,
                    center = farCenter,
                    radius = farRadius,
                ),
                radius = farRadius,
                center = farCenter,
            )

            val nearRadius = size.width * 0.52f
            val nearCenter = Offset(size.width * 0.5f + 2.2.dp.toPx(), size.height * 0.5f + 3.2.dp.toPx())
            drawCircle(
                brush = Brush.radialGradient(
                    0f to Color(0xFF1A1916).copy(alpha = 0.56f),
                    0.48f to Color(0xFF1C1B18).copy(alpha = 0.32f),
                    0.80f to Color(0xFF1C1B18).copy(alpha = 0.08f),
                    1f to Color.Transparent,
                    center = nearCenter,
                    radius = nearRadius,
                ),
                radius = nearRadius,
                center = nearCenter,
            )
        }

        if (knob != null) {
            Image(
                bitmap = knob,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High,
            )
        } else {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    Brush.radialGradient(
                        0f to Color(0xFFE3E7EC),
                        0.55f to Color(0xFFA9B0B8),
                        1f to Color(0xFF6B727A),
                        center = Offset(size.width * 0.34f, size.height * 0.32f),
                        radius = size.width * 0.72f,
                    )
                )
            }
        }
    }
}

@Composable
private fun CabinetWoodPlinth(
    u: Dp,
    width: Dp,
    height: Dp,
    woodPlank: ImageBitmap?,
    woodLeg: ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier.drawWithCache {
            val uPx = u.toPx()
            val legW = 13f * uPx
            val apronH = 34f * uPx
            val padX = ceil(32f * uPx).toInt()
            val padY = ceil(12f * uPx).toInt()
            val wPx = ceil(size.width).toInt().coerceAtLeast(1)
            val hPx = ceil(size.height).toInt().coerceAtLeast(1)
            val scale = 0.5f
            val dstW = wPx + padX * 2
            val dstH = hPx + padY * 2
            val bmpW = ceil(dstW * scale).toInt().coerceAtLeast(1)
            val bmpH = ceil(dstH * scale).toInt().coerceAtLeast(1)

            // Cached soft freestanding floor shadows matching the approved Web reference & original cabinet
            val shadowBmp = RoomShadowCache.image("personal-plinth-v18:$wPx:$hPx:$density") {
                val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                val canvas = AndroidCanvas(bitmap)
                canvas.scale(scale, scale)
                canvas.translate(padX.toFloat(), padY.toFloat())
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)

                // 1. Left foot soft outward horizontal grounding feather (slightly tighter under 11 o'clock light)
                paint.maskFilter = BlurMaskFilter((6f * uPx).coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL)
                paint.shader = AndroidRadialGradient(
                    2f * uPx, size.height - 2f * uPx, 28f * uPx,
                    intArrayOf(
                        android.graphics.Color.argb(92, 34, 24, 18),
                        android.graphics.Color.argb(38, 36, 26, 20),
                        android.graphics.Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.54f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawOval(-20f * uPx, size.height - 21f * uPx, 10f * uPx, size.height + 1f * uPx, paint)

                // 2. Right foot soft outward horizontal grounding feather (slightly fuller toward 5 o'clock)
                paint.shader = AndroidRadialGradient(
                    size.width - 2f * uPx, size.height - 2f * uPx, 32f * uPx,
                    intArrayOf(
                        android.graphics.Color.argb(112, 34, 24, 18),
                        android.graphics.Color.argb(48, 36, 26, 20),
                        android.graphics.Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.54f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawOval(size.width - 10f * uPx, size.height - 21f * uPx, size.width + 24f * uPx, size.height + 1f * uPx, paint)
                paint.shader = null

                // 3. Crisp dark straight under-apron shadow strip fading smoothly to exact leg-bottom floor line
                paint.maskFilter = BlurMaskFilter((1.4f * uPx).coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL)
                paint.shader = android.graphics.LinearGradient(
                    0f, apronH - 1f * uPx, 0f, size.height + 1f * uPx,
                    intArrayOf(
                        android.graphics.Color.argb(170, 20, 12, 6),
                        android.graphics.Color.argb(88, 28, 18, 10),
                        android.graphics.Color.argb(24, 34, 24, 16),
                        android.graphics.Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.44f, 0.80f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(legW - 2f * uPx, apronH - 1f * uPx, size.width - legW + 4f * uPx, size.height + 1f * uPx, paint)
                paint.shader = null

                // 4. Razor-crisp grounding contact lines directly beneath left & right feet
                paint.maskFilter = BlurMaskFilter((1.2f * uPx).coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL)
                paint.color = android.graphics.Color.argb(145, 24, 12, 6)
                canvas.drawRect(0f, size.height - 0.5f * uPx, legW + 1f * uPx, size.height + 1.5f * uPx, paint)
                canvas.drawRect(size.width - legW - 1f * uPx, size.height - 0.5f * uPx, size.width + 1f * uPx, size.height + 1.5f * uPx, paint)

                bitmap.asImageBitmap()
            }

            val apronLeftPx = legW.roundToInt()
            val apronW = (size.width - legW * 2f).roundToInt().coerceAtLeast(1)
            val apronHPx = apronH.roundToInt().coerceAtLeast(1)
            val legWPx = legW.roundToInt().coerceAtLeast(1)
            val legHPx = hPx

            val apronSideShade = Brush.horizontalGradient(
                0f to Color(0xFF160A04).copy(alpha = 0.46f),
                0.08f to Color(0xFF180B05).copy(alpha = 0.18f),
                0.19f to Color.Transparent,
                0.88f to Color.Transparent,
                0.95f to Color(0xFF180B04).copy(alpha = 0.10f),
                1f to Color(0xFF180B04).copy(alpha = 0.24f),
                startX = legW,
                endX = size.width - legW,
            )
            val apronOverhang = Brush.verticalGradient(
                0f to Color(0xFF140A04).copy(alpha = 0.48f),
                0.45f to Color(0xFF140A04).copy(alpha = 0.20f),
                1f to Color.Transparent,
                startY = 0f,
                endY = 9f * uPx,
            )
            val leftLegShade = Brush.horizontalGradient(
                0f to Color(0xFFFFE0B9).copy(alpha = 0.22f),
                0.32f to Color.Transparent,
                1f to Color(0xFF2A1208).copy(alpha = 0.24f),
                startX = 0f,
                endX = legW,
            )
            val rightLegShade = Brush.horizontalGradient(
                0f to Color(0xFFFFE0B9).copy(alpha = 0.12f),
                0.48f to Color(0xFF2A1208).copy(alpha = 0.12f),
                1f to Color(0xFF240F06).copy(alpha = 0.34f),
                startX = size.width - legW,
                endX = size.width,
            )
            val legOverhang = Brush.verticalGradient(
                0f to Color(0xFF160B04).copy(alpha = 0.36f),
                0.55f to Color(0xFF160B04).copy(alpha = 0.12f),
                1f to Color.Transparent,
                startY = 0f,
                endY = 5f * uPx,
            )

            onDrawBehind {
                // Grounding shadows
                drawImage(
                    shadowBmp,
                    dstOffset = IntOffset(-padX, -padY),
                    dstSize = IntSize(dstW, dstH),
                    filterQuality = FilterQuality.Low,
                )

                // Recessed horizontal-grain center wood apron
                if (woodPlank != null) {
                    drawImage(
                        woodPlank,
                        dstOffset = IntOffset(apronLeftPx, 0),
                        dstSize = IntSize(apronW, apronHPx),
                    )
                } else {
                    drawRect(Color(0xFF9E5428), topLeft = Offset(legW, 0f), size = Size(size.width - legW * 2f, apronH))
                }
                drawRect(apronSideShade, topLeft = Offset(legW, 0f), size = Size(size.width - legW * 2f, apronH))
                drawRect(apronOverhang, topLeft = Offset(legW, 0f), size = Size(size.width - legW * 2f, 9f * uPx))
                drawRect(Color(0xFF2C1408).copy(alpha = 0.45f), topLeft = Offset(legW, apronH - 1.dp.toPx()), size = Size(size.width - legW * 2f, 1.dp.toPx()))

                // Left solid-wood vertical-grain leg
                if (woodLeg != null) {
                    drawImage(woodLeg, dstOffset = IntOffset.Zero, dstSize = IntSize(legWPx, legHPx))
                } else {
                    drawRect(Color(0xFFA85C2E), topLeft = Offset.Zero, size = Size(legW, size.height))
                }
                drawRect(leftLegShade, topLeft = Offset.Zero, size = Size(legW, size.height))
                drawRect(legOverhang, topLeft = Offset.Zero, size = Size(legW, 5f * uPx))
                drawRect(Color(0xFFFFDCB2).copy(alpha = 0.24f), topLeft = Offset.Zero, size = Size(1.dp.toPx(), size.height))
                drawRect(Color(0xFF180A04).copy(alpha = 0.72f), topLeft = Offset(0f, size.height - 1.5.dp.toPx()), size = Size(legW, 1.5.dp.toPx()))

                // Right solid-wood vertical-grain leg
                val rightX = size.width - legW
                if (woodLeg != null) {
                    drawImage(woodLeg, dstOffset = IntOffset(rightX.roundToInt(), 0), dstSize = IntSize(legWPx, legHPx))
                } else {
                    drawRect(Color(0xFFA85C2E), topLeft = Offset(rightX, 0f), size = Size(legW, size.height))
                }
                drawRect(rightLegShade, topLeft = Offset(rightX, 0f), size = Size(legW, size.height))
                drawRect(legOverhang, topLeft = Offset(rightX, 0f), size = Size(legW, 5f * uPx))
                drawRect(Color(0xFF30160A).copy(alpha = 0.36f), topLeft = Offset(size.width - 0.75.dp.toPx(), 0f), size = Size(0.75.dp.toPx(), size.height))
                drawRect(Color(0xFF180A04).copy(alpha = 0.72f), topLeft = Offset(rightX, size.height - 1.5.dp.toPx()), size = Size(legW, 1.5.dp.toPx()))
            }
        }
    )
}
