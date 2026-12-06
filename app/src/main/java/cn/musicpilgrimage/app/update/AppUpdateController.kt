package cn.musicpilgrimage.app.update

import android.content.Context
import android.content.Intent
import android.util.Log
import cn.musicpilgrimage.app.BuildConfig
import cn.musicpilgrimage.app.data.AppConnectivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal sealed interface AppUpdatePhase {
    data object Idle : AppUpdatePhase
    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val sourceIndex: Int,
        val sourceCount: Int,
    ) : AppUpdatePhase {
        val fraction: Float
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    }
    data object Verifying : AppUpdatePhase
    data class ReadyToInstall(val apkFile: File) : AppUpdatePhase
    data class AwaitingUnknownSourcesPermission(val apkFile: File) : AppUpdatePhase
}

internal data class AppUpdateFeedback(
    val id: Long,
    val message: String,
    val isError: Boolean,
)

internal data class AppUpdateUiState(
    val currentVersionName: String = BuildConfig.VERSION_NAME,
    val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    val checking: Boolean = false,
    val availableManifest: AppUpdateManifest? = null,
    val mandatory: Boolean = false,
    val sheetVisible: Boolean = false,
    val phase: AppUpdatePhase = AppUpdatePhase.Idle,
    val meteredConfirmPending: Boolean = false,
    val error: String? = null,
    val manualFeedback: AppUpdateFeedback? = null,
    val autoLaunchInstallToken: Long = 0L,
) {
    val hasAvailableUpdate: Boolean get() = availableManifest != null

    val isDownloadingOrVerifying: Boolean
        get() = phase is AppUpdatePhase.Downloading || phase is AppUpdatePhase.Verifying

    val settingsSubtitle: String
        get() {
            val manifest = availableManifest
            return when {
                checking -> "正在检查更新…"
                phase is AppUpdatePhase.Downloading && manifest != null ->
                    "正在下载 v${manifest.versionName} · ${(phase.fraction * 100).toInt()}%"
                phase is AppUpdatePhase.Verifying -> "正在校验安装包…"
                (phase is AppUpdatePhase.ReadyToInstall || phase is AppUpdatePhase.AwaitingUnknownSourcesPermission) && manifest != null ->
                    "v${manifest.versionName} 已就绪，点击安装"
                manifest != null -> "发现新版本 v${manifest.versionName}"
                else -> "当前版本 v$currentVersionName"
            }
        }
}

internal sealed interface InstallActionResult {
    data class LaunchInstaller(val intent: Intent) : InstallActionResult
    data class RequestUnknownSources(val intent: Intent) : InstallActionResult
    data class Failed(val message: String) : InstallActionResult
}

