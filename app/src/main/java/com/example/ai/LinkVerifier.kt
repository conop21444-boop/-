package com.example.ai

import android.util.Log
import com.example.data.CandidateCodec
import com.example.data.CandidateLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

private const val TAG = "LinkVerifier"

object LinkVerifier {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"

    private val TITLE_REGEX = Regex(
        "<title[^>]*>(.*?)</title>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val OG_TITLE_REGEX = Regex(
        "<meta[^>]+(?:property|name)=[\"'](?:og:title|twitter:title)[\"'][^>]+content=[\"']([^\"']+)[\"']",
        RegexOption.IGNORE_CASE
    )
    private val OG_TITLE_ALT_REGEX = Regex(
        "<meta[^>]+content=[\"']([^\"']+)[\"'][^>]+(?:property|name)=[\"'](?:og:title|twitter:title)[\"']",
        RegexOption.IGNORE_CASE
    )
    private val OG_SITE_REGEX = Regex(
        "<meta[^>]+property=[\"']og:site_name[\"'][^>]+content=[\"']([^\"']+)[\"']",
        RegexOption.IGNORE_CASE
    )

    private val DDG_RESULT_REGEX = Pattern.compile(
        "<a[^>]*class=\"[^\"]*result__a[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>",
        Pattern.CASE_INSENSITIVE or Pattern.DOTALL
    )

