package cn.musicpilgrimage.app.ui.room

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.musicpilgrimage.app.data.MusicWork
import cn.musicpilgrimage.app.ui.LocalDetailZoom
import cn.musicpilgrimage.app.ui.LocalRouteEntryId
import cn.musicpilgrimage.app.ui.RELEASE_COVER_SIDE_INSET

@Composable
internal fun NativeWorkArchive(
    work: MusicWork,
    releaseTitle: String,
    favorite: Boolean,
    onFavorite: () -> Unit,
    onPlace: (String) -> Unit,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onPerform: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val media = remember(context) { SwissDetailMedia(context) }
    val entryId = LocalRouteEntryId.current
    val art = work.artwork
    val transitionThumbnail = LocalDetailZoom.current?.thumbnailFor(entryId, art?.id)
    val cover = remember(media, art) { media.artwork(art) }
    val reason = remember(work.places, context) { archiveAdmissionReason(work.places) { PlaceEditorialCopy.name(context, it) } }
    val places = remember(work.places, media) { work.places.map(media::archiveLink) }
    var sources by rememberSaveable(work.id) { mutableStateOf(false) }
    val scroll = rememberScrollState()

    RoomWall(Modifier.fillMaxSize().testTag("native-work-archive")) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val inset = SwissTokens.ContentInset
            val ratio = (art?.aspectRatio ?: 1f).coerceIn(.35f, 3f)
            val coverHeight = if (cover.isBlank()) 0.dp else 20.dp + (maxWidth - inset * 2) / ratio
            val threshold = with(LocalDensity.current) { (coverHeight + 114.dp).roundToPx() }
            val collapsed by remember(scroll, threshold) { derivedStateOf { scroll.value >= threshold } }
            val scrolled by remember(scroll) { derivedStateOf { scroll.value > 0 } }
            Column(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            ) {
                RoomHeader(
                    if (collapsed) work.title else "作品档案",
                    onBack = onBack,
                    onSpace = {},
                    showDivider = scrolled,
                )
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(scroll)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                        .testTag("work-archive-scroll"),
                ) {
                    if (cover.isNotBlank()) {
                        ArchiveImage(
                            "$entryId:work:${work.id}",
                            ArchivePicture(cover, art?.thumbnailUrl, art?.imageUrl, art?.imageWidth, art?.imageHeight),
                            "作品发行封面",
                            Modifier.padding(start = inset, top = 20.dp, end = inset)
                                .fillMaxWidth().aspectRatio(ratio).testTag("work-archive-cover"),
                            credit = art?.imageCredit?.let { stripCreditUrls(it, trimMidDot = true) },
                            onSources = { sources = true },
                            thumbnail = transitionThumbnail,
                            sleeve = true,
                        )
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = inset).padding(top = 28.dp, bottom = 44.dp)) {
                        SwissEyebrow("WORK / MUSIC & PLACES")
                        Text(
                            work.title, Modifier.padding(top = 8.dp, bottom = 6.dp).testTag("work-archive-title"),
                            fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, color = RoomColors.Ink,
                        )
                        val artistLine = listOf(work.artist, releaseTitle).filter(String::isNotBlank).joinToString(" · ")
                        if (artistLine.isNotEmpty()) Text(artistLine, fontSize = 13.sp, lineHeight = 19.sp, color = RoomColors.Muted)
                        if (reason.isNotBlank()) {
                            Column(
                                Modifier.fillMaxWidth().padding(top = 22.dp).drawBehind {
                                    drawRect(RoomColors.Red, size = Size(2.dp.toPx(), size.height))
                                }.padding(start = 14.dp, top = 3.dp, bottom = 3.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                SwissEyebrow("收录原因")
                                Text(reason, fontSize = 14.sp, lineHeight = 23.sp, color = RoomColors.Ink)
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        Row(Modifier.fillMaxWidth()) {
                            ArchiveFavoriteAction(favorite, onFavorite, Modifier.testTag("work-archive-favorite"))
                            ArchiveSearchAction(onSearch, Modifier.testTag("work-archive-search"))
                            if (onPerform != null) {
                                ArchivePerformAction("演奏${work.title}", onPerform, Modifier.testTag("work-archive-perform"))
                            }
                        }
                        ReleaseSectionTitle("关联地点", "PLACES")
                        Spacer(Modifier.height(6.dp))
                        places.forEach { place ->
                            ReleaseArchiveRow(place.name, place.relations, { onPlace(place.id) }) {
                                place.photo?.let { PlacePhotoThumbnail(place.id, it, Modifier.size(48.dp).coverShadow()) }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        SwissInlineLink("资料来源 ↗", { sources = true })
                    }
                }
            }
        }
    }
    if (sources) SwissArtworkSources(art, work.title, work.places) { sources = false }
}
