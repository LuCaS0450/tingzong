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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.RectangleShape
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
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import cn.musicpilgrimage.app.ui.LocalPhysicalMotion
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import kotlin.math.abs
import kotlin.math.roundToInt

private val MonographCrimson = Color(0xFFC03226)
private val MonographWarmWhite = Color(0xF0FCFBF8)
private val MonographPaperCanvas = Color(0xFFE7E4DC)
private val DarkroomBg = Color(0xFF0F1210)
private val DarkroomCanvas = Color(0xFF161917)
private val DarkroomIvory = Color(0xFFF8F6F0)
private val OpticalPillShape = RoundedCornerShape(percent = 50)
private val OpticalPillWidth = 9.dp
private val OpticalPillHeight = 24.dp

/**
 * 100% Web-Fidelity Photo Monograph Then & Now Curtain Comparison Stage:
 * - Fixed 16:10 gallery monograph ratio (zero layout jump on decode)
 * - 1dp white optical hairline blade stopping cleanly at the 9x24dp vertical optical pill edges
 * - 9x24dp frosted vertical pill handle (0.85dp white rim, 0.5dp inner highlight bevel,
 *   1.35x9dp vertical crimson needle with subtle luminous halo, scales to 1.12x on drag)
 * - Synchronized 0.5dp micro-track rail with 14x1.5dp crimson cursor 8dp below photo
 * - Interaction-revealed boxless 「原作」/「此刻」 labels (opacity 0 at rest, 180ms ease on drag,
 *   auto-hidden near <18% / >82% edges, yielding cleanly to vertical LazyColumn scrolling)
 */
@Composable
internal fun RecreationCurtainStage(
    originalModel: Any,
    recreationModel: Any,
    modifier: Modifier = Modifier,
    initialFraction: Float = 0.5f,
    darkroom: Boolean = false,
    aspectRatio: Float = 16f / 10f,
    testTagPrefix: String = "room-curtain",
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val haptics = LocalHapticFeedback.current
    val motion = LocalPhysicalMotion.current

    var fraction by remember(originalModel, recreationModel) {
        mutableFloatStateOf(initialFraction.coerceIn(0.04f, 0.96f))
    }
    var isDragging by remember { mutableStateOf(false) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }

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

    // Reuse cached ImageRequests directly without cloning or bypassing Coil memory/disk caches
    val origReq = remember(originalModel) {
        if (originalModel is ImageRequest) originalModel
        else ImageRequest.Builder(context)
            .data(originalModel)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .size(1280, 1280)
            .crossfade(false)
            .build()
    }
    val recReq = remember(recreationModel) {
        if (recreationModel is ImageRequest) recreationModel
        else ImageRequest.Builder(context)
            .data(recreationModel)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .size(1280, 1280)
            .crossfade(false)
            .build()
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
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .then(
                    if (darkroom) Modifier
                    else Modifier.shadow(
                        elevation = 1.5.dp,
                        shape = RectangleShape,
                        ambientColor = Color(0x18000000),
                        spotColor = Color(0x18000000),
                    )
                )
                .background(if (darkroom) DarkroomCanvas else MonographPaperCanvas)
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

            // Optical 1dp white hairline blade — stops cleanly at top & bottom edges of the 9x24dp vertical pill
            Canvas(Modifier.fillMaxSize()) {
                val x = size.width * fraction
                val midY = size.height * 0.5f
                val pillHalfHeight = ((OpticalPillHeight / 2) * handleScale).toPx()
                val topEnd = (midY - pillHalfHeight).coerceAtLeast(0f)
                val botStart = (midY + pillHalfHeight).coerceAtMost(size.height)

                val haloW = 3.5.dp.toPx()
                val bladeW = 1.dp.toPx()
                val haloColor = Color(0x52000000)
                val bladeColor = Color(0xEBFFFFFF)

                if (topEnd > 0f) {
                    drawLine(haloColor, Offset(x, 0f), Offset(x, topEnd), haloW)
                    drawLine(bladeColor, Offset(x, 0f), Offset(x, topEnd), bladeW)
                }
                if (botStart < size.height) {
                    drawLine(haloColor, Offset(x, botStart), Offset(x, size.height), haloW)
                    drawLine(bladeColor, Offset(x, botStart), Offset(x, size.height), bladeW)
                }
            }

            // 9x24dp Ultra-Refined Frosted Vertical Optical Pill with Luminous 9dp Vertical Crimson Needle
            if (stageSize.width > 0 && stageSize.height > 0) {
                val halfWPx = with(density) { (OpticalPillWidth / 2).toPx() }
                val halfHPx = with(density) { (OpticalPillHeight / 2).toPx() }
                val xPx = (stageSize.width * fraction - halfWPx).roundToInt()
                val yPx = (stageSize.height * 0.5f - halfHPx).roundToInt()

                Box(
                    Modifier
                        .offset { IntOffset(xPx, yPx) }
                        .size(width = OpticalPillWidth, height = OpticalPillHeight)
                        .graphicsLayer {
                            scaleX = handleScale
                            scaleY = handleScale
                        }
                        .shadow(4.dp, OpticalPillShape, ambientColor = Color(0x88000000), spotColor = Color(0x88000000))
                        .clip(OpticalPillShape)
                        .background(handleFill)
                        .border(0.85.dp, Color(0xEBFFFFFF), OpticalPillShape)
                        .padding(0.85.dp)
                        .border(0.5.dp, Color(0x59FFFFFF), OpticalPillShape)
                        .testTag("$testTagPrefix-handle"),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(width = 5.dp, height = 12.dp)) {
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val nw = 1.35.dp.toPx()
                        val nh = 9.dp.toPx()
                        // Subtle white optical halo behind crimson needle
                        drawRoundRect(
                            color = Color(0x8CFFFFFF),
                            topLeft = Offset(cx - nw * 1.15f, cy - nh * 0.55f),
                            size = Size(nw * 2.3f, nh * 1.1f),
                            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                        )
                        drawRoundRect(
                            color = MonographCrimson,
                            topLeft = Offset(cx - nw * 0.5f, cy - nh * 0.5f),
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
            val cx = (size.width * fraction).coerceIn(
                cursorW * 0.5f,
                (size.width - cursorW * 0.5f).coerceAtLeast(cursorW * 0.5f),
            )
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
                        .height(30.dp)
                        .border(0.75.dp, DarkroomIvory.copy(alpha = 0.32f))
                        .clickable(
                            role = Role.Button,
                            onClick = { stacked = !stacked },
                        )
                        .padding(horizontal = 10.dp)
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
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            val origReq = remember(originalModel) {
                                if (originalModel is ImageRequest) originalModel
                                else ImageRequest.Builder(context)
                                    .data(originalModel)
                                    .memoryCachePolicy(CachePolicy.ENABLED)
                                    .diskCachePolicy(CachePolicy.ENABLED)
                                    .size(1280, 1280)
                                    .build()
                            }
                            val recReq = remember(recreationModel) {
                                if (recreationModel is ImageRequest) recreationModel
                                else ImageRequest.Builder(context)
                                    .data(recreationModel)
                                    .memoryCachePolicy(CachePolicy.ENABLED)
                                    .diskCachePolicy(CachePolicy.ENABLED)
                                    .size(1280, 1280)
                                    .build()
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .background(DarkroomCanvas)
                                    .border(0.5.dp, Color.White.copy(alpha = 0.14f))
                            ) {
                                AsyncImage(origReq, "原作画面", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .background(DarkroomCanvas)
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
