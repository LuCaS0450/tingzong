package cn.musicpilgrimage.app.update

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal const val APP_UPDATE_BUCKET = "app-updates"
internal const val APP_UPDATE_MANIFEST_OBJECT = "manifest.json"
internal const val APP_UPDATE_AUTO_CHECK_COOLDOWN_MS = 12L * 60L * 60L * 1000L

internal data class AppUpdateManifest(
    val schemaVersion: Int,
    val channel: String,
    val versionCode: Int,
    val versionName: String,
    val minSupportedVersionCode: Int,
    val publishedAt: String,
    val releaseNotes: List<String>,
    val apkSizeBytes: Long,
    val apkSha256: String,
    val downloadUrls: List<String>,
    val releasePageUrl: String?,
) {
    val fallbackBrowserUrl: String
        get() = releasePageUrl?.takeIf { it.isNotBlank() } ?: downloadUrls.first()

    companion object {
        const val SUPPORTED_SCHEMA_VERSION = 1
        const val MAX_MANIFEST_BYTES = 256L * 1024L
        const val MAX_APK_BYTES = 500L * 1024L * 1024L
        private val SHA256_REGEX = Regex("[a-f0-9]{64}")

        fun parse(rawJson: String, allowLoopbackHttp: Boolean = false): AppUpdateManifest {
            require(rawJson.isNotBlank()) { "更新清单为空" }
            val json = JSONObject(rawJson)
            val schemaVersion = json.optInt("schemaVersion", -1)
            require(schemaVersion == SUPPORTED_SCHEMA_VERSION) { "不支持的更新清单版本: $schemaVersion" }

            val channel = json.optString("channel", "stable").trim().ifEmpty { "stable" }
            require(channel == "stable") { "不支持的更新通道: $channel" }

            val versionCode = json.optInt("versionCode", -1)
            require(versionCode > 0) { "无效的版本号: $versionCode" }

            val versionName = json.optString("versionName", "").trim()
            require(versionName.isNotEmpty() && versionName.length <= 64) { "无效的版本名称" }

            val minSupportedVersionCode = json.optInt("minSupportedVersionCode", 0)
            require(minSupportedVersionCode >= 0) { "无效的最低兼容版本号" }

            val publishedAt = json.optString("publishedAt", "").trim()

            val apkSizeBytes = json.optLong("apkSizeBytes", -1L)
            require(apkSizeBytes in 1L..MAX_APK_BYTES) { "安装包大小超出合理范围" }

            val apkSha256 = json.optString("apkSha256", "").trim().lowercase(Locale.ROOT)
            require(SHA256_REGEX.matches(apkSha256)) { "安装包校验摘要无效" }

            val downloadUrls = parseUrlList(json.optJSONArray("downloadUrls"), allowLoopbackHttp)
            require(downloadUrls.isNotEmpty()) { "缺少可用的安装包下载地址" }

            val releasePageUrl = json.optString("releasePageUrl", "").trim().takeIf { it.isNotEmpty() }
            if (releasePageUrl != null) {
                require(isAllowedUrl(releasePageUrl, allowLoopbackHttp)) { "无效的发布页地址" }
            }

            val releaseNotes = parseReleaseNotes(json)

            return AppUpdateManifest(
                schemaVersion = schemaVersion,
                channel = channel,
                versionCode = versionCode,
                versionName = versionName,
                minSupportedVersionCode = minSupportedVersionCode,
                publishedAt = publishedAt,
                releaseNotes = releaseNotes,
                apkSizeBytes = apkSizeBytes,
                apkSha256 = apkSha256,
                downloadUrls = downloadUrls,
                releasePageUrl = releasePageUrl,
            )
        }

        private fun parseUrlList(array: JSONArray?, allowLoopbackHttp: Boolean): List<String> {
            if (array == null) return emptyList()
            val seen = LinkedHashSet<String>()
            for (index in 0 until array.length()) {
                val url = array.optString(index, "").trim()
                if (url.isNotEmpty()) {
                    require(isAllowedUrl(url, allowLoopbackHttp)) { "下载地址必须使用 HTTPS: $url" }
                    seen.add(url)
                }
            }
            return seen.toList()
        }

        private fun parseReleaseNotes(json: JSONObject): List<String> {
            val raw = json.opt("releaseNotes") ?: return emptyList()
            val lines = when (raw) {
                is JSONArray -> List(raw.length()) { raw.optString(it, "") }
                is String -> raw.lines()
                else -> emptyList()
            }
            return lines
                .map { it.trim().removePrefix("- ").removePrefix("• ").trim() }
                .filter { it.isNotEmpty() }
                .take(20)
        }

        internal fun isAllowedUrl(url: String, allowLoopbackHttp: Boolean): Boolean {
            if (url.startsWith("https://")) return url.length > "https://".length
            if (allowLoopbackHttp && (url.startsWith("http://127.0.0.1:") || url.startsWith("http://localhost:"))) {
                return true
            }
            return false
        }
    }
}

internal sealed interface AppUpdateDecision {
    data object UpToDate : AppUpdateDecision
    data class OptionalUpdate(
        val manifest: AppUpdateManifest,
        val skippedByUser: Boolean,
    ) : AppUpdateDecision
    data class MandatoryUpdate(
        val manifest: AppUpdateManifest,
    ) : AppUpdateDecision
}

internal object AppUpdatePolicy {
    fun evaluate(
        manifest: AppUpdateManifest,
        currentVersionCode: Int,
        skippedVersionCode: Int,
    ): AppUpdateDecision {
        if (manifest.versionCode <= currentVersionCode) {
            return AppUpdateDecision.UpToDate
        }
        if (manifest.minSupportedVersionCode > 0 && currentVersionCode < manifest.minSupportedVersionCode) {
            return AppUpdateDecision.MandatoryUpdate(manifest)
        }
        return AppUpdateDecision.OptionalUpdate(
            manifest = manifest,
            skippedByUser = skippedVersionCode == manifest.versionCode,
        )
    }

    fun shouldAutoCheck(
        autoCheckEnabled: Boolean,
        lastCheckedAtMs: Long,
        nowMs: Long,
        cooldownMs: Long = APP_UPDATE_AUTO_CHECK_COOLDOWN_MS,
    ): Boolean {
        if (!autoCheckEnabled) return false
        if (lastCheckedAtMs <= 0L) return true
        val elapsed = nowMs - lastCheckedAtMs
        return elapsed < 0L || elapsed >= cooldownMs
    }

    fun formatApkSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val mb = bytes / (1024.0 * 1024.0)
        if (mb >= 1.0) {
            return String.format(Locale.US, "%.1f MB", mb)
        }
        val kb = bytes / 1024.0
        return String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
    }

    fun formatPublishedDate(publishedAt: String): String {
        val trimmed = publishedAt.trim()
        if (trimmed.length >= 10 && trimmed[4] == '-' && trimmed[7] == '-') {
            return trimmed.substring(0, 10)
        }
        return trimmed
    }
}
