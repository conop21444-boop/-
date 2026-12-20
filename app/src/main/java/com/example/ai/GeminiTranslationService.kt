package com.example.ai

import android.util.Log
import com.example.data.TranslatedWord
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiTranslation"
private const val FAST_AUDIO_MODEL = "gemini-3.5-flash-lite"
private const val FALLBACK_MODEL = "gemini-4-hydrogen"
private const val PRIMARY_TIMEOUT_MS = 18_000L
private const val FALLBACK_TIMEOUT_MS = 30_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

class GeminiTranslationService {

    private val wordItemSchema = Schema.obj(
        properties = mapOf(
            "englishWord" to Schema.string(description = "The exact spoken English/Franco word, idiom, or technical term."),
            "baladiMeaning" to Schema.string(description = "Everyday Egyptian Arabic (بالبلدي) meaning — short and punchy, 1 to 4 words."),
            "fushaMeaning" to Schema.string(description = "Concise Modern Standard Arabic (فصحى) meaning — 1 to 4 words."),
            "simpleExplanation" to Schema.string(description = "One short, super-clear sentence in everyday Egyptian Arabic explaining what this term actually means and its intent in the video.")
        )
    )

    private val translationResponseSchema = Schema.obj(
        properties = mapOf(
            "words" to Schema.array(
                items = wordItemSchema,
                description = "Unique English, Franco, slang, or technical terms heard in the video clip. Empty array if none are present."
            )
        )
    )

    private val systemPrompt = content {
        text(
            """
            You are a friendly Egyptian Arabic translator and explainer for the app "يا عم اتكلم عربي".
            You listen to short clips from social media videos (YouTube, TikTok, Instagram Reels, etc.).

            For EACH unique English word, Franco-Arab expression, slang phrase, or technical/business term actually spoken in the clip, return:
            1) englishWord: the exact spoken word or short phrase.
            2) baladiMeaning: everyday natural Egyptian Arabic (بالبلدي المصري) — short, 1-4 words.
            3) fushaMeaning: crisp Modern Standard Arabic (الفصحى) — short, 1-4 words.
            4) simpleExplanation: ONE clear, warm Egyptian Arabic sentence (max 14 words) explaining the meaning and intent so the viewer immediately understands what the speaker means.

            Strict rules:
            - Extract ONLY terms actually spoken in this clip (never hallucinate).
            - If the video is fully in English, pick up to 5 important / non-obvious words or idioms spoken in the clip.
            - If the clip is silence, music only, or plain simple Arabic with no foreign/technical terms, return an empty "words" array.
            - Maximum 6 terms per clip.
            """.trimIndent()
        )
    }

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = translationResponseSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val fastAudioModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FAST_AUDIO_MODEL,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in message }
        }
        return false
    }

    private suspend fun executeJsonPrompt(promptContent: Content): List<TranslatedWord> {
        val rawJson = try {
            withTimeout(PRIMARY_TIMEOUT_MS) {
                streamToText(fastAudioModel, promptContent)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Fast audio model timed out; failing over to $FALLBACK_MODEL", e)
            withTimeout(FALLBACK_TIMEOUT_MS) {
                streamToText(fallbackModel, promptContent)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Fast audio model hit transient error; failing over to $FALLBACK_MODEL", e)
            withTimeout(FALLBACK_TIMEOUT_MS) {
                streamToText(fallbackModel, promptContent)
            }
        }

        if (rawJson.isBlank()) return emptyList()
        return parseWordsJson(rawJson)
    }

    private suspend fun streamToText(model: GenerativeModel, promptContent: Content): String {
        val buffer = StringBuilder()
        model.generateContentStream(promptContent).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                buffer.append(delta)
            }
        }
        return buffer.toString()
    }

    internal fun parseWordsJson(rawJson: String): List<TranslatedWord> {
        val root = JSONObject(rawJson)
        val array = root.optJSONArray("words") ?: return emptyList()
        val seen = mutableSetOf<String>()
        val results = mutableListOf<TranslatedWord>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val english = item.optString("englishWord").trim()
            val baladi = item.optString("baladiMeaning").trim()
            val fusha = item.optString("fushaMeaning").trim()
            val explanation = item.optString("simpleExplanation").trim()
            if (english.isEmpty() || (baladi.isEmpty() && fusha.isEmpty())) continue
            val key = english.lowercase()
            if (seen.add(key)) {
                results.add(
                    TranslatedWord(
                        englishWord = english,
                        baladiMeaning = baladi.ifEmpty { fusha },
                        fushaMeaning = fusha.ifEmpty { baladi },
                        simpleExplanation = explanation
                    )
                )
            }
        }
        return results
    }

    suspend fun translateAudioChunk(wavBytes: ByteArray): List<TranslatedWord> {
        val prompt = content {
            inlineData(wavBytes, "audio/wav")
            text(
                "Listen carefully to this short video audio clip. Extract spoken English, Franco-Arab, slang, or technical terms (if fully English, pick up to 5 key words/idioms). Ignore music, silence, or plain Arabic. Give baladiMeaning, fushaMeaning, and a 1-sentence simpleExplanation in easy Egyptian Arabic explaining the intent."
            )
        }
        return executeJsonPrompt(prompt)
    }
}
