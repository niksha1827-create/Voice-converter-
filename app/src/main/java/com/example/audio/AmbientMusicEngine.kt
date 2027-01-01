package com.example.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Pure Kotlin harmonic ambient score synthesizer & voice-ducking audio mixer.
 * Generates lush, seamlessly loopable, copyright-free background music tailored
 * to each storytelling mood (Fantasy, Mysterious, Warm, Logical, Mythic).
 */
object AmbientMusicEngine {
    private const val TWO_PI = 2.0 * PI

    /**
     * Synthesizes a seamless looping mono ambient score buffer of [durationSamples] at [sampleRate].
     */
    fun synthesizeTrack(
        trackId: String,
        durationSamples: Int,
        sampleRate: Int = WavUtils.DEFAULT_SAMPLE_RATE
    ): FloatArray {
        val out = FloatArray(durationSamples)
        if (trackId == "none" || durationSamples <= 0) return out

        val loopSeconds = 16.0
        val loopSamples = (loopSeconds * sampleRate).toInt().coerceAtLeast(1)
        val loop = FloatArray(loopSamples)

        when (trackId) {
            "fantasy_realm" -> buildFantasyRealm(loop, sampleRate, loopSeconds)
            "mystery_shadow" -> buildMysteryShadow(loop, sampleRate, loopSeconds)
            "warm_hearth" -> buildWarmHearth(loop, sampleRate, loopSeconds)
            "logical_focus" -> buildLogicalFocus(loop, sampleRate, loopSeconds)
            "royal_epic" -> buildRoyalEpic(loop, sampleRate, loopSeconds)
            else -> buildFantasyRealm(loop, sampleRate, loopSeconds)
        }

        // Normalize loop cleanly to peak ~0.85 so user volume slider behaves predictably
        var peak = 1e-4f
        for (v in loop) {
            val a = abs(v)
            if (a > peak) peak = a
        }
        val normGain = 0.85f / peak
        for (i in loop.indices) {
            loop[i] = loop[i] * normGain
        }

        // Tile with gentle 0.6s crossfade at loop boundaries and overall fade-in/out
        val fadeInSamples = min(durationSamples / 6, (sampleRate * 1.4).toInt())
        val fadeOutSamples = min(durationSamples / 5, (sampleRate * 2.2).toInt())
        for (i in 0 until durationSamples) {
            var sample = loop[i % loopSamples]
            if (i < fadeInSamples && fadeInSamples > 0) {
                sample *= (i.toFloat() / fadeInSamples).pow(1.4f)
            }
            val remain = durationSamples - 1 - i
            if (remain < fadeOutSamples && fadeOutSamples > 0) {
                sample *= (remain.toFloat() / fadeOutSamples).pow(1.5f)
            }
            out[i] = sample
        }
        return out
    }

