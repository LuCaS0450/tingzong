package cn.musicpilgrimage.app.ui.room

import cn.musicpilgrimage.app.ui.AppMotionDialog
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.musicpilgrimage.app.*
import cn.musicpilgrimage.app.data.*

@Composable internal fun RoomPlaceDetail(
    place:Place,entryScenes:Set<String>,vm:PlaceViewModel,session:SessionViewModel,
    favorite:Boolean,favoriteBusy:Boolean,onFavorite:()->Unit,onLogin:()->Unit,
    onForm:(String,String,ContentItem?)->Unit,onProfile:(String)->Unit,onAdd:()->Unit,
    catalog:MusicCatalogue,onMusicArchive:(MusicArchiveTarget)->Unit,
    onBack:()->Unit,onMap:()->Unit={},onOpenCamera:(String)->Unit={}
) {
    val owner by session.signedIn.collectAsStateWithLifecycle()
    val own by vm.ownItems.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val context=LocalContext.current
    val media=remember(context){SwissDetailMedia(context)}
    val photo=remember(place,media){media.archivePhoto(place)}
    val recreation=remember(place,entryScenes){place.scenes.firstOrNull{it.id in entryScenes&&it.canRecreate}
        ?:place.scenes.firstOrNull{it.canRecreate}}
    var sources by rememberSaveable(place.id){mutableStateOf(false)}
    var referenceReady by remember(recreation?.id){mutableStateOf(false)}
    val targets=remember(catalog,place.id){catalog.placeArchiveTargets(place.id)}
    val archivePlace=remember(place,photo,entryScenes,targets){media.placeArchive(place,photo,entryScenes,targets)}
    val placeTitle=remember(archivePlace,place){archivePlace.optString("name").ifBlank{place.name}}
    val listState=rememberLazyListState()
    val scrolled by remember(listState){derivedStateOf{listState.firstVisibleItemIndex>0||listState.firstVisibleItemScrollOffset>0}}
    val collapsed by remember(listState){derivedStateOf{listState.firstVisibleItemIndex>0||listState.firstVisibleItemScrollOffset>420}}
    Box(Modifier.fillMaxSize().background(RoomColors.Wall)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top+WindowInsetsSides.Horizontal+WindowInsetsSides.Bottom))
        .testTag("room-place-detail")) {
        Column(Modifier.fillMaxSize()) {
            RoomHeader(
                if(collapsed) placeTitle else "地点档案",
                onBack=onBack,
                onSpace={},
                showDivider=scrolled,
            )
            Box(Modifier.weight(1f)) {
                RoomPlaceCommunity(place,vm,session,onLogin,onForm,onProfile,listState=listState) {
                    val sample=remember(place.id){BundledRecreationSamples.forPlace(place.id)}
                    Column(verticalArrangement=Arrangement.spacedBy(20.dp)) {
                        NativePlaceArchive(place,archivePlace,photo,targets,favorite,favoriteBusy,
                            onFavorite,onAdd,onMap,onMusicArchive,{sources=true})
                        if(recreation!=null) {
                            Box(Modifier.fillMaxWidth().padding(horizontal=SwissTokens.ContentInset)) {
                                SwissOutlinedButton(
                                    onClick={onOpenCamera(recreation.id)},
                                    modifier=Modifier.fillMaxWidth().heightIn(min=46.dp).testTag("place-open-optical-camera"),
                                    shape=SwissTokens.SharpShape,
                                ) {
                                    Icon(Icons.Outlined.PhotoCamera,null,Modifier.size(17.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("打开复刻取景器",fontSize=13.5.sp)
                                }
                            }
                        }
                        if(sample!=null) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal=SwissTokens.ContentInset),
                                verticalArrangement=Arrangement.spacedBy(10.dp),
                            ) {
                                Text("双时空复刻对照",color=RoomColors.Muted,fontSize=12.sp,letterSpacing=0.8.sp)
                                BundledRecreationMonographCard(
                                    sample=sample,
                                    canOpenCamera=recreation!=null,
                                    onOpenCamera={recreation?.let{onOpenCamera(it.id)}},
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if(sources)AppMotionDialog({sources=false},properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)) {
        val sourcesList=rememberLazyListState()
        val sourcesScrolled by remember(sourcesList){derivedStateOf{sourcesList.firstVisibleItemIndex>0||sourcesList.firstVisibleItemScrollOffset>0}}
        RoomWall(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {Column {
            RoomHeader("资料来源",onBack={sources=false},onSpace={},showDivider=sourcesScrolled)
            LazyColumn(Modifier.fillMaxSize(),state=sourcesList,contentPadding=PaddingValues(SwissTokens.ContentInset),verticalArrangement=Arrangement.spacedBy(22.dp)) {
                item {
                    Text(PlaceEditorialCopy.name(context,place),fontSize=25.sp,lineHeight=34.sp,color=RoomColors.Ink)
                }
                if(photo!=null)item {
                    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text("地点照片",fontSize=18.sp,color=RoomColors.Ink)
                        Text("${photo.description} · ${photo.author}",fontSize=14.sp,color=RoomColors.Muted)
                        RoomSourceLink("查看原始照片",photo.source)
                        RoomSourceLink("${photo.license} · 已缩放与转码",photo.licenseUrl)
                    }
                }
                else item {
                    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text("地图示意",fontSize=18.sp,color=RoomColors.Ink)
                        val coordinateUrl=place.coordinateSource.substringBefore(' ').substringBefore('（')
                        if(coordinateUrl.startsWith("https://"))RoomSourceLink("查看参考位置依据",coordinateUrl)
                        if(archivePlace.has("locator")) {
                            RoomSourceLink("街区地图数据 · OpenStreetMap", "https://www.openstreetmap.org/copyright")
                            RoomSourceLink("矢量数据处理 · OpenMapTiles", "https://openmaptiles.org/about/")
                        } else RoomSourceLink("Natural Earth 地图轮廓", "https://www.naturalearthdata.com/about/terms-of-use/")
                    }
                }
                items(place.scenes.filter(Scene::publiclyVisible).distinctBy{listOf(it.artistId,it.work,it.kind,it.associationSourceUrl.ifBlank{it.sourceUrl})},key={it.id}){scene->Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color=RoomColors.Line)
                    Text("${scene.work} · ${scene.artistName}",fontSize=18.sp,lineHeight=27.sp,color=RoomColors.Ink)
                    Text(scene.archiveConnection().label,fontSize=12.sp,color=RoomColors.Muted)
                    scene.timestampSeconds?.let{Text("原作 ${it/60}:${(it%60).toString().padStart(2,'0')}",fontSize=12.sp,color=RoomColors.Muted)}
                    val credit=stripCreditUrls(scene.imageCredit.orEmpty(), trimMidDot = true)
                    if(credit.isNotBlank())Text(credit,fontSize=12.sp,lineHeight=20.sp,color=RoomColors.Muted)
                    if(scene.sourceUrl.startsWith("http"))RoomSourceLink("查看作品来源",scene.sourceUrl)
                    if(scene.canonicalWorkUrl.startsWith("http")&&scene.canonicalWorkUrl!=scene.sourceUrl)RoomSourceLink("查看原作版本",scene.canonicalWorkUrl)
                    if(scene.associationSourceUrl.startsWith("https://"))RoomSourceLink("查看地点关联依据",scene.associationSourceUrl)
                }}
                if(recreation!=null)item {
                    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("复刻原作参考",fontSize=16.sp,color=RoomColors.Ink)
                        RoomReference(recreation,recreation.work,Modifier.fillMaxWidth().aspectRatio(recreation.aspectRatio),onReady={referenceReady=it})
                        SwissOutlinedButton({sources=false;if(owner==null)onLogin()else onForm("recreation",recreation.id,own.find{it.kind=="recreation"&&it.sceneId==recreation.id})},
                            enabled=referenceReady&&!busy,modifier=Modifier.fillMaxWidth()){Text("复刻这个镜头")}
                    }
                }
                item{SwissTextButton({sources=false;if(owner==null)onLogin()else onForm("correction",place.id,null)}){Text("补充地点信息")}}
            }
        }}
    }
}
@Composable internal fun RoomSourceLink(title:String,url:String) {
    val context=LocalContext.current
    SwissTextButton({runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}.onFailure{Toast.makeText(context,"暂时无法打开链接",Toast.LENGTH_SHORT).show()}}){Icon(Icons.Outlined.OpenInNew,null,Modifier.size(15.dp));Spacer(Modifier.width(7.dp));Text(title)}
}

