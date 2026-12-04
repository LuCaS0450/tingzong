package cn.musicpilgrimage.app.ui.room

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.musicpilgrimage.app.data.*
import cn.musicpilgrimage.app.ui.rememberDetailZoomSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun RoomWorkRow(work:MusicWork,onClick:()->Unit) {
    RoomSearchResultRow(work.title, work.artist, "room-work-${work.id}", onClick) {
        RoomWorkCover(work, Modifier.size(60.dp))
    }
}

@Composable
private fun RoomSearchResultRow(title: String, artist: String, tag: String, onClick: () -> Unit, cover: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag(tag).clickable(role = Role.Button, onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        cover()
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(title,color=RoomColors.Ink,fontSize=16.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(artist,color=RoomColors.Muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        Icon(Icons.Outlined.ChevronRight,null,Modifier.size(18.dp),tint=RoomColors.Muted)
    }
}

@Composable internal fun RoomWorkCover(work:MusicWork,modifier:Modifier) {
    val artwork=work.artwork
    val zoom=rememberDetailZoomSource("song/${Uri.encode(work.id)}",artwork?.takeIf{it.approved}?.id,ContentScale.Fit)
    RoomCover(artwork,work.title,zoom?.position(modifier)?:modifier,onImageReady=zoom?.let{source->
        { ready, _, image -> source.image=if(ready)image else null }
    })
}

@Composable internal fun RoomAlbum(release:MusicRelease,favorite:Boolean,onFavorite:()->Unit,onWork:(MusicWork)->Unit,onPlace:(String)->Unit,onBack:()->Unit={},onSearch:()->Unit={},performTitle:String?=null,onPerform:(()->Unit)?=null) {
    NativeReleaseArchive(release,favorite,onFavorite,onWork,onPlace,onBack,onSearch,performTitle,onPerform)
}

private enum class MusicSearchCategory(val title: String) { All("全部"), Songs("歌曲"), Albums("专辑") }

private const val SearchPreviewSize = 4

@Composable
internal fun RoomSearch(
    catalog: MusicCatalogue,
    initialQuery: String = "",
    onWork: (MusicWork) -> Unit,
    onAlbum: (MusicRelease) -> Unit,
) {
    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    var category by rememberSaveable { mutableStateOf(MusicSearchCategory.All) }
    val requester=remember { FocusRequester() }
    val keyboard=LocalSoftwareKeyboardController.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun scrollToResultsStart() {
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
            scope.launch { listState.scrollToItem(0) }
        }
    }
    fun selectCategory(next: MusicSearchCategory) {
        if (category == next) return
        category = next
        scrollToResultsStart()
    }
    fun updateQuery(value: String) {
        query = value
        scrollToResultsStart()
    }
    LaunchedEffect(lifecycle) {
        lifecycle.currentStateFlow.first{it.isAtLeast(Lifecycle.State.RESUMED)}
        requester.requestFocus()
    }
    val entered = query
    var results by remember(catalog, entered) { mutableStateOf<MusicSearchResults?>(null) }
    LaunchedEffect(catalog, entered) {
        if (entered.isNotBlank()) results = withContext(Dispatchers.Default) { catalog.searchAll(entered) }
    }
    val songs = results?.songs.orEmpty()
    val albums = results?.albums.orEmpty()
    val empty = when (category) {
        MusicSearchCategory.All -> songs.isEmpty() && albums.isEmpty()
        MusicSearchCategory.Songs -> songs.isEmpty()
        MusicSearchCategory.Albums -> albums.isEmpty()
    }
    Column(Modifier.fillMaxSize().testTag("room-search")) {
        OutlinedTextField(query,::updateQuery,Modifier.fillMaxWidth().padding(horizontal=SwissTokens.ContentInset,vertical=6.dp).focusRequester(requester).testTag("room-search-input"),
            placeholder={Text("歌名、歌手或专辑")},leadingIcon={Icon(Icons.Outlined.Search,null)},
            trailingIcon={if(query.isNotEmpty())IconButton({updateQuery("")}){Icon(Icons.Outlined.Close,"清空搜索")}},
            singleLine=true,shape=SwissTokens.SharpShape,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={keyboard?.hide()}),colors=OutlinedTextFieldDefaults.colors(focusedContainerColor=RoomColors.Paper,unfocusedContainerColor=RoomColors.Paper))
        MusicSearchTabs(category, ::selectCategory)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().imePadding(), state = listState,
            contentPadding = PaddingValues(horizontal = SwissTokens.ContentInset, vertical = 12.dp),
        ) {
            if (results != null && empty) {
                item("empty") {
                    val label = if (category == MusicSearchCategory.All) "结果" else category.title
                    Text("没有找到相关$label，试试其他关键词。", color = RoomColors.Muted, fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 8.dp))
                }
            }
            if (category != MusicSearchCategory.Songs && albums.isNotEmpty()) {
                if (category == MusicSearchCategory.All) item("album-heading") {
                    MusicSearchHeading(MusicSearchCategory.Albums, albums.size) { selectCategory(MusicSearchCategory.Albums) }
                }
                items(if (category == MusicSearchCategory.All) albums.take(SearchPreviewSize) else albums, key = { "album:${it.id}" }) { album ->
                    RoomSearchResultRow(album.title, album.artist, "room-search-album-${album.id}", {
                        keyboard?.hide()
                        onAlbum(album)
                    }) {
                        RoomCover(album.artwork, album.title, Modifier.size(60.dp))
                    }
                }
            }
            if (category != MusicSearchCategory.Albums && songs.isNotEmpty()) {
                if (category == MusicSearchCategory.All) item("song-heading") {
                    MusicSearchHeading(MusicSearchCategory.Songs, songs.size) { selectCategory(MusicSearchCategory.Songs) }
                }
                items(if (category == MusicSearchCategory.All) songs.take(SearchPreviewSize) else songs, key = { "song:${it.id}" }) { work ->
                    RoomWorkRow(work) {
                        keyboard?.hide()
                        onWork(work)
                    }
                }
            }
        }
    }
}

