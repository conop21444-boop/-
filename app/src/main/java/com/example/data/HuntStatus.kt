package com.example.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

enum class HuntStatus {
    PROCESSING,
    HIGH_CONFIDENCE,
    AMBIGUOUS,
    NOT_FOUND,
    ERROR;

    companion object {
        fun fromName(raw: String): HuntStatus =
            entries.firstOrNull { it.name == raw } ?: NOT_FOUND
    }
}

data class CandidateLink(
    val title: String,
    val url: String,
    val domain: String,
    val source: String,
    val httpStatus: Int? = null,
    val verifiedTitle: String? = null,
    val isReachable: Boolean = false,
    val score: Int = 0,
    val verifiedAt: Long = 0L,
    val isBotProtected: Boolean = false,
    val isSoft404: Boolean = false,
    val googleQuery: String? = null
)

object CandidateCodec {
    fun encode(candidates: List<CandidateLink>): String {
        val array = JSONArray()
        candidates.forEach { item ->
            val obj = JSONObject()
                .put("title", item.title)
                .put("url", item.url)
                .put("domain", item.domain)
                .put("source", item.source)
                .put("httpStatus", item.httpStatus ?: JSONObject.NULL)
                .put("verifiedTitle", item.verifiedTitle ?: JSONObject.NULL)
                .put("isReachable", item.isReachable)
                .put("score", item.score)
                .put("verifiedAt", item.verifiedAt)
                .put("isBotProtected", item.isBotProtected)
                .put("isSoft404", item.isSoft404)
                .put("googleQuery", item.googleQuery ?: JSONObject.NULL)
            array.put(obj)
        }
        return array.toString()
    }

    fun decode(json: String): List<CandidateLink> {
        if (json.isBlank()) return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val url = obj.optString("url").trim()
                if (url.isBlank()) return@mapNotNull null
                val domain = obj.optString("domain").ifBlank { extractDomain(url) }
                CandidateLink(
                    title = obj.optString("title").ifBlank { domain },
                    url = url,
                    domain = domain,
                    source = obj.optString("source").ifBlank { "web_search" },
                    httpStatus = if (obj.isNull("httpStatus")) null else obj.optInt("httpStatus"),
                    verifiedTitle = if (obj.isNull("verifiedTitle")) null else obj.optString("verifiedTitle").takeIf { it.isNotBlank() },
                    isReachable = obj.optBoolean("isReachable", false),
                    score = obj.optInt("score", 0),
                    verifiedAt = obj.optLong("verifiedAt", 0L),
                    isBotProtected = obj.optBoolean("isBotProtected", false),
                    isSoft404 = obj.optBoolean("isSoft404", false),
                    googleQuery = if (obj.isNull("googleQuery")) null else obj.optString("googleQuery").takeIf { it.isNotBlank() }
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun extractDomain(url: String): String {
        return try {
            val host = URI(url).host.orEmpty()
            host.removePrefix("www.")
        } catch (_: Exception) {
            url.removePrefix("https://").removePrefix("http://").substringBefore("/").removePrefix("www.")
        }
    }
}
