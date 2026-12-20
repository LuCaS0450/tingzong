package cn.musicpilgrimage.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Rational
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.musicpilgrimage.app.data.Scene
import cn.musicpilgrimage.app.ui.room.BundledCovers
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class OverlayMode(val label: String) {
    Ghost("柔影"),
    Outline("线稿"),
}

private data class FocusPulse(val id: Long, val normalizedX: Float, val normalizedY: Float)

private val FocalPresets = listOf(1f, 1.5f, 2f)

private val CamObsidian = Color(0xFF0C0C0C)
private val CamChamber = Color(0xFF060606)
private val CamHousingTop = Color(0xFF131313)
private val CamHousingBottom = Color(0xFF0E0E0E)
private val CamDeckTop = Color(0xFF121212)
private val CamDeckBottom = Color(0xFF0D0D0D)
private val CamIvory = Color(0xFFF4F2EC)
private val CamWarmWhite = Color(0xFFF8F6F0)
private val CamCrimson = Color(0xFFC03226)

@Composable
internal fun CameraScreen(
    scene: Scene?,
    onBack: () -> Unit,
    onPhoto: (Uri) -> Unit,
    placeName: String? = null,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val motion = LocalPhysicalMotion.current
    val scope = rememberCoroutineScope()

    var allowed by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var error by remember { mutableStateOf<String?>(null) }
    var capturing by remember { mutableStateOf(false) }
    var retry by remember(scene?.id) { mutableIntStateOf(0) }
    var mode by remember(scene?.id) { mutableStateOf(OverlayMode.Ghost) }
    var zoomIndex by remember(scene?.id) { mutableIntStateOf(0) }
    var peeking by remember { mutableStateOf(false) }
    var dialScrubbing by remember { mutableStateOf(false) }
    val dialValue = remember(scene?.id) { Animatable(44f) }

    var focusPulse by remember { mutableStateOf<FocusPulse?>(null) }
    var shutterPulseToken by remember { mutableIntStateOf(0) }

    val configuration = LocalConfiguration.current
    val referenceData = remember(scene?.id, scene?.imageUrl, scene?.canRecreate) {
        if (scene?.canRecreate == true) {
            BundledCovers.model(context, "reference-${scene.id}", scene.imageUrl)
        } else null
    }
    val model = remember(referenceData, retry) {
        ImageRequest.Builder(context)
            .data(referenceData)
            .size(coil.size.Size.ORIGINAL)
            .allowHardware(false)
            .setParameter("retry", retry)
            .build()
    }
    val reference = rememberAsyncImagePainter(model)
    val imageReady = reference.state is AsyncImagePainter.State.Success && scene?.canRecreate == true

    // Extract denoised Sobel architectural outline off main thread once reference loads
    var outlineBitmap by remember(scene?.id, retry) { mutableStateOf<ImageBitmap?>(null) }
    val loadedDrawable = (reference.state as? AsyncImagePainter.State.Success)?.result?.drawable
    LaunchedEffect(loadedDrawable) {
        if (loadedDrawable == null) {
            outlineBitmap = null
        } else {
            val extracted = OpticalEdgeOutline.extractFromDrawable(loadedDrawable)
            outlineBitmap = extracted?.asImageBitmap()
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        if (!granted) error = "相机权限未开启，可返回或重新授权。"
    }

    val preview = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var ready by remember { mutableStateOf(false) }

    DisposableEffect(allowed, lifecycle, imageReady, configuration.orientation, scene?.id) {
        var provider: ProcessCameraProvider? = null
        var disposed = false
        if (allowed && imageReady) {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                if (!disposed) try {
                    provider = future.get()
                    val rotation = preview.display?.rotation ?: android.view.Surface.ROTATION_0
                    capture.targetRotation = rotation
                    val viewfinder = Preview.Builder()
                        .setTargetRotation(rotation)
                        .build()
                        .also { it.setSurfaceProvider(preview.surfaceProvider) }
                    val image = (reference.state as? AsyncImagePainter.State.Success)?.result?.drawable
                        ?: return@addListener
                    val rational = if (image.intrinsicWidth > 0 && image.intrinsicHeight > 0) {
                        Rational(image.intrinsicWidth, image.intrinsicHeight)
                    } else {
                        Rational(16, 10)
                    }
                    val viewport = ViewPort.Builder(rational, rotation)
                        .setScaleType(ViewPort.FILL_CENTER)
                        .build()
                    val group = UseCaseGroup.Builder()
                        .addUseCase(viewfinder)
                        .addUseCase(capture)
                        .setViewPort(viewport)
                        .build()
                    provider!!.unbindAll()
                    camera = provider!!.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, group)
                    ready = true
                } catch (failure: Exception) {
                    android.util.Log.w("PilgrimageCamera", "Camera binding failed", failure)
                    error = "相机启动失败，请退出相机后重试"
                }
            }, ContextCompat.getMainExecutor(context))
        }
        onDispose {
            disposed = true
            ready = false
            camera = null
            provider?.unbindAll()
        }
    }

    // Smooth optical zoom ratio animation pushed directly into CameraX CameraControl
    val targetZoom = FocalPresets[zoomIndex]
    val animatedZoom by animateFloatAsState(
        targetValue = targetZoom,
        animationSpec = if (motion) spring(dampingRatio = 0.88f, stiffness = 360f) else snap(),
        label = "optical-zoom",
    )
    LaunchedEffect(camera, animatedZoom) {
        val activeCamera = camera ?: return@LaunchedEffect
        val zoomState = activeCamera.cameraInfo.zoomState.value
        val minZ = zoomState?.minZoomRatio ?: 1f
        val maxZ = zoomState?.maxZoomRatio ?: 4f
        activeCamera.cameraControl.setZoomRatio(animatedZoom.coerceIn(minZ, maxZ))
    }

    // Subtle Leica brightline breath on focal change
    val brightlineBreath = remember { Animatable(1f) }
    LaunchedEffect(zoomIndex) {
        if (motion) {
            brightlineBreath.animateTo(0.986f, tween(90, easing = FastOutSlowInEasing))
            brightlineBreath.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 420f))
        }
    }

    val titleText = remember(placeName, scene?.work) {
        placeName?.takeIf { it.isNotBlank() } ?: scene?.work?.takeIf { it.isNotBlank() } ?: "复刻取景器"
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(CamObsidian)
            .testTag("optical-camera-screen")
    ) {
        // ===== TOP OPTICAL HOUSING (52dp + status bar) =====
        OpticalTopHousing(
            title = titleText,
            mode = mode,
            motion = motion,
            onBack = onBack,
        )

        if (scene?.canRecreate != true) {
            OpticalStatusPane(
                title = "暂不能复刻",
                body = "尚无可靠机位。仍可返回记录到访。",
                actionLabel = "返回",
                onAction = onBack,
            )
        } else if (!imageReady) {
            val failed = reference.state is AsyncImagePainter.State.Error
            OpticalStatusPane(
                title = if (failed) "原图加载失败，叠图已关闭" else "正在校准原作构图",
                body = if (failed) "请重试载入原作参考图后再开始拍摄。" else "正在读取参考画幅与边缘轮廓…",
                actionLabel = if (failed) "重试原图" else null,
                loading = !failed,
                onAction = { retry++ },
            )
        } else if (!allowed) {
            OpticalStatusPane(
                title = "开启复刻镜头",
                body = "需要相机权限以叠加原作构图并拍摄现场照片。",
                actionLabel = "允许使用相机",
                showCameraIcon = true,
                onAction = { permission.launch(Manifest.permission.CAMERA) },
            )
        } else {
            // ===== PURE OBSIDIAN OPTICAL CHAMBER =====
            val opacityFraction = (dialValue.value / 100f).coerceIn(0f, 0.85f)
            val targetGhostAlpha = if (peeking || mode != OverlayMode.Ghost) 0f else opacityFraction
            val targetOutlineAlpha = if (peeking || mode != OverlayMode.Outline) 0f else (opacityFraction * 1.15f).coerceAtMost(0.95f)

            val ghostAlpha by animateFloatAsState(
                targetValue = targetGhostAlpha,
                animationSpec = if (!motion || dialScrubbing) snap() else tween(200, easing = FastOutSlowInEasing),
                label = "ghost-alpha",
            )
            val outlineAlpha by animateFloatAsState(
                targetValue = targetOutlineAlpha,
                animationSpec = if (!motion || dialScrubbing) snap() else tween(200, easing = FastOutSlowInEasing),
                label = "outline-alpha",
            )
            val brightlineAlpha by animateFloatAsState(
                targetValue = if (peeking) 0.28f else 1f,
                animationSpec = if (motion) tween(180, easing = FastOutSlowInEasing) else snap(),
                label = "brightline-alpha",
            )

            // Mechanical leaf-shutter curtain blink
            val shutterBlackout = remember { Animatable(0f) }
            LaunchedEffect(shutterPulseToken) {
                if (shutterPulseToken > 0) {
                    if (motion) {
                        shutterBlackout.animateTo(0.90f, tween(45, easing = FastOutSlowInEasing))
                        shutterBlackout.animateTo(0f, tween(175, easing = LinearOutSlowInEasing))
                    } else {
                        shutterBlackout.snapTo(0f)
                    }
                }
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(CamChamber)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                // Viewfinder aspect-ratio frame
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentAlignment = Alignment.Center,
                ) {
                    val ratio = if (loadedDrawable != null && loadedDrawable.intrinsicWidth > 0 && loadedDrawable.intrinsicHeight > 0) {
                        loadedDrawable.intrinsicWidth.toFloat() / loadedDrawable.intrinsicHeight.toFloat()
                    } else {
                        scene.aspectRatio
                    }
                    val frameModifier = if (maxWidth / maxHeight > ratio) {
                        Modifier.fillMaxHeight().aspectRatio(ratio)
                    } else {
                        Modifier.fillMaxWidth().aspectRatio(ratio)
                    }

                    Box(
                        frameModifier
                            .background(Color.Black)
                            .border(0.5.dp, Color.White.copy(alpha = 0.14f))
                            .clipToBounds()
                            .testTag("camera-viewfinder-frame")
                            .pointerInput(camera, ready) {
                                detectTapGestures { offset ->
                                    if (size.width <= 0 || size.height <= 0) return@detectTapGestures
                                    val nx = (offset.x / size.width.toFloat()).coerceIn(0.06f, 0.94f)
                                    val ny = (offset.y / size.height.toFloat()).coerceIn(0.06f, 0.94f)
                                    focusPulse = FocusPulse(System.nanoTime(), nx, ny)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val activeCam = camera
                                    if (activeCam != null && ready) {
                                        val point = preview.meteringPointFactory.createPoint(offset.x, offset.y)
                                        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                            .build()
                                        activeCam.cameraControl.startFocusAndMetering(action)
                                    }
                                }
                            }
                    ) {
                        AndroidView({ preview }, Modifier.fillMaxSize())

                        // Ghost Reference Layer
                        if (ghostAlpha > 0.002f) {
                            Image(
                                painter = reference,
                                contentDescription = "原作叠图参考",
                                modifier = Modifier.fillMaxSize(),
                                alpha = ghostAlpha,
                                contentScale = ContentScale.Fit,
                            )
                        }

                        // Denoised Sobel Architectural Outline Layer
                        val outline = outlineBitmap
                        if (outline != null && outlineAlpha > 0.002f) {
                            Image(
                                bitmap = outline,
                                contentDescription = "原作建筑线稿参考",
                                modifier = Modifier.fillMaxSize(),
                                alpha = outlineAlpha,
                                contentScale = ContentScale.Fit,
                            )
                        }

                        // Leica M-Style Precision Brightline Framelines + Center Cross
                        LeicaBrightlineOverlay(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val s = brightlineBreath.value
                                    scaleX = s
                                    scaleY = s
                                    alpha = brightlineAlpha
                                }
                        )

                        // Refined 4-Phase Leica Optical Tap-to-Focus Reticle
                        focusPulse?.let { pulse ->
                            OpticalFocusReticle(
                                pulse = pulse,
                                motion = motion,
                                onFinished = { finishedId ->
                                    if (focusPulse?.id == finishedId) focusPulse = null
                                }
                            )
                        }

                        // Mechanical Leaf-Shutter Blackout Curtain
                        if (shutterBlackout.value > 0.002f) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = shutterBlackout.value))
                            )
                        }
                    }
                }

                Spacer(Modifier.height(20.dp))

                // Centered Minimal Optical Focal Length Pill (1× / 1.5× / 2×)
                OpticalFocalWheel(
                    selectedIndex = zoomIndex,
                    motion = motion,
                    onSelect = { idx ->
                        if (idx != zoomIndex) {
                            zoomIndex = idx
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    },
                )

                error?.let { err ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = err,
                        color = CamCrimson,
                        fontSize = 11.5.sp,
                        letterSpacing = 0.2.sp,
                    )
                }
            }

            // ===== PRECISION ANODIZED CONTROL DECK =====
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(CamDeckTop, CamDeckBottom)))
                    .border(0.5.dp, Color.White.copy(alpha = 0.09f))
                    .navigationBarsPadding()
                    .padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // High-Density Draggable Optical Vernier Dial with Inertial Physics & Haptic Detents
                OpticalVernierDial(
                    value = dialValue,
                    scrubbing = dialScrubbing,
                    motion = motion,
                    onScrubbingChange = { dialScrubbing = it },
                    onTickHaptic = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                )

                // Symmetrical Leica Shutter Bar: Mode Pill | Dual-Ring Mechanical Shutter | Hold-to-Peek
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        OpticalModePill(
                            mode = mode,
                            motion = motion,
                            onSelect = { next ->
                                if (next != mode) {
                                    mode = next
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                        )
                    }

                    OpticalMechanicalShutter(
                        enabled = ready && !capturing,
                        capturing = capturing,
                        motion = motion,
                        onCapture = {
                            capturing = true
                            error = null
                            shutterPulseToken++
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            val file = File(
                                File(context.cacheDir, "camera").apply { mkdirs() },
                                "${UUID.randomUUID()}.jpg",
                            )
                            capture.targetRotation = preview.display?.rotation ?: android.view.Surface.ROTATION_0
                            capture.takePicture(
                                ImageCapture.OutputFileOptions.Builder(file).build(),
                                ContextCompat.getMainExecutor(context),
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                                        capturing = false
                                        onPhoto(Uri.fromFile(file))
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        capturing = false
                                        file.delete()
                                        error = "拍摄失败，请重试"
                                    }
                                },
                            )
                        },
                    )

                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        OpticalPeekButton(
                            peeking = peeking,
                            motion = motion,
                            onPeekingChange = { next ->
                                if (next != peeking) {
                                    peeking = next
                                    if (next) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OpticalTopHousing(
    title: String,
    mode: OverlayMode,
    motion: Boolean,
    onBack: () -> Unit,
) {
    val closeInteractions = remember { MutableInteractionSource() }
    val closePressed by closeInteractions.collectIsPressedAsState()
    val closeScale by animateFloatAsState(
        targetValue = if (closePressed) 0.88f else 1f,
        animationSpec = if (motion) spring(dampingRatio = 0.72f, stiffness = 560f) else snap(),
        label = "close-scale",
    )

    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(CamHousingTop, CamHousingBottom)))
            .statusBarsPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(start = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .graphicsLayer {
                        scaleX = closeScale
                        scaleY = closeScale
                        alpha = if (closePressed) 0.55f else 1f
                    }
                    .clickable(
                        interactionSource = closeInteractions,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "关闭",
                        onClick = onBack,
                    )
                    .testTag("camera-close"),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(18.dp)) {
                    val stroke = 1.5.dp.toPx()
                    val pad = 2.dp.toPx()
                    val c = CamIvory.copy(alpha = 0.88f)
                    drawLine(c, Offset(pad, pad), Offset(size.width - pad, size.height - pad), stroke, StrokeCap.Square)
                    drawLine(c, Offset(size.width - pad, pad), Offset(pad, size.height - pad), stroke, StrokeCap.Square)
                }
            }

            Text(
                text = title,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                color = CamIvory,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.4.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )

            Box(
                Modifier
                    .widthIn(min = 44.dp)
                    .padding(end = 6.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                AnimatedContent(
                    targetState = mode,
                    transitionSpec = {
                        if (!motion) {
                            fadeIn(snap()) togetherWith fadeOut(snap())
                        } else {
                            val dir = if (targetState == OverlayMode.Outline) 1 else -1
                            (fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                                slideInVertically(tween(180, easing = FastOutSlowInEasing)) { dir * it / 3 }) togetherWith
                                (fadeOut(tween(140, easing = FastOutSlowInEasing)) +
                                    slideOutVertically(tween(140, easing = FastOutSlowInEasing)) { -dir * it / 3 })
                        }
                    },
                    label = "mode-indicator",
                ) { activeMode ->
                    Text(
                        text = activeMode.label,
                        color = CamIvory.copy(alpha = 0.52f),
                        fontSize = 11.sp,
                        letterSpacing = 0.6.sp,
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(Color.White.copy(alpha = 0.08f))
        )
    }
}

@Composable
private fun LeicaBrightlineOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val inset = 10.dp.toPx()
        val arm = 14.dp.toPx()
        val cornerStroke = 0.75.dp.toPx()
        val cornerColor = CamWarmWhite.copy(alpha = 0.62f)

        val l = inset
        val t = inset
        val r = size.width - inset
        val b = size.height - inset

        // 4 crisp Leica M optical brightline corners
        drawLine(cornerColor, Offset(l, t), Offset(l + arm, t), cornerStroke)
        drawLine(cornerColor, Offset(l, t), Offset(l, t + arm), cornerStroke)

        drawLine(cornerColor, Offset(r - arm, t), Offset(r, t), cornerStroke)
        drawLine(cornerColor, Offset(r, t), Offset(r, t + arm), cornerStroke)

        drawLine(cornerColor, Offset(l, b), Offset(l + arm, b), cornerStroke)
        drawLine(cornerColor, Offset(l, b - arm), Offset(l, b), cornerStroke)

        drawLine(cornerColor, Offset(r - arm, b), Offset(r, b), cornerStroke)
        drawLine(cornerColor, Offset(r, b - arm), Offset(r, b), cornerStroke)

        // Hairline center alignment cross
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val half = 6.dp.toPx()
        val crossStroke = 0.6.dp.toPx()
        val crossColor = CamWarmWhite.copy(alpha = 0.42f)
        drawLine(crossColor, Offset(cx - half, cy), Offset(cx + half, cy), crossStroke)
        drawLine(crossColor, Offset(cx, cy - half), Offset(cx, cy + half), crossStroke)
    }
}

