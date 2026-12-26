package cn.musicpilgrimage.app.update

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

class AppUpdateTest {
    private val sampleSha = "a".repeat(64)

    @Test
    fun parseManifest_acceptsValidPayloadAndNormalizesNotes() {
        val raw = """
            {
              "schemaVersion": 1,
              "channel": "stable",
              "versionCode": 25,
              "versionName": "2.3.0",
              "minSupportedVersionCode": 20,
              "publishedAt": "2026-12-06T12:00:00Z",
              "releaseNotes": ["- 新增应用内自动更新", "• 优化地图加载"],
              "apkSizeBytes": 99405004,
              "apkSha256": "${sampleSha.uppercase()}",
              "downloadUrls": [
                "https://github.com/LuCaS0450/tingzong/releases/download/v2.3.0/tingzong.apk",
                "https://cdn.example.com/tingzong.apk"
              ],
              "releasePageUrl": "https://github.com/LuCaS0450/tingzong/releases/tag/v2.3.0"
            }
        """.trimIndent()

        val manifest = AppUpdateManifest.parse(raw)
        assertEquals(25, manifest.versionCode)
        assertEquals("2.3.0", manifest.versionName)
        assertEquals(20, manifest.minSupportedVersionCode)
        assertEquals(sampleSha, manifest.apkSha256)
        assertEquals(listOf("新增应用内自动更新", "优化地图加载"), manifest.releaseNotes)
        assertEquals(2, manifest.downloadUrls.size)
        assertEquals("https://github.com/LuCaS0450/tingzong/releases/tag/v2.3.0", manifest.fallbackBrowserUrl)
    }