    /**
     * Mixes voice PCM with synthesized background music, including automatic voice-ducking
     * and gentle intro/outro breath room so stories sound studio-mastered.
     */
    fun mixVoiceWithBgm(
        voice: DecodedPcm,
        trackId: String,
        bgmVolume: Float,
        autoDucking: Boolean = true,
        introSeconds: Float = 0.8f,
        outroSeconds: Float = 1.6f
    ): DecodedPcm {
        val sr = voice.sampleRate.coerceAtLeast(8000)
        val clampedVol = bgmVolume.coerceIn(0f, 1f)
        if (trackId == "none" || clampedVol <= 0.01f) {
            // Still apply gentle peak normalization to pure voice
            return DecodedPcm(normalizeVoiceSamples(voice.samples), sr, 1)
        }

        val introSamples = (introSeconds * sr).toInt()
        val outroSamples = (outroSeconds * sr).toInt()
        val totalSamples = introSamples + voice.samples.size + outroSamples
        val bgm = synthesizeTrack(trackId, totalSamples, sr)
        val mixed = ShortArray(totalSamples)

        // Smooth voice envelope follower for auto-ducking
        var env = 0f
        val attack = 1f - exp(-1.0 / (0.045 * sr)).toFloat()
        val release = 1f - exp(-1.0 / (0.42 * sr)).toFloat()
        val voiceGain = 1.0f

        // Precompute voice RMS scaling so voice sits consistently crisp above music
        val normVoice = normalizeVoiceSamples(voice.samples)

        for (i in 0 until totalSamples) {
            val vIdx = i - introSamples
            val vSample = if (vIdx in normVoice.indices) normVoice[vIdx] / 32768f else 0f
            val vAbs = abs(vSample)
            env += if (vAbs > env) (vAbs - env) * attack else (vAbs - env) * release

            // Duck music smoothly down to ~42% during active speech, swelling back up during pauses
            val duckFactor = if (autoDucking) {
                (1.0f - (env * 2.4f).coerceIn(0f, 0.58f))
            } else {
                1.0f
            }

            // Music multiplier mapped naturally so 0.30 slider sounds warm & cinematic, never overpowering
            val mSample = bgm[i] * (clampedVol * 0.55f) * duckFactor
            val sum = vSample * voiceGain + mSample
            // Soft analog saturation limiter to avoid harsh digital clipping
            val limited = tanh(sum.toDouble() * 1.08) / tanh(1.08)
            mixed[i] = (limited * 31800.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        return DecodedPcm(mixed, sr, 1)
    }

    private fun normalizeVoiceSamples(samples: ShortArray): ShortArray {
        if (samples.isEmpty()) return samples
        var peak = 1
        for (s in samples) {
            val a = abs(s.toInt())
            if (a > peak) peak = a
        }
        val gain = (28000.0 / peak).coerceIn(0.6, 2.2)
        return ShortArray(samples.size) { i ->
            (samples[i] * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    // D Dorian enchanted harp + warm string pad + twinkling chimes
    private fun buildFantasyRealm(buf: FloatArray, sr: Int, loopSec: Double) {
        val chords = arrayOf(
            doubleArrayOf(146.83, 220.00, 261.63, 329.63), // Dm7
            doubleArrayOf(116.54, 174.61, 220.00, 261.63), // Bbmaj7
            doubleArrayOf(130.81, 196.00, 246.94, 293.66), // Cmaj9
            doubleArrayOf(146.83, 220.00, 293.66, 349.23)  // Dmadd9
        )
        val chordSec = loopSec / chords.size
        addWarmPad(buf, sr, chords, chordSec, 0.36, 0.14)

        // Harp arpeggio plucks
        val arpNotes = doubleArrayOf(
            293.66, 349.23, 440.00, 523.25, 440.00, 349.23, 329.63, 440.00,
            233.08, 349.23, 440.00, 523.25, 587.33, 440.00, 349.23, 261.63,
            261.63, 329.63, 392.00, 493.88, 587.33, 493.88, 392.00, 329.63,
            293.66, 349.23, 440.00, 587.33, 659.25, 587.33, 440.00, 349.23
        )
        val stepSec = loopSec / arpNotes.size
        for (idx in arpNotes.indices) {
            val start = (idx * stepSec * sr).toInt()
            addPluck(buf, sr, start, arpNotes[idx], 1.6, 0.16, bright = true)
            if (idx % 4 == 0) {
                addShimmerBell(buf, sr, start + (stepSec * 0.5 * sr).toInt(), arpNotes[idx] * 2.0, 2.2, 0.055)
            }
        }
    }

    // D Harmonic Minor brooding cello drone + echoing eerie celesta bells + soft wind
    private fun buildMysteryShadow(buf: FloatArray, sr: Int, loopSec: Double) {
        val chords = arrayOf(
            doubleArrayOf(73.42, 110.00, 146.83, 220.00),  // D5 deep
            doubleArrayOf(69.30, 103.83, 146.83, 207.65),  // C# dim tension
            doubleArrayOf(77.78, 116.54, 155.56, 233.08),  // Eb shadow
            doubleArrayOf(73.42, 110.00, 138.59, 220.00)   // A/D suspense
        )
        val chordSec = loopSec / chords.size
        addWarmPad(buf, sr, chords, chordSec, 0.48, 0.10)

        // Sparse echoing bell drops
        val bellEvents = listOf(
            0.6 to 587.33, 2.8 to 554.37, 5.1 to 466.16, 7.6 to 440.00,
            9.5 to 698.46, 11.7 to 554.37, 13.8 to 440.00
        )
        for ((timeSec, freq) in bellEvents) {
            val start = (timeSec * sr).toInt()
            addShimmerBell(buf, sr, start, freq, 3.2, 0.11)
            addShimmerBell(buf, sr, start + (0.45 * sr).toInt(), freq, 2.5, 0.045)
        }

        // Subtle filtered night breeze shimmer
        var lfo = 0.0
        var lp = 0.0
        var seed = 1337L
        for (i in buf.indices) {
            seed = seed * 6364136223846793005L + 1L
            val white = ((seed ushr 33).toDouble() / Int.MAX_VALUE.toDouble()) * 2.0 - 1.0
            lp += (white - lp) * 0.015
            lfo = 0.5 + 0.5 * sin(TWO_PI * (i.toDouble() / buf.size) * 2.0)
            buf[i] += (lp * (0.045 + 0.035 * lfo)).toFloat()
        }
    }

    // F Major 7 cozy Rhodes pad + gentle kalimba melody
    private fun buildWarmHearth(buf: FloatArray, sr: Int, loopSec: Double) {
        val chords = arrayOf(
            doubleArrayOf(174.61, 220.00, 261.63, 329.63), // Fmaj7
            doubleArrayOf(146.83, 174.61, 220.00, 261.63), // Dm7
            doubleArrayOf(116.54, 174.61, 220.00, 293.66), // Bbmaj7
            doubleArrayOf(130.81, 196.00, 246.94, 329.63)  // Cmaj7
        )
        val chordSec = loopSec / chords.size
        addWarmPad(buf, sr, chords, chordSec, 0.34, 0.18)

        val melody = listOf(
            0.25 to 349.23, 1.25 to 440.00, 2.25 to 523.25, 3.0 to 440.00,
            4.25 to 392.00, 5.25 to 349.23, 6.25 to 329.63,
            8.25 to 349.23, 9.25 to 440.00, 10.25 to 587.33, 11.25 to 523.25,
            12.25 to 493.88, 13.5 to 392.00, 14.75 to 349.23
        )
        for ((t, f) in melody) {
            addPluck(buf, sr, (t * sr).toInt(), f, 1.8, 0.15, bright = false)
        }
    }

    // Minimal clean glass marimba pulse + warm C Major 9 bed
    private fun buildLogicalFocus(buf: FloatArray, sr: Int, loopSec: Double) {
        val chords = arrayOf(
            doubleArrayOf(130.81, 196.00, 246.94, 293.66), // Cmaj9
            doubleArrayOf(110.00, 164.81, 220.00, 246.94), // Am9
            doubleArrayOf(146.83, 196.00, 220.00, 261.63), // F6/9-ish
            doubleArrayOf(130.81, 196.00, 246.94, 293.66)  // Cmaj9
        )
        val chordSec = loopSec / chords.size
        addWarmPad(buf, sr, chords, chordSec, 0.25, 0.08)

        val pulses = 32
        val stepSec = loopSec / pulses
        val pattern = doubleArrayOf(523.25, 659.25, 587.33, 392.00, 440.00, 659.25, 523.25, 493.88)
        for (i in 0 until pulses) {
            val start = (i * stepSec * sr).toInt()
            val accent = if (i % 4 == 0) 0.12 else 0.06
            addPluck(buf, sr, start, pattern[i % pattern.size], 0.65, accent, bright = false)
        }
    }

    // Majestic swelling ancient fifth harmonies + slow deep heartbeat drum
    private fun buildRoyalEpic(buf: FloatArray, sr: Int, loopSec: Double) {
        val chords = arrayOf(
            doubleArrayOf(98.00, 146.83, 196.00, 293.66),  // G5
            doubleArrayOf(87.31, 130.81, 174.61, 261.63),  // F5
            doubleArrayOf(82.41, 123.47, 164.81, 246.94),  // E5
            doubleArrayOf(98.00, 146.83, 220.00, 293.66)   // Gsus2
        )
        val chordSec = loopSec / chords.size
        addWarmPad(buf, sr, chords, chordSec, 0.45, 0.22)

        // Slow cinematic low drum pulses
        val beatTimes = doubleArrayOf(0.0, 2.0, 4.0, 6.0, 8.0, 10.0, 12.0, 14.0, 15.0)
        for (t in beatTimes) {
            addLowDrum(buf, sr, (t * sr).toInt(), 58.0, 1.1, if (t == 0.0 || t == 8.0) 0.36 else 0.24)
        }
    }

    private fun addWarmPad(
        buf: FloatArray,
        sr: Int,
        chords: Array<DoubleArray>,
        chordSec: Double,
        gain: Double,
        vibratoRateHz: Double
    ) {
        val total = buf.size
        val chordSamples = (chordSec * sr).toInt().coerceAtLeast(1)
        val crossfade = (chordSamples * 0.32).toInt().coerceAtLeast(1)

        for (i in 0 until total) {
            val chordIdx = (i / chordSamples) % chords.size
            val posInChord = i % chordSamples
            val nextChordIdx = (chordIdx + 1) % chords.size
            val t = i.toDouble() / sr
            val vib = 1.0 + 0.0028 * sin(TWO_PI * vibratoRateHz * t)

            var curSum = 0.0
            for (f in chords[chordIdx]) {
                val ph = TWO_PI * f * vib * t
                curSum += sin(ph) * 0.72 + sin(ph * 2.0) * 0.16 + sin(ph * 0.5) * 0.12
            }
            curSum /= chords[chordIdx].size

            val fadeWeight = if (posInChord > chordSamples - crossfade) {
                (posInChord - (chordSamples - crossfade)).toDouble() / crossfade
            } else 0.0

            val sample = if (fadeWeight > 0.0) {
                var nextSum = 0.0
                for (f in chords[nextChordIdx]) {
                    val ph = TWO_PI * f * vib * t
                    nextSum += sin(ph) * 0.72 + sin(ph * 2.0) * 0.16 + sin(ph * 0.5) * 0.12
                }
                nextSum /= chords[nextChordIdx].size
                curSum * (1.0 - fadeWeight) + nextSum * fadeWeight
            } else curSum

            buf[i] += (sample * gain).toFloat()
        }
    }

    private fun addPluck(
        buf: FloatArray,
        sr: Int,
        startSample: Int,
        freq: Double,
        decaySec: Double,
        amp: Double,
        bright: Boolean
    ) {
        val len = (decaySec * sr).toInt()
        for (j in 0 until len) {
            val idx = (startSample + j) % buf.size
            val t = j.toDouble() / sr
            val env = (1.0 - exp(-t * 95.0)) * exp(-t * (if (bright) 2.6 else 3.2))
            val body = sin(TWO_PI * freq * t) +
                (if (bright) 0.32 * sin(TWO_PI * freq * 2.0 * t) * exp(-t * 5.0)
                else 0.14 * sin(TWO_PI * freq * 2.0 * t) * exp(-t * 6.0))
            buf[idx] += (body * env * amp).toFloat()
        }
    }

    private fun addShimmerBell(
        buf: FloatArray,
        sr: Int,
        startSample: Int,
        freq: Double,
        decaySec: Double,
        amp: Double
    ) {
        val len = (decaySec * sr).toInt()
        for (j in 0 until len) {
            val idx = (startSample + j) % buf.size
            val t = j.toDouble() / sr
            val env = (1.0 - exp(-t * 140.0)) * exp(-t * 1.45)
            val tone = sin(TWO_PI * freq * t) * 0.7 +
                sin(TWO_PI * freq * 2.01 * t) * 0.2 * exp(-t * 2.4) +
                sin(TWO_PI * freq * 3.0 * t) * 0.1 * exp(-t * 3.6)
            buf[idx] += (tone * env * amp).toFloat()
        }
    }

    private fun addLowDrum(
        buf: FloatArray,
        sr: Int,
        startSample: Int,
        baseFreq: Double,
        decaySec: Double,
        amp: Double
    ) {
        val len = (decaySec * sr).toInt()
        var phase = 0.0
        for (j in 0 until len) {
            val idx = (startSample + j) % buf.size
            val t = j.toDouble() / sr
            val pitch = baseFreq * (1.0 + 0.85 * exp(-t * 22.0))
            phase += TWO_PI * pitch / sr
            val env = (1.0 - exp(-t * 120.0)) * exp(-t * 3.4)
            buf[idx] += (sin(phase) * env * amp).toFloat()
        }
    }
}
