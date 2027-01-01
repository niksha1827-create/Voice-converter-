package com.example.audio

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class DecodedPcm(
    val samples: ShortArray,
    val sampleRate: Int,
    val channels: Int
) {
    val durationMs: Long
        get() = if (sampleRate <= 0 || channels <= 0) 0L
        else (samples.size.toLong() * 1000L) / (sampleRate.toLong() * channels.toLong())
}

object WavUtils {
    const val DEFAULT_SAMPLE_RATE = 24000

    /**
     * Parses a RIFF/WAV byte array or falls back to treating raw bytes as 16-bit signed LE mono PCM.
     */
    fun decodeToMonoPcm(bytes: ByteArray, defaultSampleRate: Int = DEFAULT_SAMPLE_RATE): DecodedPcm {
        if (bytes.size >= 44 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
        ) {
            var sampleRate = defaultSampleRate
            var channels = 1
            var bitsPerSample = 16
            var dataOffset = -1
            var dataSize = 0
            var offset = 12
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

            while (offset + 8 <= bytes.size) {
                val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
                val chunkSize = buf.getInt(offset + 4)
                if (chunkSize < 0) break
                val bodyStart = offset + 8
                if (chunkId == "fmt " && bodyStart + 16 <= bytes.size) {
                    channels = buf.getShort(bodyStart + 2).toInt().coerceAtLeast(1)
                    sampleRate = buf.getInt(bodyStart + 4).coerceAtLeast(8000)
                    bitsPerSample = buf.getShort(bodyStart + 14).toInt().coerceAtLeast(8)
                } else if (chunkId == "data") {
                    dataOffset = bodyStart
                    dataSize = min(chunkSize, bytes.size - bodyStart)
                    break
                }
                offset = bodyStart + chunkSize + (chunkSize and 1)
            }

            if (dataOffset >= 0 && dataSize >= 2 && bitsPerSample == 16) {
                val frameCount = dataSize / (2 * channels)
                val mono = ShortArray(frameCount)
                var pos = dataOffset
                for (i in 0 until frameCount) {
                    var sum = 0
                    for (ch in 0 until channels) {
                        val s = (bytes[pos].toInt() and 0xFF) or (bytes[pos + 1].toInt() shl 8)
                        sum += s.toShort().toInt()
                        pos += 2
                    }
                    mono[i] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                return DecodedPcm(mono, sampleRate, 1)
            }
        }

        // Raw 16-bit LE mono PCM
        val sampleCount = bytes.size / 2
        val samples = ShortArray(sampleCount)
        for (i in 0 until sampleCount) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt() shl 8
            samples[i] = (lo or hi).toShort()
        }
        return DecodedPcm(samples, defaultSampleRate, 1)
    }

    /**
     * Concatenates multiple PCM chunks with a natural pause between chunks and resamples if needed.
     */
    fun concatenateWithPause(
        chunks: List<DecodedPcm>,
        pauseMs: Int = 260,
        targetSampleRate: Int = DEFAULT_SAMPLE_RATE
    ): DecodedPcm {
        if (chunks.isEmpty()) return DecodedPcm(ShortArray(0), targetSampleRate, 1)
        val pauseSamples = ((targetSampleRate.toLong() * pauseMs) / 1000L).toInt()
        val normalized = chunks.map { chunk ->
            if (chunk.sampleRate == targetSampleRate) chunk.samples
            else resampleLinear(chunk.samples, chunk.sampleRate, targetSampleRate)
        }
        val totalSize = normalized.sumOf { it.size } + pauseSamples * (normalized.size - 1).coerceAtLeast(0)
        val merged = ShortArray(totalSize)
        var cursor = 0
        normalized.forEachIndexed { idx, arr ->
            System.arraycopy(arr, 0, merged, cursor, arr.size)
            cursor += arr.size
            if (idx < normalized.lastIndex) {
                cursor += pauseSamples
            }
        }
        return DecodedPcm(merged, targetSampleRate, 1)
    }

