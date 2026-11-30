package cn.musicpilgrimage.app

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.musicpilgrimage.app.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

open class FeatureViewModel(app:Application):AndroidViewModel(app) {
 val services=(app as PilgrimageApplication).services
 val repositories=services.repositories
 val busy=MutableStateFlow(false)
 val error=MutableStateFlow<String?>(null)
 val notice=MutableStateFlow<String?>(null)
 protected fun work(block:suspend ()->Unit):Job = viewModelScope.launch {
  if(busy.value) return@launch
  val owner=services.userId.value
  busy.value=true;error.value=null
  try { block() } catch(e:CancellationException) { throw e }
  catch(e:Exception) { if(services.userId.value==owner)error.value=friendlyError(e) }
  finally { busy.value=false }
 }
 fun clearError() { error.value=null }
 fun mutation(action:String,p:JSONObject=JSONObject(),done:()->Unit={}) = work { repositories.content.save(action,p);done() }
 companion object {
  fun friendlyError(e: Exception): String {
   if (e is UserActionException) return e.message ?: "操作未完成，请再试一次"
   if (BuildConfig.DEBUG) android.util.Log.w("PilgrimageAction", "Action failed", e)
   val message = e.message.orEmpty()
   return when {
    e is ApiException -> when {
     e.code == 401 -> "登录已失效，请重新登录"
     e.code == 429 -> "操作太频繁，请稍后再试"
     e.reason == "duplicate_content" -> "这条内容已经发布，可在记录里编辑"
     e.reason == "image_limit" -> "照片数量已达上限，请先删除不需要的照片"
     e.reason == "storage_limit" -> "照片空间已用完，请先删除不需要的照片"
     e.reason == "media_retry" -> "照片还没保存，请再试一次"
     e.reason == "account_disabled" -> "这个账号暂时无法使用"
     e.reason == "content_hidden" -> "这条内容已隐藏"
     e.reason == "deletion_retry" -> "注销还没完成，请稍后再试"
     else -> "操作未完成，请稍后再试"
    }
    e is java.io.IOException -> "网络连接不稳，请稍后再试"
    message.contains("Email not confirmed", true) -> "邮箱尚未验证，请打开验证邮件后登录"
    message.contains("Invalid login credentials", true) -> "邮箱或密码不正确"
    message.contains("rate limit", true) -> "操作太频繁，请稍后再试"
    else -> "操作未完成，请再试一次"
   }
  }
 }
}

class SessionViewModel(app:Application):FeatureViewModel(app) {
 val profile=MutableStateFlow<JSONObject?>(null)
 val signedIn=services.userId
 val recovery=services.recovery
 val openAuth=MutableStateFlow(false)
 init { viewModelScope.launch {
  combine(services.userId,services.changed) { id,_ -> id }.collectLatest { id ->
   if(profile.value?.optString("id")!=id){profile.value=null;error.value=null;notice.value=null}
   if(id!=null) try { val result=repositories.auth.self();if(services.userId.value==id) profile.value=result }
   catch(e:CancellationException){throw e} catch(e:Exception){error.value=friendlyError(e)}
  }
 } }
 fun authenticate(email:String,password:String,register:Boolean) = work {
  if(register) { repositories.auth.signUp(email,password);notice.value="验证邮件已发送，请在本手机打开邮件中的链接，再返回登录" }
  else repositories.auth.signIn(email,password)
 }
 fun reloadProfile()=work {
  val owner=services.userId.value ?: return@work
  val refreshed=repositories.auth.self()
  if(services.userId.value==owner)profile.value=refreshed
 }
 fun resend(email:String) = work { repositories.auth.resend(email);notice.value="已请求重发验证邮件，请同时检查垃圾邮件" }
 fun reset(email:String) = work { repositories.auth.reset(email);notice.value="如果邮箱已注册，你将收到重置密码邮件" }
 fun password(value:String,done:()->Unit) = work { repositories.auth.password(value);done() }
 fun updateProfile(value:JSONObject,done:()->Unit)=work {
  val expected=services.userId.value ?: return@work
  repositories.content.save("profile_update",value)
  val refreshed=repositories.auth.self()
  if(services.userId.value==expected){profile.value=refreshed;done()}
 }
 fun callback(uri:Uri) = work { openAuth.value=true;repositories.auth.callback(uri);notice.value="邮箱验证已完成" }
 fun signOut(done:()->Unit) = work { repositories.auth.signOut();profile.value=null;done() }
 fun deleteAccount(done:()->Unit) = work {
  val owner=services.userId.value ?: return@work
  repositories.auth.delete(owner)
  services.library.clearAccount(owner)
  services.drafts.clearOwner(owner)
  repositories.auth.signOut();profile.value=null;done()
 }
}

