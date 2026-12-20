package cn.musicpilgrimage.app.ui.room

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import cn.musicpilgrimage.app.data.AppServices
import cn.musicpilgrimage.app.data.Catalog
import cn.musicpilgrimage.app.data.ContentItem
import cn.musicpilgrimage.app.ui.InPlacePhotoViewerStandalone
import cn.musicpilgrimage.app.ui.LocalPhotoViewerCoordinator
import cn.musicpilgrimage.app.ui.PhotoViewerRequest
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest

internal fun roomPrivatePhotoRequest(
    context: android.content.Context,
    id: String,
    owner: String?,
    services: AppServices,
    maxDimension: Int? = null,
): ImageRequest {
    val cacheKey = "user-media:${owner.orEmpty()}:$id"
    return ImageRequest.Builder(context)
        .data(services.mediaUrl(id))
        .addHeader("Authorization", "Bearer ${services.token().orEmpty()}")
        .addHeader("apikey", cn.musicpilgrimage.app.BuildConfig.SUPABASE_ANON_KEY)
        .memoryCacheKey(cacheKey)
        .diskCacheKey(cacheKey)
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.ENABLED)
        .crossfade(false)
        .apply {
            if (maxDimension != null) size(maxDimension, maxDimension)
            else size(coil.size.Size.ORIGINAL)
        }
        .build()
}

@Composable internal fun roomPrivatePhotoModel(id: String?, services: AppServices, maxDimension: Int? = null): ImageRequest? {
    val context = LocalContext.current
    val owner by services.userId.collectAsState()
    // media_id is an immutable UUID; never key on services.changed or every unrelated
    // state update will cancel and re-download all visible photos.
    return remember(id, owner, maxDimension) {
        id?.let { roomPrivatePhotoRequest(context, it, owner, services, maxDimension) }
    }
}

/** Proactively warms both the user's recreation photo and the original reference into Coil cache. */
internal fun prefetchRecreationMedia(
    context: android.content.Context,
    items: List<ContentItem>,
    catalog: Catalog,
    owner: String?,
    services: AppServices,
) {
    val loader = context.imageLoader
    val memoryCache = loader.memoryCache
    items.asSequence()
        .filter { it.kind == "recreation" || it.mediaId != null }
        .take(12)
        .forEach { item ->
            item.mediaId?.takeIf { it.isNotBlank() }?.let { mediaId ->
                val key = coil.memory.MemoryCache.Key("user-media:${owner.orEmpty()}:$mediaId")
                if (memoryCache?.get(key) == null) {
                    loader.enqueue(roomPrivatePhotoRequest(context, mediaId, owner, services, maxDimension = 1280))
                }
            }
            if (item.kind == "recreation" && item.sceneId.isNotBlank()) {
                val scene = catalog.places.firstNotNullOfOrNull { p -> p.scenes.firstOrNull { it.id == item.sceneId } }
                val refModel = scene?.let { BundledCovers.model(context, "reference-${it.id}", it.imageUrl) }
                if (refModel != null) {
                    loader.enqueue(
                        ImageRequest.Builder(context)
                            .data(refModel)
                            .memoryCachePolicy(CachePolicy.ENABLED)
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .size(1280, 1280)
                            .build()
                    )
                }
            }
        }
}

@Composable internal fun RoomCommunityAvatar(name:String,modifier:Modifier=Modifier) {
    Box(modifier.size(38.dp).clip(CircleShape).background(RoomColors.Navy.copy(alpha=.10f)),contentAlignment=Alignment.Center) {
        Text(name.take(1).ifBlank{"听"},color=RoomColors.Navy,fontSize=16.sp)
    }
}

/** Both the reading image and its viewer preserve the decoded source's full ratio. */
@Composable internal fun RoomCommunityPhoto(model:Any?,description:String,modifier:Modifier=Modifier,maxWidth:Dp=600.dp,tag:String="") {
    var ratio by remember(model){mutableFloatStateOf(1f)}
    var failed by remember(model){mutableStateOf(false)}
    var loaded by remember(model){mutableStateOf(false)}
    var viewing by remember(model){mutableStateOf(false)}
    var retry by remember(model){mutableIntStateOf(0)}
    val context=LocalContext.current
    BoxWithConstraints(modifier.fillMaxWidth(),contentAlignment=Alignment.TopCenter) {
        val available=minOf(this.maxWidth,maxWidth)
        val width=minOf(available,420.dp*ratio)
        val height=width/ratio
        Box(Modifier.width(width).height(height).clip(androidx.compose.ui.graphics.RectangleShape).background(RoomColors.Wall)
            .testTag(tag).clickable(enabled=model!=null&&loaded,onClickLabel="查看大图：$description"){viewing=true},contentAlignment=Alignment.Center) {
            if(model!=null)key(model,retry){AsyncImage(
                remember(model,retry){if(model is ImageRequest)model.newBuilder().build()else ImageRequest.Builder(context).data(model).size(coil.size.Size.ORIGINAL).build()},
                description,Modifier.fillMaxSize(),contentScale=ContentScale.Fit,
                onSuccess={result->val image=result.result.drawable;if(image.intrinsicWidth>0&&image.intrinsicHeight>0)ratio=image.intrinsicWidth.toFloat()/image.intrinsicHeight;loaded=true;failed=false},
                onError={failed=true;loaded=false})}
            if(!loaded)Column(Modifier.padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Text(if(model==null)"暂无照片"else if(failed)"照片暂时无法加载"else "正在载入照片…",color=RoomColors.Muted,fontSize=12.sp)
                if(failed)SwissTextButton({failed=false;retry++}){Text("重试")}
            }
        }
    }
    // The native dialog restores window focus; an explicit request would scroll a partly visible photo.
    if(viewing)RoomCommunityPhotoViewer(model,description){viewing=false}
}

@Composable internal fun RoomCommunityPhotoViewer(
    model:Any?,
    description:String,
    credit:String?=null,
    sourceBoundsInRoot:Rect?=null,
    sourceAspectRatio:Float?=null,
    sourceIsCroppedCover:Boolean=true,
    sourceId:String?=null,
    restoreSource:(suspend ()->Unit)?=null,
    onSources:(()->Unit)?=null,
    showOriginalLoadStatus:Boolean=false,
    onClosed:()->Unit
) {
    val portal=LocalPhotoViewerCoordinator.current
    val configuration=LocalConfiguration.current
    val close by rememberUpdatedState(onClosed)
    val sources by rememberUpdatedState(onSources)
    val request=remember(model,description,credit,sourceBoundsInRoot,sourceAspectRatio,sourceIsCroppedCover,sourceId,restoreSource,showOriginalLoadStatus) {
        PhotoViewerRequest(
            id=sourceId?:model?.toString().orEmpty(),
            model=model,
            description=description,
            credit=credit,
            sourceBoundsInRoot=sourceBoundsInRoot,
            sourceAspectRatio=sourceAspectRatio,
            sourceIsCroppedCover=sourceIsCroppedCover,
            sourceOrientation=configuration.orientation,
            restoreSource=restoreSource,
            onSources=sources,
            showOriginalLoadStatus=showOriginalLoadStatus,
            onClosed=close,
        )
    }
    if(portal!=null) {
        LaunchedEffect(request) { portal.open(request) }
        DisposableEffect(portal, request) { onDispose { portal.clearIfMatches(request) } }
    } else {
        InPlacePhotoViewerStandalone(request)
    }
}
