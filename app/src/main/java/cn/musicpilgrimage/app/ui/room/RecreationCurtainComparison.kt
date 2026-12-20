package cn.musicpilgrimage.app.ui.room

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.musicpilgrimage.app.ui.LocalPhysicalMotion
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlin.math.abs
import kotlin.math.roundToInt

private val MonographCrimson = Color(0xFFC03226)
private val MonographWarmWhite = Color(0xF0FCFBF8)
private val DarkroomBg = Color(0xFF0F1210)
private val DarkroomIvory = Color(0xFFF8F6F0)

internal data class BundledRecreationSample(
    val id: String,
    val placeId: String,
    val sceneId: String,
    val placeName: String,
    val work: String,
    val author: String,
    val date: String,
    val note: String,
    val refAsset: String,
    val nowAsset: String,
)

internal object BundledRecreationSamples {
    val all: List<BundledRecreationSample> = listOf(
        BundledRecreationSample(
            id = "sample-akabanebashi",
            placeId = "akabanebashi-minami",
            sceneId = "akabanebashi-minami-jay-1",
            placeName = "赤羽桥南路口",
            work = "说好不哭",
            author = "林屿",
            date = "2026-12-04",
            note = "傍晚六点在斑马线西侧对准东京塔尖，快门按下时耳机正好唱到副歌。",
            refAsset = "file:///android_asset/design/music-space/covers/reference-akabanebashi-minami-jay-1.jpg",
            nowAsset = "file:///android_asset/design/swiss-details/media/place-photography/akabanebashi-minami.webp",
        ),
        BundledRecreationSample(
            id = "sample-saas-fee",
            placeId = "chalet-schliechte-saas-fee",
            sceneId = "wham-last-christmas-chalet",
            placeName = "Chalet Schliechte",
            work = "Last Christmas",
            author = "Mira",
            date = "2026-11-28",
            note = "四十年过去，雪地木屋的屋檐角度几乎没变。",
            refAsset = "file:///android_asset/design/music-space/covers/reference-wham-last-christmas-chalet.png",
            nowAsset = "file:///android_asset/design/swiss-details/media/place-photography/chalet-schliechte-saas-fee.webp",
        ),
        BundledRecreationSample(
            id = "sample-midorigaoka",
            placeId = "midorigaoka-railway",
            sceneId = "midorigaoka-railway-jay-1",
            placeName = "绿丘东横线铁路旁",
            work = "说好不哭",
            author = "Kazuo",
            date = "2026-11-19",
            note = "等了三班车，刚好捉到车身驶过道口的角度。",
            refAsset = "file:///android_asset/design/music-space/covers/reference-midorigaoka-railway-jay-1.jpg",
            nowAsset = "file:///android_asset/design/swiss-details/media/place-photography/midorigaoka-railway.webp",
        ),
    )

    fun forPlace(placeId: String): BundledRecreationSample? = all.firstOrNull { it.placeId == placeId }
}

@Composable
internal fun BundledRecreationMonographCard(
    sample: BundledRecreationSample,
    canOpenCamera: Boolean,
    onOpenCamera: () -> Unit,
    onOpenPlace: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var fullscreen by remember(sample.id) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .testTag("room-content-${sample.id}"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RecreationCurtainStage(
            originalModel = sample.refAsset,
            recreationModel = sample.nowAsset,
            testTagPrefix = "room-curtain-${sample.id}",
        )
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = sample.placeName,
                    color = RoomColors.Ink,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.25).sp,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .then(if (onOpenPlace != null) Modifier.clickable(onClick = onOpenPlace) else Modifier),
                )
                Text(
                    text = sample.work,
                    color = RoomColors.Muted,
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
            Text(
                text = sample.note,
                color = Color(0xFF42403C),
                fontSize = 13.sp,
                lineHeight = 21.sp,
            )
            HorizontalDivider(
                modifier = Modifier.padding(top = 4.dp),
                thickness = 0.5.dp,
                color = RoomColors.Ink.copy(alpha = 0.09f),
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(sample.author, color = RoomColors.Ink, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                    Text("·", color = RoomColors.Muted, fontSize = 11.5.sp)
                    Text(sample.date, color = RoomColors.Muted, fontSize = 11.5.sp)
                }
                if (canOpenCamera) {
                    IconButton(
                        onClick = onOpenCamera,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("room-curtain-camera-${sample.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PhotoCamera,
                            contentDescription = "打开复刻取景器",
                            modifier = Modifier.size(16.dp),
                            tint = RoomColors.Muted,
                        )
                    }
                }
                IconButton(
                    onClick = { fullscreen = true },
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("room-curtain-fullscreen-${sample.id}"),
                ) {
                    FullscreenExpandIcon(tint = RoomColors.Muted)
                }
            }
        }
    }

    if (fullscreen) {
        RecreationFullscreenCurtainDialog(
            title = sample.placeName,
            originalModel = sample.refAsset,
            recreationModel = sample.nowAsset,
            onDismiss = { fullscreen = false },
        )
    }
}

