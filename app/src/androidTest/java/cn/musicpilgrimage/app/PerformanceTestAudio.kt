package cn.musicpilgrimage.app

import cn.musicpilgrimage.app.performance.RecordedMusic
import cn.musicpilgrimage.app.performance.RecordingFile
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class TestRecordingFixture(val recording: RecordedMusic, val directory: File) : AutoCloseable {
    override fun close() {
        directory.deleteRecursively()
    }
}

/** Generates a tiny verified local pcm16-delta stereo fixture for real Oboe playback tests. */
internal fun createTestRecordingFixture(
    cacheRoot: File,
    durationUs: Long,
    sampleRate: Int = 44100,
): TestRecordingFixture {
    val frames = kotlin.math.round(durationUs / 1_000_000.0 * sampleRate).toLong()
    val dir = File(cacheRoot, "perf-test-audio-${UUID.randomUUID()}").apply { mkdirs() }
    val audioFile = File(dir, "original.pcmz")
    val period = 100 // 441 Hz at 44.1 kHz
    val table = ShortArray(period) { i -> (sin(2.0 * PI * i / period) * 2400.0).roundToInt().toShort() }
    val digest = MessageDigest.getInstance("SHA-256")
    audioFile.outputStream().buffered().use { raw ->
        DigestOutputStream(raw, digest).use { hashed ->
            GZIPOutputStream(hashed).use { gz ->
                val chunkFrames = 4096
                val bytes = ByteArray(chunkFrames * 4)
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                var prev = 0
                var written = 0L
                while (written < frames) {
                    val count = minOf(chunkFrames.toLong(), frames - written).toInt()
                    buf.clear()
                    for (i in 0 until count) {
                        val sample = table[((written + i) % period).toInt()].toInt()
                        val delta = (sample - prev).toShort()
                        prev = sample
                        buf.putShort(delta)
                        buf.putShort(delta)
                    }
                    gz.write(bytes, 0, count * 4)
                    written += count
                }
            }
        }
    }
    val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
    val spec = RecordingFile(audioFile.length(), sha256)
    val recording = RecordedMusic(
        sampleRate = sampleRate,
        variants = mapOf(1.0 to "original.pcmz"),
        local = true,
        frames = frames,
        files = mapOf("original.pcmz" to spec),
        encoding = "pcm16-delta",
    )
    return TestRecordingFixture(recording, dir)
}
