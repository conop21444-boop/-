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
}
