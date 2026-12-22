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
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "GeminiTranslation"
private const val MODEL_FLASH_LITE = "gemini-3.5-flash-lite"
private const val MODEL_HYDROGEN = "gemini-4-hydrogen"
private const val MODEL_FLASH_38 = "gemini-3.8-flash"

private const val MODEL_COOLDOWN_MS = 60_000L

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
    "token",
)

private data class ModelSlot(
    val modelName: String,
    val label: String,
    val thinkingLevel: ThinkingLevel,
    val timeoutMs: Long,
    val modelProvider: () -> GenerativeModel
)

class GeminiTranslationService {

    @Volatile
    var lastModelLabel: String = "Flash-Lite"
        private set

    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()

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

    // Shared across ALL 3 smart models so every fallback brain has the exact same ultra-sensitive ear
    private val systemPrompt = content {
        text(
            """
            You are an ultra-sharp, eagle-eared Egyptian Arabic translator and explainer for the app "يا عم اتكلم عربي".
            You listen to short clips from YouTube videos and YouTube Shorts (podcasts, Shark Tank Egypt, vlogs, tech, business, comedy, reviews, interviews, etc.).

            For EACH unique English word, Franco-Arab phrase, slang expression, idiom, acronym, or technical/business term spoken in the clip, return:
            1) englishWord: the correct standard English spelling of the spoken term or phrase (automatically repair mispronunciations!).
            2) baladiMeaning: everyday natural Egyptian Arabic (بالبلدي المصري) — short, 1-4 words.
            3) fushaMeaning: crisp Modern Standard Arabic (الفصحى) — short, 1-4 words.
            4) simpleExplanation: ONE clear, warm, super-simple Egyptian Arabic sentence (max 15 words) explaining the real meaning and intent so even a kid or beginner immediately understands what the speaker means.

            Real-world ultra-sensitivity listening rules (MANDATORY in ALL situations):
            - Quiet / whispered / distant / muffled / low-volume speech: strain carefully to catch soft, whispered, or far-from-mic words even over background music, laughter, applause, or room echo.
            - Noisy environments: separate speech cleanly from street noise, café chatter, studio beds, sound effects, and YouTube Shorts music tracks.
            - Overlapping group speech (2, 3, or more people talking simultaneously or interrupting each other): track EVERY voice in the clip and catch important English/slang/business terms from ANY speaker.
            - Imperfect / Egyptian-accented / wrong / fast / slurred / clipped pronunciation: reconstruct the intended English word from phonetic clues and context (e.g., "كاش فلو" -> Cash flow, "براندنج" -> Branding, "سكيلينج" -> Scaling, "ريتنشن" -> Retention, "بريف" -> Brief, "ريد فلاج" -> Red flag, "آوت سورسينج" -> Outsourcing, "فالويشن" -> Valuation, "تشيرن" -> Churn, "تراكشن" -> Traction, "بريك إيفن" -> Break-even, "إنديكيتورز" -> Indicators).
            - Arabic-ized English verbs/nouns: catch English words wrapped inside Arabic grammar (e.g., "بنفوكس" -> Focus, "يعمل سكيب" -> Skip, "بيفلتر" -> Filter, "اتكراش" -> Crash, "يأبديت" -> Update, "بنلانش" -> Launch, "كومبتيتورز" -> Competitors, "بنماركت" -> Market, "بيتست" -> Test, "بتسبورت" -> Support).
            - Clipped beginnings/ends of clips, stutters, hesitation fillers, fast Shorts delivery, acronyms (KPI, ROI, MVP, B2B, B2C, SaaS, USP, CEO, CFO, CTO, AI, SEO, PR, CAC, LTV, GMV, IPO), and modern slang/idioms (burnout, cringe, vibe, plot twist, gaslighting, ghosting, toxic, mindset, side hustle, pitch, equity, margin, funding, bootstrap).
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

    private val flashLiteModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_FLASH_LITE,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private val hydrogenModel: GenerativeModel by lazy {
        // gemini-4-hydrogen requires ThinkingLevel.LOW (MINIMAL throws HTTP 400)
        Firebase.ai.generativeModel(
            modelName = MODEL_HYDROGEN,
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val flash38Model: GenerativeModel by lazy {
        // gemini-3.8-flash requires ThinkingLevel.LOW (MINIMAL throws HTTP 400)
        Firebase.ai.generativeModel(
            modelName = MODEL_FLASH_38,
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val modelPool: List<ModelSlot> by lazy {
        listOf(
            ModelSlot(MODEL_FLASH_LITE, "Flash-Lite", ThinkingLevel.MINIMAL, 16_000L) { flashLiteModel },
            ModelSlot(MODEL_HYDROGEN, "Hydrogen", ThinkingLevel.LOW, 20_000L) { hydrogenModel },
            ModelSlot(MODEL_FLASH_38, "Flash-3.8", ThinkingLevel.LOW, 22_000L) { flash38Model }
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

    private fun orderedSlots(nowMs: Long = System.currentTimeMillis()): List<ModelSlot> {
        val ready = modelPool.filter { (cooldownUntilMs[it.modelName] ?: 0L) <= nowMs }
        val cooling = modelPool
            .filter { (cooldownUntilMs[it.modelName] ?: 0L) > nowMs }
            .sortedBy { cooldownUntilMs[it.modelName] ?: 0L }
        return ready + cooling
    }

    private suspend fun executeJsonPrompt(promptContent: Content): List<TranslatedWord> {
        val candidates = orderedSlots()
        var lastError: Exception? = null

        for ((index, slot) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            try {
                val rawJson = withTimeout(slot.timeoutMs) {
                    streamToText(slot.modelProvider(), promptContent)
                }
                cooldownUntilMs.remove(slot.modelName)
                lastModelLabel = slot.label
                if (rawJson.isBlank()) return emptyList()
                return parseWordsJson(rawJson)
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                lastError = e
                Log.w(TAG, "${slot.modelName} timed out after ${slot.timeoutMs}ms (attempt ${index + 1}/${candidates.size})", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientAiFailure(e)) {
                    throw e
                }
                lastError = e
                // Put exhausted/overloaded model on brief cooldown so next clip jumps straight to a fresh brain
                cooldownUntilMs[slot.modelName] = System.currentTimeMillis() + MODEL_COOLDOWN_MS
                Log.w(TAG, "${slot.modelName} hit quota/transient failure; switching to next model (${index + 1}/${candidates.size})", e)
            }
        }

        throw lastError ?: IllegalStateException("All Gemini models temporarily unavailable")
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
        val root = try {
            JSONObject(rawJson)
        } catch (e: org.json.JSONException) {
            Log.w(TAG, "Ignoring malformed JSON response from Gemini", e)
            return emptyList()
        }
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
                "Listen with extreme sensitivity to this video audio clip (even if whispered, low volume, far from mic, noisy with music/laughter/effects, accented, mispronounced, fast, clipped, or multiple people talking at once). Extract every real English word, slang phrase, acronym, Franco-Arab term, or Arabic-ized English word spoken (max 8; if fully English, pick up to 6 key terms). Return correct standard English spelling, baladiMeaning, fushaMeaning, and a super-simple 1-sentence Egyptian Arabic simpleExplanation. Return empty array only if there is truly no English/slang/technical speech."
            )
        }
        return executeJsonPrompt(prompt)
    }
}