@Composable
private fun MusicSearchTabs(category: MusicSearchCategory, onSelect: (MusicSearchCategory) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = SwissTokens.ContentInset).selectableGroup()) {
        MusicSearchCategory.entries.forEach { tab ->
            val selected = tab == category
            Box(
                Modifier.weight(1f).height(48.dp).testTag("room-search-category-${tab.name.lowercase()}")
                    .selectable(selected, role = Role.Tab) { onSelect(tab) },
                contentAlignment = Alignment.Center,
            ) {
                Text(tab.title, fontSize = 15.sp, color = if (selected) RoomColors.Ink else RoomColors.Muted,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                HorizontalDivider(Modifier.align(Alignment.BottomCenter), thickness = if (selected) 2.dp else 0.5.dp,
                    color = if (selected) RoomColors.Red else RoomColors.Line)
            }
        }
    }
}

@Composable
private fun MusicSearchHeading(category: MusicSearchCategory, count: Int, onExpand: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text(category.title, fontSize = 20.sp, fontWeight = FontWeight.Medium, color = RoomColors.Ink)
        if (count > SearchPreviewSize) {
            SwissTextButton(onExpand, contentPadding = PaddingValues(start = 8.dp)) {
                Text("查看全部${category.title}", fontSize = 13.sp)
            }
        }
    }
}

@Composable internal fun RoomSong(work:MusicWork,releaseTitle:String,favorite:Boolean,onFavorite:()->Unit,onPlace:(String)->Unit,onBack:()->Unit={},onSearch:()->Unit={},onPerform:(()->Unit)?=null) {
    NativeWorkArchive(work,releaseTitle,favorite,onFavorite,onPlace,onBack,onSearch,onPerform)
}
