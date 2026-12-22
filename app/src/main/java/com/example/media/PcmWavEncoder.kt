package com.example.media

import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

object PcmWavEncoder {
    const val SAMPLE_RATE_HZ = 16000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16

    /**
     * Computes Root Mean Square (RMS) energy of 16-bit signed PCM samples.
     * Returns value in range 0.0 .. 32768.0.
     */
    fun computeRms(samples: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sumSquares = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sumSquares += s * s
        }
        return sqrt(sumSquares / count)
    }

    /**
     * Computes peak absolute amplitude of 16-bit signed PCM samples.
     */
    fun computePeak(samples: ShortArray, count: Int): Int {
        var peak = 0
        for (i in 0 until count) {
            val a = abs(samples[i].toInt())
            if (a > peak) peak = a
        }
        return peak
    }

    /**
     * Linearly resamples mono 16-bit PCM from any higher sample rate (e.g. 48000 / 44100 Hz)
     * down to 16000 Hz so Gemini receives compact, standard speech audio.
     */
    fun resampleTo16k(
        samples: ShortArray,
        sampleCount: Int,
        inputSampleRate: Int
    ): ShortArray {
        if (sampleCount <= 0 || inputSampleRate == SAMPLE_RATE_HZ) {
            return samples.copyOf(sampleCount.coerceAtLeast(0))
        }
        val ratio = inputSampleRate.toDouble() / SAMPLE_RATE_HZ.toDouble()
        val outputLength = (sampleCount / ratio).toInt().coerceAtLeast(1)
        val out = ShortArray(outputLength)
        for (i in 0 until outputLength) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, sampleCount - 1)
            val idx1 = (idx0 + 1).coerceIn(0, sampleCount - 1)
            val frac = srcPos - idx0
            val interpolated = samples[idx0] * (1.0 - frac) + samples[idx1] * frac
            out[i] = interpolated.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * Downmixes interleaved 16-bit stereo PCM (L, R, L, R...) to mono 16-bit PCM.
     */
    fun downmixStereoToMono(samples: ShortArray, sampleCount: Int): ShortArray {
        val frames = sampleCount / 2
        if (frames <= 0) return ShortArray(0)
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            val l = samples[i * 2].toInt()
            val r = samples[i * 2 + 1].toInt()
            out[i] = ((l + r) / 2).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * Automatically boosts quiet/whispered mono PCM speech toward [targetPeak] (clamped safely)
     * so low-volume, muffled, or music-competing English words are much easier to recognize.
     * Leaves pure digital silence (peak < 18) untouched so static noise is never amplified.
     */
    fun normalizeAndBoostSpeech(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        targetPeak: Int = 26000,
        maxGain: Double = 14.0
    ): ShortArray {
        val len = sampleCount.coerceIn(0, samples.size)
        if (len == 0) return ShortArray(0)
        val peak = computePeak(samples, len)
        if (peak < 18) return samples.copyOf(len)

        val gain = (targetPeak.toDouble() / peak.toDouble()).coerceIn(1.0, maxGain)
        if (gain <= 1.05) return samples.copyOf(len)

        val out = ShortArray(len)
        for (i in 0 until len) {
            val boosted = (samples[i] * gain).toInt()
            out[i] = boosted.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * RMS-aware soft-limited automatic gain control (AGC) for live video speech.
     * Unlike peak-only normalization, quiet spoken words still get lifted cleanly even when
     * a single loud clap, laugh, or music beat hits near full scale in the same clip.
     */
    fun boostSpeechForClarity(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        targetRms: Double = 4800.0,
        maxGain: Double = 16.0
    ): ShortArray {
        val len = sampleCount.coerceIn(0, samples.size)
        if (len == 0) return ShortArray(0)
        val rms = computeRms(samples, len)
        val peak = computePeak(samples, len)
        if (peak < 16 || rms < 6.0) return samples.copyOf(len)

        val gain = (targetRms / rms).coerceIn(1.0, maxGain)
        if (gain <= 1.05) return samples.copyOf(len)

        val knee = 24000.0
        val head = 32767.0 - knee
        val out = ShortArray(len)
        for (i in 0 until len) {
            val x = samples[i] * gain
            val ax = abs(x)
            val shaped = if (ax <= knee) {
                x
            } else {
                val excess = (ax - knee) / head
                val compressed = knee + head * (excess / (1.0 + excess))
                if (x >= 0) compressed else -compressed
            }
            out[i] = shaped.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * Encodes 16-bit signed little-endian PCM shorts into a standard RIFF/WAVE byte array.
     */
    fun encodeToWav(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRate: Int = SAMPLE_RATE_HZ,
        channels: Int = CHANNELS,
        bitsPerSample: Int = BITS_PER_SAMPLE
    ): ByteArray {
        val dataSize = sampleCount * 2
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val totalDataLen = 36 + dataSize

        val out = ByteArrayOutputStream(44 + dataSize)

        fun writeString(s: String) {
            out.write(s.toByteArray(Charsets.US_ASCII))
        }

        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF)
            out.write((v shr 24) and 0xFF)
        }

        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }

        writeString("RIFF")
        writeIntLE(totalDataLen)
        writeString("WAVE")

        writeString("fmt ")
        writeIntLE(16)
        writeShortLE(1)
        writeShortLE(channels)
        writeIntLE(sampleRate)
        writeIntLE(byteRate)
        writeShortLE(blockAlign)
        writeShortLE(bitsPerSample)

        writeString("data")
        writeIntLE(dataSize)
        for (i in 0 until sampleCount) {
            writeShortLE(samples[i].toInt())
        }

        return out.toByteArray()
    }
}
