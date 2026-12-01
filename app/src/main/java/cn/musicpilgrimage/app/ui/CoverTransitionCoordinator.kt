package cn.musicpilgrimage.app.ui

import android.content.res.Configuration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import cn.musicpilgrimage.app.ui.room.coverSleeve
import cn.musicpilgrimage.app.ui.room.sleeveShadow
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import java.lang.ref.WeakReference
import kotlin.math.roundToInt
import kotlin.time.TimeSource

internal const val DEFAULT_COVER_WAIT_TIMEOUT_MS = 1200L
// Match status bar (~36dp) + 56dp header + 20dp editorial hero top spacing on a 360dp reference width.
internal fun archiveCoverTopPx(viewportWidth: Float): Float = viewportWidth * (112f / 360f)
internal const val RELEASE_COVER_SIDE_INSET = 24f

private val RectVectorConverter: TwoWayConverter<Rect, AnimationVector4D> = TwoWayConverter(
    convertToVector = { AnimationVector4D(it.left, it.top, it.right, it.bottom) },
    convertFromVector = { Rect(it.v1, it.v2, it.v3, it.v4) },
)

private fun lerpRect(from: Rect, to: Rect, fraction: Float): Rect = Rect(
    left = from.left + (to.left - from.left) * fraction,
    top = from.top + (to.top - from.top) * fraction,
    right = from.right + (to.right - from.right) * fraction,
    bottom = from.bottom + (to.bottom - from.bottom) * fraction,
)

/**
 * Shared element handoff coordinator bridging native Compose shelf cells with native detail heroes.
 * Binds each enter/return session to nav entry IDs, layout/orientation versions, and generation counters
 * so stale callbacks and premature reveals cannot happen.
 */
@Stable
internal class CoverTransitionCoordinator {
    enum class Mode {
        ENTERING,
        RETURNING,
        RETURNING_INTERACTIVE,
        RETURNING_CANCELING,
    }

    data class SourceRecord(
        val key: String,
        val ownerEntryId: String?,
        val page: Int,
        val layoutVersion: Long,
        val orientation: Int,
        val model: Any?,
        val memoryCacheKey: String?,
        val aspectRatio: Float,
        val boundsInRoot: Rect,
        val sleeve: Boolean,
        val imageLoaded: Boolean,
        val visible: Boolean = true,
        val coverBitmap: WeakReference<ImageBitmap>? = null,
    )

    data class DestinationHeroRecord(
        val identity: String,
        val navEntryId: String?,
        val orientation: Int,
        val rectInRoot: Rect,
        val drawn: Boolean,
        val failed: Boolean,
        val generation: Long = 0L,
        val drawnAtMs: Long?,
    )

    data class ActiveMorph(
        val key: String,
        val route: String,
        val releaseId: String = "",
        val sourceNavEntryId: String?,
        val targetNavEntryId: String?,
        val identity: String,
        val model: Any?,
        val sourceMemoryCacheKey: String?,
        val aspectRatio: Float,
        val fromRect: Rect,
        val toRect: Rect?,
        val sleeve: Boolean,
        val mode: Mode,
        val generation: Long,
        val orientation: Int,
        val destinationDrawn: Boolean,
        val destinationFailed: Boolean,
        val animFinished: Boolean,
        val timedOut: Boolean,
        val interactiveProgress: Float,
        val lastVisualProgress: Float,
        val lastVisualRect: Rect? = null,
        val drawnAtMs: Long?,
        val startedAt: TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow(),
        val coverBitmap: ImageBitmap? = null,
    ) {
        val destinationReady: Boolean
            get() = destinationDrawn

        val isReturnSession: Boolean
            get() = mode == Mode.RETURNING || mode == Mode.RETURNING_INTERACTIVE || mode == Mode.RETURNING_CANCELING
    }

    private val sources = mutableStateMapOf<String, SourceRecord>()
    private val destinationHeroes = mutableStateMapOf<String, DestinationHeroRecord>()
    private val releasedEntryIds = HashSet<String>()
    private val activeSettledEntryByIdentity = HashMap<String, String>()
    private val entryGeneration = HashMap<String, Long>()

