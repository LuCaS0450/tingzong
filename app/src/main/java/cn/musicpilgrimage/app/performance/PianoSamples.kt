package cn.musicpilgrimage.app.performance

import android.content.Context
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Invoke during preparation on a serialized worker, before publishing the player to UI. */
internal object PianoSamples {
    fun load(@Suppress("UNUSED_PARAMETER") context:Context,engine:NativePiano) {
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