/**
 * Photo Monograph Then & Now Curtain Comparison Stage:
 * - Clean 1dp white optical hairline divider + 21dp frosted circular lens knob with 8dp crimson needle
 * - Synchronized 0.5dp micro-track rail with 14x1.5dp crimson cursor directly below photo
 * - Interaction-revealed boxless 「原作」/「此刻」 labels (opacity 0 at rest, 180ms ease on drag,
 *   auto-hidden near <18% / >82% edges, never intercepting vertical LazyColumn scroll)
 */
@Composable
internal fun RecreationCurtainStage(
    originalModel: Any,
    recreationModel: Any,
    modifier: Modifier = Modifier,
    initialFraction: Float = 0.5f,
    darkroom: Boolean = false,
    aspectRatio: Float? = null,
    testTagPrefix: String = "room-curtain",
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val haptics = LocalHapticFeedback.current
    val motion = LocalPhysicalMotion.current

    var fraction by remember(originalModel, recreationModel) { mutableFloatStateOf(initialFraction.coerceIn(0.04f, 0.96f)) }
    var isDragging by remember { mutableStateOf(false) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }
    var detectedRatio by remember(originalModel) { mutableFloatStateOf(aspectRatio ?: 1.6f) }

    val resolvedRatio = (aspectRatio ?: detectedRatio).coerceIn(0.75f, 2.0f)

    // Interaction-revealed boxless labels: 180ms ease, hidden at rest and near edges (<18% / >82%)
    val leftTagTarget = if (isDragging && fraction >= 0.18f) 1f else 0f
    val rightTagTarget = if (isDragging && fraction <= 0.82f) 1f else 0f
    val leftTagAlpha by animateFloatAsState(
        targetValue = leftTagTarget,
        animationSpec = if (motion) tween(durationMillis = 180, easing = FastOutSlowInEasing) else snap(),
        label = "curtain-tag-left",
    )
    val rightTagAlpha by animateFloatAsState(
        targetValue = rightTagTarget,
        animationSpec = if (motion) tween(durationMillis = 180, easing = FastOutSlowInEasing) else snap(),
        label = "curtain-tag-right",
    )

    val handleScale by animateFloatAsState(
        targetValue = if (isDragging) 1.12f else 1f,
        animationSpec = if (motion) spring(dampingRatio = 0.78f, stiffness = 520f) else snap(),
        label = "curtain-handle-scale",
    )
    val handleFill by animateColorAsState(
        targetValue = if (isDragging) Color(0x5CFCFBF8) else Color(0x38FCFBF8),
        animationSpec = if (motion) tween(150, easing = FastOutSlowInEasing) else snap(),
        label = "curtain-handle-fill",
    )

    val origReq = remember(originalModel) {
        if (originalModel is ImageRequest) originalModel.newBuilder().build()
        else ImageRequest.Builder(context).data(originalModel).size(coil.size.Size.ORIGINAL).build()
    }
    val recReq = remember(recreationModel) {
        if (recreationModel is ImageRequest) recreationModel.newBuilder().build()
        else ImageRequest.Builder(context).data(recreationModel).size(coil.size.Size.ORIGINAL).build()
    }

    val tagShadow = remember(density) {
        with(density) {
            Shadow(
                color = Color(0xB8000000),
                offset = Offset(0f, 1.dp.toPx()),
                blurRadius = 8.dp.toPx(),
            )
        }
    }
    val tagStyle = remember(tagShadow) {
        TextStyle(
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.2.sp,
            color = MonographWarmWhite,
            shadow = tagShadow,
        )
    }

    val handleGrabRadiusPx = with(density) { 26.dp.toPx() }
    val touchSlop = viewConfig.touchSlop

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(resolvedRatio)
                .background(Color(0xFF0F0F0F))
                .border(
                    width = 0.5.dp,
                    color = if (darkroom) Color.White.copy(alpha = 0.14f) else Color(0x24141414),
                )
                .clipToBounds()
                .onSizeChanged { stageSize = it }
                .testTag(testTagPrefix)
                .semantics {
                    contentDescription = "拖动对比原作与此刻"
                    stateDescription = "原作显示 ${(fraction * 100).roundToInt()}%"
                }
                .pointerInput(handleGrabRadiusPx, touchSlop) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val handleX = fraction * w
                        val handleY = h * 0.5f
                        val nearHandle = abs(down.position.x - handleX) <= handleGrabRadiusPx &&
                            abs(down.position.y - handleY) <= handleGrabRadiusPx

                        var lockedHorizontal = nearHandle
                        var totalDx = 0f
                        var totalDy = 0f

                        if (lockedHorizontal) {
                            down.consume()
                            isDragging = true
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            fraction = (down.position.x / w).coerceIn(0.04f, 0.96f)
                        }

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (lockedHorizontal) change.consume()
                                    break
                                }
                                val delta = change.positionChange()
                                totalDx += delta.x
                                totalDy += delta.y

                                if (!lockedHorizontal) {
                                    val absX = abs(totalDx)
                                    val absY = abs(totalDy)
                                    if (absX > touchSlop * 0.65f && absX > absY * 1.15f) {
                                        lockedHorizontal = true
                                        isDragging = true
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else if (absY > touchSlop && absY > absX) {
                                        // Yield cleanly to parent LazyColumn vertical scrolling
                                        break
                                    }
                                }

                                if (lockedHorizontal) {
                                    change.consume()
                                    fraction = (change.position.x / w).coerceIn(0.04f, 0.96f)
                                }
                            }
                        } finally {
                            isDragging = false
                        }
                    }
                }
        ) {
            // Base layer: User's "此刻" recreation photo
            AsyncImage(
                model = recReq,
                contentDescription = "用户复刻照片",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )

            // Clipped layer: Original "原作" reference photo
            Box(
                Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        clipRect(right = size.width * fraction) {
                            this@drawWithContent.drawContent()
                        }
                    }
            ) {
                AsyncImage(
                    model = origReq,
                    contentDescription = "原作参考画面",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    onSuccess = { res ->
                        if (aspectRatio == null) {
                            val d = res.result.drawable
                            if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                                detectedRatio = (d.intrinsicWidth.toFloat() / d.intrinsicHeight.toFloat())
                                    .coerceIn(0.75f, 2.0f)
                            }
                        }
                    },
                )
            }

            // Boxless interaction-revealed labels (opacity 0 at rest, 180ms ease on drag)
            if (leftTagAlpha > 0.004f) {
                Text(
                    text = "原作",
                    style = tagStyle,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 11.dp, bottom = 10.dp)
                        .graphicsLayer { alpha = leftTagAlpha },
                )
            }
            if (rightTagAlpha > 0.004f) {
                Text(
                    text = "此刻",
                    style = tagStyle,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 11.dp, bottom = 10.dp)
                        .graphicsLayer { alpha = rightTagAlpha },
                )
            }

            // Optical 1dp white hairline blade + soft contrast halo
            Canvas(Modifier.fillMaxSize()) {
                val x = size.width * fraction
                drawLine(
                    color = Color(0x55000000),
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = 3.5.dp.toPx(),
                )
                drawLine(
                    color = Color(0xEBFFFFFF),
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
            }

            // 21dp Ultra-Refined Frosted Optical Lens Knob with 8dp Vertical Crimson Needle
            if (stageSize.width > 0 && stageSize.height > 0) {
                val knobSize = 21.dp
                val halfPx = with(density) { (knobSize / 2).toPx() }
                val xPx = (stageSize.width * fraction - halfPx).roundToInt()
                val yPx = (stageSize.height * 0.5f - halfPx).roundToInt()

                Box(
                    Modifier
                        .offset { IntOffset(xPx, yPx) }
                        .size(knobSize)
                        .graphicsLayer {
                            scaleX = handleScale
                            scaleY = handleScale
                        }
                        .shadow(4.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                        .clip(CircleShape)
                        .background(handleFill)
                        .border(0.85.dp, Color(0xEBFFFFFF), CircleShape)
                        .testTag("$testTagPrefix-handle"),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(width = 4.dp, height = 10.dp)) {
                        val nw = 1.35.dp.toPx()
                        val nh = 8.dp.toPx()
                        drawRoundRect(
                            color = MonographCrimson,
                            topLeft = Offset((size.width - nw) * 0.5f, (size.height - nh) * 0.5f),
                            size = Size(nw, nh),
                            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                        )
                    }
                }
            }
        }

        // Precision Micro-Track Ruler Directly Below Photo (Silently Cues Interactive Scrubbing)
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
        ) {
            val midY = size.height * 0.5f
            drawLine(
                color = if (darkroom) Color.White.copy(alpha = 0.22f) else Color(0x24141414),
                start = Offset(0f, midY),
                end = Offset(size.width, midY),
                strokeWidth = 0.5.dp.toPx(),
            )
            val cursorW = 14.dp.toPx()
            val cursorH = 1.5.dp.toPx()
            val cx = (size.width * fraction).coerceIn(cursorW * 0.5f, (size.width - cursorW * 0.5f).coerceAtLeast(cursorW * 0.5f))
            drawRect(
                color = MonographCrimson,
                topLeft = Offset(cx - cursorW * 0.5f, midY - cursorH * 0.5f),
                size = Size(cursorW, cursorH),
            )
        }
    }
}