    private var activeShelfEntryId: String? = null
    private var activeShelfPage by mutableIntStateOf(0)
    private var activeShelfLayoutVersion by mutableLongStateOf(0L)

    var waitTimeoutMs: Long = DEFAULT_COVER_WAIT_TIMEOUT_MS

    var activeMorph by mutableStateOf<ActiveMorph?>(null)
        private set
    var viewportBoundsInRoot by mutableStateOf(Rect.Zero)
        private set
    var currentOrientation by mutableIntStateOf(Configuration.ORIENTATION_UNDEFINED)
        private set
    var generationCounter by mutableLongStateOf(0L)
        private set

    fun updateViewportBounds(bounds: Rect, orientation: Int = currentOrientation) {
        if (orientation != Configuration.ORIENTATION_UNDEFINED && currentOrientation != orientation) {
            val previous = currentOrientation
            currentOrientation = orientation
            if (previous != Configuration.ORIENTATION_UNDEFINED) {
                cancelAll()
            }
        }
        if (bounds.width > 1f && bounds.height > 1f) viewportBoundsInRoot = bounds
    }

    fun updateShelfState(ownerEntryId: String?, page: Int, layoutVersion: Long) {
        activeShelfEntryId = ownerEntryId
        activeShelfPage = page
        activeShelfLayoutVersion = layoutVersion
    }

    fun updateSource(
        key: String,
        model: Any?,
        aspectRatio: Float,
        bounds: Rect,
        sleeve: Boolean,
        visible: Boolean = true,
        ownerEntryId: String? = activeShelfEntryId,
        page: Int = activeShelfPage,
        layoutVersion: Long = activeShelfLayoutVersion,
        orientation: Int = currentOrientation,
        memoryCacheKey: String? = null,
        imageLoaded: Boolean = model != null,
        coverBitmap: ImageBitmap? = null,
    ) {
        if (bounds.width <= 1f || bounds.height <= 1f) return
        val record = SourceRecord(
            key = key,
            ownerEntryId = ownerEntryId,
            page = page,
            layoutVersion = layoutVersion,
            orientation = orientation,
            model = model,
            memoryCacheKey = memoryCacheKey,
            aspectRatio = aspectRatio,
            boundsInRoot = bounds,
            sleeve = sleeve,
            imageLoaded = imageLoaded,
            visible = visible,
            coverBitmap = coverBitmap?.let(::WeakReference),
        )
        sources[key] = record
        val cur = activeMorph
        if (cur != null && cur.isReturnSession && cur.key == key && visible &&
            (cur.targetNavEntryId == null || cur.targetNavEntryId == ownerEntryId) &&
            page == activeShelfPage
        ) {
            activeMorph = cur.copy(toRect = bounds)
        }
    }

    private fun isAuthorizedDestinationUpdate(
        route: String?,
        key: String?,
        identity: String,
        navEntryId: String?,
        expectedGeneration: Long?,
        orientation: Int,
    ): Boolean {
        if (navEntryId != null && navEntryId in releasedEntryIds) return false
        if (orientation != Configuration.ORIENTATION_UNDEFINED &&
            currentOrientation != Configuration.ORIENTATION_UNDEFINED &&
            orientation != currentOrientation
        ) {
            return false
        }

        val cur = activeMorph
        if (expectedGeneration != null && expectedGeneration > 0L) {
            if (cur != null && cur.generation != expectedGeneration) return false
            if (cur == null && navEntryId != null) {
                val boundGen = entryGeneration[navEntryId]
                if (boundGen != null && boundGen != expectedGeneration) return false
                val settled = activeSettledEntryByIdentity[identity]
                if (settled != null && settled != navEntryId) return false
            }
        }

        if (cur != null && cur.mode == Mode.ENTERING && (route == null || cur.route == route) && (key == null || cur.key == key)) {
            if (navEntryId != null) {
                if (cur.targetNavEntryId != navEntryId) return false
            } else if (expectedGeneration == null && (cur.route != route || cur.key != key)) {
                return false
            }
            if (cur.orientation != Configuration.ORIENTATION_UNDEFINED &&
                orientation != Configuration.ORIENTATION_UNDEFINED &&
                cur.orientation != orientation
            ) {
                return false
            }
        }

        if (cur != null && cur.isReturnSession && cur.identity == identity) {
            if (navEntryId != null && cur.sourceNavEntryId != null && navEntryId != cur.sourceNavEntryId) return false
        }

        val prev = destinationHeroes[identity]
        if (prev != null && navEntryId != null && prev.navEntryId != null && prev.navEntryId != navEntryId) {
            val allowedTransfer = prev.navEntryId in releasedEntryIds ||
                activeSettledEntryByIdentity[identity] == navEntryId ||
                (cur?.mode == Mode.ENTERING && cur.targetNavEntryId == navEntryId)
            if (!allowedTransfer) return false
        }
        return true
    }