    @Test
    fun parseManifest_rejectsInsecureUrlAndBadDigest() {
        val insecure = """
            {
              "schemaVersion": 1,
              "versionCode": 25,
              "versionName": "2.3.0",
              "apkSizeBytes": 1024,
              "apkSha256": "$sampleSha",
              "downloadUrls": ["http://example.com/app.apk"]
            }
        """.trimIndent()
        try {
            AppUpdateManifest.parse(insecure)
            fail("Expected HTTP downloadUrl to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        val badSha = """
            {
              "schemaVersion": 1,
              "versionCode": 25,
              "versionName": "2.3.0",
              "apkSizeBytes": 1024,
              "apkSha256": "not-a-sha",
              "downloadUrls": ["https://example.com/app.apk"]
            }
        """.trimIndent()
        try {
            AppUpdateManifest.parse(badSha)
            fail("Expected invalid SHA-256 to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun policyEvaluate_handlesUpToDateOptionalSkippedAndMandatory() {
        val manifest = AppUpdateManifest(
            schemaVersion = 1,
            channel = "stable",
            versionCode = 26,
            versionName = "2.4.0",
            minSupportedVersionCode = 24,
            publishedAt = "2026-12-06T12:00:00Z",
            releaseNotes = emptyList(),
            apkSizeBytes = 1024,
            apkSha256 = sampleSha,
            downloadUrls = listOf("https://example.com/a.apk"),
            releasePageUrl = null,
        )

        assertEquals(AppUpdateDecision.UpToDate, AppUpdatePolicy.evaluate(manifest, currentVersionCode = 26, skippedVersionCode = 0))
        assertEquals(AppUpdateDecision.UpToDate, AppUpdatePolicy.evaluate(manifest, currentVersionCode = 27, skippedVersionCode = 0))

        val optional = AppUpdatePolicy.evaluate(manifest, currentVersionCode = 24, skippedVersionCode = 0)
        assertTrue(optional is AppUpdateDecision.OptionalUpdate && !optional.skippedByUser)

        val skipped = AppUpdatePolicy.evaluate(manifest, currentVersionCode = 24, skippedVersionCode = 26)
        assertTrue(skipped is AppUpdateDecision.OptionalUpdate && skipped.skippedByUser)

        val mandatory = AppUpdatePolicy.evaluate(manifest, currentVersionCode = 23, skippedVersionCode = 26)
        assertTrue(mandatory is AppUpdateDecision.MandatoryUpdate)
    }

    @Test
    fun autoCheckCooldown_respectsEnableFlagAndInterval() {
        val now = 1_000_000_000L
        assertFalse(AppUpdatePolicy.shouldAutoCheck(autoCheckEnabled = false, lastCheckedAtMs = 0L, nowMs = now))
        assertTrue(AppUpdatePolicy.shouldAutoCheck(autoCheckEnabled = true, lastCheckedAtMs = 0L, nowMs = now))
        assertFalse(
            AppUpdatePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                lastCheckedAtMs = now - APP_UPDATE_AUTO_CHECK_COOLDOWN_MS + 1000L,
                nowMs = now,
            ),
        )
        assertTrue(
            AppUpdatePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                lastCheckedAtMs = now - APP_UPDATE_AUTO_CHECK_COOLDOWN_MS,
                nowMs = now,
            ),
        )
    }

    @Test
    fun cleanupStaleFiles_removesOldApksAndKeepsActiveManifestFiles() {
        val dir = Files.createTempDirectory("tingzong-update-cleanup").toFile()
        try {
            val active = AppUpdateManifest(
                schemaVersion = 1,
                channel = "stable",
                versionCode = 26,
                versionName = "2.4.0",
                minSupportedVersionCode = 0,
                publishedAt = "",
                releaseNotes = emptyList(),
                apkSizeBytes = 100,
                apkSha256 = sampleSha,
                downloadUrls = listOf("https://example.com/a.apk"),
                releasePageUrl = null,
            )
            val oldInstalled = File(dir, "tingzong-v24-111111111111.apk").apply { writeText("old") }
            val oldPart = File(dir, "tingzong-v25-222222222222.apk.part").apply { writeText("stale") }
            val activePart = AppUpdateStore.partialApkFile(dir, active).apply { writeText("keep") }

            AppUpdateStore.cleanupStaleFiles(dir, currentVersionCode = 24, activeManifest = active)

            assertFalse(oldInstalled.exists())
            assertFalse(oldPart.exists())
            assertTrue(activePart.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun transfer_handlesFallbackRedirectAndRangeResume() = runBlocking {
        val payload = ByteArray(192 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val payloadSha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        val mirrorHits = AtomicInteger(0)
        val dir = Files.createTempDirectory("tingzong-update-download").toFile()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        try {
            // Source 1: serves first 64 KiB then drops connection abruptly.
            server.createContext("/primary.apk") { ex ->
                ex.responseHeaders.add("Content-Length", payload.size.toString())
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { out ->
                    out.write(payload, 0, 64 * 1024)
                    out.flush()
                }
            }
            // Source 2: 302 redirect to /cdn.apk (like GitHub Releases -> objects.githubusercontent.com)
            server.createContext("/redirect.apk") { ex ->
                ex.responseHeaders.add("Location", "http://127.0.0.1:$port/cdn.apk")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            // Source 2 target: supports HTTP 206 Range resume.
            server.createContext("/cdn.apk") { ex ->
                mirrorHits.incrementAndGet()
                val range = ex.requestHeaders.getFirst("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val start = range.removePrefix("bytes=").substringBefore("-").toInt()
                    val sliceLen = payload.size - start
                    ex.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                    ex.sendResponseHeaders(206, sliceLen.toLong())
                    ex.responseBody.use { out -> out.write(payload, start, sliceLen) }
                } else {
                    ex.sendResponseHeaders(200, payload.size.toLong())
                    ex.responseBody.use { out -> out.write(payload) }
                }
            }
            server.createContext("/manifest-404.json") { ex ->
                ex.sendResponseHeaders(404, -1)
                ex.close()
            }
            server.createContext("/manifest-supabase-bucket-missing.json") { ex ->
                val body = """{"statusCode":"404","error":"Bucket not found","message":"Bucket not found","code":"NoSuchBucket"}"""
                    .toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                ex.sendResponseHeaders(400, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/manifest-supabase-object-missing.json") { ex ->
                val body = """{"statusCode":"404","error":"not_found","message":"Object not found"}"""
                    .toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                ex.sendResponseHeaders(400, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/manifest-real-400.json") { ex ->
                val body = """{"statusCode":"400","error":"InvalidRequest","message":"Malformed query"}"""
                    .toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                ex.sendResponseHeaders(400, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/manifest.json") { ex ->
                val body = """
                    {
                      "schemaVersion": 1,
                      "channel": "stable",
                      "versionCode": 25,
                      "versionName": "2.3.0",
                      "apkSizeBytes": ${payload.size},
                      "apkSha256": "$payloadSha",
                      "downloadUrls": [
                        "http://127.0.0.1:$port/primary.apk",
                        "http://127.0.0.1:$port/redirect.apk"
                      ]
                    }
                """.trimIndent().toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            val client = OkHttpClient.Builder().followRedirects(true).build()
            try {
                AppUpdateTransfer.fetchManifest(
                    client = client,
                    manifestUrl = "http://127.0.0.1:$port/manifest-404.json",
                    allowLoopbackHttp = true,
                )
                fail("Expected 404 to throw AppUpdateManifestMissingException")
            } catch (_: AppUpdateManifestMissingException) {
                // expected
            }

            try {
                AppUpdateTransfer.fetchManifest(
                    client = client,
                    manifestUrl = "http://127.0.0.1:$port/manifest-supabase-bucket-missing.json",
                    allowLoopbackHttp = true,
                )
                fail("Expected Supabase HTTP 400 NoSuchBucket to throw AppUpdateManifestMissingException")
            } catch (_: AppUpdateManifestMissingException) {
                // expected
            }

            try {
                AppUpdateTransfer.fetchManifest(
                    client = client,
                    manifestUrl = "http://127.0.0.1:$port/manifest-supabase-object-missing.json",
                    allowLoopbackHttp = true,
                )
                fail("Expected Supabase HTTP 400 Object not found to throw AppUpdateManifestMissingException")
            } catch (_: AppUpdateManifestMissingException) {
                // expected
            }

            try {
                AppUpdateTransfer.fetchManifest(
                    client = client,
                    manifestUrl = "http://127.0.0.1:$port/manifest-real-400.json",
                    allowLoopbackHttp = true,
                )
                fail("Expected genuine HTTP 400 to throw IOException")
            } catch (err: IOException) {
                assertFalse(err is AppUpdateManifestMissingException)
                assertTrue(err.message.orEmpty().contains("HTTP 400"))
            }

            val manifest = AppUpdateTransfer.fetchManifest(
                client = client,
                manifestUrl = "http://127.0.0.1:$port/manifest.json",
                allowLoopbackHttp = true,
            )

            val partFile = AppUpdateStore.partialApkFile(dir, manifest)
            val targetFile = AppUpdateStore.targetApkFile(dir, manifest)
            val sawMirrorSource = AtomicInteger(0)

            val result = AppUpdateTransfer.downloadApkWithFallback(
                client = client,
                manifest = manifest,
                partFile = partFile,
                targetFile = targetFile,
                onProgress = { snapshot ->
                    if (snapshot.sourceIndex == 1) sawMirrorSource.incrementAndGet()
                },
            )

            assertEquals(targetFile, result)
            assertTrue(targetFile.isFile)
            assertFalse(partFile.exists())
            assertEquals(payload.size.toLong(), targetFile.length())
            assertEquals(payloadSha, AppUpdateStore.sha256Hex(targetFile))
            assertEquals(1, mirrorHits.get())
            assertTrue("Expected progress from fallback mirror source", sawMirrorSource.get() > 0)
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }
}