    private fun resampleLinear(input: ShortArray, fromRate: Int, toRate: Int): ShortArray {
        if (input.isEmpty() || fromRate <= 0 || fromRate == toRate) return input
        val ratio = fromRate.toDouble() / toRate.toDouble()
        val outLength = (input.size / ratio).toInt().coerceAtLeast(1)
        val out = ShortArray(outLength)
        for (i in 0 until outLength) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, input.lastIndex)
            val idx1 = (idx0 + 1).coerceIn(0, input.lastIndex)
            val frac = srcPos - idx0
            val val0 = input[idx0].toDouble()
            val val1 = input[idx1].toDouble()
            out[i] = (val0 + (val1 - val0) * frac)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    fun writeWavFile(file: File, samples: ShortArray, sampleRate: Int = DEFAULT_SAMPLE_RATE, channels: Int = 1) {
        file.parentFile?.mkdirs()
        val pcmBytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            pcmBytes[i * 2] = (v and 0xFF).toByte()
            pcmBytes[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        val header = buildWavHeader(pcmBytes.size, sampleRate, channels, 16)
        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcmBytes)
        }
    }

    fun toWavBytes(samples: ShortArray, sampleRate: Int = DEFAULT_SAMPLE_RATE, channels: Int = 1): ByteArray {
        val pcmSize = samples.size * 2
        val baos = ByteArrayOutputStream(44 + pcmSize)
        baos.write(buildWavHeader(pcmSize, sampleRate, channels, 16))
        val pcmBytes = ByteArray(pcmSize)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            pcmBytes[i * 2] = (v and 0xFF).toByte()
            pcmBytes[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        baos.write(pcmBytes)
        return baos.toByteArray()
    }

    private fun buildWavHeader(
        pcmDataSize: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcmDataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort()) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmDataSize)
        }.array()
    }

    /**
     * Extracts normalized waveform peaks (0.12f..1.0f) for rendering audio visualizers.
     */
    fun extractWaveform(file: File, barCount: Int = 48): List<Float> {
        if (!file.exists() || file.length() <= 44L) return defaultWaveform(barCount)
        return runCatching {
            val bytes = file.readBytes()
            val pcm = decodeToMonoPcm(bytes)
            extractWaveform(pcm.samples, barCount)
        }.getOrElse { defaultWaveform(barCount) }
    }

    fun extractWaveform(samples: ShortArray, barCount: Int = 48): List<Float> {
        if (samples.isEmpty() || barCount <= 0) return defaultWaveform(barCount)
        val bucketSize = max(1, samples.size / barCount)
        val rmsList = FloatArray(barCount)
        var maxRms = 1e-4f
        for (b in 0 until barCount) {
            val start = b * bucketSize
            val end = min(samples.size, start + bucketSize)
            if (start >= end) continue
            var sumSq = 0.0
            val step = max(1, (end - start) / 160)
            var count = 0
            var i = start
            while (i < end) {
                val norm = abs(samples[i].toDouble()) / 32768.0
                sumSq += norm * norm
                count++
                i += step
            }
            val rms = if (count > 0) sqrt(sumSq / count).toFloat() else 0f
            rmsList[b] = rms
            if (rms > maxRms) maxRms = rms
        }
        return rmsList.map { ((it / maxRms).coerceIn(0f, 1f) * 0.85f + 0.15f) }
    }

    fun defaultWaveform(barCount: Int = 48): List<Float> =
        List(barCount) { idx ->
            val t = idx.toDouble() / barCount.coerceAtLeast(1)
            (0.28 + 0.45 * abs(kotlin.math.sin(t * Math.PI * 3.5)) *
                (0.55 + 0.45 * kotlin.math.sin(t * Math.PI))).toFloat().coerceIn(0.15f, 0.95f)
        }

    fun formatDuration(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return "%d:%02d".format(minutes, seconds)
    }

    fun sanitizeFileBaseName(title: String): String {
        val cleaned = title.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(40)
        return cleaned.ifBlank { "kathavoice_story" }
    }
}