    fun updateDestinationHeroRect(
        identity: String,
        rectInRoot: Rect?,
        navEntryId: String? = null,
        orientation: Int = currentOrientation,
        drawn: Boolean = false,
        failed: Boolean = false,
        timestampMs: Long? = null,
        expectedGeneration: Long? = null,
        route: String? = null,
        key: String? = null,
    ) {
        if (!isAuthorizedDestinationUpdate(
                route = route,
                key = key,
                identity = identity,
                navEntryId = navEntryId,
                expectedGeneration = expectedGeneration,
                orientation = orientation,
            )
        ) {
            return
        }
        if (rectInRoot == null || rectInRoot.width <= 1f || rectInRoot.height <= 1f) {
            destinationHeroes.remove(identity)
            return
        }
        val prev = destinationHeroes[identity]
        val keepState = prev != null && prev.navEntryId == navEntryId && prev.orientation == orientation
        val nextDrawn = drawn || (keepState && prev?.drawn == true)
        destinationHeroes[identity] = DestinationHeroRecord(
            identity = identity,
            navEntryId = navEntryId ?: prev?.navEntryId,
            orientation = orientation,
            rectInRoot = rectInRoot,
            drawn = nextDrawn,
            failed = failed && !nextDrawn,
            generation = expectedGeneration ?: prev?.generation ?: 0L,
            drawnAtMs = if (nextDrawn) (if (keepState) prev?.drawnAtMs else null) ?: timestampMs else null,
        )
    }

    fun destinationHeroRect(identity: String): Rect? = destinationHeroes[identity]?.rectInRoot

    fun sourceFor(key: String): SourceRecord? = sources[key]

    fun estimateAlbumHeroRect(aspectRatio: Float): Rect? {
        val vp = viewportBoundsInRoot
        if (vp.width <= 1f) return null
        val top = vp.top + archiveCoverTopPx(vp.width)
        val inset = vp.width * (RELEASE_COVER_SIDE_INSET / 360f)
        val height = ((vp.width - 2 * inset) / aspectRatio.coerceIn(0.35f, 3f)).coerceAtLeast(1f)
        return Rect(vp.left + inset, top, vp.right - inset, top + height)
    }

    fun startEnter(
        key: String,
        route: String,
        predictedToRect: Rect?,
        physicalMotion: Boolean,
        sourceNavEntryId: String? = activeShelfEntryId,
        releaseId: String = "",
    ): Boolean {
        if (!physicalMotion) {
            cancelAll()
            return false
        }
        val src = sources[key] ?: run {
            cancelAll()
            return false
        }
        val matchesOrientation = currentOrientation == Configuration.ORIENTATION_UNDEFINED ||
            src.orientation == Configuration.ORIENTATION_UNDEFINED ||
            src.orientation == currentOrientation
        val matchesEntry = sourceNavEntryId == null || src.ownerEntryId == null || src.ownerEntryId == sourceNavEntryId
        if (!src.visible || !src.imageLoaded || src.model == null || !matchesOrientation || !matchesEntry ||
            src.boundsInRoot.width <= 1f || src.boundsInRoot.height <= 1f
        ) {
            cancelAll()
            return false
        }
        val gen = ++generationCounter
        val resolvedReleaseId = releaseId.ifBlank {
            route.takeIf { it.startsWith("album/") }?.removePrefix("album/")
                ?: key.removePrefix("release:")
        }
        val identity = route.takeIf { it.startsWith("album/") }?.let { "album:${it.removePrefix("album/")}" } ?: key
        activeMorph = ActiveMorph(
            key = key,
            route = route,
            releaseId = resolvedReleaseId,
            sourceNavEntryId = sourceNavEntryId ?: src.ownerEntryId,
            targetNavEntryId = null,
            identity = identity,
            model = src.model,
            sourceMemoryCacheKey = src.memoryCacheKey,
            coverBitmap = src.coverBitmap?.get(),
            aspectRatio = src.aspectRatio,
            fromRect = src.boundsInRoot,
            toRect = predictedToRect,
            sleeve = src.sleeve,
            mode = Mode.ENTERING,
            generation = gen,
            orientation = currentOrientation,
            destinationDrawn = false,
            destinationFailed = false,
            animFinished = false,
            timedOut = false,
            interactiveProgress = 0f,
            lastVisualProgress = 0f,
            lastVisualRect = src.boundsInRoot,
            drawnAtMs = null,
        )
        return true
    }

