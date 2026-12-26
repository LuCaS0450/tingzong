package cn.musicpilgrimage.app.update

import cn.musicpilgrimage.app.BuildConfig
import cn.musicpilgrimage.app.data.AppHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

internal class AppUpdateManifestMissingException(message: String) : IOException(message)

internal class AppUpdateDownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal data class DownloadProgressSnapshot(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val sourceIndex: Int,
    val sourceCount: Int,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

internal object AppUpdateTransfer {
    private val downloadLock = Mutex()
    private val CONTENT_RANGE_REGEX = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+)$", RegexOption.IGNORE_CASE)

    val manifestClient: OkHttpClient by lazy {
        AppHttp.shared.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    val downloadClient: OkHttpClient by lazy {
        AppHttp.shared.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun defaultManifestUrl(supabaseUrl: String = BuildConfig.SUPABASE_URL): String {
        val base = supabaseUrl.trim().trimEnd('/')
        check(base.startsWith("https://")) { "云端更新服务尚未配置" }
        return "$base/storage/v1/object/public/$APP_UPDATE_BUCKET/$APP_UPDATE_MANIFEST_OBJECT"
    }

    fun fetchManifest(
        client: OkHttpClient = manifestClient,
        manifestUrl: String = defaultManifestUrl(),
        allowLoopbackHttp: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): AppUpdateManifest {
        val separator = if ('?' in manifestUrl) "&" else "?"
        val request = Request.Builder()
            .url("$manifestUrl${separator}ts=$nowMs")
            .header("Cache-Control", "no-cache")
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) {
                throw AppUpdateManifestMissingException("暂未发布云端更新清单")
            }
            if (response.code == 400) {
                val errorText = readLimitedBodyText(response.body, maxBytes = 8 * 1024L)
                if (isSupabaseManifestMissing(response.code, errorText)) {
                    throw AppUpdateManifestMissingException("暂未发布云端更新清单")
                }
            }
            if (!response.isSuccessful) {
                throw IOException("检查更新失败（HTTP ${response.code}）")
            }
            val body = response.body ?: throw IOException("更新清单响应为空")
            val contentLength = body.contentLength()
            if (contentLength > AppUpdateManifest.MAX_MANIFEST_BYTES) {
                throw IOException("更新清单体积异常")
            }
            val buffer = ByteArrayOutputStream()
            body.byteStream().use { input ->
                val chunk = ByteArray(8 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(chunk)
                    if (count < 0) break
                    total += count
                    if (total > AppUpdateManifest.MAX_MANIFEST_BYTES) {
                        throw IOException("更新清单体积超出限制")
                    }
                    buffer.write(chunk, 0, count)
                }
            }
            return AppUpdateManifest.parse(
                rawJson = buffer.toString(Charsets.UTF_8.name()),
                allowLoopbackHttp = allowLoopbackHttp,
            )
        }
    }

    suspend fun downloadApkWithFallback(
        client: OkHttpClient = downloadClient,
        manifest: AppUpdateManifest,
        partFile: File,
        targetFile: File,
        onCallReady: (Call) -> Unit = {},
        onProgress: (DownloadProgressSnapshot) -> Unit = {},
    ): File = downloadLock.withLock {
        val parent = requireNotNull(targetFile.parentFile)
        check(parent.mkdirs() || parent.isDirectory) { "无法创建更新缓存目录" }

        if (AppUpdateStore.isValidApkFile(targetFile, manifest.apkSizeBytes, manifest.apkSha256)) {
            onProgress(DownloadProgressSnapshot(manifest.apkSizeBytes, manifest.apkSizeBytes, 0, manifest.downloadUrls.size))
            return@withLock targetFile
        }
        if (targetFile.exists()) {
            targetFile.delete()
        }

        if (partFile.length() > manifest.apkSizeBytes) {
            partFile.delete()
        } else if (partFile.length() == manifest.apkSizeBytes) {
            if (AppUpdateStore.isValidApkFile(partFile, manifest.apkSizeBytes, manifest.apkSha256)) {
                moveAtomically(partFile, targetFile)
                onProgress(DownloadProgressSnapshot(manifest.apkSizeBytes, manifest.apkSizeBytes, 0, manifest.downloadUrls.size))
                return@withLock targetFile
            }
            partFile.delete()
        }

        val sources = manifest.downloadUrls
        var lastError: Throwable? = null
        val context = currentCoroutineContext()

        for ((index, sourceUrl) in sources.withIndex()) {
            context.ensureActive()
            try {
                downloadFromSingleSource(
                    client = client,
                    url = sourceUrl,
                    partFile = partFile,
                    expectedBytes = manifest.apkSizeBytes,
                    sourceIndex = index,
                    sourceCount = sources.size,
                    onCallReady = onCallReady,
                    onProgress = onProgress,
                )
                context.ensureActive()
                if (AppUpdateStore.isValidApkFile(partFile, manifest.apkSizeBytes, manifest.apkSha256)) {
                    moveAtomically(partFile, targetFile)
                    return@withLock targetFile
                }
                partFile.delete()
                lastError = AppUpdateDownloadException("安装包校验未通过，正在尝试其他下载源")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                lastError = error
            }
        }

        throw AppUpdateDownloadException(
            message = "下载失败，请检查网络后重试，或使用浏览器下载安装包",
            cause = lastError,
        )
    }

    private suspend fun downloadFromSingleSource(
        client: OkHttpClient,
        url: String,
        partFile: File,
        expectedBytes: Long,
        sourceIndex: Int,
        sourceCount: Int,
        onCallReady: (Call) -> Unit,
        onProgress: (DownloadProgressSnapshot) -> Unit,
    ) {
        val context = currentCoroutineContext()
        val initialOffset = partFile.length().takeIf { it in 1L until expectedBytes } ?: 0L
        val request = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .apply {
                if (initialOffset > 0L) {
                    header("Range", "bytes=$initialOffset-")
                }
            }
            .build()

        val call = client.newCall(request)
        onCallReady(call)
        call.execute().use { response ->
            if (response.code == 416) {
                // Local partial offset is out of range for this mirror; discard and fail over cleanly.
                partFile.delete()
                throw IOException("下载源不支持当前断点范围（HTTP 416）")
            }
            if (!response.isSuccessful) {
                throw IOException("下载源返回 HTTP ${response.code}")
            }

            val body = response.body ?: throw IOException("下载响应为空")
            val resumed = response.code == 206
            val startOffset = if (resumed) {
                val rangeHeader = response.header("Content-Range").orEmpty().trim()
                val match = CONTENT_RANGE_REGEX.matchEntire(rangeHeader)
                    ?: throw IOException("下载源返回了无效的 Content-Range: $rangeHeader")
                val rangeStart = match.groupValues[1].toLongOrNull() ?: -1L
                val rangeTotal = match.groupValues[3].toLongOrNull() ?: -1L
                if (rangeStart != initialOffset || rangeTotal != expectedBytes) {
                    throw IOException("下载源分片范围不匹配: $rangeHeader")
                }
                initialOffset
            } else {
                val contentLength = body.contentLength()
                if (contentLength > 0L && contentLength != expectedBytes) {
                    throw IOException("下载源安装包大小与清单不一致")
                }
                0L
            }

            var copied = startOffset
            onProgress(DownloadProgressSnapshot(copied, expectedBytes, sourceIndex, sourceCount))
            var lastEmitAt = 0L

            RandomAccessFile(partFile, "rw").use { output ->
                if (resumed) {
                    output.seek(startOffset)
                } else {
                    output.setLength(0L)
                    output.seek(0L)
                }
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        context.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > expectedBytes) {
                            partFile.delete()
                            throw IOException("安装包数据超出预期大小")
                        }
                        output.write(buffer, 0, count)
                        val now = System.currentTimeMillis()
                        if (now - lastEmitAt >= 180L || copied == expectedBytes) {
                            lastEmitAt = now
                            onProgress(DownloadProgressSnapshot(copied, expectedBytes, sourceIndex, sourceCount))
                        }
                    }
                }
                output.fd.sync()
            }

            if (copied != expectedBytes) {
                throw IOException("下载提前中断（已接收 $copied / $expectedBytes 字节）")
            }
        }
    }

    internal fun isSupabaseManifestMissing(httpCode: Int, errorBody: String?): Boolean {
        if (httpCode == 404) return true
        if (httpCode != 400 || errorBody.isNullOrBlank()) return false
        val json = runCatching { JSONObject(errorBody) }.getOrNull() ?: return false
        val embeddedStatus = json.opt("statusCode")?.toString()?.trim()
        if (embeddedStatus == "404") return true
        val code = json.optString("code", "").trim()
        if (code.equals("NoSuchBucket", ignoreCase = true) || code.equals("NoSuchKey", ignoreCase = true)) {
            return true
        }
        val error = json.optString("error", "").trim()
        val message = json.optString("message", "").trim()
        return error.equals("Bucket not found", ignoreCase = true) ||
            error.equals("Object not found", ignoreCase = true) ||
            error.equals("not_found", ignoreCase = true) ||
            message.equals("Bucket not found", ignoreCase = true) ||
            message.equals("Object not found", ignoreCase = true)
    }

    private fun readLimitedBodyText(body: okhttp3.ResponseBody?, maxBytes: Long): String {
        if (body == null) return ""
        val buffer = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val chunk = ByteArray(2048)
            var total = 0L
            while (total < maxBytes) {
                val toRead = minOf(chunk.size.toLong(), maxBytes - total).toInt()
                val count = input.read(chunk, 0, toRead)
                if (count < 0) break
                buffer.write(chunk, 0, count)
                total += count
            }
        }
        return buffer.toString(Charsets.UTF_8.name())
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
