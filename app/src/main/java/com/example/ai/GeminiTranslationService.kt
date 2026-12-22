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
private const val MODEL_FLASH_38 = "gemini-3.8-flash"
private const val MODEL_HYDROGEN = "gemini-4-hydrogen"
private const val MODEL_FLASH_LITE = "gemini-3.5-flash-lite"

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
)

private val TRIVIAL_ENGLISH_FILLERS = setOf(
    "ok", "okay", "yes", "no", "uh", "um", "ah", "oh", "hmm", "hm",
    "hey", "hi", "bye", "wow", "the", "a", "an", "is", "are", "was",
    "were", "be", "to", "in", "on", "at", "of", "and", "or", "it", "i",
    "you", "we", "they", "he", "she", "so", "but", "if", "for", "with"
)

private val ARABIC_PREFIXES = listOf(
    "وال", "بال", "كال", "فال", "لل", "ال", "بي", "بت", "بن", "هت", "هن", "ات", "ب", "و", "ف"
)
private val ARABIC_SUFFIXES = listOf("ين", "ون", "ات", "وا", "هم", "ها", "كم", "نا")

private val ARABIC_DIACRITICS_REGEX = Regex("[\\u0617-\\u061A\\u064B-\\u0652\\u0670\\u0640]")
private val NON_WORD_REGEX = Regex("[^\\p{L}\\p{N}\\s]+")
private val MULTI_SPACE_REGEX = Regex("\\s+")
private val LATIN_LETTER_REGEX = Regex("[A-Za-z]")

data class TranslationResult(
    val heardText: String,
    val topic: String,
    val words: List<TranslatedWord>,
    val modelLabel: String,
    val latencyMs: Long
)

internal data class GroundedCandidate(
    val word: TranslatedWord,
    val spokenForm: String,
    val confidence: String = "high"
)

private data class ModelSlot(
    val modelName: String,
    val label: String,
    val timeoutMs: Long,
    val modelProvider: () -> GenerativeModel
)

class GeminiTranslationService {

    @Volatile
    var lastModelLabel: String = "Flash-3.8"
        private set

    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val emaLatencyMs = ConcurrentHashMap<String, Double>()

    private val wordItemSchema = Schema.obj(
        properties = mapOf(
            "englishWord" to Schema.string(
                description = "Standard English spelling of the clearly spoken non-Arabic term, idiom, acronym, or Arabic-ized English word."
            ),
            "spokenForm" to Schema.string(
                description = "Exact word or short phrase copied verbatim from heardText where this term was spoken."
            ),
            "confidence" to Schema.enumeration(
                values = listOf("high", "medium", "low"),
                description = "How certain you are that this exact term was clearly audible in the audio."
            ),
            "baladiMeaning" to Schema.string(
                description = "Short everyday Egyptian Arabic (بالبلدي) meaning fitting the video topic, 1 to 3 words."
            ),
            "fushaMeaning" to Schema.string(
                description = "Concise Modern Standard Arabic (فصحى) meaning fitting the video topic, 1 to 3 words."
            ),
            "simpleExplanation" to Schema.string(
                description = "One short plain Egyptian Arabic sentence (max 10 words) explaining what the speaker means here."
            )
        )
    )

    // "heardText" MUST remain first so the model grounds itself verbatim before extracting terms
    // and so streaming validation can emit verified high-confidence words immediately.
    private val translationResponseSchema = Schema.obj(
        properties = mapOf(
            "heardText" to Schema.string(
                description = "Verbatim short transcript of clearly audible speech in this clip (in its original Arabic/English mix). Empty string if silent, music only, laughter, applause, or unclear mumble."
            ),
            "topic" to Schema.string(
                description = "Short 2-word Arabic label for the video subject if clear from the speech (empty string if unsure)."
            ),
            "words" to Schema.array(
                items = wordItemSchema,
                description = "Only clearly spoken English, slang, acronyms, Franco-Arab, or Arabic-ized English terms present in heardText. Empty array if none."
            )
        )
    )