/** Minimalist 4-corner expand vector matching the Photo Monograph footer icon. */
@Composable
internal fun FullscreenExpandIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(16.dp),
) {
    Canvas(modifier) {
        val stroke = 1.4.dp.toPx()
        val arm = size.width * 0.24f
        val pad = size.width * 0.12f
        val l = pad
        val t = pad
        val r = size.width - pad
        val b = size.height - pad
        drawLine(tint, Offset(l, t), Offset(l + arm, t), stroke, StrokeCap.Square)
        drawLine(tint, Offset(l, t), Offset(l, t + arm), stroke, StrokeCap.Square)
        drawLine(tint, Offset(r - arm, t), Offset(r, t), stroke, StrokeCap.Square)
        drawLine(tint, Offset(r, t), Offset(r, t + arm), stroke, StrokeCap.Square)
        drawLine(tint, Offset(l, b), Offset(l + arm, b), stroke, StrokeCap.Square)
        drawLine(tint, Offset(l, b - arm), Offset(l, b), stroke, StrokeCap.Square)
        drawLine(tint, Offset(r - arm, b), Offset(r, b), stroke, StrokeCap.Square)
        drawLine(tint, Offset(r, b - arm), Offset(r, b), stroke, StrokeCap.Square)
    }
}

/** Fullscreen Darkroom Comparison Modal (Curtain <-> Vertical Stack toggle). */
@Composable
internal fun RecreationFullscreenCurtainDialog(
    title: String,
    originalModel: Any,
    recreationModel: Any,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val motion = LocalPhysicalMotion.current
    var stacked by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val dialogView = LocalView.current
        DisposableEffect(dialogView) {
            val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
            val controller = dialogWindow?.let { WindowCompat.getInsetsController(it, dialogView) }
            controller?.isAppearanceLightStatusBars = false
            controller?.isAppearanceLightNavigationBars = false
            onDispose {}
        }
        Column(
            Modifier
                .fillMaxSize()
                .background(DarkroomBg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .testTag("room-curtain-fullscreen-dialog")
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClickLabel = "关闭全屏对比",
                            onClick = onDismiss,
                        )
                        .testTag("room-curtain-fullscreen-close"),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(18.dp)) {
                        val s = 1.5.dp.toPx()
                        val p = 2.dp.toPx()
                        drawLine(DarkroomIvory, Offset(p, p), Offset(size.width - p, size.height - p), s, StrokeCap.Square)
                        drawLine(DarkroomIvory, Offset(size.width - p, p), Offset(p, size.height - p), s, StrokeCap.Square)
                    }
                }

                Text(
                    text = title.ifBlank { "双时空对比" },
                    color = DarkroomIvory,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                Box(
                    Modifier
                        .height(32.dp)
                        .border(0.75.dp, DarkroomIvory.copy(alpha = 0.32f))
                        .clickable(
                            role = Role.Button,
                            onClick = { stacked = !stacked },
                        )
                        .padding(horizontal = 12.dp)
                        .testTag("room-curtain-fullscreen-toggle"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (stacked) "卷帘" else "上下对照",
                        color = DarkroomIvory,
                        fontSize = 12.sp,
                    )
                }
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = stacked,
                    transitionSpec = {
                        if (motion) fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                        else fadeIn(snap()) togetherWith fadeOut(snap())
                    },
                    label = "fullscreen-curtain-mode",
                ) { isStack ->
                    if (!isStack) {
                        RecreationCurtainStage(
                            originalModel = originalModel,
                            recreationModel = recreationModel,
                            darkroom = true,
                            testTagPrefix = "room-curtain-fs",
                        )
                    } else {
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val origReq = remember(originalModel) {
                                if (originalModel is ImageRequest) originalModel.newBuilder().build()
                                else ImageRequest.Builder(context).data(originalModel).size(coil.size.Size.ORIGINAL).build()
                            }
                            val recReq = remember(recreationModel) {
                                if (recreationModel is ImageRequest) recreationModel.newBuilder().build()
                                else ImageRequest.Builder(context).data(recreationModel).size(coil.size.Size.ORIGINAL).build()
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .background(Color.Black)
                                    .border(0.5.dp, Color.White.copy(alpha = 0.14f))
                            ) {
                                AsyncImage(origReq, "原作画面", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .background(Color.Black)
                                    .border(0.5.dp, Color.White.copy(alpha = 0.14f))
                            ) {
                                AsyncImage(recReq, "此刻画面", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                        }
                    }
                }
            }
        }
    }
}