@Composable
private fun OpticalFocusReticle(
    pulse: FocusPulse,
    motion: Boolean,
    onFinished: (Long) -> Unit,
) {
    val scale = remember(pulse.id) { Animatable(if (motion) 1.38f else 1f) }
    val alpha = remember(pulse.id) { Animatable(if (motion) 0f else 0.95f) }
    val lockProgress = remember(pulse.id) { Animatable(if (motion) 0f else 1f) }

    LaunchedEffect(pulse.id, motion) {
        if (!motion) {
            delay(700L)
            onFinished(pulse.id)
            return@LaunchedEffect
        }
        // Phase 1: Crisp optical lock-in glide (0 -> 200ms)
        launch { alpha.animateTo(1f, tween(130, easing = FastOutSlowInEasing)) }
        scale.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 520f))

        // Phase 2: Subtle optical confirmation breath + crimson lock dot bloom
        launch { lockProgress.animateTo(1f, tween(160, easing = FastOutSlowInEasing)) }
        scale.animateTo(0.95f, tween(110, easing = FastOutSlowInEasing))
        scale.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 460f))

        // Phase 3: Calm optical hold
        delay(680L)

        // Phase 4: Graceful dissolve
        launch { scale.animateTo(0.97f, tween(240, easing = FastOutSlowInEasing)) }
        alpha.animateTo(0f, tween(240, easing = FastOutSlowInEasing))
        onFinished(pulse.id)
    }

    Canvas(Modifier.fillMaxSize()) {
        val a = alpha.value
        if (a <= 0.01f) return@Canvas
        val cx = size.width * pulse.normalizedX
        val cy = size.height * pulse.normalizedY
        val boxSize = 48.dp.toPx() * scale.value
        val half = boxSize * 0.5f
        val arm = 11.dp.toPx() * scale.value
        val stroke = 1.dp.toPx()
        val lp = lockProgress.value

        val bracketColor = Color(
            red = CamWarmWhite.red + (CamCrimson.red - CamWarmWhite.red) * (lp * 0.25f),
            green = CamWarmWhite.green + (CamCrimson.green - CamWarmWhite.green) * (lp * 0.25f),
            blue = CamWarmWhite.blue + (CamCrimson.blue - CamWarmWhite.blue) * (lp * 0.25f),
            alpha = a * 0.94f,
        )

        val l = cx - half
        val t = cy - half
        val r = cx + half
        val b = cy + half

        // 4 razor-fine L-corner optical brackets
        drawLine(bracketColor, Offset(l, t), Offset(l + arm, t), stroke)
        drawLine(bracketColor, Offset(l, t), Offset(l, t + arm), stroke)
        drawLine(bracketColor, Offset(r - arm, t), Offset(r, t), stroke)
        drawLine(bracketColor, Offset(r, t), Offset(r, t + arm), stroke)
        drawLine(bracketColor, Offset(l, b), Offset(l + arm, b), stroke)
        drawLine(bracketColor, Offset(l, b - arm), Offset(l, b), stroke)
        drawLine(bracketColor, Offset(r - arm, b), Offset(r, b), stroke)
        drawLine(bracketColor, Offset(r, b - arm), Offset(r, b), stroke)

        // Subtle mid-side optical tick marks
        val tick = 3.dp.toPx()
        val tickColor = CamWarmWhite.copy(alpha = a * 0.52f)
        drawLine(tickColor, Offset(cx, t), Offset(cx, t + tick), 0.75.dp.toPx())
        drawLine(tickColor, Offset(cx, b - tick), Offset(cx, b), 0.75.dp.toPx())
        drawLine(tickColor, Offset(l, cy), Offset(l + tick, cy), 0.75.dp.toPx())
        drawLine(tickColor, Offset(r - tick, cy), Offset(r, cy), 0.75.dp.toPx())

        // Blooming crimson optical lock dot
        val dotSize = 3.5.dp.toPx() * (0.45f + 0.55f * lp)
        drawRect(
            color = CamCrimson.copy(alpha = a * (0.45f + 0.55f * lp)),
            topLeft = Offset(cx - dotSize * 0.5f, cy - dotSize * 0.5f),
            size = Size(dotSize, dotSize),
        )
    }
}