class PlaceViewModel(app:Application):FeatureViewModel(app) {
 val items=MutableStateFlow<List<ContentItem>>(emptyList())
 val ownItems=MutableStateFlow<List<ContentItem>>(emptyList())
 val loaded=MutableStateFlow(false)
 private var locationId=""
 init { viewModelScope.launch { services.userId.drop(1).collect { items.value=emptyList();ownItems.value=emptyList();loaded.value=false;error.value=null } } }
 fun load(id:String,more:Boolean=false)=work {
  if(locationId!=id) {items.value=emptyList();ownItems.value=emptyList();loaded.value=false};locationId=id
  val owner=services.userId.value
  if(owner==null){loaded.value=true;return@work}
  val (next, own) = coroutineScope {
   val listJob = async { repositories.content.list(location=id,offset=if(more)items.value.size else 0) }
   val ownJob = if(more) null else async { repositories.content.list(location=id,mine=true) }
   listJob.await() to (ownJob?.await() ?: ownItems.value)
  }
  if(owner==services.userId.value) {items.value=(if(more)items.value else emptyList())+next;ownItems.value=own;loaded.value=true}
 }
}

internal data class PersonalRecordLoad(
 val owner:String,val kind:String,val page:PersonalRecordPage?,val loading:Boolean,val error:String?=null,
)

class PersonalViewModel(app:Application):FeatureViewModel(app) {
 private var contentKind=""
 private var profileId=""
 val items=MutableStateFlow<List<ContentItem>>(emptyList())
 val submissions=MutableStateFlow<List<JSONObject>>(emptyList())
 val publicProfile=MutableStateFlow<JSONObject?>(null)
 internal val records=MutableStateFlow<PersonalRecordLoad?>(null)
 private var recordJob:Job?=null
 init { viewModelScope.launch { services.userId.drop(1).collect { recordJob?.cancel();recordJob=null;records.value=null;items.value=emptyList();submissions.value=emptyList();publicProfile.value=null;error.value=null } } }
 fun load(kind:String,more:Boolean=false)=work {
  if(contentKind!=kind){items.value=emptyList();contentKind=kind}
  val owner=services.userId.value ?: return@work
  val rows=repositories.content.list(kind=kind,mine=true,offset=if(more)items.value.size else 0)
  if(owner==services.userId.value)items.value=(if(more)items.value else emptyList())+rows
 }
 internal fun cachedRecords(owner:String,kind:String)=repositories.content.personalHistory.cached(owner,kind)
 internal fun refreshRecords(kind:String,force:Boolean=false,more:Boolean=false) {
  val owner=services.userId.value ?: return
  if(more&&recordJob?.isActive==true)return
  recordJob?.cancel()
  val start=PersonalRecordLoad(owner,kind,cachedRecords(owner,kind),loading=true)
  records.value=start
  recordJob=viewModelScope.launch {
   try {
    val page=repositories.content.personalHistory.load(owner,kind,force,more)
    if(services.userId.value==owner)records.value=start.copy(page=page?:cachedRecords(owner,kind),loading=false)
   } catch(e:CancellationException){throw e}
   catch(e:Exception){
    if(services.userId.value==owner)records.value=start.copy(loading=false,error=friendlyError(e))
   }
  }
 }
 fun submissions()=work { submissions.value=emptyList();submissions.value=repositories.content.submissions() }
 fun profile(id:String)=work {
  val owner=services.userId.value
  if(profileId!=id){publicProfile.value=null;profileId=id}
  val next=repositories.content.profile(id)
  if(owner==services.userId.value&&profileId==id)publicProfile.value=next
 }
}

class AdminViewModel(app:Application):FeatureViewModel(app) {
 val data=MutableStateFlow<JSONObject?>(null)
 init { viewModelScope.launch { services.userId.drop(1).collect { data.value=null;error.value=null } } }
 fun load()=work { data.value=null;data.value=repositories.admin.load() }
 fun act(action:String,p:JSONObject)=work {repositories.admin.perform(action,p);data.value=repositories.admin.load()}
}
