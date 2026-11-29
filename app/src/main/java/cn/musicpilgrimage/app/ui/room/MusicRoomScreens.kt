package cn.musicpilgrimage.app.ui.room

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.musicpilgrimage.app.data.*
import cn.musicpilgrimage.app.ui.rememberDetailZoomSource
import coil.compose.AsyncImage
import kotlinx.coroutines.flow.first

@Composable internal fun RoomWorkRow(work:MusicWork,releaseTitle:String,onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().testTag("room-work-${work.id}").clickable(role=Role.Button,onClick=onClick).padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        RoomWorkCover(work,Modifier.size(64.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(work.title,color=RoomColors.Ink,fontSize=17.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(work.artist,color=RoomColors.Muted,fontSize=13.sp,maxLines=1)
            Text(releaseTitle,color=RoomColors.Muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        Icon(Icons.Outlined.ChevronRight,null,tint=RoomColors.Ink)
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
@Composable internal fun RoomSearch(catalog:MusicCatalogue,initialQuery:String="",onWork:(MusicWork)->Unit) {
    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    val requester=remember { FocusRequester() }
    val keyboard=LocalSoftwareKeyboardController.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.currentStateFlow.first{it.isAtLeast(Lifecycle.State.RESUMED)}
        requester.requestFocus()
    }
    val hits=remember(catalog,query){catalog.search(query)}
    Column(Modifier.fillMaxSize().testTag("room-search")) {
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth().padding(horizontal=SwissTokens.ContentInset,vertical=6.dp).focusRequester(requester).testTag("room-search-input"),
            placeholder={Text("歌名、歌手或专辑")},leadingIcon={Icon(Icons.Outlined.Search,null)},
            trailingIcon={if(query.isNotEmpty())IconButton({query=""}){Icon(Icons.Outlined.Close,"清空搜索")}},
            singleLine=true,shape=SwissTokens.SharpShape,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={keyboard?.hide()}),colors=OutlinedTextFieldDefaults.colors(focusedContainerColor=RoomColors.Paper,unfocusedContainerColor=RoomColors.Paper))
        LazyColumn(Modifier.fillMaxSize().imePadding(),state=rememberLazyListState(),contentPadding=PaddingValues(horizontal=SwissTokens.ContentInset,vertical=20.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(query.isNotBlank())item {
                Column {
                    Text("歌曲",fontSize=20.sp,fontWeight=FontWeight.Medium,color=RoomColors.Ink)
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(thickness=0.5.dp,color=RoomColors.Line)
                    Spacer(Modifier.height(6.dp))
                }
            }
            if(query.isNotBlank()&&hits.isEmpty()) item { Text("没有找到相关歌曲，试试其他关键词。",color=RoomColors.Muted,fontSize=14.sp) }
            items(hits,key={it.id}) { work ->
                RoomWorkRow(work,catalog.releases.find{it.id==work.releaseId}?.title.orEmpty()) {keyboard?.hide();onWork(work)}
            }
        }
    }
}

@Composable internal fun RoomSong(work:MusicWork,releaseTitle:String,favorite:Boolean,onFavorite:()->Unit,onPlace:(String)->Unit,onBack:()->Unit={},onSearch:()->Unit={},onPerform:(()->Unit)?=null) {
    NativeWorkArchive(work,releaseTitle,favorite,onFavorite,onPlace,onBack,onSearch,onPerform)
}
