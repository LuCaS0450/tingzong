package cn.musicpilgrimage.app.data
import android.content.Context
import android.net.Uri
import android.util.Base64
import cn.musicpilgrimage.app.BuildConfig
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.FlowType
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.providers.builtin.OTP
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val PublicGuestActions = setOf("catalog", "search", "config")
private const val CatalogCacheFreshMs = 10L * 60L * 1000L

class ApiException(val code:Int,message:String,val reason:String="unknown"):IOException(message)
class AppServices(context:Context) {
 private val app=context.applicationContext
 val secure=SecureSettings(app)
 val drafts=DraftStore(app)
 val photos=PhotoFiles(app)
 val location=DeviceLocation(app)
 internal val appUpdate by lazy { cn.musicpilgrimage.app.update.AppUpdateController(app) }
 val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
 // The SDK updates its current session after metadata saves; serialize this with login/logout.
 private val authMutation=Mutex()
 private val catalogLock=Mutex()
 val changed=MutableStateFlow(0)
 val recovery=MutableStateFlow(false)
 private val bundledMediaFuture = FutureTask { BundledCatalogMedia(app) }
 private val bundledCorrectionsFuture = FutureTask { BundledCatalogCorrections(app) }
 private val bundledBundleFuture = FutureTask {
  val media = bundledMediaFuture.apply { run() }.get()
  val corrections = bundledCorrectionsFuture.apply { run() }.get()
  val raw = app.assets.open("catalog.json").use { catalogFromStream(it) }
  val resolved = media.apply(corrections.apply(raw))
  resolved to MusicCatalogue.from(resolved)
 }
 private val catalogBacking = MutableStateFlow(Catalog(emptyList(), emptyList()))
 private val musicCatalogueBacking = MutableStateFlow(MusicCatalogue(emptyList(), emptyList()))
 val catalogReady = MutableStateFlow(false)
 @Volatile private var bundledCatalogCache: Catalog? = null
 private fun ensureBundledLoaded(): Catalog {
  bundledCatalogCache?.let { return it }
  bundledBundleFuture.run()
  val (resolved, music) = bundledBundleFuture.get()
  bundledCatalogCache = resolved
  if (!catalogReady.value) {
   catalogBacking.value = resolved
   musicCatalogueBacking.value = music
   catalogReady.value = true
  }
  return resolved
 }
 /**
  * Reactive StateFlow whose [value] stays synchronous-safe for legacy test callers
  * while normal startup observes [catalogReady] so the main thread never blocks on JSON parsing.
  */
 val catalog: StateFlow<Catalog> = object : StateFlow<Catalog> by catalogBacking {
  override val value: Catalog
   get() = if (catalogReady.value) catalogBacking.value else ensureBundledLoaded()
 }
 val musicCatalogue: StateFlow<MusicCatalogue> = object : StateFlow<MusicCatalogue> by musicCatalogueBacking {
  override val value: MusicCatalogue
   get() {
    if (!catalogReady.value) ensureBundledLoaded()
    return musicCatalogueBacking.value
   }
 }
 val cloudCatalog=MutableStateFlow(false)
 val client=if(BuildConfig.SUPABASE_URL.isNotBlank() && BuildConfig.SUPABASE_ANON_KEY.isNotBlank()) createSupabaseClient(BuildConfig.SUPABASE_URL,BuildConfig.SUPABASE_ANON_KEY) {
  install(Auth) {
   sessionManager=secure;codeVerifierCache=secure;flowType=FlowType.PKCE
   scheme="musicpilgrimage";host="auth";defaultRedirectUrl="musicpilgrimage://auth/callback"
  }
 } else null
 // Android Auth temporarily enters Initializing while the system camera/picker is open.
 // Keep the last confirmed owner then; explicit sign-out and refresh failure still clear it.
 val userId:StateFlow<String?> = client?.auth?.sessionStatus?.scan(null as String?) { previous,status ->
  when(status) {
   is SessionStatus.Authenticated -> status.session.user?.id
   SessionStatus.Initializing -> previous
   is SessionStatus.NotAuthenticated,is SessionStatus.RefreshFailure -> null
  }
 }?.distinctUntilChanged()
  ?.stateIn(scope,SharingStarted.Eagerly,null) ?: MutableStateFlow(null)
 val authReady=MutableStateFlow(client==null)
 val startupReady: StateFlow<Boolean> by lazy {
  combine(authReady, catalogReady) { auth, cat -> auth && cat }
   .stateIn(scope, SharingStarted.Eagerly, authReady.value && catalogReady.value)
 }
 init {
  scope.launch(Dispatchers.Default) {
   bundledBundleFuture.run()
   val (resolved, music) = bundledBundleFuture.get()
   bundledCatalogCache = resolved
   catalogLock.withLock {
    if (!cloudCatalog.value) {
     catalogBacking.value = resolved
     musicCatalogueBacking.value = music
    }
    catalogReady.value = true
   }
  }
  scope.launch{try{ready();val id=client?.auth?.currentUserOrNull()?.id;withTimeoutOrNull(5000){userId.first{it==id}}}catch(e:CancellationException){throw e}catch(_:Exception){}finally{authReady.value=true}}
 }
 private val http=AppHttp.shared.newBuilder()
  .connectTimeout(15,TimeUnit.SECONDS).readTimeout(30,TimeUnit.SECONDS).callTimeout(45,TimeUnit.SECONDS)
  .eventListenerFactory { call -> call.request().tag(ContentDeletionAttempt::class.java) ?: EventListener.NONE }
  .build()
 val endpoint=BuildConfig.SUPABASE_URL.trimEnd('/')+"/functions/v1/pilgrimage-v2"
 val repositories=Repositories(this)
 internal val library by lazy{PersonalLibrarySync(app,this)}
 suspend fun ready() { client?.auth?.awaitInitialization() }
 fun token():String? = client?.auth?.currentAccessTokenOrNull()
 suspend fun call(action:String,payload:JSONObject=JSONObject(),expectedOwner:String?=userId.value):Any {
  return if (action == "delete_content") {
   retryUnsentContentDeletion { attempt -> callOnce(action, payload, expectedOwner, attempt) }
  } else {
   callOnce(action, payload, expectedOwner)
  }
 }
 private suspend fun executeRequest(request: Request): Response {
  val call = http.newCall(request)
  return suspendCancellableCoroutine { continuation ->
   continuation.invokeOnCancellation { call.cancel() }
   call.enqueue(object : Callback {
    override fun onFailure(call: Call, e: IOException) { if (continuation.isActive) continuation.resumeWithException(e) }
    override fun onResponse(call: Call, response: Response) { continuation.resume(response) { _, value, _ -> value.close() } }
   })
  }
 }
 private suspend fun callOnce(
  action: String,
  payload: JSONObject,
  expectedOwner: String?,
  deletion: ContentDeletionAttempt? = null,
 ): Any = withContext(Dispatchers.IO) {
  val supabase = client ?: throw UserActionException("尚未配置在线服务，仍可浏览官方目录")
  val isPublicGuest = action in PublicGuestActions
  val requestToken = if (isPublicGuest) {
   null
  } else {
   supabase.auth.awaitInitialization()
   requireUserAction(userId.value==expectedOwner) { "账号已切换，请重新打开页面" }
   val session=supabase.auth.currentSessionOrNull()
   AuthRequestScope(session?.user?.id,session?.accessToken).authorization(expectedOwner,userId.value)
  }
  val libraryRpc=when(action){"library_state"->"personal_library_state";"library_sync"->"personal_library_sync";else->null}
  if(libraryRpc!=null)requireUserAction(expectedOwner!=null&&requestToken!=null){"请先登录后同步"}
  val requestBody=if(libraryRpc=="personal_library_state")JSONObject()
   else if(libraryRpc=="personal_library_sync")JSONObject().put("p_kind",payload.getString("kind")).put("p_expected_revision",payload.getLong("expected_revision")).put("p_data",payload.getJSONObject("data")).put("p_client_id",payload.getString("client_id"))
   else JSONObject().put("action",action).put("payload",payload)
  val requestUrl=libraryRpc?.let{BuildConfig.SUPABASE_URL.trimEnd('/')+"/rest/v1/rpc/"+it}?:endpoint
  val jsonBody = requestBody.toString().toRequestBody("application/json".toMediaType())
  val request=Request.Builder().url(requestUrl).header("apikey",BuildConfig.SUPABASE_ANON_KEY)
   .post(if (deletion == null) jsonBody else jsonBody.asOneShotDeletion())
  deletion?.let { request.tag(ContentDeletionAttempt::class.java, it) }
  requestToken?.let { request.header("Authorization","Bearer "+it) }
  val response=executeRequest(request.build())
  response.use {
    val body=runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrElse { throw ApiException(response.code,"在线服务暂不可用") }
    if(!isPublicGuest) requireUserAction(userId.value==expectedOwner) { "账号已切换，请重新打开页面" }
    if(!response.isSuccessful) {
     if(libraryRpc!=null) {
      val pgCode = body.optString("code", "unknown")
      val pgMessage = body.optString("message", "同步尚未完成，本机更改已保留。")
      val mappedCode = when {
       pgCode == "PGRST202" -> 503
       pgCode == "P0001" && pgMessage.contains("操作太频繁") -> 429
       pgCode == "P0001" && pgMessage.contains("维护中") -> 503
       else -> response.code
      }
      throw ApiException(mappedCode, if (pgCode == "P0001") pgMessage else "同步服务暂不可用，本机更改已保留。", pgCode)
     }
     throw ApiException(response.code,body.optString("error",if(response.code==404) "V2 服务尚未上线，官方目录仍可浏览" else "请求失败，请重试"),body.optString("code","unknown"))
    }
    if(libraryRpc!=null)body else body.get("data")
  }
 }
 suspend fun mutate(action:String,payload:JSONObject=JSONObject(),expectedOwner:String?=userId.value):Any {
  val result=call(action,payload,expectedOwner);changed.update { it+1 };return result
 }
 suspend fun refreshCatalog(force: Boolean = true) = withContext(Dispatchers.IO) {
  requireUserAction(client!=null) { "尚未配置在线服务，仍可浏览官方目录" }
  catalogLock.withLock {
   val cachePrefs = app.getSharedPreferences("catalog-http-cache", Context.MODE_PRIVATE)
   val cacheFile = File(app.cacheDir, "cloud-catalog-v1.json")
   val cachedEtag = cachePrefs.getString("etag", null)
   val cachedAt = cachePrefs.getLong("fetched_at", 0L)
   val now = System.currentTimeMillis()
   if (!force && (now - cachedAt) in 0L..CatalogCacheFreshMs) {
    if (cloudCatalog.value) return@withLock
    if (cacheFile.isFile) {
     val applied = runCatching {
      val bundled = ensureBundledLoaded()
      val raw = cacheFile.inputStream().use { catalogFromStream(it, wrappedInData = true) }
      val refreshed = bundledMediaFuture.get().apply(bundledCorrectionsFuture.get().apply(raw, fromCloud = true)).inBundledOrder(bundled)
      val music = MusicCatalogue.from(refreshed)
      catalogBacking.value = refreshed
      musicCatalogueBacking.value = music
      cloudCatalog.value = true
      catalogReady.value = true
     }.isSuccess
     if (applied) return@withLock
    }
   }
   val jsonBody = JSONObject().put("action", "catalog").put("payload", JSONObject()).toString()
    .toRequestBody("application/json".toMediaType())
   val requestBuilder = Request.Builder().url(endpoint)
    .header("apikey", BuildConfig.SUPABASE_ANON_KEY)
    .post(jsonBody)
   if (!cachedEtag.isNullOrBlank() && cacheFile.isFile) {
    requestBuilder.header("If-None-Match", cachedEtag)
   }
   val response = executeRequest(requestBuilder.build())
   response.use { res ->
    if (res.code == 304 && cacheFile.isFile) {
     val bundled = ensureBundledLoaded()
     if (!cloudCatalog.value) {
      val raw = cacheFile.inputStream().use { catalogFromStream(it, wrappedInData = true) }
      val refreshed = bundledMediaFuture.get().apply(bundledCorrectionsFuture.get().apply(raw, fromCloud = true)).inBundledOrder(bundled)
      val music = MusicCatalogue.from(refreshed)
      catalogBacking.value = refreshed
      musicCatalogueBacking.value = music
      cloudCatalog.value = true
      catalogReady.value = true
     }
     cachePrefs.edit().putLong("fetched_at", System.currentTimeMillis()).apply()
     return@withLock
    }
    if (!res.isSuccessful) {
     val body = runCatching { JSONObject(res.body?.string().orEmpty()) }.getOrNull()
     throw ApiException(res.code, body?.optString("error", if (res.code == 404) "V2 服务尚未上线，官方目录仍可浏览" else "请求失败，请重试") ?: "在线服务暂不可用", body?.optString("code", "unknown") ?: "unknown")
    }
    val payloadBytes = res.body?.bytes() ?: throw ApiException(res.code, "在线服务暂不可用")
    val etag = res.header("ETag")
    val refreshedPair = withContext(Dispatchers.Default) {
     val bundled = ensureBundledLoaded()
     val raw = catalogFromStream(payloadBytes.inputStream(), wrappedInData = true)
     val refreshed = bundledMediaFuture.get().apply(bundledCorrectionsFuture.get().apply(raw, fromCloud = true)).inBundledOrder(bundled)
     refreshed to MusicCatalogue.from(refreshed)
    }
    catalogBacking.value = refreshedPair.first
    musicCatalogueBacking.value = refreshedPair.second
    cloudCatalog.value = true
    catalogReady.value = true
    runCatching {
     val tmp = File(app.cacheDir, "cloud-catalog-v1.json.tmp")
     tmp.writeBytes(payloadBytes)
     if (!tmp.renameTo(cacheFile)) { tmp.copyTo(cacheFile, overwrite = true); tmp.delete() }
     cachePrefs.edit().putString("etag", etag).putLong("fetched_at", System.currentTimeMillis()).apply()
    }
   }
  }
 }
 suspend fun signIn(email:String,password:String) {
  authMutation.withLock {
  requireUserAction(email.contains('@')) { "请输入正确的邮箱" };requireUserAction(password.length>=10) { "密码至少10位" }
  (client ?: throw UserActionException("在线服务尚未配置")).auth.signInWith(Email) { this.email=email.trim();this.password=password };changed.update { it+1 }
  }
 }
 suspend fun sendEmailCode(email:String,register:Boolean) {
  authMutation.withLock {
  requireUserAction(EmailOtpController.validEmail(email)){"请输入完整邮箱"}
  val auth=(client ?: throw UserActionException("在线服务尚未配置")).auth
  if(register) {
   val cfg=call("config") as JSONObject
   if(!cfg.optBoolean("registration_enabled"))throw EmailOtpFailure(OtpFailureKind.REGISTRATION_CLOSED,"暂未开放注册，已有账号可以返回登录")
  }
  try {auth.signInWith(OTP,redirectUrl="musicpilgrimage://auth/callback") {this.email=EmailOtpController.normalized(email);createUser=register}}
  catch(e:AuthRestException){
   if(!register&&e.error=="otp_disabled")throw EmailOtpFailure(OtpFailureKind.REGISTRATION_REQUIRED,"该邮箱未注册，请先注册")
   throw emailOtpError(e,false)
  }
  }
 }
 suspend fun verifyEmailCode(email:String,code:String) {
  authMutation.withLock {
  requireUserAction(EmailOtpController.validEmail(email)&&EmailOtpController.validCode(code)){"请输入邮箱和完整验证码"}
  val auth=(client ?: throw UserActionException("在线服务尚未配置")).auth
  try {auth.verifyEmailOtp(type=OtpType.Email.EMAIL,email=EmailOtpController.normalized(email),token=code)}
  catch(e:AuthRestException){throw emailOtpError(e,true)}
  changed.update{it+1}
  withTimeoutOrNull(5000){userId.first{it!=null}}
   ?: throw EmailOtpFailure(OtpFailureKind.SEND,"登录状态同步超时，请重试")
  }
 }
 private fun emailOtpError(e:AuthRestException,verifying:Boolean):EmailOtpFailure=when(e.error) {
  "otp_expired","invalid_credentials"->EmailOtpFailure(if(verifying)OtpFailureKind.CODE else OtpFailureKind.SEND,if(verifying)"验证码不正确或已失效，请重新获取" else "暂时无法发送，请确认邮箱后重试")
  "over_request_rate_limit","over_email_send_rate_limit","over_sms_send_rate_limit"->EmailOtpFailure(OtpFailureKind.RATE_LIMIT,"获取过于频繁，请稍后重试")
  "signup_disabled"->EmailOtpFailure(OtpFailureKind.REGISTRATION_CLOSED,"暂未开放注册，已有账号可以返回登录")
  "email_address_not_authorized"->EmailOtpFailure(OtpFailureKind.SEND,"此邮箱暂时无法接收验证码，请稍后重试")
  else->EmailOtpFailure(OtpFailureKind.SEND,if(verifying)"暂时无法验证，请稍后重试" else "暂时无法发送验证码，请稍后重试")
 }
 fun accountEmail(owner:String?=userId.value)=client?.auth?.currentUserOrNull()?.takeIf{it.id==owner}?.email.orEmpty()
 fun accountAvatar(owner:String?=userId.value)=(client?.auth?.currentUserOrNull()?.takeIf{it.id==owner}?.userMetadata?.get("music_space_avatar") as? JsonPrimitive)?.contentOrNull
 suspend fun updateAccountAvatar(value:String?,owner:String) {
  authMutation.withLock {
  requireUserAction(userId.value==owner&&client?.auth?.currentUserOrNull()?.id==owner){"账号已切换，请重新打开页面"}
  requireUserAction(value==null || value.startsWith("data:image/jpeg;base64,")&&value.length<=32_000){"头像无法保存，请重新选择"}
  requireNotNull(client).auth.updateUser {data=buildJsonObject{put("music_space_avatar",value?.let(::JsonPrimitive)?:JsonNull)}}
  requireUserAction(userId.value==owner&&client.auth.currentUserOrNull()?.id==owner){"账号已切换，请重新打开页面"}
  }
 }
 suspend fun signUp(email:String,password:String) {
  authMutation.withLock {
  val cfg=call("config") as JSONObject
  requireUserAction(cfg.optBoolean("registration_enabled")) { "新用户注册暂时关闭" }
  requireUserAction(email.contains('@') && password.length in 10..128) { "请输入正确邮箱，密码需10–128位" }
  client!!.auth.signUpWith(Email,redirectUrl="musicpilgrimage://auth/callback") { this.email=email.trim();this.password=password }
  }
 }
 suspend fun resend(email:String) { (client ?: throw UserActionException("在线服务尚未配置")).auth.resendEmail(OtpType.Email.SIGNUP,email.trim()) }
 suspend fun reset(email:String) { requireUserAction(email.contains('@')) { "请输入邮箱" };(client ?: throw UserActionException("在线服务尚未配置")).auth.resetPasswordForEmail(email.trim(),redirectUrl="musicpilgrimage://auth/callback?mode=recovery") }
 suspend fun newPassword(password:String) {
  authMutation.withLock {
  requireUserAction(password.length in 10..128) { "密码需10–128位" }
  (client ?: throw UserActionException("在线服务尚未配置")).auth.updateUser { this.password=password };recovery.value=false
  }
 }
 suspend fun callback(uri:Uri) {
  authMutation.withLock {
  requireUserAction(uri.scheme=="musicpilgrimage" && uri.host=="auth" && uri.path=="/callback") { "无效认证链接" }
  uri.getQueryParameter("error_description")?.let { throw UserActionException("验证链接已失效，请重新发送") }
  val code=uri.getQueryParameter("code") ?: throw UserActionException("验证链接不完整，请重新发送")
  (client ?: throw UserActionException("在线服务尚未配置")).auth.exchangeCodeForSession(code)
  recovery.value=uri.getQueryParameter("mode")=="recovery";changed.update { it+1 }
  }
 }
 @OptIn(coil.annotation.ExperimentalCoilApi::class)
 suspend fun signOut() {
  authMutation.withLock {
  try { withTimeoutOrNull(5000) {client?.auth?.signOut()} }
  catch(cancelled:CancellationException) {throw cancelled}
  catch(error:Exception) { /* The local session must still close when revocation is offline. */ }
  finally { withContext(NonCancellable) {
   client?.auth?.clearSession()
   recovery.value=false
   coil.Coil.imageLoader(app).memoryCache?.clear()
   withContext(Dispatchers.IO) { runCatching { coil.Coil.imageLoader(app).diskCache?.clear() } }
   changed.update { it+1 }
  } }
  }
 }
 suspend fun upload(path:String,requestId:String,expectedOwner:String?=userId.value):String {
  val data=withContext(Dispatchers.IO) {
   val file=File(path).canonicalFile
   requireUserAction(file.parentFile==File(app.filesDir,"photos").canonicalFile && file.length() in 4..409600) { "草稿照片不存在或过大，请重新选择" }
   Base64.encodeToString(file.readBytes(),Base64.NO_WRAP)
  }
  return (call("upload",JSONObject().put("request_id",requestId).put("base64",data),expectedOwner) as JSONObject).getString("id")
 }
 fun mediaUrl(id:String)=endpoint+"?media="+Uri.encode(id)
}