internal class AppUpdateController(
    context: Context,
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val autoCheckEnabled: Boolean = !BuildConfig.DEBUG && context.packageName == "cn.musicpilgrimage.app",
) {
    private val appContext = context.applicationContext
    private val store = AppUpdateStore(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val feedbackSeq = AtomicLong(0L)
    private val installSeq = AtomicLong(0L)
    private val activeCallRef = AtomicReference<Call?>(null)
    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    private val _state = MutableStateFlow(
        AppUpdateUiState(
            currentVersionName = currentVersionName,
            currentVersionCode = currentVersionCode,
        ),
    )
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    fun checkOnStartup() {
        scope.launch(Dispatchers.IO) {
            runCatching { store.cleanupStaleFiles(currentVersionCode) }
        }
        checkForUpdate(manual = false)
    }

    fun checkForUpdate(manual: Boolean) {
        val current = _state.value
        if (manual && (current.isDownloadingOrVerifying || current.phase is AppUpdatePhase.ReadyToInstall || current.phase is AppUpdatePhase.AwaitingUnknownSourcesPermission)) {
            _state.update { it.copy(sheetVisible = true) }
            return
        }
        if (checkJob?.isActive == true) {
            if (manual) {
                _state.update { it.copy(checking = true) }
            }
            return
        }
        checkJob = scope.launch {
            val nowMs = System.currentTimeMillis()
            val prefs = withContext(Dispatchers.IO) { runCatching { store.readPrefs() }.getOrDefault(AppUpdatePrefsSnapshot()) }
            if (!manual && !AppUpdatePolicy.shouldAutoCheck(autoCheckEnabled, prefs.lastCheckedAtMs, nowMs)) {
                return@launch
            }
            if (!AppConnectivity.isOnline(appContext)) {
                if (manual) {
                    emitManualFeedback("当前未连接网络，请联网后重试", isError = true)
                }
                return@launch
            }

            _state.update { it.copy(checking = true, error = if (manual) null else it.error) }
            try {
                val manifest = withContext(Dispatchers.IO) {
                    AppUpdateTransfer.fetchManifest(nowMs = nowMs)
                }
                withContext(Dispatchers.IO) {
                    runCatching { store.markChecked(nowMs) }
                    runCatching { store.cleanupStaleFiles(currentVersionCode, manifest) }
                }
                val decision = AppUpdatePolicy.evaluate(
                    manifest = manifest,
                    currentVersionCode = currentVersionCode,
                    skippedVersionCode = prefs.skippedVersionCode,
                )
                applyDecision(decision, manual)
            } catch (missing: AppUpdateManifestMissingException) {
                Log.d(TAG, "No published update manifest yet: ${missing.message}")
                withContext(Dispatchers.IO) { runCatching { store.markChecked(nowMs) } }
                _state.update { it.copy(checking = false, availableManifest = null, mandatory = false) }
                if (manual) {
                    emitManualFeedback("已是最新版本 v$currentVersionName", isError = false)
                }
            } catch (cancel: CancellationException) {
                _state.update { it.copy(checking = false) }
                throw cancel
            } catch (error: Throwable) {
                Log.w(TAG, "Update check failed (manual=$manual): ${error.message}", error)
                _state.update { it.copy(checking = false) }
                if (manual) {
                    emitManualFeedback("检查更新失败，请稍后重试", isError = true)
                }
            }
        }
    }

    private suspend fun applyDecision(decision: AppUpdateDecision, manual: Boolean) {
        when (decision) {
            AppUpdateDecision.UpToDate -> {
                _state.update {
                    it.copy(
                        checking = false,
                        availableManifest = null,
                        mandatory = false,
                        sheetVisible = false,
                        phase = AppUpdatePhase.Idle,
                        error = null,
                    )
                }
                if (manual) {
                    emitManualFeedback("已是最新版本 v$currentVersionName", isError = false)
                }
            }

            is AppUpdateDecision.MandatoryUpdate -> {
                val readyFile = withContext(Dispatchers.IO) { store.verifiedApk(decision.manifest) }
                _state.update { current ->
                    val nextPhase = when {
                        current.isDownloadingOrVerifying && current.availableManifest?.versionCode == decision.manifest.versionCode -> current.phase
                        readyFile != null -> AppUpdatePhase.ReadyToInstall(readyFile)
                        else -> AppUpdatePhase.Idle
                    }
                    current.copy(
                        checking = false,
                        availableManifest = decision.manifest,
                        mandatory = true,
                        sheetVisible = true,
                        phase = nextPhase,
                        error = null,
                    )
                }
            }

            is AppUpdateDecision.OptionalUpdate -> {
                val readyFile = withContext(Dispatchers.IO) { store.verifiedApk(decision.manifest) }
                _state.update { current ->
                    val nextPhase = when {
                        current.isDownloadingOrVerifying && current.availableManifest?.versionCode == decision.manifest.versionCode -> current.phase
                        readyFile != null -> AppUpdatePhase.ReadyToInstall(readyFile)
                        else -> AppUpdatePhase.Idle
                    }
                    current.copy(
                        checking = false,
                        availableManifest = decision.manifest,
                        mandatory = false,
                        sheetVisible = manual || !decision.skippedByUser,
                        phase = nextPhase,
                        error = null,
                    )
                }
            }
        }
    }

    fun openSheet() {
        if (_state.value.availableManifest != null) {
            _state.update { it.copy(sheetVisible = true) }
        }
    }

    fun dismissSheet() {
        val current = _state.value
        if (current.mandatory) return
        _state.update { it.copy(sheetVisible = false, meteredConfirmPending = false) }
    }

    fun skipAvailableVersion() {
        val current = _state.value
        val manifest = current.availableManifest ?: return
        if (current.mandatory) return
        cancelDownload()
        scope.launch(Dispatchers.IO) {
            runCatching { store.setSkippedVersionCode(manifest.versionCode) }
        }
        _state.update { it.copy(sheetVisible = false, meteredConfirmPending = false, error = null) }
    }

    fun dismissMeteredConfirm() {
        _state.update { it.copy(meteredConfirmPending = false) }
    }

    fun consumeManualFeedback(id: Long) {
        _state.update { current ->
            if (current.manualFeedback?.id == id) current.copy(manualFeedback = null) else current
        }
    }

    fun consumeAutoLaunchInstall(token: Long) {
        _state.update { current ->
            if (current.autoLaunchInstallToken == token) current.copy(autoLaunchInstallToken = 0L) else current
        }
    }

    fun requestDownload(allowMetered: Boolean = false) {
        val current = _state.value
        val manifest = current.availableManifest ?: return
        if (current.isDownloadingOrVerifying) return

        val readyPhase = current.phase
        if (readyPhase is AppUpdatePhase.ReadyToInstall || readyPhase is AppUpdatePhase.AwaitingUnknownSourcesPermission) {
            _state.update { it.copy(autoLaunchInstallToken = installSeq.incrementAndGet(), meteredConfirmPending = false, error = null) }
            return
        }

        val existingVerified = store.verifiedApk(manifest)
        if (existingVerified != null) {
            scope.launch { verifyAndPrepareDownloadedApk(manifest, existingVerified) }
            return
        }

        if (!AppConnectivity.isOnline(appContext)) {
            _state.update { it.copy(meteredConfirmPending = false, error = "当前未连接网络，请联网后重试") }
            return
        }
        if (!allowMetered && !AppConnectivity.isUnmetered(appContext)) {
            _state.update { it.copy(meteredConfirmPending = true, error = null) }
            return
        }

        _state.update {
            it.copy(
                meteredConfirmPending = false,
                error = null,
                phase = AppUpdatePhase.Downloading(
                    downloadedBytes = store.partialApkFile(manifest).length().coerceAtMost(manifest.apkSizeBytes),
                    totalBytes = manifest.apkSizeBytes,
                    sourceIndex = 0,
                    sourceCount = manifest.downloadUrls.size,
                ),
            )
        }

        downloadJob?.cancel()
        downloadJob = scope.launch {
            try {
                val downloadedFile = withContext(Dispatchers.IO) {
                    AppUpdateTransfer.downloadApkWithFallback(
                        manifest = manifest,
                        partFile = store.partialApkFile(manifest),
                        targetFile = store.targetApkFile(manifest),
                        onCallReady = { call -> activeCallRef.set(call) },
                        onProgress = { snapshot ->
                            _state.update { stateNow ->
                                if (stateNow.availableManifest?.versionCode != manifest.versionCode) {
                                    stateNow
                                } else {
                                    stateNow.copy(
                                        phase = AppUpdatePhase.Downloading(
                                            downloadedBytes = snapshot.downloadedBytes,
                                            totalBytes = snapshot.totalBytes,
                                            sourceIndex = snapshot.sourceIndex,
                                            sourceCount = snapshot.sourceCount,
                                        ),
                                    )
                                }
                            }
                        },
                    )
                }
                activeCallRef.set(null)
                verifyAndPrepareDownloadedApk(manifest, downloadedFile)
            } catch (cancel: CancellationException) {
                activeCallRef.set(null)
                _state.update { it.copy(phase = AppUpdatePhase.Idle) }
                throw cancel
            } catch (error: Throwable) {
                activeCallRef.set(null)
                Log.w(TAG, "APK download failed: ${error.message}", error)
                _state.update {
                    it.copy(
                        phase = AppUpdatePhase.Idle,
                        sheetVisible = true,
                        error = error.message ?: "下载失败，请稍后重试或使用浏览器下载",
                    )
                }
            }
        }
    }

    private suspend fun verifyAndPrepareDownloadedApk(manifest: AppUpdateManifest, apkFile: File) {
        _state.update { it.copy(phase = AppUpdatePhase.Verifying, error = null) }
        val verification = withContext(Dispatchers.IO) {
            AppUpdateInstaller.verifyDownloadedApk(appContext, apkFile, manifest, currentVersionCode)
        }
        when (verification) {
            ApkVerificationResult.Valid -> {
                _state.update {
                    it.copy(
                        phase = AppUpdatePhase.ReadyToInstall(apkFile),
                        sheetVisible = true,
                        error = null,
                        autoLaunchInstallToken = installSeq.incrementAndGet(),
                    )
                }
            }

            is ApkVerificationResult.Failed -> {
                withContext(Dispatchers.IO) { runCatching { apkFile.delete() } }
                _state.update {
                    it.copy(
                        phase = AppUpdatePhase.Idle,
                        sheetVisible = true,
                        error = verification.message,
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        activeCallRef.getAndSet(null)?.cancel()
        downloadJob?.cancel()
        downloadJob = null
        _state.update { current ->
            if (current.isDownloadingOrVerifying) {
                current.copy(phase = AppUpdatePhase.Idle, error = null)
            } else {
                current
            }
        }
    }

    fun prepareInstall(context: Context): InstallActionResult {
        val current = _state.value
        val manifest = current.availableManifest ?: return InstallActionResult.Failed("当前没有待安装的更新")
        val apkFile = when (val p = current.phase) {
            is AppUpdatePhase.ReadyToInstall -> p.apkFile
            is AppUpdatePhase.AwaitingUnknownSourcesPermission -> p.apkFile
            else -> store.verifiedApk(manifest)
        } ?: return InstallActionResult.Failed("安装包未就绪，请重新下载")

        if (!apkFile.isFile) {
            _state.update { it.copy(phase = AppUpdatePhase.Idle, error = "安装包已失效，请重新下载") }
            return InstallActionResult.Failed("安装包已失效，请重新下载")
        }

        if (!AppUpdateInstaller.canRequestPackageInstalls(context)) {
            _state.update {
                it.copy(
                    phase = AppUpdatePhase.AwaitingUnknownSourcesPermission(apkFile),
                    error = null,
                )
            }
            return InstallActionResult.RequestUnknownSources(
                AppUpdateInstaller.createUnknownSourcesSettingsIntent(context),
            )
        }

        _state.update { it.copy(phase = AppUpdatePhase.ReadyToInstall(apkFile), error = null) }
        return runCatching {
            InstallActionResult.LaunchInstaller(AppUpdateInstaller.createInstallIntent(context, apkFile))
        }.getOrElse { error ->
            Log.w(TAG, "Failed to create install intent: ${error.message}", error)
            val msg = "无法调起系统安装器，请尝试使用浏览器下载安装"
            _state.update { it.copy(error = msg) }
            InstallActionResult.Failed(msg)
        }
    }

    fun onHostResumed(context: Context): Intent? {
        val awaiting = _state.value.phase as? AppUpdatePhase.AwaitingUnknownSourcesPermission ?: return null
        if (!AppUpdateInstaller.canRequestPackageInstalls(context)) return null
        if (!awaiting.apkFile.isFile) {
            _state.update { it.copy(phase = AppUpdatePhase.Idle, error = "安装包已失效，请重新下载") }
            return null
        }
        _state.update { it.copy(phase = AppUpdatePhase.ReadyToInstall(awaiting.apkFile), error = null) }
        return runCatching { AppUpdateInstaller.createInstallIntent(context, awaiting.apkFile) }.getOrNull()
    }

    private fun emitManualFeedback(message: String, isError: Boolean) {
        _state.update {
            it.copy(
                manualFeedback = AppUpdateFeedback(
                    id = feedbackSeq.incrementAndGet(),
                    message = message,
                    isError = isError,
                ),
            )
        }
    }

    companion object {
        private const val TAG = "AppUpdate"
    }
}