    fun bindDestinationEntry(route: String, key: String, navEntryId: String?): Long? {
        if (navEntryId == null || navEntryId in releasedEntryIds) return null
        val cur = activeMorph
        val existingBoundGen = entryGeneration[navEntryId]
        if (existingBoundGen != null) {
            return if (cur != null && cur.generation == existingBoundGen && cur.targetNavEntryId == navEntryId) existingBoundGen else null
        }
        if (cur != null && cur.mode == Mode.ENTERING && cur.route == route && cur.key == key && cur.targetNavEntryId == null) {
            activeMorph = cur.copy(targetNavEntryId = navEntryId)
            entryGeneration[navEntryId] = cur.generation
            activeSettledEntryByIdentity[cur.identity] = navEntryId
            return cur.generation
        }
        return null
    }

    fun reportDestinationHero(
        route: String,
        key: String,
        heroRectInRoot: Rect?,
        firstPaint: Boolean,
        navEntryId: String? = null,
        identity: String? = null,
        failed: Boolean = false,
        orientation: Int = currentOrientation,
        timestampMs: Long = System.currentTimeMillis(),
        expectedGeneration: Long? = null,
    ) {
        val resolvedIdentity = identity ?: key
        if (!isAuthorizedDestinationUpdate(
                route = route,
                key = key,
                identity = resolvedIdentity,
                navEntryId = navEntryId,
                expectedGeneration = expectedGeneration,
                orientation = orientation,
            )
        ) {
            return
        }
        if (navEntryId != null) {
            activeSettledEntryByIdentity[resolvedIdentity] = navEntryId
        }
        updateDestinationHeroRect(
            identity = resolvedIdentity,
            rectInRoot = heroRectInRoot,
            navEntryId = navEntryId,
            orientation = orientation,
            drawn = firstPaint,
            failed = failed,
            timestampMs = timestampMs,
            expectedGeneration = expectedGeneration,
            route = route,
            key = key,
        )
        val cur = activeMorph ?: return
        if (cur.route != route || cur.key != key || cur.mode != Mode.ENTERING) return
        if (navEntryId != null && cur.targetNavEntryId != navEntryId) return
        if (expectedGeneration != null && expectedGeneration > 0L && cur.generation != expectedGeneration) return

        val nextRect = heroRectInRoot?.takeIf { it.width > 1f && it.height > 1f } ?: cur.toRect
        val nextDrawn = cur.destinationDrawn || firstPaint
        val nextFailed = failed && !nextDrawn
        activeMorph = cur.copy(
            toRect = nextRect,
            destinationDrawn = nextDrawn,
            destinationFailed = nextFailed,
            drawnAtMs = cur.drawnAtMs ?: if (nextDrawn) timestampMs else null,
        )
    }

    fun updateVisualProgress(generation: Long, progress: Float, visualRect: Rect? = null) {
        val cur = activeMorph ?: return
        if (cur.generation == generation) {
            activeMorph = cur.copy(
                lastVisualProgress = progress.coerceIn(0f, 1f),
                lastVisualRect = visualRect ?: cur.lastVisualRect,
            )
        }
    }

    fun markAnimFinished(generation: Long) {
        val cur = activeMorph ?: return
        if (cur.generation != generation) return
        activeMorph = cur.copy(animFinished = true, lastVisualProgress = 1f)
        if (cur.mode == Mode.RETURNING || cur.mode == Mode.RETURNING_CANCELING) {
            clearMorphIfGeneration(generation)
        }
    }

