package cn.musicpilgrimage.app.performance

import android.content.Context
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Invoke during preparation on a serialized worker, before publishing the player to UI. */
internal object PianoSamples {
    fun load(context:Context,engine:NativePiano) {
        val assets=context.assets
        val manifest = runCatching {
            assets.open("performance/piano/samples.json").bufferedReader().use { it.readText() }
        }.getOrNull()
        if (manifest != null) {
            val samples = JSONObject(manifest).getJSONArray("samples")
            for (i in 0 until samples.length()) {
                val row = samples.getJSONObject(i)
                val name = row.getString("file"); require(Regex("[0-9]+\\.pcmz").matches(name))
                val bytes = assets.open("performance/piano/$name").use { input -> GZIPInputStream(input).use { it.readBytes() } }
                require(bytes.size % 4 == 0 && bytes.size <= 48000 * 16 * 4)
                val pcm = FloatArray(bytes.size / 4)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(pcm)
                engine.setSample(engine.handle, row.getInt("root"), row.getInt("sampleRate"), pcm)
            }
            return
        }
        // Studio tracks use Opus backing audio; synthesize a clean lightweight A4 (MIDI 69)
        // harmonic piano tone on demand for score-only fallback and native audio tests.
        val sampleRate = 44100
        val frames = sampleRate * 2
        val pcm = FloatArray(frames) { i ->
            val t = i.toDouble() / sampleRate
            val attack = (t / 0.008).coerceAtMost(1.0)
            val env = attack * exp(-t * 2.4)
            val wave = 0.62 * sin(2.0 * PI * 440.0 * t) +
                0.24 * sin(2.0 * PI * 880.0 * t) * exp(-t * 1.4) +
                0.10 * sin(2.0 * PI * 1320.0 * t) * exp(-t * 2.5)
            (wave * env * 0.36).toFloat()
        }
        engine.setSample(engine.handle, 69, sampleRate, pcm)
    }
}