    private val systemPrompt = content {
        text(
            """
            You are a razor-sharp, strictly truthful Egyptian Arabic audio translator.
            You listen to a short video audio clip (Egyptian Arabic, mixed Arabic + English, or English).

            STEP 1 — Transcribe strictly what you ACTUALLY HEAR into "heardText":
            - Write only clearly audible spoken words verbatim (Arabic in Arabic script, English in English or as pronounced).
            - If the clip is silent, music only, sound effects, laughter, applause, breathing, or unclear mumble, set "heardText" to "", "topic" to "", and "words" to [].
            - NEVER guess, autocomplete, or invent sentences that were not clearly spoken.

            STEP 2 — Detect video "topic" (0 to 2 Arabic words) only if clear from the speech, so meanings match the real domain.

            STEP 3 — Extract ONLY truly spoken non-Arabic terms from "heardText" into "words":
            - Every item MUST appear inside "heardText", and "spokenForm" MUST copy that exact word or short phrase verbatim from "heardText".
            - Rate "confidence" honestly: use "high" only if crystal clear, "medium" if clear with slight accent/noise, "low" if uncertain.
            - Include English words, idioms, slang, technical/business terms, acronyms, and Arabic-ized English words spoken in Egyptian Arabic.
            - Ignore ordinary Arabic words, trivial English fillers, and any term listed as already explained unless clearly used with a new meaning.
            - If the clip is entirely English, select up to 4 most helpful words or idioms actually spoken.
            - NEVER echo words from previous context unless they are clearly spoken again inside THIS audio clip.
            - Returning an empty "words" array is always better than guessing.

            Output style:
            - englishWord: correct standard English spelling.
            - baladiMeaning: crisp Egyptian Arabic (1-3 words) matching the video topic.
            - fushaMeaning: crisp Modern Standard Arabic (1-3 words) matching the video topic.
            - simpleExplanation: ONE short plain Egyptian Arabic sentence (max 10 words) explaining the real intent here.
            - Max 5 terms per clip.
            """.trimIndent()
        )
    }

    private fun buildConfig(level: ThinkingLevel, maxTokens: Int) = generationConfig {
        temperature = 0.0f
        responseMimeType = "application/json"
        responseSchema = translationResponseSchema
        maxOutputTokens = maxTokens
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val flash38Model: GenerativeModel by lazy {
        // Primary: native audio/speech accuracy (requires ThinkingLevel.LOW; MINIMAL throws HTTP 400)
        Firebase.ai.generativeModel(
            modelName = MODEL_FLASH_38,
            generationConfig = buildConfig(ThinkingLevel.LOW, maxTokens = 2048),
            systemInstruction = systemPrompt
        )
    }

    private val hydrogenModel: GenerativeModel by lazy {
        // Secondary: strong extraction & noisy audio fallback (requires ThinkingLevel.LOW)
        Firebase.ai.generativeModel(
            modelName = MODEL_HYDROGEN,
            generationConfig = buildConfig(ThinkingLevel.LOW, maxTokens = 2048),
            systemInstruction = systemPrompt
        )
    }

    private val flashLiteModel: GenerativeModel by lazy {
        // Emergency fallback only if both primary audio models hit quota/503/timeout
        Firebase.ai.generativeModel(
            modelName = MODEL_FLASH_LITE,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL, maxTokens = 1024),
            systemInstruction = systemPrompt
        )
    }

