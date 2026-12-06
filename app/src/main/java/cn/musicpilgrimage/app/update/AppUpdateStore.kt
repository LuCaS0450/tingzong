package cn.musicpilgrimage.app.update

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import cn.musicpilgrimage.app.design.appPreferenceStore
import kotlinx.coroutines.flow.first
import java.io.File
import java.security.MessageDigest

internal data class AppUpdatePrefsSnapshot(
    val lastCheckedAtMs: Long = 0L,
    val skippedVersionCode: Int = 0,
)

internal class AppUpdateStore(context: Context) {
    private val appContext = context.applicationContext
    private val store = appContext.appPreferenceStore
    private val lastCheckedAtKey = longPreferencesKey("app_update_last_checked_at_ms")
    private val skippedVersionKey = intPreferencesKey("app_update_skipped_version_code")

    val updatesDir: File
        get() = File(appContext.filesDir, "updates")

    suspend fun readPrefs(): AppUpdatePrefsSnapshot {
        val prefs = store.data.first()
        return AppUpdatePrefsSnapshot(
            lastCheckedAtMs = prefs[lastCheckedAtKey] ?: 0L,
            skippedVersionCode = prefs[skippedVersionKey] ?: 0,
        )
    }

    suspend fun markChecked(nowMs: Long) {
        store.edit { it[lastCheckedAtKey] = nowMs }
    }

    suspend fun setSkippedVersionCode(versionCode: Int) {
        store.edit { it[skippedVersionKey] = versionCode }
    }

    fun targetApkFile(manifest: AppUpdateManifest): File =
        targetApkFile(updatesDir, manifest)

    fun partialApkFile(manifest: AppUpdateManifest): File =
        partialApkFile(updatesDir, manifest)

    fun verifiedApk(manifest: AppUpdateManifest): File? {
        val file = targetApkFile(manifest)
        return file.takeIf { isValidApkFile(it, manifest.apkSizeBytes, manifest.apkSha256) }
    }

    fun cleanupStaleFiles(currentVersionCode: Int, activeManifest: AppUpdateManifest? = null) {
        cleanupStaleFiles(updatesDir, currentVersionCode, activeManifest)
    }

    companion object {
        private val VERSION_NAME_REGEX = Regex("^tingzong-v(\\d+)-[a-f0-9]{12}\\.apk(?:\\.part)?$")

        fun targetApkFile(dir: File, manifest: AppUpdateManifest): File =
            File(dir, "tingzong-v${manifest.versionCode}-${manifest.apkSha256.take(12)}.apk")

        fun partialApkFile(dir: File, manifest: AppUpdateManifest): File =
            File(dir, "tingzong-v${manifest.versionCode}-${manifest.apkSha256.take(12)}.apk.part")

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun isValidApkFile(file: File, expectedBytes: Long, expectedSha256: String): Boolean {
            if (!file.isFile || file.length() != expectedBytes) return false
            return runCatching { sha256Hex(file) == expectedSha256 }.getOrDefault(false)
        }

        fun cleanupStaleFiles(
            dir: File,
            currentVersionCode: Int,
            activeManifest: AppUpdateManifest? = null,
        ) {
            if (!dir.isDirectory) return
            val keepNames = buildSet {
                if (activeManifest != null) {
                    add(targetApkFile(dir, activeManifest).name)
                    add(partialApkFile(dir, activeManifest).name)
                }
            }
            dir.listFiles()?.forEach { file ->
                if (!file.isFile || file.name in keepNames) return@forEach
                val match = VERSION_NAME_REGEX.matchEntire(file.name)
                val fileVersion = match?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (fileVersion == null || fileVersion <= currentVersionCode || activeManifest != null) {
                    file.delete()
                }
            }
        }
    }
}
