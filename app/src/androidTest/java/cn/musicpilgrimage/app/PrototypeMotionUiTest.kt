package cn.musicpilgrimage.app

import android.annotation.SuppressLint
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.down
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.up
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import cn.musicpilgrimage.app.data.Catalog
import cn.musicpilgrimage.app.data.Place
import cn.musicpilgrimage.app.data.ReleaseArtwork
import cn.musicpilgrimage.app.data.Scene
import cn.musicpilgrimage.app.performance.Judgment
import cn.musicpilgrimage.app.performance.LibraryDatabase
import cn.musicpilgrimage.app.performance.MusicEvent
import cn.musicpilgrimage.app.performance.PerformanceController
import cn.musicpilgrimage.app.performance.PerformanceScreen
import cn.musicpilgrimage.app.performance.PerformanceUi
import cn.musicpilgrimage.app.performance.PlayOptions
import cn.musicpilgrimage.app.performance.PlayState
import cn.musicpilgrimage.app.performance.RollingTabularDigits
import cn.musicpilgrimage.app.performance.SongPackage
import cn.musicpilgrimage.app.performance.SongSection
import cn.musicpilgrimage.app.performance.Target
import cn.musicpilgrimage.app.ui.AppBottomSheet
import cn.musicpilgrimage.app.ui.AppCenterConfirmDialog
import cn.musicpilgrimage.app.ui.AppPhotoViewerCoordinator
import cn.musicpilgrimage.app.ui.AppPhotoViewerPortal
import cn.musicpilgrimage.app.ui.AppPredictiveBackHandler
import cn.musicpilgrimage.app.ui.AppSavedConfirmNotice
import cn.musicpilgrimage.app.ui.AppSheetCoordinator
import cn.musicpilgrimage.app.ui.LocalAppHaptics
import cn.musicpilgrimage.app.ui.LocalPhotoViewerCoordinator
import cn.musicpilgrimage.app.ui.LocalPhysicalMotion
import cn.musicpilgrimage.app.ui.LocalSheetCoordinator
import cn.musicpilgrimage.app.ui.PilgrimageTheme
import cn.musicpilgrimage.app.ui.rememberAppHaptics
import cn.musicpilgrimage.app.ui.room.RoomBrowseState
import cn.musicpilgrimage.app.ui.room.RoomCommunityPhotoViewer
import cn.musicpilgrimage.app.ui.room.RoomPerformanceResult
import cn.musicpilgrimage.app.ui.room.RoomWall
import cn.musicpilgrimage.app.ui.room.SwissWorldWall
import cn.musicpilgrimage.app.ui.room.WorldFocusKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class PrototypeMotionUiTest {
    @get:Rule val compose = createComposeRule()

    @SuppressLint("VisibleForTests")
    @Test
    fun predictiveBackCancelAndLayerPriority_preservesSheetAndDirtyForm() {
        var sheetOpen by mutableStateOf(true)
        var dirtyFormOpen by mutableStateOf(true)
        var discardDialogVisible by mutableStateOf(false)
        var backStartedCount by mutableIntStateOf(0)
        var backCanceledCount by mutableIntStateOf(0)
        lateinit var dispatcher: OnBackPressedDispatcher

        compose.setContent {
            val owner = requireNotNull(LocalOnBackPressedDispatcherOwner.current)
            dispatcher = owner.onBackPressedDispatcher
            val sheetCoord = remember { AppSheetCoordinator() }
            val haptics = rememberAppHaptics()
            PilgrimageTheme {
                CompositionLocalProvider(
                    LocalPhysicalMotion provides true,
                    LocalSheetCoordinator provides sheetCoord,
                    LocalAppHaptics provides haptics,
                ) {
                    RoomWall(Modifier.fillMaxSize()) {
                        if (dirtyFormOpen) {
                            Box(Modifier.fillMaxSize().testTag("dirty-form-editor")) {
                                Text("未保存草稿")
                            }
                            AppPredictiveBackHandler(
                                enabled = true,
                                onStart = { backStartedCount++ },
                                onCancel = { backCanceledCount++ },
                                onBack = { discardDialogVisible = true },
                            )
                        }
                        AppBottomSheet(
                            visible = sheetOpen,
                            busy = false,
                            onDismissRequest = { sheetOpen = false },
                        ) { _, _ ->
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(220.dp)
                                    .padding(20.dp)
                                    .testTag("predictive-sheet-body"),
                            ) {
                                Text("加入行程面板")
                            }
                        }
                        sheetCoord.entries.forEach { portalEntry ->
                            key(portalEntry.id) { portalEntry.content() }
                        }
                        if (discardDialogVisible) {
                            AppCenterConfirmDialog(onDismissRequest = { discardDialogVisible = false }) {
                                Column(Modifier.padding(20.dp)) {
                                    Text("放弃修改？")
                                    Button(onClick = { discardDialogVisible = false }) { Text("继续编辑") }
                                    Button(onClick = {
                                        discardDialogVisible = false
                                        dirtyFormOpen = false
                                    }) { Text("放弃") }
                                }
                            }
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        compose.onNodeWithTag("predictive-sheet-body").assertIsDisplayed()

        // Start predictive back gesture across bottom sheet and cancel midway: sheet stays intact.
        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(16f, 400f, 0.1f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(180f, 400f, 0.52f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackCancelled()
        }
        compose.waitForIdle()
        assertTrue(sheetOpen)
        assertTrue(dirtyFormOpen)
        assertFalse(discardDialogVisible)
        compose.onNodeWithTag("predictive-sheet-body").assertIsDisplayed()

        // Commit back: only topmost layer (bottom sheet) dismisses first; dirty form remains open.
        compose.runOnUiThread { dispatcher.onBackPressed() }
        compose.waitForIdle()
        assertFalse(sheetOpen)
        assertTrue(dirtyFormOpen)
        assertFalse(discardDialogVisible)

        // Start & cancel predictive back on dirty form: handler is restored intact and no dialog opens.
        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(16f, 400f, 0.1f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(160f, 400f, 0.45f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackCancelled()
        }
        compose.waitForIdle()
        assertTrue(backStartedCount >= 1)
        assertTrue(backCanceledCount >= 1)
        assertFalse(discardDialogVisible)

        // Commit back on dirty form opens discard confirmation rather than dropping changes.
        compose.runOnUiThread { dispatcher.onBackPressed() }
        compose.waitForIdle()
        assertTrue(discardDialogVisible)
        compose.onNodeWithText("放弃修改？").assertIsDisplayed()
        compose.onNodeWithText("继续编辑").performClick()
        compose.waitForIdle()
        assertFalse(discardDialogVisible)
        assertTrue(dirtyFormOpen)
    }

    @Test
    fun bottomSheet_busyReboundDismissAndReduceMotionConfirm() {
        var visible by mutableStateOf(true)
        var busy by mutableStateOf(true)
        var motion by mutableStateOf(true)
        var savedVisible by mutableStateOf(false)
        lateinit var dispatcher: OnBackPressedDispatcher

        compose.setContent {
            dispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            val sheetCoord = remember { AppSheetCoordinator() }
            val haptics = rememberAppHaptics()
            PilgrimageTheme {
                CompositionLocalProvider(
                    LocalPhysicalMotion provides motion,
                    LocalSheetCoordinator provides sheetCoord,
                    LocalAppHaptics provides haptics,
                ) {
                    RoomWall(Modifier.fillMaxSize()) {
                        AppBottomSheet(
                            visible = visible,
                            busy = busy,
                            onDismissRequest = { visible = false },
                        ) { _, _ ->
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(260.dp)
                                    .padding(20.dp)
                                    .testTag("busy-sheet-body"),
                            ) {
                                Text("行程列表内容")
                            }
                        }
                        sheetCoord.entries.forEach { portalEntry ->
                            key(portalEntry.id) { portalEntry.content() }
                        }
                        AppSavedConfirmNotice(message = "已加入行程", visible = savedVisible)
                    }
                }
            }
        }

        compose.waitForIdle()
        compose.onNodeWithTag("busy-sheet-body").assertIsDisplayed()

        // While busy = true, downward swipe must rubber-band back rather than closing mid-save.
        compose.onNodeWithTag("busy-sheet-body").performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertTrue(visible)
        compose.onNodeWithTag("busy-sheet-body").assertIsDisplayed()

        // Once save completes (busy = false), downward swipe dismisses sheet & triggers confirmation.
        busy = false
        compose.waitForIdle()
        compose.onNodeWithTag("busy-sheet-body").performTouchInput { swipeDown() }
        compose.waitUntil(3_000) { !visible }
        assertFalse(visible)
        compose.onNodeWithTag("app-bottom-sheet-surface").assertDoesNotExist()

        motion = false
        visible = true
        compose.waitForIdle()
        val sheet = compose.onNodeWithTag("app-bottom-sheet-surface")
        val settledBounds = sheet.fetchSemanticsNode().boundsInRoot
        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 300f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(80f, 300f, 0.6f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        assertEquals(settledBounds, sheet.fetchSemanticsNode().boundsInRoot)
        compose.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        sheet.assertIsDisplayed()
        compose.runOnUiThread { dispatcher.onBackPressed() }
        compose.waitUntil(3_000) { !visible }

        // With Reduce Motion ON, confirmation toast renders its final readable state immediately.
        savedVisible = true
        compose.waitForIdle()
        compose.onNodeWithText("已加入行程").assertIsDisplayed()
    }

    @Test
    fun originalPhotoViewerOffersRetryAfterLoadFailure() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val directory = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "original-photo-").toFile()
        val missingImage = File(directory, "original.png")
        try {
            compose.setContent {
                PilgrimageTheme {
                    RoomCommunityPhotoViewer(
                        model = missingImage,
                        description = "MV 截图",
                        showOriginalLoadStatus = true,
                        onClosed = {},
                    )
                }
            }
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("原图暂时无法加载")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("关闭大图").assertIsDisplayed()
            missingImage.outputStream().use { output ->
                val bitmap = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(AndroidColor.RED)
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                bitmap.recycle()
            }
            compose.onNodeWithText("重试").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("正在载入原图…") or hasText("原图暂时无法加载"))
                    .fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithContentDescription("MV 截图").assertIsDisplayed()
        } finally {
            missingImage.delete()
            directory.delete()
        }
    }

    @Test
    fun inPlacePhotoViewer_morphFromBoundsDragDismissAndReduceMotion() {
        var open by mutableStateOf(true)
        var motion by mutableStateOf(true)
        var closedCount by mutableIntStateOf(0)
        lateinit var viewerCoord: AppPhotoViewerCoordinator
        lateinit var dispatcher: OnBackPressedDispatcher

        compose.setContent {
            dispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            viewerCoord = remember { AppPhotoViewerCoordinator() }
            val haptics = rememberAppHaptics()
            PilgrimageTheme {
                CompositionLocalProvider(
                    LocalPhysicalMotion provides motion,
                    LocalPhotoViewerCoordinator provides viewerCoord,
                    LocalAppHaptics provides haptics,
                ) {
                    RoomWall(Modifier.fillMaxSize()) {
                        if (open) {
                            RoomCommunityPhotoViewer(
                                model = null,
                                description = "塞纳河畔实景图",
                                credit = "示例摄影",
                                sourceBoundsInRoot = Rect(48f, 240f, 348f, 480f),
                                sourceAspectRatio = 1.25f,
                                sourceIsCroppedCover = true,
                                sourceId = "place-photo-1",
                                onClosed = {
                                    closedCount++
                                    open = false
                                },
                            )
                        }
                        AppPhotoViewerPortal(viewerCoord)
                    }
                }
            }
        }

        compose.waitForIdle()
        compose.onNodeWithTag("room-community-photo-viewer").assertIsDisplayed()
        assertEquals("place-photo-1", viewerCoord.hiddenPhotoId)
        compose.onNodeWithContentDescription("关闭大图").assertIsDisplayed()

        // Swipe down at initial zoom closes viewer cleanly and restores hidden thumbnail visibility.
        compose.onNodeWithTag("room-community-photo-viewer").performTouchInput {
            swipeDown(startY = 300f, endY = 980f)
        }
        compose.waitUntil(3_000) { closedCount == 1 }
        compose.waitForIdle()
        assertFalse(open)
        assertNull(viewerCoord.hiddenPhotoId)

        // Reduce Motion ON: opens & closes immediately without blocking UI interaction.
        motion = false
        open = true
        compose.waitForIdle()
        compose.onNodeWithTag("room-community-photo-viewer").assertIsDisplayed()
        val image = compose.onNodeWithContentDescription("塞纳河畔实景图")
        val viewerBounds = image.fetchSemanticsNode().boundsInRoot
        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 300f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(80f, 300f, 0.6f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        assertEquals(viewerBounds, image.fetchSemanticsNode().boundsInRoot)
        compose.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        image.assertIsDisplayed()
        compose.runOnUiThread { dispatcher.onBackPressed() }
        compose.waitUntil(2_000) { closedCount == 2 }
        assertNull(viewerCoord.hiddenPhotoId)
    }

    @Test
    fun performanceResult_instantActionAndRollingNumeralSemantics() {
        compose.mainClock.autoAdvance = false
        var generation by mutableIntStateOf(0)
        var countdownDigit by mutableStateOf("3")
        val song = SongPackage(
            id = "test-track",
            version = 1,
            title = "夜曲",
            artist = "示例音乐人",
            referenceEdition = "标准版",
            durationUs = 12_000_000L,
            events = emptyList(),
            easy = emptyList(),
            standard = emptyList(),
            sections = emptyList(),
            placeIds = emptyList(),
            sources = JSONObject(),
        )
        val ui = PerformanceUi(
            state = PlayState.FINISHED,
            score = 9860,
            bestCombo = 24,
            judgments = listOf(Judgment.PERFECT, Judgment.GOOD, Judgment.PARTIAL, Judgment.MISSED),
            newRecord = true,
        )

        compose.setContent {
            val haptics = rememberAppHaptics()
            PilgrimageTheme {
                CompositionLocalProvider(
                    LocalPhysicalMotion provides true,
                    LocalAppHaptics provides haptics,
                ) {
                    RoomWall(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize()) {
                            RollingTabularDigits(
                                valueText = countdownDigit,
                                fontSize = 36.sp,
                                color = Color.Black,
                                motion = true,
                                modifier = Modifier.testTag("test-countdown-digits"),
                            )
                            RoomPerformanceResult(
                                song = song,
                                ui = ui,
                                artwork = ReleaseArtwork("rel-test", "夜曲", 2024, "Single", null),
                                preview = false,
                                onAgain = { generation++ },
                                onExplore = null,
                                onRetrySave = {},
                                attemptGeneration = generation,
                            )
                        }
                    }
                }
            }
        }

        // Frame 0: title, final score, and Replay action must be immediately clickable without waiting for stagger.
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("test-countdown-digits").assertIsDisplayed()
        compose.onNodeWithTag("performance-result").assertIsDisplayed()
        compose.onNodeWithTag("performance-result-score").assertIsDisplayed()
        compose.onNodeWithTag("performance-again").performClick()
        assertEquals(1, generation)

        // Advancing clock reveals staggered accuracy & new record cleanly and updates rolling digit atomically.
        countdownDigit = "2"
        compose.mainClock.advanceTimeBy(280)
        compose.waitForIdle()
        compose.onNodeWithTag("performance-result-accuracy").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("51.2%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("新纪录").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2").assertExists()
    }

    @SuppressLint("VisibleForTests")
    @Test
    fun bottomSheet_midDismissUpwardTakeover_midAndHighDetents_singleDismissCallback() {
        var open by mutableStateOf(true)
        var dismissCount by mutableIntStateOf(0)
        var lastExpanded by mutableStateOf(false)
        var underlyingBackCount by mutableIntStateOf(0)
        lateinit var dispatcher: OnBackPressedDispatcher

        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                dispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                val sheetCoord = remember { AppSheetCoordinator() }
                val haptics = rememberAppHaptics()
                PilgrimageTheme {
                    CompositionLocalProvider(
                        LocalPhysicalMotion provides true,
                        LocalSheetCoordinator provides sheetCoord,
                        LocalAppHaptics provides haptics,
                    ) {
                        RoomWall(Modifier.fillMaxSize()) {
                            AppPredictiveBackHandler(enabled = true, onBack = { underlyingBackCount++ })
                            AppBottomSheet(
                                visible = open,
                                busy = false,
                                allowExpandDetent = true,
                                onDismissRequest = {
                                    dismissCount++
                                    open = false
                                },
                            ) { isExpanded, _ ->
                                lastExpanded = isExpanded
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .padding(20.dp)
                                        .testTag("takeover-sheet-body"),
                                ) {
                                    Text(if (isExpanded) "已展开高挡" else "默认中挡")
                                }
                            }
                            sheetCoord.entries.forEach { portalEntry ->
                                key(portalEntry.id) { portalEntry.content() }
                            }
                        }
                    }
                }
            }

            compose.mainClock.advanceTimeBy(900)
            compose.waitForIdle()
            val surface = compose.onNodeWithTag("app-bottom-sheet-surface")
            surface.assertIsDisplayed()
            val midHeight = surface.fetchSemanticsNode().size.height
            assertFalse(lastExpanded)
            assertEquals(0, dismissCount)

            // Start dismissing downward (~215px -> DISMISSING), then grab midway and pull gently up -> settles back to MID detent.
            surface.performTouchInput {
                swipeDown(startY = 20f, endY = 240f, durationMillis = 100L)
            }
            compose.mainClock.advanceTimeBy(16)
            assertEquals(0, dismissCount)
            assertTrue(open)

            surface.performTouchInput {
                down(Offset(centerX, midHeight * 0.85f))
                repeat(8) {
                    advanceEventTime(90L)
                    moveBy(Offset(0f, -45f))
                }
                up()
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            assertTrue(open)
            assertEquals(0, dismissCount)
            assertFalse(lastExpanded)
            compose.onNodeWithText("默认中挡").assertIsDisplayed()

            // Start dismissing again, grab midway and pull strongly upward -> settles to HIGH detent.
            surface.performTouchInput {
                swipeDown(startY = 20f, endY = 240f, durationMillis = 100L)
            }
            compose.mainClock.advanceTimeBy(16)
            assertEquals(0, dismissCount)

            surface.performTouchInput {
                down(Offset(centerX, midHeight * 0.85f))
                repeat(11) {
                    advanceEventTime(16L)
                    moveBy(Offset(0f, -85f))
                }
                up()
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            assertTrue(open)
            assertEquals(0, dismissCount)
            assertTrue(lastExpanded)
            val highHeight = surface.fetchSemanticsNode().size.height
            assertTrue("Expected high detent > mid detent ($highHeight vs $midHeight)", highHeight > midHeight + 100)
            compose.onNodeWithText("已展开高挡").assertIsDisplayed()

            // Fire repeated Back presses while sheet is closing -> consumes all Back presses and fires dismiss once.
            compose.runOnUiThread {
                dispatcher.onBackPressed()
                dispatcher.onBackPressed()
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            assertFalse(open)
            assertEquals(1, dismissCount)
            assertEquals(0, underlyingBackCount)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun bottomSheet_openInterrupt_nestedScrollTop_busyRecovery_andCompactBounds() {
        var open by mutableStateOf(true)
        var busy by mutableStateOf(false)
        var dismissCount by mutableIntStateOf(0)
        var compactOpen by mutableStateOf(false)
        var listStateRef: androidx.compose.foundation.lazy.LazyListState? = null

        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                val sheetCoord = remember { AppSheetCoordinator() }
                val haptics = rememberAppHaptics()
                PilgrimageTheme {
                    CompositionLocalProvider(
                        LocalPhysicalMotion provides true,
                        LocalSheetCoordinator provides sheetCoord,
                        LocalAppHaptics provides haptics,
                    ) {
                        RoomWall(Modifier.fillMaxSize()) {
                            if (!compactOpen) {
                                AppBottomSheet(
                                    visible = open,
                                    busy = busy,
                                    allowExpandDetent = true,
                                    onDismissRequest = {
                                        dismissCount++
                                        open = false
                                    },
                                ) { _, _ ->
                                    val listState = rememberLazyListState()
                                    listStateRef = listState
                                    LazyColumn(
                                        state = listState,
                                        modifier = Modifier.fillMaxSize().testTag("sheet-nested-list"),
                                    ) {
                                        items(28) { idx ->
                                            Text(
                                                "行程条目 $idx",
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp, horizontal = 20.dp),
                                            )
                                        }
                                    }
                                }
                                sheetCoord.entries.forEach { portalEntry ->
                                    key(portalEntry.id) { portalEntry.content() }
                                }
                            } else {
                                Box(Modifier.width(640.dp).height(340.dp).testTag("landscape-viewport")) {
                                    val compactCoord = remember { AppSheetCoordinator() }
                                    CompositionLocalProvider(LocalSheetCoordinator provides compactCoord) {
                                        AppBottomSheet(
                                            visible = true,
                                            busy = false,
                                            allowExpandDetent = true,
                                            onDismissRequest = {},
                                        ) { _, _ ->
                                            Box(Modifier.fillMaxSize().padding(16.dp)) {
                                                Text("横屏安全区域内容")
                                            }
                                        }
                                        compactCoord.entries.forEach { portalEntry ->
                                            key(portalEntry.id) { portalEntry.content() }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Interrupt opening animation midway -> touch visible part of opening sheet and swipe down to close once.
            compose.mainClock.advanceTimeBy(96)
            compose.onNodeWithTag("app-bottom-sheet-surface").performTouchInput {
                swipeDown(startY = height * 0.55f, endY = height * 0.96f, durationMillis = 100L)
            }
            compose.mainClock.advanceTimeBy(900)
            compose.waitForIdle()
            assertEquals(1, dismissCount)
            assertFalse(open)

            // Re-open, scroll list down -> downward swipe scrolls list first without dismissing.
            dismissCount = 0
            open = true
            compose.mainClock.advanceTimeBy(900)
            compose.waitForIdle()
            compose.runOnUiThread {
                kotlinx.coroutines.runBlocking { listStateRef?.scrollToItem(10) }
            }
            compose.mainClock.advanceTimeBy(64)
            compose.onNodeWithTag("sheet-nested-list").performTouchInput {
                swipeDown(startY = centerY - 60f, endY = centerY + 80f, durationMillis = 120L)
            }
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
            assertEquals(0, dismissCount)
            assertTrue(open)

            // Scroll back to top index 0 -> swipe down transfers to sheet and triggers busy recovery mid-exit.
            compose.runOnUiThread {
                kotlinx.coroutines.runBlocking { listStateRef?.scrollToItem(0) }
            }
            compose.mainClock.advanceTimeBy(64)
            compose.onNodeWithTag("app-bottom-sheet-surface").performTouchInput {
                swipeDown(startY = 20f, endY = height * 0.42f, durationMillis = 120L)
            }
            compose.mainClock.advanceTimeBy(32)
            busy = true
            compose.mainClock.advanceTimeBy(800)
            compose.waitForIdle()
            assertEquals(0, dismissCount)
            assertTrue(open)

            // Compact landscape viewport keeps drag handle inside container vertical bounds.
            compactOpen = true
            compose.mainClock.advanceTimeBy(800)
            compose.waitForIdle()
            val viewportBounds = compose.onNodeWithTag("landscape-viewport").fetchSemanticsNode().boundsInRoot
            val handleNode = compose.onNodeWithTag("app-bottom-sheet-handle")
            handleNode.assertIsDisplayed()
            val handleBounds = handleNode.fetchSemanticsNode().boundsInRoot
            assertTrue(handleBounds.top >= viewportBounds.top)
            assertTrue(handleBounds.bottom <= viewportBounds.bottom)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @SuppressLint("VisibleForTests")
    @Test
    fun inPlacePhotoViewer_entranceCloseTap_repeatBackDuringClose_andPredictiveCancel() {
        var open by mutableStateOf(true)
        var instanceKey by mutableIntStateOf(0)
        var closedCount by mutableIntStateOf(0)
        var underlyingBackCount by mutableIntStateOf(0)
        lateinit var dispatcher: OnBackPressedDispatcher

        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                dispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                val viewerCoord = remember { AppPhotoViewerCoordinator() }
                val haptics = rememberAppHaptics()
                PilgrimageTheme {
                    CompositionLocalProvider(
                        LocalPhysicalMotion provides true,
                        LocalPhotoViewerCoordinator provides viewerCoord,
                        LocalAppHaptics provides haptics,
                    ) {
                        RoomWall(Modifier.fillMaxSize()) {
                            AppPredictiveBackHandler(enabled = true, onBack = { underlyingBackCount++ })
                            if (open) {
                                key(instanceKey) {
                                    RoomCommunityPhotoViewer(
                                        model = null,
                                        description = "街角唱片店实景",
                                        credit = "测试摄影",
                                        sourceBoundsInRoot = Rect(40f, 220f, 340f, 460f),
                                        sourceAspectRatio = 1.25f,
                                        sourceIsCroppedCover = false,
                                        sourceId = "photo-$instanceKey",
                                        onClosed = {
                                            closedCount++
                                            open = false
                                        },
                                    )
                                }
                            }
                            AppPhotoViewerPortal(viewerCoord)
                        }
                    }
                }
            }

            // Close button is mounted and clickable right during OPENING entrance animation.
            compose.mainClock.advanceTimeBy(48)
            compose.onNodeWithContentDescription("关闭大图").performClick()
            compose.mainClock.advanceTimeBy(800)
            compose.waitForIdle()
            assertEquals(1, closedCount)
            assertEquals(0, underlyingBackCount)

            // Re-open, settle, cancel predictive back -> viewer remains open, then repeat Back during CLOSING stays single-pop.
            instanceKey++
            open = true
            compose.mainClock.advanceTimeBy(700)
            compose.waitForIdle()
            compose.onNodeWithTag("room-community-photo-viewer").assertIsDisplayed()

            compose.runOnUiThread {
                dispatcher.dispatchOnBackStarted(BackEventCompat(16f, 400f, 0.1f, BackEventCompat.EDGE_LEFT))
                dispatcher.dispatchOnBackProgressed(BackEventCompat(180f, 400f, 0.48f, BackEventCompat.EDGE_LEFT))
                dispatcher.dispatchOnBackCancelled()
            }
            compose.mainClock.advanceTimeBy(400)
            compose.waitForIdle()
            assertEquals(1, closedCount)
            compose.onNodeWithTag("room-community-photo-viewer").assertIsDisplayed()

            compose.runOnUiThread {
                dispatcher.onBackPressed()
                dispatcher.onBackPressed()
            }
            compose.mainClock.advanceTimeBy(800)
            compose.waitForIdle()
            assertEquals(2, closedCount)
            assertEquals(0, underlyingBackCount)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun performanceResult_instantExploreAction_andReduceMotionDigitsSync() {
        var generation by mutableIntStateOf(0)
        var exploreCount by mutableIntStateOf(0)
        var digit by mutableStateOf("3")
        val song = SongPackage(
            id = "test-track-2",
            version = 1,
            title = "前奏曲",
            artist = "示例音乐人",
            referenceEdition = "标准版",
            durationUs = 10_000_000L,
            events = emptyList(),
            easy = emptyList(),
            standard = emptyList(),
            sections = emptyList(),
            placeIds = emptyList(),
            sources = JSONObject(),
        )
        val ui = PerformanceUi(
            state = PlayState.FINISHED,
            score = 8420,
            bestCombo = 16,
            judgments = listOf(Judgment.PERFECT, Judgment.GOOD),
            newRecord = false,
        )

        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                val haptics = rememberAppHaptics()
                PilgrimageTheme {
                    CompositionLocalProvider(
                        LocalPhysicalMotion provides false,
                        LocalAppHaptics provides haptics,
                    ) {
                        RoomWall(Modifier.fillMaxSize()) {
                            Column(Modifier.fillMaxSize()) {
                                RollingTabularDigits(
                                    valueText = digit,
                                    fontSize = 36.sp,
                                    color = Color.Black,
                                    motion = false,
                                )
                                RoomPerformanceResult(
                                    song = song,
                                    ui = ui,
                                    artwork = ReleaseArtwork("rel-2", "前奏曲", 2024, "Single", null),
                                    preview = false,
                                    onAgain = { generation++ },
                                    onExplore = { exploreCount++ },
                                    onRetrySave = {},
                                    attemptGeneration = generation,
                                )
                            }
                        }
                    }
                }
            }

            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("performance-again").performClick()
            compose.onNodeWithTag("performance-explore").performClick()
            assertEquals(1, generation)
            assertEquals(1, exploreCount)

            digit = "2"
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText("2").assertExists()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun nativeWorld_p2_2_programmaticCameraTargetAndSummaryMotion() {
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val scene = Scene("scene", "artist", "艺人", "测试作品", imageStatus = "approved", verificationStatus = "verified")
        val catalog = Catalog(
            listOf(
                Place("p1", "地点甲", "巴黎", "法国", 48.8566, 2.3522, scenes = listOf(scene)),
                Place("p2", "地点乙", "维也纳", "奥地利", 48.2082, 16.3738, scenes = listOf(scene.copy(id = "scene2"))),
            )
        )
        var motion by mutableStateOf(true)
        lateinit var browse: RoomBrowseState

        compose.setContent {
            val currentCtx = LocalContext.current
            val rememberedBrowse = remember(currentCtx) { RoomBrowseState(currentCtx) }
            browse = rememberedBrowse
            androidx.compose.runtime.DisposableEffect(rememberedBrowse) {
                onDispose { rememberedBrowse.worldController?.destroy() }
            }
            PilgrimageTheme {
                CompositionLocalProvider(LocalPhysicalMotion provides motion) {
                    SwissWorldWall(
                        catalog = catalog,
                        browse = rememberedBrowse,
                        favorites = emptySet(),
                        favoriteBusy = false,
                        onPlace = {},
                        onFavorite = {},
                        onAdd = {},
                        onSearch = {},
                        onBack = {},
                        visits = emptySet(),
                        active = true,
                    )
                }
            }
        }

        compose.waitUntil(15_000) {
            compose.runOnUiThread {
                val diag = browse.worldController?.diagnostics()
                diag != null && diag.ready && diag.hasVisual
            }
        }
        val ctrl = checkNotNull(browse.worldController)

        // 1) Programmatic camera target + Reduce Motion toggled mid-flight settles immediately at p1.
        compose.runOnUiThread { browse.focusWorld("p1", WorldFocusKind.Street) }
        compose.waitForIdle()
        compose.runOnUiThread { motion = false }
        compose.waitUntil(5_000) {
            compose.runOnUiThread {
                val d = ctrl.diagnostics()
                !ctrl.hasPendingCameraTarget() &&
                    kotlin.math.abs(d.latitude - 48.8566) < 0.05 &&
                    kotlin.math.abs(d.longitude - 2.3522) < 0.05 &&
                    d.zoom >= 14.5
            }
        }

        // 2) Switch Place p1 -> p2 mid-flight, then toggle Reduce Motion -> lands at p2 (NOT p1).
        compose.runOnUiThread {
            motion = true
            ctrl.jumpTo(0.0, 0.0, 1.0)
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            browse.focusWorld("p1", WorldFocusKind.Street)
            browse.focusWorld("p2", WorldFocusKind.Street)
            motion = false
        }
        compose.waitUntil(5_000) {
            compose.runOnUiThread {
                val d = ctrl.diagnostics()
                !ctrl.hasPendingCameraTarget() &&
                    kotlin.math.abs(d.latitude - 48.2082) < 0.05 &&
                    kotlin.math.abs(d.longitude - 16.3738) < 0.05 &&
                    d.zoom >= 14.5
            }
        }

        // 3) Summary open, swipe dismiss, and immediate reopen/swap onto p1 keeps summary open on p1.
        compose.runOnUiThread { motion = true }
        compose.onNodeWithTag("world-place-summary").assertIsDisplayed()
        compose.onNodeWithTag("world-summary-handle").performTouchInput { swipeDown() }
        compose.runOnUiThread { browse.focusWorld("p1", WorldFocusKind.List) }
        compose.onNodeWithTag("world-place-summary").assertIsDisplayed()
        compose.onNodeWithTag("world-summary-title").assertIsDisplayed()
    }

    @Test
    fun performanceScreen_reduceMotionParity_and_staticLiveScore_withRollingSettlement() {
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val uid = UUID.randomUUID().toString()
        val events = listOf(
            MusicEvent(0, 1_500_000L, 250_000L, 69, 100, 3),
            MusicEvent(1, 3_000_000L, 900_000L, 72, 100, 3),
            MusicEvent(2, 5_300_000L, 250_000L, 76, 100, 3),
        )
        val targets = listOf(
            Target(0, listOf(0), 0, 1_500_000L, 250_000L, false),
            Target(1, listOf(1), 1, 3_000_000L, 900_000L, true),
            Target(2, listOf(2), 2, 5_300_000L, 250_000L, false),
        )
        val fixtureSong = SongPackage(
            id = "parity-song-$uid",
            version = 1,
            title = "动效同条件验证曲目",
            artist = "测试演奏家",
            referenceEdition = "标准版",
            durationUs = 7_500_000L,
            events = events,
            easy = emptyList(),
            standard = targets,
            sections = listOf(
                SongSection("前奏", 0L, 2_300_000L, "scene-1", 120.0),
                SongSection("主部", 2_300_000L, 7_500_000L, "scene-2", 120.0),
            ),
            placeIds = emptyList(),
            sources = JSONObject(),
        )

        data class RunSummary(val score: Int, val bestCombo: Int, val judgments: List<Judgment>)

        var motion by mutableStateOf(true)
        var activePassKey by mutableIntStateOf(0)
        var activeController by mutableStateOf<PerformanceController?>(null)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val haptics = rememberAppHaptics()
            PilgrimageTheme {
                CompositionLocalProvider(
                    LocalPhysicalMotion provides motion,
                    LocalAppHaptics provides haptics,
                ) {
                    RoomWall(Modifier.fillMaxSize()) {
                        activeController?.let { controller ->
                            key(activePassKey) {
                                PerformanceScreen(controller, onPrepare = {})
                            }
                        }
                    }
                }
            }
        }

        fun runPass(passIndex: Int, toggleReduceMotionMidSong: Boolean): RunSummary {
            val owner = "parity-owner-$uid-$passIndex"
            val store = ViewModelStore()
            val controller = ViewModelProvider(
                store,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                        PerformanceController(ctx.applicationContext as Application, fixtureSong, owner, PlayOptions()) as T
                },
            )[PerformanceController::class.java]

            motion = true
            activeController = controller
            activePassKey = passIndex
            try {
                fun awaitState(label: String, cond: () -> Boolean) {
                    val deadline = SystemClock.elapsedRealtime() + 15_000L
                    while (!cond() && SystemClock.elapsedRealtime() < deadline) {
                        compose.mainClock.advanceTimeByFrame()
                        Thread.sleep(10)
                    }
                    val ui = controller.ui.value
                    assertTrue(
                        "Timed out awaiting [$label]: state=${ui.state}, countIn=${ui.countIn}, posUs=${ui.positionUs}, msg=${ui.message}",
                        cond(),
                    )
                    compose.mainClock.advanceTimeBy(32)
                }

                awaitState("READY") { controller.ui.value.state == PlayState.READY }
                compose.onNodeWithTag("performance-start").performClick()

                awaitState("STARTING") { controller.ui.value.state == PlayState.STARTING }
                compose.onNodeWithTag("performance-countdown").assertIsDisplayed()
                if (toggleReduceMotionMidSong) motion = false

                awaitState("note0") { controller.ui.value.countIn == 0 && controller.ui.value.positionUs >= 1_470_000L }
                compose.onNodeWithTag("performance-score").assertIsDisplayed()
                compose.onNodeWithTag("performance-lane-0").performTouchInput { click(center) }
                if (toggleReduceMotionMidSong) motion = true

                awaitState("note1_down") { controller.ui.value.positionUs >= 2_970_000L }
                compose.onNodeWithTag("performance-lane-1").performTouchInput { down(center) }
                awaitState("note1_up") { controller.ui.value.positionUs >= 3_890_000L }
                compose.onNodeWithTag("performance-lane-1").performTouchInput { up() }

                awaitState("before_pause") { controller.ui.value.positionUs >= 4_150_000L }
                compose.onNodeWithTag("performance-pause").performSemanticsAction(SemanticsActions.OnClick)
                awaitState("PAUSED") { controller.ui.value.state == PlayState.PAUSED }
                if (toggleReduceMotionMidSong) motion = false
                compose.onNodeWithTag("performance-start").performClick()

                awaitState("note2") { controller.ui.value.countIn == 0 && controller.ui.value.positionUs >= 5_270_000L }
                compose.onNodeWithTag("performance-lane-2").performTouchInput { click(center) }

                awaitState("FINISHED") { controller.ui.value.state == PlayState.FINISHED }
                compose.onNodeWithTag("performance-result").assertIsDisplayed()
                compose.onNodeWithTag("performance-result-score").assertIsDisplayed()
                compose.onNodeWithTag("performance-again").assertIsDisplayed()
                return RunSummary(
                    score = controller.ui.value.score,
                    bestCombo = controller.ui.value.bestCombo,
                    judgments = controller.ui.value.judgments.toList(),
                )
            } finally {
                compose.runOnUiThread {
                    activeController = null
                    store.clear()
                }
                runCatching {
                    runBlocking(Dispatchers.IO) {
                        LibraryDatabase.open(ctx).openHelper.writableDatabase.apply {
                            execSQL("delete from performance_checkpoints where owner=?", arrayOf(owner))
                            execSQL("delete from performance_runs where owner=?", arrayOf(owner))
                            execSQL("delete from performance_results where owner=?", arrayOf(owner))
                        }
                    }
                }
            }
        }

        try {
            val fullMotionRun = runPass(passIndex = 1, toggleReduceMotionMidSong = false)
            val toggledMotionRun = runPass(passIndex = 2, toggleReduceMotionMidSong = true)
            assertEquals(3, fullMotionRun.judgments.size)
            assertEquals(fullMotionRun.judgments.size, toggledMotionRun.judgments.size)
            assertTrue(
                "Full motion must hit every target cleanly: ${fullMotionRun.judgments}",
                fullMotionRun.judgments.all { it == Judgment.PERFECT || it == Judgment.GOOD },
            )
            assertTrue(
                "Reduce Motion toggle must hit every target identically without skips/misses: ${toggledMotionRun.judgments}",
                toggledMotionRun.judgments.all { it == Judgment.PERFECT || it == Judgment.GOOD },
            )
            assertEquals(fullMotionRun.bestCombo, toggledMotionRun.bestCombo)
            assertEquals(3, fullMotionRun.bestCombo)
            assertTrue(fullMotionRun.score > 0 && toggledMotionRun.score > 0)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