    fun markDestinationWaitTimedOut(generation: Long) {
        val cur = activeMorph ?: return
        if (cur.generation != generation || cur.mode != Mode.ENTERING) return
        if (cur.destinationDrawn || cur.destinationFailed) return
        activeMorph = cur.copy(timedOut = true)
        clearMorphIfGeneration(generation)
    }

    fun markRevealDispatched(generation: Long, settledRect: Rect?) {
        val cur = activeMorph ?: return
        if (cur.generation != generation || cur.mode != Mode.ENTERING) return
        if (!cur.animFinished || settledRect == null || settledRect != cur.toRect) return
        if (!cur.destinationDrawn && !cur.destinationFailed && !cur.timedOut) return
        // Native destinations and the overlay share the same drawing pass: reveal and clear atomically.
        clearMorphIfGeneration(generation)
    }

    fun beginReturnSession(
        key: String,
        route: String,
        identity: String,
        physicalMotion: Boolean,
        sourceNavEntryId: String? = null,
        targetNavEntryId: String? = null,
        interactive: Boolean = false,
        orientation: Int = currentOrientation,
    ): Long? {
        if (!physicalMotion) {
            cancelAll()
            return null
        }
        val destCell = sources[key] ?: run {
            cancelAll()
            return null
        }
        val matchesTarget = targetNavEntryId == null || destCell.ownerEntryId == null || destCell.ownerEntryId == targetNavEntryId
        val matchesPage = destCell.page == activeShelfPage
        val matchesLayout = destCell.layoutVersion == activeShelfLayoutVersion
        val matchesOrientation = orientation == Configuration.ORIENTATION_UNDEFINED ||
            destCell.orientation == Configuration.ORIENTATION_UNDEFINED ||
            destCell.orientation == orientation
        val vp = viewportBoundsInRoot
        val cellVisibleInViewport = vp.width <= 1f || (
            destCell.boundsInRoot.right > vp.left + 8f &&
                destCell.boundsInRoot.left < vp.right - 8f &&
                destCell.boundsInRoot.bottom > vp.top + 8f &&
                destCell.boundsInRoot.top < vp.bottom - 8f
            )
        if (!destCell.visible || !destCell.imageLoaded || !matchesTarget || !matchesPage ||
            !matchesLayout || !matchesOrientation || !cellVisibleInViewport ||
            destCell.boundsInRoot.width <= 1f
        ) {
            cancelAll()
            return null
        }

        val existing = activeMorph
        val canInterruptMidEnter = existing != null &&
            existing.key == key &&
            existing.route == route &&
            existing.mode == Mode.ENTERING &&
            !existing.animFinished &&
            existing.lastVisualProgress > 0.02f &&
            !existing.destinationFailed &&
            existing.targetNavEntryId != null &&
            (sourceNavEntryId == null || existing.targetNavEntryId == sourceNavEntryId)
        val currentVisualRect: Rect? = when {
            canInterruptMidEnter -> {
                existing!!.lastVisualRect ?: run {
                    val target = existing.toRect ?: destinationHeroes[identity]?.rectInRoot
                    target?.let { lerpRect(existing.fromRect, it, existing.lastVisualProgress.coerceIn(0f, 1f)) }
                }
            }
            existing != null && existing.key == key && existing.route == route && existing.mode == Mode.RETURNING_CANCELING &&
                (sourceNavEntryId == null || existing.sourceNavEntryId == null || existing.sourceNavEntryId == sourceNavEntryId) -> {
                existing.lastVisualRect ?: existing.fromRect
            }
            else -> null
        }

        val heroRecord = destinationHeroes[identity]
        val startRect = currentVisualRect ?: run {
            if (heroRecord == null || !heroRecord.drawn || heroRecord.failed) {
                cancelAll()
                return null
            }
            if (sourceNavEntryId != null && heroRecord.navEntryId != null && heroRecord.navEntryId != sourceNavEntryId) {
                cancelAll()
                return null
            }
            if (orientation != Configuration.ORIENTATION_UNDEFINED &&
                heroRecord.orientation != Configuration.ORIENTATION_UNDEFINED &&
                heroRecord.orientation != orientation
            ) {
                cancelAll()
                return null
            }
            val heroVisible = vp.width <= 1f || (
                heroRecord.rectInRoot.bottom > vp.top + 32f &&
                    heroRecord.rectInRoot.top < vp.bottom - 20f
                )
            if (!heroVisible || heroRecord.rectInRoot.width <= 1f) {
                cancelAll()
                return null
            }
            heroRecord.rectInRoot
        }

        val initialBackProgress = if (existing != null && existing.key == key && existing.route == route && existing.mode == Mode.RETURNING_CANCELING &&
            (sourceNavEntryId == null || existing.sourceNavEntryId == null || existing.sourceNavEntryId == sourceNavEntryId)
        ) {
            (existing.lastVisualProgress / 0.45f).coerceIn(0f, 1f)
        } else {
            0f
        }

        val gen = ++generationCounter
        val resolvedReleaseId = route.takeIf { it.startsWith("album/") }?.removePrefix("album/")
            ?: key.removePrefix("release:")
        activeMorph = ActiveMorph(
            key = key,
            route = route,
            releaseId = resolvedReleaseId,
            sourceNavEntryId = sourceNavEntryId,
            targetNavEntryId = targetNavEntryId ?: destCell.ownerEntryId,
            identity = identity,
            model = destCell.model,
            sourceMemoryCacheKey = destCell.memoryCacheKey,
            coverBitmap = destCell.coverBitmap?.get(),
            aspectRatio = destCell.aspectRatio,
            fromRect = startRect,
            toRect = destCell.boundsInRoot,
            sleeve = destCell.sleeve,
            mode = if (interactive) Mode.RETURNING_INTERACTIVE else Mode.RETURNING,
            generation = gen,
            orientation = orientation,
            destinationDrawn = true,
            destinationFailed = false,
            animFinished = false,
            timedOut = false,
            interactiveProgress = initialBackProgress,
            lastVisualProgress = if (interactive) initialBackProgress * 0.45f else 0f,
            lastVisualRect = startRect,
            drawnAtMs = heroRecord?.drawnAtMs,
        )
        return gen
    }

