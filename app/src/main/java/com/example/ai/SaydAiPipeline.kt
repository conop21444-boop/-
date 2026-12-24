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
private const val PRIMARY_TIMEOUT_MS = 12_000L
private const val FALLBACK_TIMEOUT_MS = 22_000L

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

    private val multiExtractionSchema = Schema.obj(
        properties = mapOf(
            "items" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "targetName" to Schema.string(description = "Exact brand, app, website, tool, product, or repo name"),
                        "simpleName" to Schema.string(description = "Very short simple Arabic label (3-5 words max), e.g. 'أداة تصميم شعارات' or 'موقع إزالة الخلفية'"),
                        "ocrText" to Schema.string(description = "Exact text snippet read from the video frame for this item"),
                        "visibleUrls" to Schema.array(
                            items = Schema.string(),
                            description = "ONLY literal URLs/domains physically printed in the frame for this item"
                        ),
                        "searchQuery" to Schema.string(description = "Focused query to locate the official link for this item")
                    )
                ),
                description = "All distinct websites, apps, AI tools, products, or resources seen anywhere across the collected video frames (max 6 unique items)"
            ),
            "note" to Schema.string(description = "Short honest Arabic note if nothing clear was seen")
        )
    )

    private fun extractionConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = extractionSchema
        maxOutputTokens = 1536
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun multiExtractionConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = multiExtractionSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun searchConfig(level: ThinkingLevel) = generationConfig {
        maxOutputTokens = 1024
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryExtractModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = extractionConfig(ThinkingLevel.MINIMAL)
        )
    }

    private val fallbackExtractModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = extractionConfig(ThinkingLevel.LOW)
        )
    }

    private val primaryMultiExtractModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = multiExtractionConfig(ThinkingLevel.MINIMAL)
        )
    }

    private val fallbackMultiExtractModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = multiExtractionConfig(ThinkingLevel.LOW)
        )
    }

    private val primarySearchModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = searchConfig(ThinkingLevel.MINIMAL),
            tools = listOf(Tool.googleSearch())
        )
    }

    private val fallbackSearchModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = searchConfig(ThinkingLevel.LOW),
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

    /**
     * Whole-video multi-link analysis: inspects up to 12 distinct sampled video frames,
     * finds every unique website/app/tool/product shown on screen, gives each one a
     * simple Arabic name, then runs real search + HTTP verification for each item.
     */
    suspend fun huntMultiFromVideoFrames(frames: List<Bitmap>): List<HuntOutcome> {
        if (frames.isEmpty()) {
            return listOf(errorOutcome("لم تُلتقط أي فريمات من الفيديو.", "Empty multi frame list"))
        }

        val promptContent = content {
            text(
                """
                You are analyzing a sequence of distinct frames sampled across a whole reel/video for SAYD.
                Find EVERY UNIQUE website, app, AI tool, software, product, GitHub repo, or resource mentioned visually anywhere in the video frames (maximum 6 unique items, deduplicated!).
                Rules:
                1. Ignore social media UI buttons/counts/status bars.
                2. For each unique item:
                   - targetName: exact original brand/site/app name.
                   - simpleName: a very short, plain Arabic label (2-5 words) describing what it is simply (e.g. 'موقع إزالة الخلفية', 'تطبيق مونتاج فيديو', 'أداة تصميم صور').
                   - visibleUrls: ONLY literal URLs/domains physically printed in the frames. NEVER guess a URL.
                   - searchQuery: focused query to find its official page.
                   - ocrText: exact snippet read from the frame.
                3. If nothing clear appears in any frame, return items=[] and explain honestly in Arabic in note.
                """.trimIndent()
            )
            frames.take(12).forEach { bitmap ->
                image(bitmap)
            }
        }

        val rawResponse = try {
            runWithFallback(primaryMultiExtractModel, fallbackMultiExtractModel) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(promptContent).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString()
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Multi-frame extraction timed out", e)
            return listOf(errorOutcome("انتهى وقت تحليل فريمات الفيديو. جرّب مقطعاً أقصر أو تأكد من الإنترنت.", e.message))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Multi-frame extraction failed", e)
            return listOf(errorOutcome(formatReadableAiError(e), e.localizedMessage))
        }

        val jsonText = extractCleanJsonObject(rawResponse)
        val parsed = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: return listOf(errorOutcome("تعذّرت قراءة نتائج تحليل الفيديو.", "Invalid JSON"))

        val itemsArray = parsed.optJSONArray("items")
        val extractions = mutableListOf<Pair<String, ExtractionResult>>() // simpleName to ExtractionResult
        if (itemsArray != null) {
            val seenTargets = mutableSetOf<String>()
            for (i in 0 until itemsArray.length()) {
                val obj = itemsArray.optJSONObject(i) ?: continue
                val targetName = obj.optString("targetName").trim()
                val simpleName = obj.optString("simpleName").trim()
                val ocrText = obj.optString("ocrText").trim()
                val query = obj.optString("searchQuery").trim().ifBlank { targetName }
                val urlsArr = obj.optJSONArray("visibleUrls")
                val visibleUrls = mutableListOf<String>()
                if (urlsArr != null) {
                    for (j in 0 until urlsArr.length()) {
                        val u = urlsArr.optString(j).trim()
                        if (u.isNotBlank()) visibleUrls.add(u)
                    }
                }
                val key = (targetName.ifBlank { query }).lowercase()
                if (key.isBlank() || !seenTargets.add(key)) continue
                extractions.add(
                    simpleName to ExtractionResult(
                        foundCandidate = true,
                        targetName = targetName.ifBlank { simpleName.ifBlank { query } },
                        ocrText = ocrText,
                        visibleUrls = visibleUrls.distinct(),
                        searchQuery = query,
                        alternateQueries = emptyList(),
                        note = ""
                    )
                )
                if (extractions.size >= 6) break
            }
        }

        if (extractions.isEmpty()) {
            return listOf(
                HuntOutcome(
                    status = HuntStatus.NOT_FOUND,
                    title = "لم تظهر روابط واضحة في الفيديو",
                    url = "",
                    domain = "",
                    ocrText = "",
                    searchQuery = "",
                    summary = parsed.optString("note").ifBlank {
                        "حلّلت ${frames.size} فريمات مختلفة ولم أجد أسماء مواقع أو أدوات واضحة على الشاشة."
                    },
                    candidates = emptyList(),
                    httpStatus = null,
                    sourceType = "none"
                )
            )
        }

        // Run search + HTTP verification in parallel batches of 3 for much faster whole-video results
        return coroutineScope {
            extractions.chunked(3).flatMap { batch ->
                batch.map { (simpleLabel, extraction) ->
                    async(Dispatchers.IO) {
                        val result = searchAndVerify(extraction)
                        val friendlyTitle = when {
                            simpleLabel.isNotBlank() && extraction.targetName.isNotBlank() &&
                                !simpleLabel.equals(extraction.targetName, ignoreCase = true) ->
                                "${extraction.targetName} — $simpleLabel"
                            simpleLabel.isNotBlank() -> simpleLabel
                            else -> result.title
                        }
                        result.copy(title = friendlyTitle)
                    }
                }.awaitAll()
            }
        }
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

    private data class GroundingSearchResult(
        val sources: List<Pair<String, String>>,
        val executedQueries: List<String>,
        val groundedNote: String,
        val errorMessage: String? = null
    )

    private suspend fun searchAndVerify(extraction: ExtractionResult): HuntOutcome = coroutineScope {
        val rawCandidates = linkedMapOf<String, Triple<String, String, String?>>() // normalizedLowerUrl -> (title, source, googleQuery)
        val executedGoogleQueries = mutableListOf<String>()
        var groundedNote = ""
        var googleError: String? = null
        var googleAttempted = false

        // 1. Fast-path: if a literal URL was physically printed on screen, verify it right away.
        // If active (HTTP 200..399 & not soft-404), return immediately without slow extra searches!
        val directOcrUrls = extraction.visibleUrls.mapNotNull { LinkVerifier.normalizeCandidateUrl(it) }.distinct()
        if (directOcrUrls.isNotEmpty()) {
            val verifiedOcr = withContext(Dispatchers.IO) {
                directOcrUrls.take(2).map { normalized ->
                    async {
                        LinkVerifier.verifyCandidate(
                            rawTitle = extraction.targetName.ifBlank { CandidateCodec.extractDomain(normalized) },
                            rawUrl = normalized,
                            source = "ocr_url",
                            targetName = extraction.targetName.ifBlank { CandidateCodec.extractDomain(normalized) }
                        )
                    }
                }.awaitAll().filterNotNull()
            }
            val activeDirect = verifiedOcr.firstOrNull { it.isReachable && !it.isSoft404 }
            if (activeDirect != null) {
                val displayTitle = extraction.targetName.ifBlank { activeDirect.verifiedTitle ?: activeDirect.title }
                return@coroutineScope HuntOutcome(
                    status = HuntStatus.HIGH_CONFIDENCE,
                    title = displayTitle,
                    url = activeDirect.url,
                    domain = activeDirect.domain,
                    ocrText = extraction.ocrText,
                    searchQuery = extraction.searchQuery.ifBlank { extraction.targetName },
                    summary = buildHonestSummary(activeDirect, isHigh = true),
                    candidates = listOf(activeDirect),
                    httpStatus = activeDirect.httpStatus,
                    sourceType = activeDirect.source
                )
            }
            directOcrUrls.forEach { normalized ->
                val label = extraction.targetName.ifBlank { CandidateCodec.extractDomain(normalized) }
                rawCandidates.putIfAbsent(normalized.lowercase(), Triple(label, "ocr_url", null))
            }
        }

        val primaryQuery = extraction.searchQuery.ifBlank { extraction.targetName }.trim()
        val queriesToTry = (listOf(primaryQuery) + extraction.alternateQueries)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        // 2. Single fast Google Search Grounding call (backup query ONLY if 0 sources came back)
        var googleSourceCount = 0
        if (primaryQuery.isNotBlank()) {
            googleAttempted = true
            val primaryGrounding = searchWithGoogleGrounding(primaryQuery, extraction.targetName)
            executedGoogleQueries.addAll(primaryGrounding.executedQueries)
            if (primaryGrounding.groundedNote.isNotBlank()) {
                groundedNote = primaryGrounding.groundedNote
            }
            if (primaryGrounding.errorMessage != null) {
                googleError = primaryGrounding.errorMessage
            }
            primaryGrounding.sources.forEach { (title, url) ->
                val normalized = LinkVerifier.normalizeCandidateUrl(url) ?: return@forEach
                val usedQuery = primaryGrounding.executedQueries.firstOrNull() ?: primaryQuery
                if (rawCandidates.putIfAbsent(normalized.lowercase(), Triple(title, "google_search", usedQuery)) == null) {
                    googleSourceCount++
                }
            }

            if (googleSourceCount == 0 && queriesToTry.size > 1) {
                val backupGrounding = searchWithGoogleGrounding(queriesToTry[1], extraction.targetName)
                executedGoogleQueries.addAll(backupGrounding.executedQueries)
                if (groundedNote.isBlank() && backupGrounding.groundedNote.isNotBlank()) {
                    groundedNote = backupGrounding.groundedNote
                }
                if (googleError == null && backupGrounding.errorMessage != null) {
                    googleError = backupGrounding.errorMessage
                }
                backupGrounding.sources.forEach { (title, url) ->
                    val normalized = LinkVerifier.normalizeCandidateUrl(url) ?: return@forEach
                    val usedQuery = backupGrounding.executedQueries.firstOrNull() ?: queriesToTry[1]
                    if (rawCandidates.putIfAbsent(normalized.lowercase(), Triple(title, "google_search", usedQuery)) == null) {
                        googleSourceCount++
                    }
                }
            }
        }

        val finalQueryDisplay = executedGoogleQueries.distinct().firstOrNull() ?: primaryQuery

        // 3. Last-resort fallback ONLY if Google Search returned 0 usable URLs
        if (rawCandidates.isEmpty() && primaryQuery.isNotBlank()) {
            val ddgResults = LinkVerifier.searchDuckDuckGoFallback(primaryQuery, limit = 4)
            ddgResults.forEach { (title, url) ->
                val normalized = LinkVerifier.normalizeCandidateUrl(url) ?: return@forEach
                rawCandidates.putIfAbsent(normalized.lowercase(), Triple(title, "web_search", null))
            }
        }

        if (rawCandidates.isEmpty()) {
            val title = extraction.targetName.ifBlank { "لم يُعثر على مصدر نشط" }
            val honestMessage = when {
                googleError != null -> "تعذّر الوصول لبحث Google الحي ($googleError). جرّب مرة تانية."
                googleAttempted -> "بحث Google لم يرجّح أي رابط رسمي نشط لهذا الاسم."
                else -> "تمت قراءة الاسم لكن لم تتوفر جملة بحث صالحة."
            }
            return@coroutineScope HuntOutcome(
                status = HuntStatus.NOT_FOUND,
                title = title,
                url = "",
                domain = "",
                ocrText = extraction.ocrText,
                searchQuery = finalQueryDisplay,
                summary = honestMessage,
                candidates = emptyList(),
                httpStatus = null,
                sourceType = "none",
                errorMessage = googleError
            )
        }

        // 4. Verify up to 4 candidates in parallel via fast HTTP checks
        val entriesToVerify = rawCandidates.entries.take(4).toList()
        val verifiedAll = withContext(Dispatchers.IO) {
            entriesToVerify.map { (normalizedUrl, meta) ->
                async {
                    LinkVerifier.verifyCandidate(
                        rawTitle = meta.first,
                        rawUrl = normalizedUrl,
                        source = meta.second,
                        targetName = extraction.targetName.ifBlank { primaryQuery },
                        googleQuery = meta.third
                    )
                }
            }.awaitAll().filterNotNull()
        }

        val deduped = verifiedAll
            .groupBy { it.url.trimEnd('/').lowercase() }
            .map { (_, group) -> group.maxByOrNull { it.score }!! }

        val activeCandidates = deduped
            .filter { it.isReachable && !it.isSoft404 }
            .sortedByDescending { it.score }
        val protectedCandidates = deduped
            .filter { !it.isReachable && !it.isSoft404 && it.isBotProtected }
            .sortedByDescending { it.score }

        val ranked = (activeCandidates + protectedCandidates).take(3)
        val droppedDeadCount = deduped.size - activeCandidates.size - protectedCandidates.size

        if (ranked.isEmpty()) {
            val deadSummary = if (droppedDeadCount > 0) {
                "تم فحص $droppedDeadCount رابط لكنها غير نشطة أو متوقفة، لذلك لم أعتمد أياً منها."
            } else {
                "الروابط المكتشفة لم تكن نشطة بعد الفحص المباشر."
            }
            return@coroutineScope HuntOutcome(
                status = HuntStatus.NOT_FOUND,
                title = extraction.targetName.ifBlank { "لا يوجد مصدر نشط" },
                url = "",
                domain = "",
                ocrText = extraction.ocrText,
                searchQuery = finalQueryDisplay,
                summary = if (googleError != null) "$deadSummary • ملاحظة: $googleError" else deadSummary,
                candidates = emptyList(),
                httpStatus = null,
                sourceType = "none",
                errorMessage = googleError
            )
        }

        val top = ranked.first()
        val second = ranked.getOrNull(1)
        val isTrustedSource = top.source == "ocr_url" || top.source == "google_search"
        val isTrulyActive = top.isReachable && !top.isSoft404
        val exactMatchBonus = normalizedBrandMatchesDomain(
            extraction.targetName.ifBlank { primaryQuery },
            top.domain
        )
        val clearWinner = isTrulyActive && isTrustedSource && (
            top.source == "ocr_url" ||
                (top.score >= 76 && (second == null || (top.score - second.score) >= 14 || exactMatchBonus))
            )

        val displayTitle = extraction.targetName.ifBlank { top.verifiedTitle ?: top.title }

        return@coroutineScope if (clearWinner) {
            // Confirmed link: keep ONLY the single verified winner (no extra link clutter!)
            HuntOutcome(
                status = HuntStatus.HIGH_CONFIDENCE,
                title = displayTitle,
                url = top.url,
                domain = top.domain,
                ocrText = extraction.ocrText,
                searchQuery = finalQueryDisplay,
                summary = buildHonestSummary(top, isHigh = true, groundedNote = groundedNote, googleError = googleError),
                candidates = listOf(top),
                httpStatus = top.httpStatus,
                sourceType = top.source,
                errorMessage = googleError
            )
        } else {
            val count = ranked.size
            val ambiguousNote = when {
                !isTrulyActive && top.isBotProtected ->
                    "المصدر محمي من الفحص التلقائي (HTTP ${top.httpStatus}) — افتحه للتأكد."
                top.source == "web_search" ->
                    "تم استخدام بحث الويب البديل — راجع النتيجة قبل الاعتماد."
                else ->
                    "وجدت $count ${if (count == 1) "نتيجة محتملة" else "نتائج محتملة"} — اختر الصح."
            }
            val combinedSummary = listOfNotNull(
                ambiguousNote,
                googleError?.let { "تنبيه Google: $it" }
            ).joinToString(" • ")

            HuntOutcome(
                status = HuntStatus.AMBIGUOUS,
                title = displayTitle,
                url = top.url,
                domain = top.domain,
                ocrText = extraction.ocrText,
                searchQuery = finalQueryDisplay,
                summary = combinedSummary,
                candidates = ranked,
                httpStatus = top.httpStatus,
                sourceType = top.source,
                errorMessage = googleError
            )
        }
    }

    private fun normalizedBrandMatchesDomain(targetName: String, domain: String): Boolean {
        val normalizedTarget = targetName.lowercase().replace(Regex("[^a-z0-9\\u0600-\\u06FF]+"), "")
        val normalizedDomain = domain.lowercase().substringBeforeLast('.').replace("-", "").replace(".", "")
        return normalizedTarget.length >= 3 && normalizedDomain == normalizedTarget
    }

    private suspend fun searchWithGoogleGrounding(
        query: String,
        targetName: String
    ): GroundingSearchResult {
        val searchPrompt = """
            Use Google Search to find the official, currently ACTIVE website, official app store page, GitHub repository, or primary official source for: "$query" (target name: "$targetName").
            Rules:
            - Rely strictly on live Google Search results.
            - Prefer authoritative official domains over blogs, rumors, or aggregators.
            - Do NOT invent or type URLs manually.
            - Return one short plain Arabic sentence confirming what the official source is (20 words max).
        """.trimIndent()

        val response = try {
            runWithFallback(primarySearchModel, fallbackSearchModel) { model ->
                model.generateContent(searchPrompt)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Google Search grounding failed for '$query': ${e.message}")
            return GroundingSearchResult(
                sources = emptyList(),
                executedQueries = emptyList(),
                groundedNote = "",
                errorMessage = formatReadableGroundingError(e)
            )
        }

        val metadata = response.candidates.firstOrNull()?.groundingMetadata
        val chunks = metadata?.groundingChunks.orEmpty()
        val executedQueries = metadata?.webSearchQueries.orEmpty()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val sources = chunks.mapNotNull { chunk ->
            val web = chunk.web ?: return@mapNotNull null
            val uri = web.uri?.trim().orEmpty()
            val title = web.title?.trim().orEmpty()
            if (uri.startsWith("http://") || uri.startsWith("https://")) {
                title to uri
            } else {
                null
            }
        }.distinctBy { it.second.lowercase() }

        // Only surface model summary text if it is backed by actual Google Search chunks
        val groundedNote = if (sources.isNotEmpty()) {
            response.text
                ?.replace(Regex("https?://\\S+"), "")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.take(140)
                .orEmpty()
        } else {
            ""
        }

        return GroundingSearchResult(
            sources = sources,
            executedQueries = executedQueries,
            groundedNote = groundedNote,
            errorMessage = null
        )
    }

    private fun extractCleanJsonObject(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
    }

    private fun formatReadableGroundingError(e: Exception): String {
        val msg = e.localizedMessage.orEmpty()
        return when {
            e is UnknownHostException || msg.contains("Unable to resolve host", ignoreCase = true) ->
                "لا يوجد اتصال إنترنت"
            msg.contains("403", ignoreCase = true) || msg.contains("app check", ignoreCase = true) ->
                "HTTP 403 / App Check"
            msg.contains("429", ignoreCase = true) || msg.contains("quota", ignoreCase = true) ->
                "حد الاستخدام المؤقت (429)"
            e is TimeoutCancellationException -> "انتهى وقت استجابة بحث Google"
            else -> msg.ifBlank { "خطأ في خدمة بحث Google" }.take(90)
        }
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

    private fun buildHonestSummary(
        top: CandidateLink,
        isHigh: Boolean,
        groundedNote: String = "",
        googleError: String? = null
    ): String {
        val statusText = when {
            top.httpStatus != null && top.isReachable && !top.isSoft404 -> "نشط • HTTP ${top.httpStatus}"
            top.isBotProtected && top.httpStatus != null -> "محمي • HTTP ${top.httpStatus}"
            top.httpStatus != null -> "رد السيرفر بـ ${top.httpStatus}"
            else -> "لم يكتمل فحص HTTP"
        }
        val sourceLabel = when (top.source) {
            "ocr_url" -> if (top.googleQuery != null) "رابط مباشر من الفريم ومؤكد عبر Google" else "رابط مباشر من الفريم"
            "google_search" -> "Google Search (مصدر موثّق)"
            else -> "بحث ويب بديل"
        }
        val head = if (isHigh) {
            "تم التحقق ($statusText) • $sourceLabel"
        } else {
            "نتيجة محتملة ($statusText) • $sourceLabel"
        }
        val extras = listOfNotNull(
            groundedNote.takeIf { it.isNotBlank() && top.source == "google_search" },
            googleError?.let { "ملاحظة Google: $it" }
        )
        return (listOf(head) + extras).joinToString(" — ")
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
