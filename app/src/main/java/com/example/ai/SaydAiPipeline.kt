package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.CandidateCodec
import com.example.data.CandidateLink
import com.example.data.HuntStatus
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.net.UnknownHostException

private const val TAG = "SaydAiPipeline"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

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
    "deadline exceeded"
)

data class ExtractionResult(
    val foundCandidate: Boolean,
    val targetName: String,
    val ocrText: String,
    val visibleUrls: List<String>,
    val searchQuery: String,
    val alternateQueries: List<String>,
    val note: String
)

data class HuntOutcome(
    val status: HuntStatus,
    val title: String,
    val url: String,
    val domain: String,
    val ocrText: String,
    val searchQuery: String,
    val summary: String,
    val candidates: List<CandidateLink>,
    val httpStatus: Int?,
    val sourceType: String,
    val errorMessage: String? = null
)

class SaydAiPipeline {

    private val extractionSchema = Schema.obj(
        properties = mapOf(
            "foundCandidate" to Schema.boolean(description = "true if a specific website, app, tool, product, repo, book, or resource name/URL is visible"),
            "targetName" to Schema.string(description = "Exact primary brand/app/website/product/tool name shown on screen (empty if none)"),
            "ocrText" to Schema.string(description = "Accurate verbatim OCR transcription of relevant text across all frames"),
            "visibleUrls" to Schema.array(
                items = Schema.string(),
                description = "Only literal URLs, domains, or .com/.ai/.io/.org/.app handles physically visible in the frame (NEVER guess URLs)"
            ),
            "searchQuery" to Schema.string(description = "Best concise search query to locate the exact official page"),
            "alternateQueries" to Schema.array(
                items = Schema.string(),
                description = "Up to 2 backup search queries (e.g., English spelling, official website + category)"
            ),
            "note" to Schema.string(description = "One short honest Arabic sentence explaining what was spotted or why nothing was found")
        )
    )