    fun startReturn(
        key: String,
        route: String,
        identity: String,
        physicalMotion: Boolean,
        sourceNavEntryId: String? = null,
        targetNavEntryId: String? = null,
    ): Boolean = beginReturnSession(
        key = key,
        route = route,
        identity = identity,
        physicalMotion = physicalMotion,
        sourceNavEntryId = sourceNavEntryId,
        targetNavEntryId = targetNavEntryId,
        interactive = false,
    ) != null

    fun updateInteractiveReturn(generation: Long, progress: Float) {
        val cur = activeMorph ?: return
        if (cur.generation == generation && cur.mode == Mode.RETURNING_INTERACTIVE) {
            val clamped = progress.coerceIn(0f, 1f)
            activeMorph = cur.copy(
                interactiveProgress = clamped,
                lastVisualProgress = clamped * 0.45f,
            )
        }
    }

    fun cancelInteractiveReturn(generation: Long) {
        val cur = activeMorph ?: return
        if (cur.generation == generation && cur.mode == Mode.RETURNING_INTERACTIVE) {
            if (cur.lastVisualProgress <= 0.01f) {
                clearMorphIfGeneration(generation)
            } else {
                activeMorph = cur.copy(mode = Mode.RETURNING_CANCELING)
            }
        }
    }

    fun commitInteractiveReturn(generation: Long): Boolean {
        val cur = activeMorph ?: return false
        if (cur.generation != generation) return false
        if (cur.mode != Mode.RETURNING_INTERACTIVE && cur.mode != Mode.RETURNING_CANCELING) return false
        activeMorph = cur.copy(mode = Mode.RETURNING)
        return true
    }

