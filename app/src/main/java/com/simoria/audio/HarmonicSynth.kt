package com.simoria.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Procedural harmonic chime synthesiser.
 *
 * Generates soft sine/bell tones on the fly with [AudioTrack] — zero audio
 * files. A small additive voice model (fundamental + 2 partials) with a
 * percussive attack and exponential release produces clean, meditative
 * chimes when nodes pulse or the sculpture reaches harmony.
 */
class HarmonicSynth(
    sampleRate: Int = 44100
) {
    private val sampleRate = sampleRate
    private val mainHandler = Handler(Looper.getMainLooper())
    private var track: AudioTrack? = null
    private var released = false

    /** When true all chime output is suppressed (settings audio toggle). */
    @Volatile
    var muted: Boolean = false

    // Pentatonic-ish palette — frequencies in Hz, warm and consonant
    private val nodeFreqs = floatArrayOf(
        261.63f,  // C4
        293.66f,  // D4
        329.63f,  // E4
        392.00f,  // G4
        440.00f,  // A4
        523.25f,  // C5
        587.33f,  // D5
        659.25f   // E5
    )

    private val harmonyChord = floatArrayOf(
        261.63f, 329.63f, 392.00f, 523.25f, 659.25f
    )

    init {
        ensureTrack()
    }

    @Synchronized
    private fun ensureTrack(): AudioTrack? {
        if (released) return null
        if (track != null) return track
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuf)
            .build()
        return track
    }

    /** Soft chime mapped to a node index. */
    fun playNodePulse(nodeIndex: Int, intensity: Float = 1f) {
        val freq = nodeFreqs[((nodeIndex % nodeFreqs.size) + nodeFreqs.size) % nodeFreqs.size]
        playTone(freq, durationMs = 720, gain = 0.22f * intensity.coerceIn(0.2f, 1f), partials = 3)
    }

    /** Tick used while a pulse travels along an edge. */
    fun playEdgeTick(intensity: Float = 0.5f) {
        playTone(880f, durationMs = 220, gain = 0.10f * intensity, partials = 2)
    }

    /** Warm full chord when harmony blooms. */
    fun playHarmonyChord() {
        val voices = harmonyChord
        val durationMs = 2200L
        val samples = (sampleRate * durationMs / 1000L).toInt()
        val buffer = FloatArray(samples)
        voices.forEachIndexed { i, f ->
            val delay = (i * 45L)
            val voice = renderVoice(f, samples, gain = 0.16f, partials = 4)
            val shift = (delay * sampleRate / 1000L).toInt().coerceIn(0, samples - 1)
            for (s in shift until samples) {
                buffer[s] += voice[s - shift]
            }
        }
        // Soft master soft-clip
        for (i in buffer.indices) {
            val x = buffer[i] * 0.85f
            buffer[i] = if (x > 1f) 1f else if (x < -1f) -1f else x
        }
        writeBuffer(buffer)
    }

    /** Brief ambient pad to accompany placement. */
    fun playPlace() {
        playTone(196.00f, durationMs = 900, gain = 0.14f, partials = 3)
        playTone(293.66f, durationMs = 900, gain = 0.10f, partials = 2)
    }

    /**
     * Render a single tone (additive sine partials + ADSR-ish envelope)
     * and push it to the AudioTrack.
     */
    @Synchronized
    fun playTone(
        freq: Float,
        durationMs: Long = 600,
        gain: Float = 0.2f,
        partials: Int = 3
    ) {
        if (released) return
        val samples = (sampleRate * durationMs / 1000L).toInt().coerceAtLeast(1)
        val buffer = renderVoice(freq, samples, gain, partials)
        writeBuffer(buffer)
    }

    private fun renderVoice(freq: Float, samples: Int, gain: Float, partials: Int): FloatArray {
        val buf = FloatArray(samples)
        val twoPiF = 2.0 * PI * freq / sampleRate
        val attack = (samples * 0.04).toInt().coerceAtLeast(1)
        for (i in 0 until samples) {
            val t = i
            var s = 0f
            // Partial stack: 1, 2, 3 with decreasing amplitude (bell-ish)
            for (p in 1..partials.coerceIn(1, 5)) {
                val amp = 1f / (p * p * 0.65f + 0.35f)
                s += sin(twoPiF * p * t).toFloat() * amp
            }
            s /= partials.coerceIn(1, 5).toFloat()

            // Envelope
            val attackEnv = if (i < attack) i.toFloat() / attack else 1f
            val releaseEnv = exp(-3.2f * i / samples)
            val tremolo = 1f + 0.04f * sin(2.0 * PI * 5.0 * i / sampleRate).toFloat()
            buf[i] = s * gain * attackEnv * releaseEnv * tremolo
        }
        return buf
    }

    @Synchronized
    private fun writeBuffer(mono: FloatArray) {
        if (released || muted || mono.isEmpty()) return
        val t = ensureTrack() ?: return
        val pcm = ShortArray(mono.size)
        for (i in mono.indices) {
            val v = (mono[i] * Short.MAX_VALUE).toInt()
            pcm[i] = v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        mainHandler.post {
            try {
                if (t.state != AudioTrack.STATE_INITIALIZED) return@post
                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    t.play()
                }
                t.write(pcm, 0, pcm.size)
            } catch (_: IllegalStateException) {
                // Session may be tearing down — ignore
            }
        }
    }

    @Synchronized
    fun release() {
        released = true
        mainHandler.post {
            try {
                track?.release()
            } catch (_: Exception) {
            }
            track = null
        }
    }
}
