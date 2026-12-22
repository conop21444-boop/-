package com.example

import com.example.media.PcmWavEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmWavEncoderTest {

    @Test
    fun `rms of silence is zero`() {
        val silence = ShortArray(1024) { 0 }
        val rms = PcmWavEncoder.computeRms(silence, silence.size)
        assertEquals(0.0, rms, 0.0001)
    }

    @Test
    fun `rms of steady signal matches amplitude`() {
        val samples = ShortArray(1024) { if (it % 2 == 0) 2000 else -2000 }
        val rms = PcmWavEncoder.computeRms(samples, samples.size)
        assertEquals(2000.0, rms, 0.01)
    }

    @Test
    fun `wav header is valid 16khz mono pcm16`() {
        val sampleCount = 1600
        val samples = ShortArray(sampleCount) { (it * 5).toShort() }
        val wav = PcmWavEncoder.encodeToWav(samples, sampleCount)

        assertEquals(44 + sampleCount * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + sampleCount * 2, bb.getInt(4))
        assertEquals(1.toShort(), bb.getShort(20)) // PCM format
        assertEquals(1.toShort(), bb.getShort(22)) // Mono
        assertEquals(16000, bb.getInt(24)) // Sample rate
        assertEquals(16.toShort(), bb.getShort(34)) // Bits per sample
        assertEquals(sampleCount * 2, bb.getInt(40)) // Data chunk size
        assertTrue(wav[44] == 0.toByte() && wav[45] == 0.toByte())
    }

    @Test
    fun `resamples 48khz mono pcm cleanly to 16khz`() {
        val input48k = ShortArray(4800) { (it % 1000).toShort() }
        val out16k = PcmWavEncoder.resampleTo16k(input48k, input48k.size, 48000)
        assertEquals(1600, out16k.size)
        assertEquals(input48k[0], out16k[0])
        assertEquals(input48k[300], out16k[100])
    }

    @Test
    fun `downmixes stereo pcm cleanly to mono`() {
        val stereo = shortArrayOf(1000, 3000, -2000, 2000, 500, 500)
        val mono = PcmWavEncoder.downmixStereoToMono(stereo, stereo.size)
        assertEquals(3, mono.size)
        assertEquals(2000.toShort(), mono[0])
        assertEquals(0.toShort(), mono[1])
        assertEquals(500.toShort(), mono[2])
    }

    @Test
    fun `boosts quiet speech safely and leaves pure silence untouched`() {
        val quiet = shortArrayOf(100, -200, 1000, -1000)
        val boosted = PcmWavEncoder.normalizeAndBoostSpeech(quiet)
        assertTrue(PcmWavEncoder.computePeak(boosted, boosted.size) >= 12000)

        val silence = shortArrayOf(0, 5, -3, 0)
        val keptSilent = PcmWavEncoder.normalizeAndBoostSpeech(silence)
        assertEquals(5.toShort(), keptSilent[1])
    }

    @Test
    fun `anti-aliased resampler reduces high-frequency hiss and keeps exact output length`() {
        // 20 kHz sine-like alternating signal at 48 kHz should be heavily attenuated by low-pass anti-aliasing
        val input48k = ShortArray(4800) { if (it % 2 == 0) 10000 else -10000 }
        val out16k = PcmWavEncoder.resampleTo16kAntiAliased(input48k, input48k.size, 48000)
        assertEquals(1600, out16k.size)
        assertTrue(PcmWavEncoder.computeRms(out16k) < 4000.0)
    }

    @Test
    fun `high-pass filter strips DC offset and low rumble`() {
        val dcSignal = ShortArray(4800) { 12000 }
        val filtered = PcmWavEncoder.removeDcAndHighPass(dcSignal, dcSignal.size, 48000)
        assertTrue(PcmWavEncoder.computeRms(filtered) < 50.0)
    }

    @Test
    fun `prepareSpeechAudio gently boosts quiet speech max 3_5x and ignores loud or silent clips`() {
        // Quiet 1 kHz-ish speech at 48 kHz
        val quiet = ShortArray(4800) { (1200.0 * kotlin.math.sin(2.0 * Math.PI * 1000.0 * it / 48000.0)).toInt().toShort() }
        val preparedQuiet = PcmWavEncoder.prepareSpeechAudio(quiet, quiet.size, 48000)
        val gainRatio = PcmWavEncoder.computeRms(preparedQuiet) / PcmWavEncoder.computeRms(quiet)
        assertTrue("Expected gentle boost between 1.5x and 3.6x, got $gainRatio", gainRatio in 1.5..3.6)

        // Silence stays quiet (not blasted 16x into noise!)
        val noiseFloor = ShortArray(4800) { if (it % 2 == 0) 20 else -20 }
        val preparedNoise = PcmWavEncoder.prepareSpeechAudio(noiseFloor, noiseFloor.size, 48000)
        assertTrue(PcmWavEncoder.computePeak(preparedNoise) <= 40)

        // Already-loud audio is not boosted/distorted
        val loud = ShortArray(4800) { (22000.0 * kotlin.math.sin(2.0 * Math.PI * 1000.0 * it / 48000.0)).toInt().toShort() }
        val preparedLoud = PcmWavEncoder.prepareSpeechAudio(loud, loud.size, 48000)
        assertTrue(PcmWavEncoder.computePeak(preparedLoud) <= 23000)
    }

    @Test
    fun `trimEdgeSilence removes long dead silence while preserving natural edge padding`() {
        val sampleRate = 16000
        val samples = ShortArray(sampleRate * 2) // 2s total: 0.7s silence + 0.6s speech + 0.7s silence
        for (i in (sampleRate * 0.7).toInt() until (sampleRate * 1.3).toInt()) {
            samples[i] = (4000.0 * kotlin.math.sin(2.0 * Math.PI * 800.0 * i / sampleRate)).toInt().toShort()
        }
        val trimmed = PcmWavEncoder.trimEdgeSilence(samples, samples.size, sampleRate, silenceRmsThreshold = 80.0, paddingMs = 120)
        assertTrue("Expected trimmed length (~13440) < 16000, got ${trimmed.size}", trimmed.size in 12000..16000)
    }

    @Test
    fun `zeroCrossingRate and AdaptiveNoiseFloor separate speech from hiss and steady music`() {
        val speechLike = ShortArray(1600) { (2000.0 * kotlin.math.sin(2.0 * Math.PI * 600.0 * it / 16000.0)).toInt().toShort() }
        val hissLike = ShortArray(1600) { if (it % 2 == 0) 2000 else -2000 }
        val zcrSpeech = PcmWavEncoder.computeZeroCrossingRate(speechLike)
        val zcrHiss = PcmWavEncoder.computeZeroCrossingRate(hissLike)
        assertTrue("Speech ZCR should be moderate, got $zcrSpeech", zcrSpeech in 0.02..0.25)
        assertTrue("Hiss ZCR should be very high, got $zcrHiss", zcrHiss > 0.8)

        val floor = com.example.media.AdaptiveNoiseFloor(initialFloor = 45.0)
        // Steady background music raises floor slightly without firing speech when below threshold
        repeat(20) {
            floor.classifySpeechFrame(speechBandRms = 140.0, peak = 280, zcr = 0.08, userBaseThreshold = 200.0)
        }
        assertTrue("Floor should adapt above initial 45, got ${floor.floorRms}", floor.floorRms > 80.0)
        // Clear speech well above music triggers true
        assertTrue(floor.classifySpeechFrame(speechBandRms = 600.0, peak = 1800, zcr = 0.08, userBaseThreshold = 200.0))
        // Pure hiss fails ZCR gate even when loud
        assertTrue(!floor.classifySpeechFrame(speechBandRms = 1200.0, peak = 2800, zcr = 0.90, userBaseThreshold = 200.0))
    }
}