    fun releaseEntrySession(navEntryId: String?, generation: Long? = null) {
        if (navEntryId == null) return
        releasedEntryIds.add(navEntryId)
        if (releasedEntryIds.size > 256) {
            releasedEntryIds.clear()
            releasedEntryIds.add(navEntryId)
        }
        activeSettledEntryByIdentity.entries.removeAll { it.value == navEntryId }
        entryGeneration.remove(navEntryId)
        val heroKeysToRemove = destinationHeroes.entries
            .filter { (_, rec) -> rec.navEntryId == navEntryId }
            .map { it.key }
        heroKeysToRemove.forEach { destinationHeroes.remove(it) }

        val cur = activeMorph ?: return
        val genMatches = generation == null || cur.generation == generation
        if (!genMatches) return
        val matchesEnter = cur.mode == Mode.ENTERING && cur.targetNavEntryId == navEntryId
        val matchesInteractiveReturn = (cur.mode == Mode.RETURNING_INTERACTIVE || cur.mode == Mode.RETURNING_CANCELING) &&
            cur.sourceNavEntryId == navEntryId
        if (matchesEnter || matchesInteractiveReturn) {
            cancelAll()
        }
    }

    fun clearMorphIfGeneration(generation: Long) {
        val cur = activeMorph ?: return
        if (cur.generation == generation) {
            activeMorph = null
        }
    }

    fun cancelAll() {
        generationCounter++
        activeMorph = null
    }

    fun isSourceHidden(key: String, ownerEntryId: String? = null, page: Int? = null): Boolean {
        val cur = activeMorph ?: return false
        if (cur.key != key || cur.toRect == null) return false
        val ownerBound = when {
            ownerEntryId == null -> true
            cur.mode == Mode.ENTERING -> cur.sourceNavEntryId == null || cur.sourceNavEntryId == ownerEntryId
            else -> cur.targetNavEntryId == null || cur.targetNavEntryId == ownerEntryId
        }
        val pageBound = page == null || page == activeShelfPage
        return ownerBound && pageBound
    }

    fun shouldHoldHeroHidden(key: String?, route: String?, navEntryId: String? = null): Boolean {
        val cur = activeMorph ?: return false
        val match = (key != null && cur.key == key) || (route != null && cur.route == route)
        if (!match) return false
        val entryMatch = when {
            navEntryId == null -> true
            cur.mode == Mode.ENTERING -> cur.targetNavEntryId == null || cur.targetNavEntryId == navEntryId
            else -> cur.sourceNavEntryId == null || cur.sourceNavEntryId == navEntryId
        }
        if (!entryMatch) return false
        return cur.mode == Mode.ENTERING || cur.isReturnSession
    }

    fun isMorphingEnter(key: String): Boolean {
        val cur = activeMorph ?: return false
        return cur.mode == Mode.ENTERING && cur.key == key
    }

    fun isReturning(route: String?): Boolean {
        if (route == null) return false
        val cur = activeMorph ?: return false
        return cur.isReturnSession && cur.route == route
    }

    fun isEntering(route: String?): Boolean {
        if (route == null) return false
        val cur = activeMorph ?: return false
        return cur.mode == Mode.ENTERING && cur.route == route
    }
}