    private fun extractionConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = extractionSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun searchConfig(level: ThinkingLevel) = generationConfig {
        maxOutputTokens = 2048
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryExtractModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = extractionConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackExtractModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = extractionConfig(ThinkingLevel.MINIMAL)
        )
    }

    private val primarySearchModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = searchConfig(ThinkingLevel.LOW),
            tools = listOf(Tool.googleSearch())
        )
    }

    private val fallbackSearchModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = searchConfig(ThinkingLevel.MINIMAL),
            tools = listOf(Tool.googleSearch())
        )
    }

    suspend fun huntFromFrames(frames: List<Bitmap>): HuntOutcome {
        if (frames.isEmpty()) {
            return errorOutcome("لم تتوفر صورة لتحليلها. جرّب الضغط مرة أخرى.", "Empty frame list")
        }

        val extraction = try {
            extractFromFrames(frames)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "OCR extraction timed out", e)
            return errorOutcome("انتهى وقت قراءة الصورة. تأكد من الإنترنت وجرّب تاني.", e.message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "OCR extraction failed", e)
            return errorOutcome(formatReadableAiError(e), e.localizedMessage)
        }

        if (!extraction.foundCandidate && extraction.targetName.isBlank() && extraction.visibleUrls.isEmpty()) {
            return HuntOutcome(
                status = HuntStatus.NOT_FOUND,
                title = "لم أجد اسماً أو رابطاً واضحاً",
                url = "",
                domain = "",
                ocrText = extraction.ocrText,
                searchQuery = "",
                summary = extraction.note.ifBlank { "الفريم لا يحتوي على اسم موقع أو تطبيق أو منتج واضح." },
                candidates = emptyList(),
                httpStatus = null,
                sourceType = "none"
            )
        }

        return searchAndVerify(extraction)
    }

    suspend fun reSearchFromText(
        targetName: String,
        ocrText: String,
        query: String
    ): HuntOutcome {
        val cleanQuery = query.ifBlank { targetName }.trim()
        if (cleanQuery.isBlank()) {
            return HuntOutcome(
                status = HuntStatus.NOT_FOUND,
                title = "لا يوجد نص للبحث",
                url = "",
                domain = "",
                ocrText = ocrText,
                searchQuery = "",
                summary = "مافيش جملة بحث متاحة لإعادة المحاولة.",
                candidates = emptyList(),
                httpStatus = null,
                sourceType = "none"
            )
        }
        val extraction = ExtractionResult(
            foundCandidate = true,
            targetName = targetName.ifBlank { cleanQuery },
            ocrText = ocrText,
            visibleUrls = extractUrlsFromText(ocrText),
            searchQuery = cleanQuery,
            alternateQueries = listOfNotNull(
                targetName.takeIf { it.isNotBlank() && it != cleanQuery }?.let { "$it official website" }
            ),
            note = ""
        )
        return searchAndVerify(extraction)
    }

    private suspend fun extractFromFrames(frames: List<Bitmap>): ExtractionResult {
        val promptContent = content {
            text(
                """
                You are an ultra-precise OCR and entity extractor for SAYD, an Android link-hunting app.
                The input contains 1 to 3 video frame(s) captured 0.5 seconds apart from reels/shorts/videos.
                Inspect every corner, caption, floating sticker, lower-third banner, browser address bar, QR label, app header, and product box.
                Rules:
                1. Copy ALL relevant visible text (Arabic, English, numbers, domains) verbatim into ocrText. Combine clues across all frames if text appears/fades between frames.
                2. Ignore social media UI chrome (like/comment/share counters, home/search bottom nav, battery/clock status bar).
                3. Pick the SINGLE primary website, app, AI tool, software, product, GitHub repo, or brand featured in the content for targetName.
                4. Include in visibleUrls ONLY literal URLs or domain names physically printed in the frames. NEVER invent or guess a domain.
                5. Write a concise, exact searchQuery (include category words like "tool", "app", "website", or "GitHub" when clear from the frame to avoid ambiguous matches).
                6. Add up to 2 short alternateQueries if helpful (e.g., Arabic/English spelling variants).
                7. If truly no identifiable website/app/product/resource is visible, set foundCandidate=false.
                8. Keep note short and completely honest in Arabic.
                """.trimIndent()
            )
            frames.take(3).forEach { bitmap ->
                image(bitmap)
            }
        }

        val rawResponse = runWithFallback(primaryExtractModel, fallbackExtractModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(promptContent).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        val jsonText = extractCleanJsonObject(rawResponse)
        if (jsonText.isBlank()) {
            throw IllegalStateException("النموذج أرجع استجابة فارغة.")
        }

        val json = JSONObject(jsonText)
        val urlsArray = json.optJSONArray("visibleUrls")
        val visibleUrls = mutableListOf<String>()
        if (urlsArray != null) {
            for (i in 0 until urlsArray.length()) {
                val raw = urlsArray.optString(i).trim()
                if (raw.isNotBlank()) visibleUrls.add(raw)
            }
        }

        val altArray = json.optJSONArray("alternateQueries")
        val alternateQueries = mutableListOf<String>()
        if (altArray != null) {
            for (i in 0 until altArray.length()) {
                val raw = altArray.optString(i).trim()
                if (raw.isNotBlank()) alternateQueries.add(raw)
            }
        }

        return ExtractionResult(
            foundCandidate = json.optBoolean("foundCandidate", false),
            targetName = json.optString("targetName").trim(),
            ocrText = json.optString("ocrText").trim(),
            visibleUrls = visibleUrls.distinct(),
            searchQuery = json.optString("searchQuery").trim(),
            alternateQueries = alternateQueries.distinct().take(2),
            note = json.optString("note").trim()
        )
    }

    private suspend fun searchAndVerify(extraction: ExtractionResult): HuntOutcome = coroutineScope {
        val rawCandidates = linkedMapOf<String, Pair<String, String>>() // normalizedLowerUrl -> (title, source)

        // 1. Highest priority: literal URLs physically printed in the frame(s)
        extraction.visibleUrls.forEach { rawUrl ->
            val normalized = LinkVerifier.normalizeCandidateUrl(rawUrl) ?: return@forEach
            val label = extraction.targetName.ifBlank { CandidateCodec.extractDomain(normalized) }
            rawCandidates.putIfAbsent(normalized.lowercase(), label to "ocr_url")
        }

        val primaryQuery = extraction.searchQuery.ifBlank { extraction.targetName }.trim()
        val queriesToTry = (listOf(primaryQuery) + extraction.alternateQueries)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        // 2. Real Google Search Grounding via Firebase AI Logic
        if (primaryQuery.isNotBlank()) {
            try {
                val groundingResults = searchWithGoogleGrounding(primaryQuery, extraction.targetName)
                groundingResults.forEach { (title, url) ->
                    val normalized = LinkVerifier.normalizeCandidateUrl(url) ?: return@forEach
                    rawCandidates.putIfAbsent(normalized.lowercase(), title to "google_search")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Primary Google Search grounding failed: ${e.message}")
            }

            // Try backup alternate query if fewer than 2 candidates were found
            if (rawCandidates.size < 2 && queriesToTry.size > 1) {
                try {
                    val backupResults = searchWithGoogleGrounding(queriesToTry[1], extraction.targetName)
                    backupResults.forEach { (title, url) ->
                        val normalized = LinkVerifier.normalizeCandidateUrl(url) ?: return@forEach
                        rawCandidates.putIfAbsent(normalized.lowercase(), title to "google_search")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Backup Google Search grounding failed: ${e.message}")
                }
            }
        }

        // 3. Real DuckDuckGo HTML search fallback if grounding returned fewer than 2 URLs
        if (rawCandidates.size < 2 && primaryQuery.isNotBlank()) {
            val ddgResults = LinkVerifier.searchDuckDuckGoFallback(primaryQuery, limit = 5)
            ddgResults.forEach { (title, url) ->
                val normalized = LinkVerifier.normalizeCandidateUrl(url) ?: return@forEach
                rawCandidates.putIfAbsent(normalized.lowercase(), title to "web_search")
            }
        }

        if (rawCandidates.isEmpty()) {
            val title = extraction.targetName.ifBlank { "لم يُعثر على رابط" }
            return@coroutineScope HuntOutcome(
                status = HuntStatus.NOT_FOUND,
                title = title,
                url = "",
                domain = "",
                ocrText = extraction.ocrText,
                searchQuery = primaryQuery,
                summary = "تمت قراءة الاسم لكن البحث لم يرجّح رابطاً حقيقياً موثوقاً.",
                candidates = emptyList(),
                httpStatus = null,
                sourceType = "none"
            )
        }

        // 4. Verify up to 6 candidates in parallel via real HTTP checks
        val entriesToVerify = rawCandidates.entries.take(6).toList()
        val verified = withContext(Dispatchers.IO) {
            entriesToVerify.map { (normalizedUrl, meta) ->
                async {
                    LinkVerifier.verifyCandidate(
                        rawTitle = meta.first,
                        rawUrl = normalizedUrl,
                        source = meta.second,
                        targetName = extraction.targetName.ifBlank { primaryQuery }
                    )
                }
            }.awaitAll().filterNotNull()
        }

        val ranked = verified
            .groupBy { it.url.trimEnd('/').lowercase() }
            .map { (_, group) -> group.maxByOrNull { it.score }!! }
            .sortedByDescending { it.score }
            .take(3)

        if (ranked.isEmpty()) {
            return@coroutineScope HuntOutcome(
                status = HuntStatus.NOT_FOUND,
                title = extraction.targetName.ifBlank { "تعذّر التحقق" },
                url = "",
                domain = "",
                ocrText = extraction.ocrText,
                searchQuery = primaryQuery,
                summary = "الروابط المكتشفة لم تكن صالحة بعد الفحص.",
                candidates = emptyList(),
                httpStatus = null,
                sourceType = "none"
            )
        }

        val top = ranked.first()
        val second = ranked.getOrNull(1)
        val clearWinner = top.isReachable &&
            (top.source == "ocr_url" ||
                (top.score >= 72 && (second == null || (top.score - second.score) >= 16)))

        val displayTitle = extraction.targetName.ifBlank { top.verifiedTitle ?: top.title }

        return@coroutineScope if (clearWinner) {
            HuntOutcome(
                status = HuntStatus.HIGH_CONFIDENCE,
                title = displayTitle,
                url = top.url,
                domain = top.domain,
                ocrText = extraction.ocrText,
                searchQuery = primaryQuery,
                summary = buildHonestSummary(top, isHigh = true),
                candidates = ranked,
                httpStatus = top.httpStatus,
                sourceType = top.source
            )
        } else {
            val count = ranked.size
            HuntOutcome(
                status = HuntStatus.AMBIGUOUS,
                title = displayTitle,
                url = top.url,
                domain = top.domain,
                ocrText = extraction.ocrText,
                searchQuery = primaryQuery,
                summary = "وجدت $count ${if (count == 1) "نتيجة محتملة غير مؤكدة" else "نتائج محتملة"} — افتح التفاصيل لاختيار الصح.",
                candidates = ranked,
                httpStatus = top.httpStatus,
                sourceType = top.source
            )
        }
    }

    private suspend fun searchWithGoogleGrounding(
        query: String,
        targetName: String
    ): List<Pair<String, String>> {
        val searchPrompt = """
            Find the exact official website, app store page, GitHub repo, or official product page for: "$query" (target name: "$targetName").
            Use Google Search and focus strictly on official/primary sources.
            Reply with one short Arabic sentence.
        """.trimIndent()

        val response = runWithFallback(primarySearchModel, fallbackSearchModel) { model ->
            model.generateContent(searchPrompt)
        }

        val chunks = response.candidates.firstOrNull()?.groundingMetadata?.groundingChunks
            ?: return emptyList()

        return chunks.mapNotNull { chunk ->
            val web = chunk.web ?: return@mapNotNull null
            val uri = web.uri?.trim().orEmpty()
            val title = web.title?.trim().orEmpty()
            if (uri.startsWith("http://") || uri.startsWith("https://")) {
                title to uri
            } else {
                null
            }
        }
    }

    private fun extractCleanJsonObject(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
    }

    private fun formatReadableAiError(e: Exception): String {
        val msg = e.localizedMessage.orEmpty()
        return when {
            e is UnknownHostException || msg.contains("Unable to resolve host", ignoreCase = true) ->
                "لا يوجد اتصال بالإنترنت حالياً."
            msg.contains("403", ignoreCase = true) || msg.contains("app check", ignoreCase = true) ->
                "فشل التحقق من الخدمة (HTTP 403 / App Check). تأكد من تحديث التطبيق واتصال الشبكة."
            msg.contains("429", ignoreCase = true) || msg.contains("quota", ignoreCase = true) ->
                "ضغط مؤقت على الخدمة (429). جرّب بعد ثواني."
            else -> "فشلت قراءة الفريم: ${msg.ifBlank { "خطأ غير متوقع" }}"
        }
    }

    private fun buildHonestSummary(top: CandidateLink, isHigh: Boolean): String {
        val statusText = when {
            top.httpStatus != null && top.isReachable -> "HTTP ${top.httpStatus}"
            top.httpStatus != null -> "رد السيرفر بـ ${top.httpStatus}"
            else -> "لم يكتمل فحص HTTP"
        }
        val sourceLabel = when (top.source) {
            "ocr_url" -> "رابط مقروء مباشرة من الفريم"
            "google_search" -> "بحث Google"
            else -> "بحث الويب"
        }
        return if (isHigh) {
            "تم التحقق ($statusText) • $sourceLabel"
        } else {
            "نتيجة محتملة ($statusText) • $sourceLabel"
        }
    }

    private fun extractUrlsFromText(text: String): List<String> {
        val regex = Regex("(https?://[^\\s]+|(?:www\\.)?[a-zA-Z0-9-]+\\.[a-zA-Z]{2,}(?:/[^\\s]*)?)")
        return regex.findAll(text).map { it.value }.take(4).toList()
    }

    private fun errorOutcome(message: String, raw: String?): HuntOutcome = HuntOutcome(
        status = HuntStatus.ERROR,
        title = "تعذّرت المحاولة",
        url = "",
        domain = "",
        ocrText = "",
        searchQuery = "",
        summary = message,
        candidates = emptyList(),
        httpStatus = null,
        sourceType = "none",
        errorMessage = raw
    )

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }
}
