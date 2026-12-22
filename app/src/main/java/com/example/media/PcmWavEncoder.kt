package com.example.media

import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object PcmWavEncoder {
    const val SAMPLE_RATE_HZ = 16000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16

    /**
     * Computes Root Mean Square (RMS) energy of 16-bit signed PCM samples.
     * Returns value in range 0.0 .. 32768.0.
     */
    fun computeRms(samples: ShortArray, count: Int = samples.size): Double {
        val len = count.coerceIn(0, samples.size)
        if (len <= 0) return 0.0
        var sumSquares = 0.0
        for (i in 0 until len) {
            val s = samples[i].toDouble()
            sumSquares += s * s
        }
        return sqrt(sumSquares / len)
    }

    /**
     * Computes peak absolute amplitude of 16-bit signed PCM samples.
     */
    fun computePeak(samples: ShortArray, count: Int = samples.size): Int {
        val len = count.coerceIn(0, samples.size)
        var peak = 0
        for (i in 0 until len) {
            val a = abs(samples[i].toInt())
            if (a > peak) peak = a
        }
        return peak
    }

    /**
     * Computes Zero-Crossing Rate (0.0 .. 1.0).
     * Human speech sits roughly in 0.015 .. 0.36; pure DC/sub-bass hum is near 0.0,
     * while pure white hiss/cymbal wash climbs > 0.42.
     */
    fun computeZeroCrossingRate(samples: ShortArray, count: Int = samples.size): Double {
        val len = count.coerceIn(0, samples.size)
        if (len < 2) return 0.0
        var crossings = 0
        var prev = samples[0].toInt()
        for (i in 1 until len) {
            val cur = samples[i].toInt()
            if ((prev >= 0 && cur < 0) || (prev < 0 && cur >= 0)) {
                crossings++
            }
            prev = cur
        }
        return crossings.toDouble() / (len - 1).toDouble()
    }

    /**
     * Removes DC offset and applies a clean single-pole high-pass filter (~95 Hz by default)
     * so low-frequency rumble, background bass beats, and hum stop masking spoken consonants.
     */
    fun removeDcAndHighPass(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRate: Int = SAMPLE_RATE_HZ,
        cutoffHz: Double = 95.0
    ): ShortArray {
        val len = sampleCount.coerceIn(0, samples.size)
        if (len == 0) return ShortArray(0)

        var mean = 0.0
        for (i in 0 until len) mean += samples[i]
        mean /= len

        val dt = 1.0 / sampleRate.coerceAtLeast(8000)
        val rc = 1.0 / (2.0 * PI * cutoffHz.coerceAtLeast(20.0))
        val alpha = rc / (rc + dt)

        val out = ShortArray(len)
        var prevIn = 0.0
        var prevOut = 0.0
        for (i in 0 until len) {
            val x = samples[i] - mean
            val y = alpha * (prevOut + x - prevIn)
            prevIn = x
            prevOut = y
            out[i] = y.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * Gentle high-frequency clarity lift (mild pre-emphasis coefficient 0.25) applied on 16kHz speech
     * so soft English consonants (t, k, p, f, s, sh, th) remain crisp without adding harsh hiss.
     */
    private fun applyMildSpeechClarity(samples: ShortArray): ShortArray {
        if (samples.size < 2) return samples
        val coeff = 0.22
        val out = ShortArray(samples.size)
        out[0] = samples[0]
        for (i in 1 until samples.size) {
            val v = samples[i] - coeff * samples[i - 1]
            out[i] = v.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * Trims excess leading and trailing silence while preserving [paddingMs] of natural edge audio
     * so opening and closing consonants are never clipped and Gemini receives compact, fast WAV payloads.
     */
    fun trimEdgeSilence(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRate: Int = SAMPLE_RATE_HZ,
        silenceRmsThreshold: Double = 70.0,
        paddingMs: Int = 120
    ): ShortArray {
        val len = sampleCount.coerceIn(0, samples.size)
        if (len == 0) return ShortArray(0)

        val windowSize = (sampleRate * 20 / 1000).coerceAtLeast(16) // 20ms windows
        if (len <= windowSize * 3) return samples.copyOf(len)

        var firstActive = -1
        var lastActive = -1
        var pos = 0
        while (pos < len) {
            val end = min(pos + windowSize, len)
            var sumSq = 0.0
            for (i in pos until end) {
                val s = samples[i].toDouble()
                sumSq += s * s
            }
            val rms = sqrt(sumSq / (end - pos))
            if (rms >= silenceRmsThreshold) {
                if (firstActive < 0) firstActive = pos
                lastActive = end
            }
            pos = end
        }

        if (firstActive < 0 || lastActive <= firstActive) {
            return ShortArray(0)
        }

        val padSamples = (sampleRate * paddingMs / 1000).coerceAtLeast(0)
        val start = max(0, firstActive - padSamples)
        val end = min(len, lastActive + padSamples)
        return samples.copyOfRange(start, end)
    }

    /**
     * Computes high-passed speech-band RMS quickly for a short frame (e.g. 50–100ms)
     * so heavy bass music or DC offset does not falsely trigger voice detection.
     */
    fun computeSpeechBandRms(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRate: Int = 48000
    ): Double {
        val len = sampleCount.coerceIn(0, samples.size)
        if (len < 2) return 0.0
        val dt = 1.0 / sampleRate.coerceAtLeast(8000)
        val rc = 1.0 / (2.0 * PI * 120.0)
        val alpha = rc / (rc + dt)
        var prevIn = samples[0].toDouble()
        var prevOut = 0.0
        var sumSq = 0.0
        for (i in 1 until len) {
            val x = samples[i].toDouble()
            val y = alpha * (prevOut + x - prevIn)
            prevIn = x
            prevOut = y
            sumSq += y * y
        }
        return sqrt(sumSq / (len - 1))
    }

    /**
     * Linearly resamples mono 16-bit PCM from any higher sample rate down to 16000 Hz.
     * Kept for exact backwards compatibility with callers/tests expecting linear indexing.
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
     * Anti-aliased downsampler to 16000 Hz using a weighted low-pass triangular filter
     * across each decimation window. Prevents high-frequency hiss/cymbals/sibilants from aliasing
     * into the speech band when converting 48kHz or 44.1kHz YouTube audio to 16kHz.
     */
    fun resampleTo16kAntiAliased(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        inputSampleRate: Int
    ): ShortArray {
        val len = sampleCount.coerceIn(0, samples.size)
        if (len <= 0 || inputSampleRate == SAMPLE_RATE_HZ) {
            return samples.copyOf(len)
        }
        if (inputSampleRate < SAMPLE_RATE_HZ) {
            return resampleTo16k(samples, len, inputSampleRate)
        }

        val ratio = inputSampleRate.toDouble() / SAMPLE_RATE_HZ.toDouble()
        val outputLength = (len / ratio).toInt().coerceAtLeast(1)
        val out = ShortArray(outputLength)
        val halfWin = (ratio * 0.75).coerceAtLeast(1.0)

        for (i in 0 until outputLength) {
            val center = i * ratio
            val start = (center - halfWin).toInt().coerceIn(0, len - 1)
            val end = (center + halfWin).toInt().coerceAtLeast(start).coerceIn(0, len - 1)
            var weightedSum = 0.0
            var weightTotal = 0.0
            for (j in start..end) {
                val dist = abs(j - center)
                val w = (1.0 - dist / (halfWin + 0.5)).coerceAtLeast(0.0)
                weightedSum += samples[j] * w
                weightTotal += w
            }
            val value = if (weightTotal > 0.0) weightedSum / weightTotal else samples[start].toDouble()
            out[i] = value.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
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
     * Automatically boosts quiet mono PCM speech toward [targetPeak] (clamped safely).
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
     * Prime studio-clean preprocessing for internal digital video playback audio:
     * 1) Removes DC offset & low-frequency rumble/bass (< 95 Hz).
     * 2) Resamples cleanly to 16 kHz with anti-aliasing so consonants stay sharp.
     * 3) Applies mild consonant clarity pre-emphasis (only when real speech is present).
     * 4) Gently lifts genuinely quiet speech (MAX 3.5x) without clipping or blasting noise.
     * 5) Trims dead leading/trailing silence (keeps 120ms edge padding) for faster uploads.
     */
    fun prepareSpeechAudio(
        monoSamples: ShortArray,
        sampleCount: Int = monoSamples.size,
        inputSampleRate: Int
    ): ShortArray {
        val len = sampleCount.coerceIn(0, monoSamples.size)
        if (len == 0) return ShortArray(0)

        val filtered = removeDcAndHighPass(monoSamples, len, inputSampleRate, cutoffHz = 95.0)
        val resampled = resampleTo16kAntiAliased(filtered, filtered.size, inputSampleRate)

        val prePeak = computePeak(resampled, resampled.size)
        val preRms = computeRms(resampled, resampled.size)
        if (prePeak < 220 || preRms < 40.0) {
            return resampled
        }

        val trimmed = trimEdgeSilence(resampled, resampled.size, SAMPLE_RATE_HZ, silenceRmsThreshold = max(55.0, preRms * 0.14), paddingMs = 120)
        val working = if (trimmed.size >= SAMPLE_RATE_HZ / 3) trimmed else resampled
        val clarified = applyMildSpeechClarity(working)

        val peak = computePeak(clarified, clarified.size)
        val rms = computeRms(clarified, clarified.size)
        if (peak < 220 || rms < 40.0 || peak >= 16000) {
            return clarified
        }

        val gainForPeak = 24000.0 / peak.toDouble()
        val gainForRms = 2600.0 / rms
        val safeGain = min(min(gainForPeak, gainForRms), 3.5).coerceAtLeast(1.0)
        if (safeGain <= 1.08) return clarified

        val out = ShortArray(clarified.size)
        for (i in clarified.indices) {
            val v = (clarified[i] * safeGain).toInt()
            out[i] = v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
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