    private val modelPool: List<ModelSlot> by lazy {
        listOf(
            ModelSlot(MODEL_FLASH_38, "Flash-3.8", 13_000L) { flash38Model },
            ModelSlot(MODEL_HYDROGEN, "Hydrogen", 13_000L) { hydrogenModel },
            ModelSlot(MODEL_FLASH_LITE, "Flash-Lite", 9_000L) { flashLiteModel }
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

    private fun recordLatency(modelName: String, elapsedMs: Long) {
        val prev = emaLatencyMs[modelName]
        val next = if (prev == null) elapsedMs.toDouble() else prev * 0.7 + elapsedMs * 0.3
        emaLatencyMs[modelName] = next
    }

    private fun orderedSlots(nowMs: Long = System.currentTimeMillis()): List<ModelSlot> {
        val ready = modelPool.filter { (cooldownUntilMs[it.modelName] ?: 0L) <= nowMs }
        val cooling = modelPool
            .filter { (cooldownUntilMs[it.modelName] ?: 0L) > nowMs }
            .sortedBy { cooldownUntilMs[it.modelName] ?: 0L }
        // Prefer Flash-3.8 when healthy; only promote Hydrogen if Flash-3.8's rolling latency is way worse
        val smartReady = if (ready.size >= 2) {
            val f38Lat = emaLatencyMs[MODEL_FLASH_38] ?: 0.0
            val hydLat = emaLatencyMs[MODEL_HYDROGEN] ?: 0.0
            if (f38Lat > 6500.0 && hydLat in 1.0..(f38Lat * 0.65)) {
                listOfNotNull(ready.find { it.modelName == MODEL_HYDROGEN }) +
                    ready.filterNot { it.modelName == MODEL_HYDROGEN }
            } else {
                ready
            }
        } else {
            ready
        }
        return smartReady + cooling
    }

    suspend fun translateAudioChunk(
        wavBytes: ByteArray,
        previousContext: String = "",
        currentTopic: String = "",
        alreadyExplained: Set<String> = emptySet(),
        onWordReady: ((TranslatedWord) -> Unit)? = null
    ): TranslationResult {
        val contextSb = StringBuilder()
        if (currentTopic.isNotBlank()) {
            contextSb.append("Video topic: \"").append(currentTopic.take(40)).append("\"\n")
        }
        if (previousContext.isNotBlank()) {
            contextSb.append("Previous line (passive context ONLY — do NOT repeat words from here unless spoken again in THIS audio): \"")
                .append(previousContext.take(220))
                .append("\"\n")
        }
        if (alreadyExplained.isNotEmpty()) {
            val skipList = alreadyExplained.take(15).joinToString(", ")
            contextSb.append("Already explained (skip unless new meaning): ").append(skipList).append("\n")
        }
        contextSb.append(
            "Transcribe verbatim what is clearly heard into heardText (empty string if silent/music/unclear), then extract ONLY high/medium-confidence non-Arabic terms truly present in heardText."
        )

        val prompt = content {
            inlineData(wavBytes, "audio/wav")
            text(contextSb.toString())
        }
        return executeGroundedPrompt(prompt, currentTopic, onWordReady)
    }

    private suspend fun executeGroundedPrompt(
        promptContent: Content,
        fallbackTopic: String,
        onWordReady: ((TranslatedWord) -> Unit)?
    ): TranslationResult {
        val candidates = orderedSlots()
        var lastError: Exception? = null

        for ((index, slot) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val startMs = System.currentTimeMillis()
            val emittedKeys = mutableSetOf<String>()
            val emittedWords = mutableListOf<TranslatedWord>()
            val pendingCandidates = mutableListOf<GroundedCandidate>()
            var knownHeardText: String? = null
            var detectedTopic: String = fallbackTopic

            fun tryFlushCandidate(candidate: GroundedCandidate) {
                val heard = knownHeardText ?: run {
                    pendingCandidates.add(candidate)
                    return
                }
                if (isGroundedInTranscript(candidate, heard)) {
                    val key = normalizeText(candidate.word.englishWord)
                    if (key.isNotEmpty() && emittedKeys.add(key)) {
                        emittedWords.add(candidate.word)
                        onWordReady?.invoke(candidate.word)
                    }
                }
            }

            try {
                val rawJson = withTimeout(slot.timeoutMs) {
                    streamGroundedResponse(
                        model = slot.modelProvider(),
                        promptContent = promptContent,
                        onHeardText = { heard ->
                            if (knownHeardText == null) {
                                knownHeardText = heard
                                val buffered = pendingCandidates.toList()
                                pendingCandidates.clear()
                                buffered.forEach { tryFlushCandidate(it) }
                            }
                        },
                        onTopic = { t ->
                            if (t.isNotBlank()) detectedTopic = t
                        },
                        onWordCandidate = { candidate ->
                            tryFlushCandidate(candidate)
                        }
                    )
                }

                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                recordLatency(slot.modelName, elapsed)
                cooldownUntilMs.remove(slot.modelName)
                lastModelLabel = slot.label

                if (rawJson.isBlank()) {
                    return TranslationResult("", detectedTopic, emptyList(), slot.label, elapsed)
                }

                val (finalHeard, finalTopic, finalCandidates) = parseResponseJson(rawJson)
                val effectiveHeard = finalHeard.ifBlank { knownHeardText.orEmpty() }
                val effectiveTopic = finalTopic.ifBlank { detectedTopic }

                for (c in finalCandidates) {
                    if (isGroundedInTranscript(c, effectiveHeard)) {
                        val key = normalizeText(c.word.englishWord)
                        if (key.isNotEmpty() && emittedKeys.add(key)) {
                            emittedWords.add(c.word)
                            onWordReady?.invoke(c.word)
                        }
                    }
                }

                return TranslationResult(
                    heardText = effectiveHeard,
                    topic = effectiveTopic,
                    words = emittedWords,
                    modelLabel = slot.label,
                    latencyMs = elapsed
                )
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (emittedWords.isNotEmpty()) {
                    lastModelLabel = slot.label
                    return TranslationResult(knownHeardText.orEmpty(), detectedTopic, emittedWords, slot.label, elapsed)
                }
                lastError = e
                cooldownUntilMs[slot.modelName] = System.currentTimeMillis() + 30_000L
                Log.w(TAG, "${slot.modelName} timed out after ${slot.timeoutMs}ms (attempt ${index + 1}/${candidates.size})", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (emittedWords.isNotEmpty()) {
                    lastModelLabel = slot.label
                    return TranslationResult(knownHeardText.orEmpty(), detectedTopic, emittedWords, slot.label, elapsed)
                }
                if (!isTransientAiFailure(e)) {
                    throw e
                }
                lastError = e
                cooldownUntilMs[slot.modelName] = System.currentTimeMillis() + MODEL_COOLDOWN_MS
                Log.w(TAG, "${slot.modelName} hit quota/transient failure; switching (${index + 1}/${candidates.size})", e)
            }
        }

        throw lastError ?: IllegalStateException("All Gemini models temporarily unavailable")
    }

    private suspend fun streamGroundedResponse(
        model: GenerativeModel,
        promptContent: Content,
        onHeardText: (String) -> Unit,
        onTopic: (String) -> Unit,
        onWordCandidate: (GroundedCandidate) -> Unit
    ): String {
        val buffer = StringBuilder()
        var scanCursor = 0
        var heardDispatched = false
        var topicDispatched = false

        model.generateContentStream(promptContent).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                buffer.append(delta)
                if (!heardDispatched) {
                    val extracted = tryExtractCompletedJsonStringField(buffer, "heardText")
                    if (extracted != null) {
                        heardDispatched = true
                        onHeardText(extracted.trim())
                    }
                }
                if (!topicDispatched) {
                    val topicVal = tryExtractCompletedJsonStringField(buffer, "topic")
                    if (topicVal != null) {
                        topicDispatched = true
                        onTopic(topicVal.trim())
                    }
                }
                scanCursor = emitCompletedWordObjects(buffer, scanCursor, onWordCandidate)
            }
        }
        return buffer.toString()
    }

    private fun tryExtractCompletedJsonStringField(buffer: StringBuilder, fieldName: String): String? {
        val marker = "\"$fieldName\""
        val keyIdx = buffer.indexOf(marker)
        if (keyIdx < 0) return null
        val colonIdx = buffer.indexOf(":", keyIdx + marker.length)
        if (colonIdx < 0) return null
        var i = colonIdx + 1
        while (i < buffer.length && buffer[i].isWhitespace()) i++
        if (i >= buffer.length || buffer[i] != '"') return null
        i++
        val start = i
        var escape = false
        while (i < buffer.length) {
            val c = buffer[i]
            if (escape) {
                escape = false
            } else if (c == '\\') {
                escape = true
            } else if (c == '"') {
                val rawJsonLiteral = "\"" + buffer.substring(start, i) + "\""
                return try {
                    JSONObject("{\"v\":$rawJsonLiteral}").optString("v")
                } catch (_: Exception) {
                    buffer.substring(start, i)
                }
            }
            i++
        }
        return null
    }

    private fun emitCompletedWordObjects(
        buffer: StringBuilder,
        startFrom: Int,
        onCandidate: (GroundedCandidate) -> Unit
    ): Int {
        val arrayMarker = buffer.indexOf("\"words\"")
        if (arrayMarker < 0) return startFrom
        val wordsIdx = buffer.indexOf("[", arrayMarker)
        if (wordsIdx < 0) return startFrom

        var i = if (startFrom <= wordsIdx) wordsIdx + 1 else startFrom
        var inString = false
        var escape = false
        var depth = 0
        var objStart = -1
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
                        parseSingleCandidateObject(objJson)?.let(onCandidate)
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

    private fun parseSingleCandidateObject(rawObj: String): GroundedCandidate? {
        return try {
            val item = JSONObject(rawObj)
            val english = item.optString("englishWord").trim()
            val spoken = item.optString("spokenForm").trim()
            val confidence = item.optString("confidence", "high").trim().lowercase()
            val baladi = item.optString("baladiMeaning").trim()
            val fusha = item.optString("fushaMeaning").trim()
            val explanation = item.optString("simpleExplanation").trim()
            if (english.isEmpty() || (baladi.isEmpty() && fusha.isEmpty())) null
            else GroundedCandidate(
                word = TranslatedWord(
                    englishWord = english,
                    baladiMeaning = baladi.ifEmpty { fusha },
                    fushaMeaning = fusha.ifEmpty { baladi },
                    simpleExplanation = explanation
                ),
                spokenForm = spoken,
                confidence = confidence
            )
        } catch (_: org.json.JSONException) {
            null
        }
    }

    internal data class ParsedResponse(
        val heardText: String,
        val topic: String,
        val candidates: List<GroundedCandidate>
    )

    internal fun parseResponseJson(rawJson: String): ParsedResponse {
        val root = try {
            JSONObject(rawJson)
        } catch (e: org.json.JSONException) {
            Log.w(TAG, "Ignoring malformed JSON response from Gemini", e)
            return ParsedResponse("", "", emptyList())
        }
        val heard = root.optString("heardText").trim()
        val topic = root.optString("topic").trim()
        val array = root.optJSONArray("words") ?: return ParsedResponse(heard, topic, emptyList())
        val results = mutableListOf<GroundedCandidate>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val english = item.optString("englishWord").trim()
            val spoken = item.optString("spokenForm").trim()
            val confidence = item.optString("confidence", "high").trim().lowercase()
            val baladi = item.optString("baladiMeaning").trim()
            val fusha = item.optString("fushaMeaning").trim()
            val explanation = item.optString("simpleExplanation").trim()
            if (english.isEmpty() || (baladi.isEmpty() && fusha.isEmpty())) continue
            results.add(
                GroundedCandidate(
                    word = TranslatedWord(
                        englishWord = english,
                        baladiMeaning = baladi.ifEmpty { fusha },
                        fushaMeaning = fusha.ifEmpty { baladi },
                        simpleExplanation = explanation
                    ),
                    spokenForm = spoken,
                    confidence = confidence
                )
            )
        }
        return ParsedResponse(heard, topic, results)
    }

    internal fun parseWordsJson(rawJson: String): List<TranslatedWord> {
        val parsed = parseResponseJson(rawJson)
        val seen = mutableSetOf<String>()
        val results = mutableListOf<TranslatedWord>()
        for (c in parsed.candidates) {
            if (parsed.heardText.isNotEmpty() && !isGroundedInTranscript(c, parsed.heardText)) continue
            val key = c.word.englishWord.lowercase()
            if (seen.add(key)) {
                results.add(c.word)
            }
        }
        return results
    }

    companion object {
        internal fun normalizeText(raw: String): String {
            val noDiacritics = raw.replace(ARABIC_DIACRITICS_REGEX, "")
            val unifiedArabic = noDiacritics
                .replace('أ', 'ا')
                .replace('إ', 'ا')
                .replace('آ', 'ا')
                .replace('ٱ', 'ا')
                .replace('ة', 'ه')
                .replace('ى', 'ي')
            return unifiedArabic
                .lowercase()
                .replace(NON_WORD_REGEX, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        }

        private fun arabicStem(token: String): String {
            var s = token
            for (prefix in ARABIC_PREFIXES) {
                if (s.startsWith(prefix) && s.length - prefix.length >= 3) {
                    s = s.removePrefix(prefix)
                    break
                }
            }
            for (suffix in ARABIC_SUFFIXES) {
                if (s.endsWith(suffix) && s.length - suffix.length >= 3) {
                    s = s.removeSuffix(suffix)
                    break
                }
            }
            return s
        }

        /**
         * Triple-shield deterministic anti-hallucination guard:
         * 1) Rejects "low" confidence items.
         * 2) Requires English word to contain Latin letters and not be a trivial filler.
         * 3) Verifies spokenForm (exact or Arabic morphological stem) OR English stem appears inside heardText.
         */
        internal fun isGroundedInTranscript(candidate: GroundedCandidate, heardText: String): Boolean {
            if (candidate.confidence == "low") return false

            val rawEng = candidate.word.englishWord.trim()
            if (!LATIN_LETTER_REGEX.containsMatchIn(rawEng)) return false

            val normHeard = normalizeText(heardText)
            if (normHeard.length < 2) return false

            val normEng = normalizeText(rawEng)
            if (normEng.length < 2 || normEng in TRIVIAL_ENGLISH_FILLERS) return false

            val normBaladi = normalizeText(candidate.word.baladiMeaning)
            if (normBaladi.isNotEmpty() && normBaladi == normEng) return false

            val heardTokens = normHeard.split(' ').filter { it.length >= 2 }
            val heardStems = heardTokens.map(::arabicStem).toSet()

            val normSpoken = normalizeText(candidate.spokenForm)
            if (normSpoken.length >= 2) {
                if (normSpoken in normHeard) return true
                val spokenTokens = normSpoken.split(' ').filter { it.length >= 2 }
                if (spokenTokens.any { token ->
                        val stem = arabicStem(token)
                        token in normHeard || (stem.length >= 3 && (stem in heardStems || stem in normHeard))
                    }
                ) {
                    return true
                }
            }

            // Fallback: check direct English term / stem match inside heardText
            if (normEng in normHeard) return true
            val engTokens = normEng.split(' ').filter { it.length >= 3 && it !in TRIVIAL_ENGLISH_FILLERS }
            return engTokens.any { it in normHeard }
        }
    }
}