@Composable
internal fun CoverTransitionOverlay(
    coordinator: CoverTransitionCoordinator,
) {
    val morph = coordinator.activeMorph ?: return
    LaunchedEffect(morph.generation, morph.mode) {
        if (morph.mode != CoverTransitionCoordinator.Mode.ENTERING) return@LaunchedEffect
        val elapsed = morph.startedAt.elapsedNow().inWholeMilliseconds
        delay((coordinator.waitTimeoutMs - elapsed).coerceAtLeast(0))
        coordinator.markDestinationWaitTimedOut(morph.generation)
    }
    val target = morph.toRect ?: return
    val context = LocalContext.current

    val startVisualFraction = remember(morph.generation, morph.mode) {
        when (morph.mode) {
            CoverTransitionCoordinator.Mode.ENTERING -> 0f
            CoverTransitionCoordinator.Mode.RETURNING -> morph.lastVisualProgress.coerceIn(0f, 1f)
            CoverTransitionCoordinator.Mode.RETURNING_INTERACTIVE -> morph.lastVisualProgress.coerceIn(0f, 1f)
            CoverTransitionCoordinator.Mode.RETURNING_CANCELING -> morph.lastVisualProgress.coerceIn(0f, 1f)
        }
    }
    val progress = remember(morph.generation, morph.mode) { Animatable(startVisualFraction) }
    val smoothedToRect = remember(morph.generation) { Animatable(target, RectVectorConverter) }

    LaunchedEffect(morph.generation, target) {
        if (smoothedToRect.targetValue != target) {
            smoothedToRect.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = 120, easing = AppNavEasing),
            )
        }
    }

    LaunchedEffect(morph.generation, morph.mode) {
        when (morph.mode) {
            CoverTransitionCoordinator.Mode.ENTERING -> {
                progress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = CoverMorphMillis, easing = AppNavEasing),
                ) {
                    val liveRect = lerpRect(morph.fromRect, smoothedToRect.value, value)
                    coordinator.updateVisualProgress(morph.generation, value, liveRect)
                }
                coordinator.markAnimFinished(morph.generation)
            }
            CoverTransitionCoordinator.Mode.RETURNING -> {
                val remainingMs = ((1f - startVisualFraction) * CoverMorphMillis).roundToInt().coerceIn(110, CoverMorphMillis)
                progress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = remainingMs, easing = AppNavEasing),
                ) {
                    val liveRect = lerpRect(morph.fromRect, smoothedToRect.value, value)
                    coordinator.updateVisualProgress(morph.generation, value, liveRect)
                }
                coordinator.markAnimFinished(morph.generation)
            }
            CoverTransitionCoordinator.Mode.RETURNING_CANCELING -> {
                val remainingMs = ((startVisualFraction / 0.45f).coerceIn(0.2f, 1f) * CoverMorphCancelMillis).roundToInt()
                progress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = remainingMs, easing = AppNavEasing),
                ) {
                    val liveRect = lerpRect(morph.fromRect, smoothedToRect.value, value)
                    coordinator.updateVisualProgress(morph.generation, value, liveRect)
                }
                coordinator.markAnimFinished(morph.generation)
            }
            CoverTransitionCoordinator.Mode.RETURNING_INTERACTIVE -> {
                progress.snapTo((morph.interactiveProgress * 0.45f).coerceIn(0f, 0.45f))
            }
        }
    }

    LaunchedEffect(morph.generation, morph.mode, morph.interactiveProgress) {
        if (morph.mode == CoverTransitionCoordinator.Mode.RETURNING_INTERACTIVE) {
            val next = (morph.interactiveProgress * 0.45f).coerceIn(0f, 0.45f)
            progress.snapTo(next)
            coordinator.updateVisualProgress(
                morph.generation,
                next,
                lerpRect(morph.fromRect, smoothedToRect.value, next),
            )
        }
    }

    val settledRect = smoothedToRect.value.takeIf { it == target && !smoothedToRect.isRunning }
    LaunchedEffect(
        morph.generation,
        morph.animFinished,
        settledRect,
        morph.destinationDrawn,
        morph.destinationFailed,
        morph.timedOut,
    ) {
        coordinator.markRevealDispatched(morph.generation, settledRect)
    }

    val t = when (morph.mode) {
        CoverTransitionCoordinator.Mode.RETURNING_INTERACTIVE -> (morph.interactiveProgress * 0.45f).coerceIn(0f, 0.45f)
        else -> progress.value.coerceIn(0f, 1f)
    }
    val activeRect = lerpRect(morph.fromRect, smoothedToRect.value, t)
    SideEffect {
        coordinator.updateVisualProgress(morph.generation, t, activeRect)
    }
    val left = activeRect.left
    val top = activeRect.top
    val width = activeRect.width.coerceAtLeast(1f)
    val height = activeRect.height.coerceAtLeast(1f)
    val density = LocalDensity.current
    val widthDp = with(density) { width.toDp() }
    val heightDp = with(density) { height.toDp() }

    val imageRequest = remember(morph.model, morph.sourceMemoryCacheKey, context) {
        ImageRequest.Builder(context)
            .data(morph.model)
            .apply {
                morph.sourceMemoryCacheKey?.let { placeholderMemoryCacheKey(it) }
            }
            .crossfade(false)
            .build()
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .drawWithContent { if (coordinator.activeMorph?.generation == morph.generation) drawContent() }
                .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                .size(widthDp, heightDp)
                .then(if (morph.sleeve) Modifier.sleeveShadow().coverSleeve() else Modifier)
                .background(Panel),
        ) {
            val bitmap = morph.coverBitmap
            if (bitmap != null) Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            else AsyncImage(
                model = imageRequest,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        }
    }
}