    private val TAG_STRIP_REGEX = Regex("<[^>]+>")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun normalizeCandidateUrl(raw: String): String? {
        var cleaned = raw.trim().trimEnd('.', ',', ';', ')', ']', '>', '"', '\'')
        if (cleaned.isBlank()) return null
        if (!cleaned.startsWith("http://", ignoreCase = true) &&
            !cleaned.startsWith("https://", ignoreCase = true)
        ) {
            if (!cleaned.contains('.') || cleaned.contains(' ')) return null
            cleaned = "https://$cleaned"
        }
        return try {
            val uri = java.net.URI(cleaned)
            val host = uri.host?.lowercase().orEmpty()
            if (host.isBlank() || !host.contains('.')) return null
            // Skip plain search engine query pages unless it's a Vertex grounding redirect we must resolve
            if ((host == "google.com" || host == "www.google.com") && uri.path.startsWith("/search")) {
                return null
            }
            cleaned
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Performs a fast HTTP GET (first 20KB max) to resolve redirects, confirm status code,
     * and extract real page <title> / og:title / og:site_name for high-accuracy matching.
     */
    suspend fun verifyCandidate(
        rawTitle: String,
        rawUrl: String,
        source: String,
        targetName: String,
        googleQuery: String? = null
    ): CandidateLink? = withContext(Dispatchers.IO) {
        val normalized = normalizeCandidateUrl(rawUrl) ?: return@withContext null
        var finalUrl = normalized
        var statusCode: Int? = null
        var pageTitle: String? = null
        var ogSiteName: String? = null
        var reachable = false
        var soft404 = false
        var botProtected = false
        val verifiedAt = System.currentTimeMillis()

        try {
            val request = Request.Builder()
                .url(normalized)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                .header("Accept-Language", "ar,en;q=0.9")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                statusCode = response.code
                finalUrl = stripTrackingParams(response.request.url.toString())
                reachable = response.code in 200..399
                botProtected = response.code == 403 || response.code == 429

                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if (contentType.contains("html") || contentType.isBlank()) {
                    val bodyStream = response.body?.byteStream()
                    if (bodyStream != null) {
                        val buffer = ByteArray(20 * 1024)
                        var totalRead = 0
                        while (totalRead < buffer.size) {
                            val read = bodyStream.read(buffer, totalRead, buffer.size - totalRead)
                            if (read <= 0) break
                            totalRead += read
                        }
                        if (totalRead > 0) {
                            val html = String(buffer, 0, totalRead, Charsets.UTF_8)
                            val htmlTitle = TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
                            val ogTitle = OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
                                ?: OG_TITLE_ALT_REGEX.find(html)?.groupValues?.getOrNull(1)
                            val siteName = OG_SITE_REGEX.find(html)?.groupValues?.getOrNull(1)

                            val best = ogTitle?.takeIf { it.isNotBlank() } ?: htmlTitle
                            if (!best.isNullOrBlank()) {
                                pageTitle = decodeHtml(best)
                                    .replace(WHITESPACE_REGEX, " ")
                                    .trim()
                                    .take(100)
                            }
                            if (!siteName.isNullOrBlank()) {
                                ogSiteName = decodeHtml(siteName)
                                    .replace(WHITESPACE_REGEX, " ")
                                    .trim()
                                    .take(60)
                            }
                            if (reachable) {
                                soft404 = looksLikeDeadOrParkedPage(pageTitle, ogSiteName)
                                if (soft404) {
                                    reachable = false
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "HTTP verification failed for $normalized: ${e.message}")
        }

        // Never return unresolved Vertex AI Search redirect wrapper links
        val domain = CandidateCodec.extractDomain(finalUrl)
        if (domain.endsWith("vertexaisearch.cloud.google.com")) {
            return@withContext null
        }

        val displayTitle = rawTitle.trim().ifBlank { pageTitle ?: ogSiteName ?: domain }
        val score = computeScore(
            targetName = targetName,
            candidateTitle = listOfNotNull(pageTitle, ogSiteName, displayTitle).joinToString(" "),
            domain = domain,
            url = finalUrl,
            source = source,
            httpStatus = statusCode,
            reachable = reachable,
            botProtected = botProtected,
            soft404 = soft404
        )

        CandidateLink(
            title = displayTitle,
            url = finalUrl,
            domain = domain,
            source = source,
            httpStatus = statusCode,
            verifiedTitle = pageTitle ?: ogSiteName,
            isReachable = reachable,
            score = score,
            verifiedAt = verifiedAt,
            isBotProtected = botProtected,
            isSoft404 = soft404,
            googleQuery = googleQuery
        )
    }

    suspend fun searchDuckDuckGoFallback(query: String, limit: Int = 5): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isBlank()) return@withContext emptyList()
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val searchUrl = "https://html.duckduckgo.com/html/?q=$encoded"
            val results = mutableListOf<Pair<String, String>>()
            try {
                val request = Request.Builder()
                    .url(searchUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext emptyList()
                    val html = response.body?.string().orEmpty()
                    val matcher = DDG_RESULT_REGEX.matcher(html)
                    while (matcher.find() && results.size < limit) {
                        val rawHref = matcher.group(1).orEmpty()
                        val rawText = matcher.group(2).orEmpty()
                        val targetUrl = unwrapDuckDuckGoUrl(rawHref) ?: continue
                        val cleanTitle = decodeHtml(rawText.replace(TAG_STRIP_REGEX, ""))
                            .replace(WHITESPACE_REGEX, " ")
                            .trim()
                        if (targetUrl.startsWith("http")) {
                            results.add(cleanTitle to targetUrl)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "DuckDuckGo fallback failed: ${e.message}")
            }
            results
        }

    private fun stripTrackingParams(url: String): String {
        return try {
            val uri = java.net.URI(url)
            val rawQuery = uri.rawQuery ?: return url
            val trackingPrefixes = listOf("utm_", "fbclid", "gclid", "mc_cid", "mc_eid")
            val kept = rawQuery.split("&")
                .filter { param ->
                    val key = param.substringBefore("=").lowercase()
                    trackingPrefixes.none { prefix -> key == prefix || key.startsWith(prefix) }
                }
            val newQuery = if (kept.isEmpty()) null else kept.joinToString("&")
            java.net.URI(uri.scheme, uri.authority, uri.path, newQuery, uri.fragment).toString()
        } catch (_: Exception) {
            url
        }
    }

    private fun looksLikeDeadOrParkedPage(pageTitle: String?, ogSiteName: String?): Boolean {
        val text = listOfNotNull(pageTitle, ogSiteName).joinToString(" ").lowercase().trim()
        if (text.isBlank()) return false
        val deadPatterns = listOf(
            "404 not found",
            "page not found",
            "error 404",
            "error 410",
            "410 gone",
            "this page could not be found",
            "domain for sale",
            "buy this domain",
            "parked domain",
            "account suspended",
            "الصفحة غير موجودة",
            "خطأ 404"
        )
        return deadPatterns.any { text.contains(it) } ||
            text == "404" ||
            text == "not found"
    }

    private fun unwrapDuckDuckGoUrl(href: String): String? {
        val cleaned = decodeHtml(href)
        val uddgIndex = cleaned.indexOf("uddg=")
        if (uddgIndex >= 0) {
            val param = cleaned.substring(uddgIndex + 5).substringBefore("&")
            return runCatching { URLDecoder.decode(param, "UTF-8") }.getOrNull()
        }
        return if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) {
            cleaned
        } else if (cleaned.startsWith("//")) {
            "https:$cleaned"
        } else {
            null
        }
    }

    private fun computeScore(
        targetName: String,
        candidateTitle: String,
        domain: String,
        url: String,
        source: String,
        httpStatus: Int?,
        reachable: Boolean,
        botProtected: Boolean,
        soft404: Boolean
    ): Int {
        var score = 0
        when (source) {
            "ocr_url" -> score += 48
            "google_search" -> score += 40
            "web_search" -> score += 12
        }

        when {
            soft404 -> score -= 120
            reachable -> score += 36
            botProtected -> score += 10
            httpStatus == 404 || httpStatus == 410 || (httpStatus != null && httpStatus >= 500) -> score -= 100
            else -> score -= 40
        }

        val normalizedTarget = targetName.lowercase().replace(Regex("[^a-z0-9\\u0600-\\u06FF]+"), "")
        val normalizedDomain = domain.lowercase().substringBeforeLast('.').replace("-", "").replace(".", "")

        // Strong bonus when the domain label directly matches the brand/product name
        if (normalizedTarget.length >= 3 && normalizedDomain.isNotEmpty()) {
            if (normalizedDomain == normalizedTarget) {
                score += 40
            } else if (normalizedDomain.contains(normalizedTarget) || normalizedTarget.contains(normalizedDomain)) {
                score += 22
            }
        }

        // Bonus for clean root/official pages over deep noisy tracking paths
        val pathDepth = url.substringAfter("://").substringAfter("/", "").split("/").count { it.isNotBlank() }
        if (pathDepth == 0) score += 8

        val targetTokens = targetName.lowercase()
            .split(Regex("[^a-z0-9\\u0600-\\u06FF]+"))
            .filter { it.length >= 2 }
        if (targetTokens.isNotEmpty()) {
            val domainLower = domain.lowercase()
            val titleLower = candidateTitle.lowercase()
            val domainHits = targetTokens.count { token -> domainLower.contains(token) }
            val titleHits = targetTokens.count { token -> titleLower.contains(token) }
            score += (domainHits * 16).coerceAtMost(32)
            score += (titleHits * 8).coerceAtMost(24)
        }
        return score
    }

    private fun decodeHtml(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&nbsp;", " ")
    }
}
