package com.example.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val TAG = "GeminiNaturalTts"
private const val TTS_MODEL = "gemini-3.1-flash-tts-preview"
private const val TTS_TIMEOUT_MS = 10_000L
private const val DEFAULT_SAMPLE_RATE = 24000

/**
 * Human-like natural Egyptian-Arabic voice synthesis powered by Gemini Flash TTS
 * (`gemini-3.1-flash-tts-preview`) via Firebase AI Logic (no API key or billing needed).
 *
 * Streams raw 24kHz 16-bit mono PCM audio directly into AudioTrack for low-latency, warm speech.
 * Automatically invokes [onFallbackToLocal] if offline or if synthesis fails/times out.
 */
class GeminiNaturalTts(private val scope: CoroutineScope) {

    private var activeJob: Job? = null
    @Volatile
    private var activeTrack: AudioTrack? = null

    fun stop() {
        activeJob?.cancel()
        activeJob = null
        releaseTrack()
    }

    private fun releaseTrack() {
        val t = activeTrack ?: return
        activeTrack = null
        runCatching {
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                t.pause()
                t.flush()
            }
            t.stop()
            t.release()
        }
    }

    @OptIn(PublicPreviewAPI::class)
    fun speak(
        text: String,
        tone: String,
        onStart: () -> Unit,
        onComplete: () -> Unit,
        onFallbackToLocal: () -> Unit
    ) {
        val clean = text.trim()
        if (clean.isBlank()) {
            onComplete()
            return
        }
        stop()

        val voiceName = when (tone) {
            "deep" -> "Charon" // Calm, composed, deep JARVIS-style voice
            "fast" -> "Puck"   // Energetic, crisp voice
            else -> "Kore"     // Warm, balanced natural voice
        }

        val styledPrompt = when (tone) {
            "deep" -> "اقرأ الجملة التالية بصوت هادئ وطبيعي وودود وبلكنة مصرية قريبة للقلب:\n$clean"
            "fast" -> "اقرأ الجملة التالية بسرعة طبيعية وحيوية وبلكنة مصرية:\n$clean"
            else -> "اقرأ الجملة التالية بصوت بشري طبيعي ودافئ وبلكنة مصرية:\n$clean"
        }

        val job = scope.launch(Dispatchers.IO) {
            val myJob = currentCoroutineContext()[Job]
            var startedAudio = false
            var localTrack: AudioTrack? = null
            try {
                val model = Firebase.ai.generativeModel(
                    modelName = TTS_MODEL,
                    generationConfig = generationConfig {
                        responseModalities = listOf(ResponseModality.AUDIO)
                        speechConfig = SpeechConfig(voice = Voice(voiceName))
                    }
                )

                val audioResult = withTimeout(TTS_TIMEOUT_MS) {
                    val response = model.generateContent(styledPrompt)
                    val part = response.candidates.firstOrNull()
                        ?.content?.parts
                        ?.filterIsInstance<InlineDataPart>()
                        ?.firstOrNull { it.mimeType.startsWith("audio/") }
                    part?.let { it.inlineData to it.mimeType }
                }

                val pcmBytes = audioResult?.first
                val mimeType = audioResult?.second.orEmpty()
                if (pcmBytes == null || pcmBytes.isEmpty()) {
                    Log.w(TAG, "Gemini TTS returned empty audio; falling back to local TTS")
                    if (activeJob === myJob) {
                        withContext(Dispatchers.Main) { onFallbackToLocal() }
                    }
                    return@launch
                }

                val sampleRate = Regex("rate=(\\d+)").find(mimeType)
                    ?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?.takeIf { it in 8000..48000 }
                    ?: DEFAULT_SAMPLE_RATE

                // Skip 44-byte WAV header if returned as audio/wav, otherwise play raw PCM directly
                val isWav = pcmBytes.size > 44 &&
                    pcmBytes[0] == 'R'.code.toByte() &&
                    pcmBytes[1] == 'I'.code.toByte() &&
                    pcmBytes[2] == 'F'.code.toByte() &&
                    pcmBytes[3] == 'F'.code.toByte()
                val offset = if (isWav) 44 else 0
                val playLen = pcmBytes.size - offset
                if (playLen <= 0) {
                    if (activeJob === myJob) {
                        withContext(Dispatchers.Main) { onFallbackToLocal() }
                    }
                    return@launch
                }

                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(minBuf, minOf(playLen, 32768)))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                if (activeJob !== myJob) {
                    runCatching { track.release() }
                    return@launch
                }
                localTrack = track
                activeTrack = track
                withContext(Dispatchers.Main) {
                    if (activeJob === myJob) onStart()
                }
                startedAudio = true
                track.play()

                var pos = offset
                val chunkSize = 4096
                while (pos < pcmBytes.size && activeJob === myJob) {
                    val toWrite = minOf(chunkSize, pcmBytes.size - pos)
                    val written = track.write(pcmBytes, pos, toWrite)
                    if (written <= 0) break
                    pos += written
                }

                // Wait for AudioTrack playback head to drain so the final word is never clipped
                val totalFrames = playLen / 2L
                val maxDrainMs = ((totalFrames * 1000L) / sampleRate).coerceIn(200L, 12_000L)
                var waitedMs = 0L
                while (activeJob === myJob && waitedMs < maxDrainMs) {
                    val playedFrames = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }
                        .getOrDefault(totalFrames)
                    if (playedFrames >= totalFrames) break
                    delay(40L)
                    waitedMs += 40L
                }
                if (activeTrack === localTrack) releaseTrack()
                if (activeJob === myJob) {
                    withContext(Dispatchers.Main) { onComplete() }
                }
            } catch (e: CancellationException) {
                if (activeTrack === localTrack) releaseTrack()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gemini natural TTS failed (${e.javaClass.simpleName}): ${e.message}")
                if (activeTrack === localTrack) releaseTrack()
                if (activeJob === myJob) {
                    withContext(Dispatchers.Main) {
                        if (startedAudio) onComplete() else onFallbackToLocal()
                    }
                }
            }
        }
        activeJob = job
    }
}
