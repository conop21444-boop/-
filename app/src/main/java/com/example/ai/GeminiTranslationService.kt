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

    private val systemPrompt = content {
        text(
            """
            You are a real-time, eagle-eared Egyptian Arabic translator for "يا عم اتكلم عربي".
            You receive short 1.8-second YouTube/Shorts audio clips (podcasts, Shark Tank Egypt, vlogs, tech, business, slang).

            Output every unique English word, slang term, idiom, acronym, Franco-Arab term, or Arabic-ized English word spoken in the clip:
            - englishWord: correct standard English spelling (auto-fix mispronunciations).
            - baladiMeaning: crisp Egyptian Arabic (1-3 words max).
            - fushaMeaning: crisp Modern Standard Arabic (1-3 words max).
            - simpleExplanation: ONE short, simple Egyptian Arabic sentence (max 10 words) explaining the real intent.

            Ultra-sensitivity rules (apply to EVERY clip):
            - Catch quiet, whispered, distant, muffled, or low-volume words even over music, laughter, applause, echo, or street noise.
            - Track ALL speakers when 2+ people talk simultaneously or interrupt each other.
            - Repair Egyptian-accented, fast, slurred, or clipped pronunciation ("كاش فلو"->Cash flow, "براندنج"->Branding, "سكيلينج"->Scaling, "ريتنشن"->Retention, "فالويشن"->Valuation, "تشيرن"->Churn, "تراكشن"->Traction, "ريد فلاج"->Red flag, "بريف"->Brief).
            - Catch Arabic-ized English verbs/nouns ("بنفوكس"->Focus, "سكيب"->Skip, "بيفلتر"->Filter, "اتكراش"->Crash, "يأبديت"->Update, "بنلانش"->Launch, "كومبتيتورز"->Competitors, "بنماركت"->Market, "بيتست"->Test).
            - Catch acronyms (KPI, ROI, MVP, B2B, B2C, SaaS, USP, CEO, CFO, AI, SEO, PR, CAC, LTV) & slang (burnout, cringe, vibe, plot twist, toxic, mindset, pitch, equity, margin, funding).
            - If the clip is fully English, pick up to 4 most important / non-obvious words or idioms.
            - Do NOT invent words: if truly silent, pure music, or plain everyday Arabic only, return empty "words".
            - Keep every field ultra-short for instant display. Max 5 terms per clip.
            """.trimIndent()
        )
    }

    private fun buildConfig(level: ThinkingLevel, maxTokens: Int) = generationConfig {
        temperature = 0.2f
        responseMimeType = "application/json"
        responseSchema = translationResponseSchema
        maxOutputTokens = maxTokens
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val flashLiteModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_FLASH_LITE,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL, maxTokens = 1024),
            systemInstruction = systemPrompt
        )
    }

    private val hydrogenModel: GenerativeModel by lazy {
        // gemini-4-hydrogen requires ThinkingLevel.LOW (MINIMAL throws HTTP 400)
        Firebase.ai.generativeModel(
            modelName = MODEL_HYDROGEN,
            generationConfig = buildConfig(ThinkingLevel.LOW, maxTokens = 2048),
            systemInstruction = systemPrompt
        )
    }

    private val flash38Model: GenerativeModel by lazy {
        // gemini-3.8-flash requires ThinkingLevel.LOW (MINIMAL throws HTTP 400)
        Firebase.ai.generativeModel(
            modelName = MODEL_FLASH_38,
            generationConfig = buildConfig(ThinkingLevel.LOW, maxTokens = 2048),
            systemInstruction = systemPrompt
        )
    }

    private val modelPool: List<ModelSlot> by lazy {
        listOf(
            ModelSlot(MODEL_FLASH_LITE, "Flash-Lite", ThinkingLevel.MINIMAL, 8_000L) { flashLiteModel },
            ModelSlot(MODEL_HYDROGEN, "Hydrogen", ThinkingLevel.LOW, 12_000L) { hydrogenModel },
            ModelSlot(MODEL_FLASH_38, "Flash-3.8", ThinkingLevel.LOW, 14_000L) { flash38Model }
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

    private suspend fun executeJsonPrompt(
        promptContent: Content,
        onWordReady: ((TranslatedWord) -> Unit)?
    ): List<TranslatedWord> {
        val candidates = orderedSlots()
        var lastError: Exception? = null

        for ((index, slot) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val emittedKeys = mutableSetOf<String>()
            val streamedWords = mutableListOf<TranslatedWord>()
            try {
                val rawJson = withTimeout(slot.timeoutMs) {
                    streamToText(slot.modelProvider(), promptContent) { word ->
                        val key = word.englishWord.lowercase()
                        if (emittedKeys.add(key)) {
                            streamedWords.add(word)
                            onWordReady?.invoke(word)
                        }
                    }
                }
                cooldownUntilMs.remove(slot.modelName)
                lastModelLabel = slot.label
                if (rawJson.isBlank()) return streamedWords
                val parsed = parseWordsJson(rawJson)
                if (parsed.isEmpty()) return streamedWords
                // Emit any remaining word not caught mid-stream
                for (w in parsed) {
                    if (emittedKeys.add(w.englishWord.lowercase())) {
                        streamedWords.add(w)
                        onWordReady?.invoke(w)
                    }
                }
                return streamedWords
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                if (streamedWords.isNotEmpty()) {
                    // Already delivered live words from this clip — don't stall waiting on retry!
                    lastModelLabel = slot.label
                    return streamedWords
                }
                lastError = e
                Log.w(TAG, "${slot.modelName} timed out after ${slot.timeoutMs}ms (attempt ${index + 1}/${candidates.size})", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (streamedWords.isNotEmpty()) {
                    lastModelLabel = slot.label
                    return streamedWords
                }
                if (!isTransientAiFailure(e)) {
                    throw e
                }
                lastError = e
                cooldownUntilMs[slot.modelName] = System.currentTimeMillis() + MODEL_COOLDOWN_MS
                Log.w(TAG, "${slot.modelName} hit quota/transient failure; switching to next model (${index + 1}/${candidates.size})", e)
            }
        }

        throw lastError ?: IllegalStateException("All Gemini models temporarily unavailable")
    }

    private suspend fun streamToText(
        model: GenerativeModel,
        promptContent: Content,
        onPartialWord: (TranslatedWord) -> Unit
    ): String {
        val buffer = StringBuilder()
        var scanCursor = 0
        model.generateContentStream(promptContent).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                buffer.append(delta)
                scanCursor = emitCompletedWordObjects(buffer, scanCursor, onPartialWord)
            }
        }
        return buffer.toString()
    }

    /**
     * Progressively extracts complete JSON word objects inside "words":[...] as soon as their
     * closing '}' arrives in the stream, so translated terms appear instantaneously.
     */
    private fun emitCompletedWordObjects(
        buffer: StringBuilder,
        startFrom: Int,
        onPartialWord: (TranslatedWord) -> Unit
    ): Int {
        var i = startFrom
        var inString = false
        var escape = false
        var depth = 0
        var objStart = -1

        // Only start tracking inner objects once we've seen the "words" array opening '['
        val wordsIdx = buffer.indexOf("[")
        if (wordsIdx < 0) return startFrom
        if (i <= wordsIdx) i = wordsIdx + 1

        var nextCursor = i
        while (i < buffer.length) {
            val c = buffer[i]
            if (escape) {
                escape = false
            } else if (c == '\\' && inString) {
                escape = true
            } else if (c == '"') {
                inString = !inString
            } else if (!inString) {
                if (c == '{') {
                    if (depth == 0) objStart = i
                    depth++
                } else if (c == '}' && depth > 0) {
                    depth--
                    if (depth == 0 && objStart >= 0) {
                        val objJson = buffer.substring(objStart, i + 1)
                        parseSingleWordObject(objJson)?.let(onPartialWord)
                        objStart = -1
                        nextCursor = i + 1
                    }
                } else if (c == ']' && depth == 0) {
                    return i
                }
            }
            i++
        }
        return nextCursor
    }

    private fun parseSingleWordObject(rawObj: String): TranslatedWord? {
        return try {
            val item = JSONObject(rawObj)
            val english = item.optString("englishWord").trim()
            val baladi = item.optString("baladiMeaning").trim()
            val fusha = item.optString("fushaMeaning").trim()
            val explanation = item.optString("simpleExplanation").trim()
            if (english.isEmpty() || (baladi.isEmpty() && fusha.isEmpty())) null
            else TranslatedWord(
                englishWord = english,
                baladiMeaning = baladi.ifEmpty { fusha },
                fushaMeaning = fusha.ifEmpty { baladi },
                simpleExplanation = explanation
            )
        } catch (_: org.json.JSONException) {
            null
        }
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

    suspend fun translateAudioChunk(
        wavBytes: ByteArray,
        onWordReady: ((TranslatedWord) -> Unit)? = null
    ): List<TranslatedWord> {
        val prompt = content {
            inlineData(wavBytes, "audio/wav")
            text(
                "Extract every English/slang/acronym/Franco/Arabic-ized English term in this short clip (even if quiet, whispered, noisy, accented, mispronounced, or overlapping speakers). Keep meanings ultra-short for instant live display."
            )
        }
        return executeJsonPrompt(prompt, onWordReady)
    }
}