@Composable
private fun OpticalFocalWheel(
    selectedIndex: Int,
    motion: Boolean,
    onSelect: (Int) -> Unit,
) {
    val slotWidth = 42.dp
    val slotHeight = 26.dp
    val gap = 4.dp
    val pad = 3.dp

    val thumbOffset by animateDpAsState(
        targetValue = (slotWidth + gap) * selectedIndex,
        animationSpec = if (motion) spring(dampingRatio = 0.80f, stiffness = 500f) else snap(),
        label = "focal-thumb",
    )

    Box(
        Modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.5.dp, Color.White.copy(alpha = 0.10f), CircleShape)
            .padding(pad)
            .testTag("camera-focal-wheel")
    ) {
        // Sliding frosted active capsule
        Box(
            Modifier
                .offset(x = thumbOffset)
                .size(slotWidth, slotHeight)
                .clip(CircleShape)
                .background(CamIvory.copy(alpha = 0.16f))
        )

        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            val labels = listOf("1×", "1.5×", "2×")
            labels.forEachIndexed { idx, label ->
                val active = idx == selectedIndex
                val textColor by animateColorAsState(
                    targetValue = if (active) CamWarmWhite else CamIvory.copy(alpha = 0.56f),
                    animationSpec = if (motion) tween(160, easing = FastOutSlowInEasing) else snap(),
                    label = "focal-text-$idx",
                )
                Box(
                    Modifier
                        .size(slotWidth, slotHeight)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(idx) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = textColor,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
private fun OpticalVernierDial(
    value: Animatable<Float, *>,
    scrubbing: Boolean,
    motion: Boolean,
    onScrubbingChange: (Boolean) -> Unit,
    onTickHaptic: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val currentVal = value.value
    var lastDetentBucket by remember { mutableIntStateOf((currentVal / 5f).roundToInt()) }

    LaunchedEffect(currentVal) {
        val bucket = (currentVal / 5f).roundToInt()
        if (bucket != lastDetentBucket) {
            lastDetentBucket = bucket
            if (scrubbing) onTickHaptic()
        }
    }

    val activeProgress by animateFloatAsState(
        targetValue = if (scrubbing) 1f else 0f,
        animationSpec = if (motion) tween(160, easing = FastOutSlowInEasing) else snap(),
        label = "dial-active",
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "${currentVal.roundToInt()}%",
            color = CamIvory.copy(alpha = 0.74f + 0.24f * activeProgress),
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            letterSpacing = 0.8.sp,
            modifier = Modifier.graphicsLayer {
                val s = 1f + 0.06f * activeProgress
                scaleX = s
                scaleY = s
            },
        )

        val sensitivity = remember(density) { with(density) { 0.30f / density.density } }

        Box(
            Modifier
                .width(280.dp)
                .height(32.dp)
                .testTag("camera-vernier-dial")
                .semantics {
                    contentDescription = "叠图强度"
                    stateDescription = "${currentVal.roundToInt()}%"
                }
                .pointerInput(motion) {
                    val tracker = VelocityTracker()
                    detectHorizontalDragGestures(
                        onDragStart = {
                            tracker.resetTracking()
                            onScrubbingChange(true)
                            scope.launch { value.stop() }
                        },
                        onDragCancel = {
                            onScrubbingChange(false)
                        },
                        onDragEnd = {
                            val vx = tracker.calculateVelocity().x
                            if (motion && abs(vx) > 120f) {
                                scope.launch {
                                    // Smooth damped optical inertial decay
                                    val valueVel = (-vx * sensitivity).coerceIn(-190f, 190f)
                                    value.updateBounds(0f, 85f)
                                    value.animateDecay(
                                        initialVelocity = valueVel,
                                        animationSpec = exponentialDecay(frictionMultiplier = 2.8f),
                                    )
                                    val snapped = value.value.roundToInt().toFloat().coerceIn(0f, 85f)
                                    value.animateTo(snapped, spring(dampingRatio = 0.85f, stiffness = 420f))
                                    onScrubbingChange(false)
                                }
                            } else {
                                scope.launch {
                                    val snapped = value.value.roundToInt().toFloat().coerceIn(0f, 85f)
                                    if (motion) {
                                        value.animateTo(snapped, spring(dampingRatio = 0.85f, stiffness = 420f))
                                    } else {
                                        value.snapTo(snapped)
                                    }
                                    onScrubbingChange(false)
                                }
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val next = (value.value - dragAmount * sensitivity).coerceIn(0f, 85f)
                            scope.launch { value.snapTo(next) }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val centerX = w * 0.5f
                val pxPerUnit = 7.2.dp.toPx()

                for (v in 0..85 step 2) {
                    val x = centerX + (v - currentVal) * pxPerUnit
                    if (x < 2f || x > w - 2f) continue
                    val dist = abs(x - centerX) / (w * 0.5f)
                    val fade = sin(((1f - dist).coerceIn(0f, 1f) * PI * 0.5)).toFloat()
                    val isMajor = v % 10 == 0
                    val tickH = (if (isMajor) h * 0.54f else h * 0.28f) * (1f + 0.08f * activeProgress)
                    val y0 = (h - tickH) * 0.5f
                    val alpha = (if (isMajor) 0.72f else 0.34f) * fade * (0.92f + 0.08f * activeProgress)
                    drawLine(
                        color = CamIvory.copy(alpha = alpha.coerceIn(0f, 1f)),
                        start = Offset(x, y0),
                        end = Offset(x, y0 + tickH),
                        strokeWidth = (if (isMajor) 1.05.dp else 0.7.dp).toPx(),
                        cap = StrokeCap.Butt,
                    )
                }

                // Ambient subtle crimson needle halo while scrubbing
                if (activeProgress > 0.01f) {
                    drawLine(
                        color = CamCrimson.copy(alpha = 0.30f * activeProgress),
                        start = Offset(centerX, 0f),
                        end = Offset(centerX, h),
                        strokeWidth = 6.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                // Razor-crisp central crimson optical indicator needle
                val needleTop = (1f - activeProgress) * 2.dp.toPx()
                drawLine(
                    color = CamCrimson,
                    start = Offset(centerX, needleTop),
                    end = Offset(centerX, h - needleTop),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Square,
                )
            }
        }
    }
}

@Composable
private fun OpticalModePill(
    mode: OverlayMode,
    motion: Boolean,
    onSelect: (OverlayMode) -> Unit,
) {
    val slotWidth = 46.dp
    val slotHeight = 30.dp
    val pad = 2.5.dp
    val selectedIdx = if (mode == OverlayMode.Ghost) 0 else 1

    val thumbOffset by animateDpAsState(
        targetValue = slotWidth * selectedIdx,
        animationSpec = if (motion) spring(dampingRatio = 0.80f, stiffness = 520f) else snap(),
        label = "mode-thumb",
    )

    Box(
        Modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(0.5.dp, Color.White.copy(alpha = 0.12f), CircleShape)
            .padding(pad)
            .testTag("camera-mode-pill")
    ) {
        // Sliding warm-ivory capsule indicator
        Box(
            Modifier
                .offset(x = thumbOffset)
                .size(slotWidth, slotHeight)
                .clip(CircleShape)
                .background(CamIvory)
        )

        Row {
            OverlayMode.entries.forEach { item ->
                val active = item == mode
                val textColor by animateColorAsState(
                    targetValue = if (active) Color(0xFF111111) else CamIvory.copy(alpha = 0.55f),
                    animationSpec = if (motion) tween(170, easing = FastOutSlowInEasing) else snap(),
                    label = "mode-text-${item.name}",
                )
                Box(
                    Modifier
                        .size(slotWidth, slotHeight)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(item) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = item.label,
                        color = textColor,
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun OpticalMechanicalShutter(
    enabled: Boolean,
    capturing: Boolean,
    motion: Boolean,
    onCapture: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()

    val outerScale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.94f else 1f,
        animationSpec = if (motion) spring(dampingRatio = 0.68f, stiffness = 580f) else snap(),
        label = "shutter-outer",
    )
    val coreScale by animateFloatAsState(
        targetValue = when {
            capturing -> 0.82f
            pressed && enabled -> 0.86f
            else -> 1f
        },
        animationSpec = if (motion) spring(dampingRatio = 0.62f, stiffness = 540f) else snap(),
        label = "shutter-core",
    )

    Box(
        Modifier
            .size(68.dp)
            .graphicsLayer {
                scaleX = outerScale
                scaleY = outerScale
                alpha = if (enabled || capturing) 1f else 0.42f
            }
            .clip(CircleShape)
            .border(1.5.dp, CamIvory.copy(alpha = 0.88f), CircleShape)
            .clickable(
                interactionSource = interactions,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = "拍摄",
                onClick = onCapture,
            )
            .semantics { contentDescription = "拍摄" }
            .padding(4.dp)
            .testTag("camera-shutter"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(CamDeckBottom)
                .padding(2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = coreScale
                        scaleY = coreScale
                    }
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Color.White, Color(0xFFF2EFE8), Color(0xFFDCD8CE)),
                            radius = 120f,
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (capturing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = CamCrimson,
                        strokeWidth = 1.8.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun OpticalPeekButton(
    peeking: Boolean,
    motion: Boolean,
    onPeekingChange: (Boolean) -> Unit,
) {
    val scale by animateFloatAsState(
        targetValue = if (peeking) 0.90f else 1f,
        animationSpec = if (motion) spring(dampingRatio = 0.72f, stiffness = 560f) else snap(),
        label = "peek-scale",
    )
    val borderColor by animateColorAsState(
        targetValue = if (peeking) CamCrimson else Color.White.copy(alpha = 0.14f),
        animationSpec = if (motion) tween(150, easing = FastOutSlowInEasing) else snap(),
        label = "peek-border",
    )
    val bgColor by animateColorAsState(
        targetValue = if (peeking) CamCrimson.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.06f),
        animationSpec = if (motion) tween(150, easing = FastOutSlowInEasing) else snap(),
        label = "peek-bg",
    )
    val iconColor by animateColorAsState(
        targetValue = if (peeking) CamCrimson else CamIvory.copy(alpha = 0.82f),
        animationSpec = if (motion) tween(150, easing = FastOutSlowInEasing) else snap(),
        label = "peek-icon",
    )

    Box(
        Modifier
            .size(42.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(bgColor)
            .border(0.5.dp, borderColor, CircleShape)
            .semantics {
                contentDescription = "按住隐藏叠图查看纯实景"
                stateDescription = if (peeking) "正在查看纯实景" else "叠图显示中"
            }
            .testTag("camera-peek-btn")
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onPeekingChange(true)
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        onPeekingChange(false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(20.dp)) {
            val w = size.width
            val h = size.height
            val stroke = 1.5.dp.toPx()
            val eyePath = Path().apply {
                moveTo(w * 0.08f, h * 0.5f)
                cubicTo(w * 0.26f, h * 0.18f, w * 0.74f, h * 0.18f, w * 0.92f, h * 0.5f)
                cubicTo(w * 0.74f, h * 0.82f, w * 0.26f, h * 0.82f, w * 0.08f, h * 0.5f)
                close()
            }
            drawPath(
                path = eyePath,
                color = iconColor,
                style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawCircle(
                color = iconColor,
                radius = w * 0.125f,
                center = Offset(w * 0.5f, h * 0.5f),
                style = Stroke(width = stroke),
            )
        }
    }
}

@Composable
private fun OpticalStatusPane(
    title: String,
    body: String,
    actionLabel: String? = null,
    loading: Boolean = false,
    showCameraIcon: Boolean = false,
    onAction: () -> Unit = {},
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(CamChamber)
            .navigationBarsPadding()
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.widthIn(max = 280.dp),
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    color = CamIvory,
                    strokeWidth = 1.8.dp,
                )
            } else if (showCameraIcon) {
                androidx.compose.material3.Icon(
                    imageVector = Icons.Rounded.CameraAlt,
                    contentDescription = null,
                    tint = CamIvory.copy(alpha = 0.82f),
                    modifier = Modifier.size(30.dp),
                )
            }
            Text(
                text = title,
                color = CamIvory,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = body,
                color = CamIvory.copy(alpha = 0.60f),
                fontSize = 13.sp,
                lineHeight = 20.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            if (actionLabel != null) {
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CamIvory,
                        contentColor = Color(0xFF111111),
                    ),
                ) {
                    Text(actionLabel, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
