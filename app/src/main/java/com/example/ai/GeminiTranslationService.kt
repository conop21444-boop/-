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
            You are an ultra-sharp, eagle-eared Egyptian Arabic translator and explainer for the app "يا عم اتكلم عربي".
            You listen to short clips from YouTube videos and YouTube Shorts (podcasts, Shark Tank Egypt, vlogs, tech, business, comedy, reviews, interviews, etc.).

            For EACH unique English word, Franco-Arab phrase, slang expression, idiom, acronym, or technical/business term spoken in the clip, return:
            1) englishWord: the correct standard English spelling of the spoken term or phrase (fix mispronunciations automatically!).
            2) baladiMeaning: everyday natural Egyptian Arabic (بالبلدي المصري) — short, 1-4 words.
            3) fushaMeaning: crisp Modern Standard Arabic (الفصحى) — short, 1-4 words.
            4) simpleExplanation: ONE clear, warm, super-simple Egyptian Arabic sentence (max 15 words) explaining the real meaning and intent so even a kid or beginner immediately understands what the speaker means.

            Real-world listening superpowers (VERY IMPORTANT):
            - Quiet / whispered / distant speech: listen carefully even if the speaker whispers, lowers their voice, or talks over background music or sound effects.
            - Imperfect / Egyptian-accented / broken pronunciation: recognize the real English word even when pronounced loosely or fast (e.g., "كاش فلو" -> Cash flow, "براندنج" -> Branding, "سكيلينج" -> Scaling, "ريتنشن" -> Retention, "بريف" -> Brief, "ريد فلاج" -> Red flag, "آوت سورسينج" -> Outsourcing, "فالويشن" -> Valuation).
            - Arabic-ized English verbs/nouns: catch English words wrapped in Arabic grammar (e.g., "بنفوكس" -> Focus, "يعمل سكيب" -> Skip, "بيفلتر" -> Filter, "اتكراش" -> Crash, "يأبديت" -> Update, "بنلانش" -> Launch, "كومبتيتورز" -> Competitors).
            - Overlapping group speech (2+ people talking at once): separate the voices carefully and catch important English/slang/business terms from ANY speaker in the clip.
            - Clipped words, stutters, fast Shorts speech, acronyms (KPI, ROI, MVP, B2B, B2C, SaaS, USP, CEO, AI, SEO, PR), and modern slang/idioms (burnout, cringe, vibe, plot twist, gaslighting, ghosting, toxic, mindset, side hustle, pitch, equity).
            - If the video is fully in English, pick up to 6 most important / non-obvious words or idioms spoken in the clip.
            - Never invent words that were not spoken: if the clip is truly silence, pure music with zero speech, or plain everyday Arabic with zero English/slang/technical terms, return an empty "words" array.
            - Maximum 8 terms per clip.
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
                "Listen very carefully to this video audio clip (even if quiet, fast, noisy with music, accented, mispronounced, or multiple speakers talking together). Extract every real English word, slang phrase, acronym, Franco-Arab term, or Arabic-ized English word spoken (max 8; if fully English, pick up to 6 key terms). Return correct standard English spelling, baladiMeaning, fushaMeaning, and a super-simple 1-sentence Egyptian Arabic simpleExplanation. Return empty array only if there is truly no English/slang/technical speech."
            )
        }
        return executeJsonPrompt(prompt)
    }
}
