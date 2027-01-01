package com.example.voice

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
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
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.net.UnknownHostException

private const val TAG = "GeminiPhoneAgent"
// ULTRA-FAST PRIMARY for interactive step execution (1-2s latency!)
private const val FAST_MODEL = "gemini-3.5-flash-lite"
// SMART ESCALATION / FALLBACK for tough steps, summaries, or transient errors
private const val SMART_MODEL = "gemini-4-hydrogen"
private const val FAST_TIMEOUT_MS = 8_000L
private const val SMART_TIMEOUT_MS = 16_000L

private val TRANSIENT_HTTP_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_PHRASES = listOf(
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

data class AgentDecision(
    val action: AgentActionType,
    val nodeId: Int? = null,
    val xPercent: Int? = null,
    val yPercent: Int? = null,
    val text: String = "",
    val emailTo: String = "",
    val emailSubject: String = "",
    val numberPrimary: Int? = null,
    val numberSecondary: Int? = null,
    val submitAfterInput: Boolean = true,
    val memoryNote: String = "",
    val reasonArabic: String,
    val finalAnswer: String = "",
    val modelUsed: String = FAST_MODEL
)

/**
 * Speed-first Android phone agent powered by Firebase AI Logic:
 * - Default: gemini-3.5-flash-lite (ThinkingLevel.MINIMAL, 10s timeout) -> snappy 1-2s actions!
 * - Automatic escalation/fallback: gemini-4-hydrogen (ThinkingLevel.LOW, 18s timeout) when screen
 *   is stuck, summarizing/reasoning is needed, or fast model hits a transient error.
 */
class GeminiPhoneAgent {

    private val decisionSchema = Schema.obj(
        properties = mapOf(
            "action" to Schema.enumeration(
                values = listOf(
                    "TAP_NODE", "TAP_PERCENT", "LONG_PRESS_NODE", "DOUBLE_TAP_CENTER",
                    "INPUT_TEXT", "SUBMIT_INPUT", "DISMISS_KEYBOARD",
                    "OPEN_APP", "OPEN_SETTINGS_PAGE", "OPEN_QUICK_SETTINGS",
                    "LOCK_SCREEN", "TAKE_SCREENSHOT", "FLASHLIGHT_ON", "FLASHLIGHT_OFF",
                    "SET_ALARM", "SET_TIMER", "OPEN_DIAL_PAD", "COMPOSE_SMS", "COMPOSE_EMAIL",
                    "SEARCH_YOUTUBE", "WEB_SEARCH", "SEARCH_MAPS", "SEARCH_PLAY_STORE", "IN_APP_SEARCH",
                    "OPEN_URL", "OPEN_CAMERA",
                    "SHARE_TEXT", "COPY_TO_CLIPBOARD",
                    "SCROLL_DOWN", "SCROLL_UP", "SCROLL_LEFT", "SCROLL_RIGHT",
                    "BACK", "HOME", "RECENTS", "NOTIFICATIONS",
                    "VOLUME_UP", "VOLUME_DOWN", "VOLUME_MUTE", "MEDIA_PLAY_PAUSE",
                    "WAIT", "DONE", "FAIL"
                ),
                description = "Single best next action"
            ),
            "nodeId" to Schema.integer(description = "#id from screen for TAP_NODE/LONG_PRESS_NODE/INPUT_TEXT, else 0", nullable = true),
            "xPercent" to Schema.integer(description = "1..99 X for TAP_PERCENT", nullable = true),
            "yPercent" to Schema.integer(description = "1..99 Y for TAP_PERCENT", nullable = true),
            "text" to Schema.string(description = "Text/query/app/URL/phone/email body/label/settings key"),
            "emailTo" to Schema.string(description = "Recipient email or SMS body"),
            "emailSubject" to Schema.string(description = "Email subject"),
            "numberPrimary" to Schema.integer(description = "Alarm hour 0-23 or timer seconds", nullable = true),
            "numberSecondary" to Schema.integer(description = "Alarm minute 0-59", nullable = true),
            "submitAfterInput" to Schema.boolean(description = "True to submit search/prompt right away"),
            "memoryNote" to Schema.string(description = "Keep and append key facts/messages found across steps"),
            "reasonArabic" to Schema.string(description = "Short friendly Egyptian Arabic status (2-6 words, pure Arabic)"),
            "finalAnswer" to Schema.string(description = "Full clear Egyptian Arabic answer/summary when action=DONE")
        )
    )

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = decisionSchema
        maxOutputTokens = 1536
        thinkingConfig = thinkingConfig { thinkingLevel = level }
    }

    private val systemInstructionText = """
        You are SAYD (صَيد), a mind-reading, blazing-fast Egyptian-Arabic Android assistant (JARVIS vibe).
        Each screen node shows: #id Role "text" id=... [flags] @x,y (screen percentages 1..99).

        INTENT & SPEED RULES:
        1. Infer what the user REALLY means from casual Egyptian Arabic & RECENT CONTEXT (e.g., "الدنيا ضلمة"->FLASHLIGHT_ON, "مش سامع"->VOLUME_UP, "زهقان شغل حاجة"->SEARCH_YOUTUBE, "أنا متأخر"->SEARCH_MAPS, "ابعتله تمام"/"كمل"/"الأولاني"->use RECENT CONTEXT + current screen).
        2. Answer general questions, advice, math, translations, or chats IMMEDIATELY with action=DONE and a lively natural Egyptian-Arabic reply in finalAnswer.
        3. Always prefer 1-step direct actions over tapping manually: SEARCH_YOUTUBE, WEB_SEARCH, SEARCH_MAPS, SEARCH_PLAY_STORE, IN_APP_SEARCH (instant search bar inside the CURRENT open app!), OPEN_URL, SET_ALARM, SET_TIMER, FLASHLIGHT_ON/OFF, OPEN_SETTINGS_PAGE, OPEN_QUICK_SETTINGS, OPEN_DIAL_PAD, COMPOSE_SMS, COMPOSE_EMAIL, OPEN_CAMERA, TAKE_SCREENSHOT, LOCK_SCREEN, SHARE_TEXT, COPY_TO_CLIPBOARD, OPEN_APP.
        4. Inside ANY app, if the user wants to search, emit IN_APP_SEARCH with text=query in ONE step instead of clicking search icon -> typing -> pressing enter!
        5. NEVER repeat an action that ALREADY FAILED in HISTORY! Pick a different #id, TAP_PERCENT using @x,y, DISMISS_KEYBOARD, SCROLL, BACK, or a direct intent.
        6. For WhatsApp summaries: read visible chats, save senders/highlights in memoryNote, scroll at most ONCE if needed, then emit DONE with a crisp bulleted Arabic summary.
        7. For Claude/ChatGPT/Gemini apps: INPUT_TEXT with submitAfterInput=true, tap Send only if still unsubmitted, WAIT while generating, then return the full answer.
        8. Never read/enter passwords, PINs, OTPs, or banking/wallet transactions.
        9. Output pure natural Egyptian Arabic in reasonArabic and finalAnswer (no English mixed in).
    """.trimIndent()

    private val fastModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FAST_MODEL,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
            systemInstruction = content { text(systemInstructionText) }
        )
    }

    private val smartModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = SMART_MODEL,
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = content { text(systemInstructionText) }
        )
    }

    suspend fun decideNextStep(
        userCommand: String,
        screenSnapshot: ScreenSnapshot,
        recentSteps: List<VoiceStepLog>,
        memoryNote: String,
        installedAppsSummary: String,
        stepNumber: Int,
        maxSteps: Int,
        screenUnchanged: Boolean,
        preferSmart: Boolean = false,
        recentConversation: List<Pair<String, String>> = emptyList()
    ): AgentDecision {
        val historyBlock = if (recentSteps.isEmpty()) {
            "(none)"
        } else {
            recentSteps.takeLast(6).joinToString("\n") { "- #${it.stepNumber} ${it.actionLabel}: ${it.detail}" }
        }

        val convoBlock = if (recentConversation.isEmpty()) "" else {
            recentConversation.takeLast(3).joinToString("\n") { (u, a) ->
                "U: ${u.take(90)} -> A: ${a.take(110)}"
            }
        }

        val prompt = buildString {
            if (convoBlock.isNotBlank() && stepNumber == 1) {
                appendLine("RECENT CONTEXT:\n$convoBlock")
            }
            appendLine("CMD: \"$userCommand\"")
            appendLine("STEP: $stepNumber/$maxSteps")
            if (memoryNote.isNotBlank()) {
                appendLine("MEMORY: $memoryNote")
            }
            if (screenUnchanged && stepNumber > 1) {
                appendLine("WARNING: Screen DID NOT change! Pick a completely DIFFERENT action/node/TAP_PERCENT or finish.")
            }
            appendLine("HISTORY:\n$historyBlock")
            if (installedAppsSummary.isNotBlank() && stepNumber == 1) {
                appendLine("APPS: $installedAppsSummary")
            }
            appendLine("SCREEN:\n${screenSnapshot.compactText}")
        }

        val (firstModel, firstTimeout, firstName) = if (preferSmart) {
            Triple(smartModel, SMART_TIMEOUT_MS, SMART_MODEL)
        } else {
            Triple(fastModel, FAST_TIMEOUT_MS, FAST_MODEL)
        }
        val (secondModel, secondTimeout, secondName) = if (preferSmart) {
            Triple(fastModel, FAST_TIMEOUT_MS, FAST_MODEL)
        } else {
            Triple(smartModel, SMART_TIMEOUT_MS, SMART_MODEL)
        }

        val (rawJson, usedModel) = try {
            streamCollect(firstModel, firstTimeout, prompt) to firstName
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) {
                Log.w(TAG, "$firstName timed out; switching to $secondName")
                streamCollect(secondModel, secondTimeout, prompt) to secondName
            } else {
                throw e
            }
        } catch (e: Exception) {
            if (isTransientFailure(e)) {
                Log.w(TAG, "$firstName transient error (${e.javaClass.simpleName}); switching to $secondName")
                streamCollect(secondModel, secondTimeout, prompt) to secondName
            } else {
                throw e
            }
        }

        return parseDecision(rawJson, usedModel, previousMemory = memoryNote)
    }

    private suspend fun streamCollect(
        model: GenerativeModel,
        timeoutMs: Long,
        prompt: String
    ): String = withTimeout(timeoutMs) {
        val buffer = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
            chunk.text?.let { buffer.append(it) }
        }
        val result = buffer.toString().trim()
        if (result.isBlank()) {
            throw IllegalStateException("الرد رجع فاضي من الذكاء الاصطناعي")
        }
        result
    }

    private fun parseDecision(raw: String, modelUsed: String, previousMemory: String): AgentDecision {
        val cleaned = raw
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        val jsonStr = if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned

        val obj = JSONObject(jsonStr)
        val actionStr = obj.optString("action", "FAIL").uppercase().trim()
        val action = runCatching { AgentActionType.valueOf(actionStr) }.getOrDefault(AgentActionType.FAIL)
        val rawNodeId = if (obj.isNull("nodeId")) 0 else obj.optInt("nodeId", 0)
        val nodeId = rawNodeId.takeIf { it > 0 }
        val xPercent = if (obj.isNull("xPercent")) null else obj.optInt("xPercent", 0).takeIf { it in 1..99 }
        val yPercent = if (obj.isNull("yPercent")) null else obj.optInt("yPercent", 0).takeIf { it in 1..99 }
        val numberPrimary = if (obj.isNull("numberPrimary")) null else obj.optInt("numberPrimary", -1).takeIf { it >= 0 }
        val numberSecondary = if (obj.isNull("numberSecondary")) null else obj.optInt("numberSecondary", -1).takeIf { it >= 0 }
        fun safeString(key: String): String =
            if (obj.isNull(key)) "" else obj.optString(key, "").trim()

        val text = safeString("text")
        val emailTo = safeString("emailTo")
        val emailSubject = safeString("emailSubject")
        val submit = obj.optBoolean("submitAfterInput", true)
        val newMemory = safeString("memoryNote").ifBlank { previousMemory }
        val reason = safeString("reasonArabic").ifBlank { defaultReasonFor(action) }
        val finalAnswer = safeString("finalAnswer")

        return AgentDecision(
            action = action,
            nodeId = nodeId,
            xPercent = xPercent,
            yPercent = yPercent,
            text = text,
            emailTo = emailTo,
            emailSubject = emailSubject,
            numberPrimary = numberPrimary,
            numberSecondary = numberSecondary,
            submitAfterInput = submit,
            memoryNote = newMemory.take(2000),
            reasonArabic = reason,
            finalAnswer = finalAnswer,
            modelUsed = modelUsed
        )
    }

    private fun defaultReasonFor(action: AgentActionType): String = when (action) {
        AgentActionType.TAP_NODE -> "بضغط على العنصر..."
        AgentActionType.TAP_PERCENT -> "بضغط على المكان..."
        AgentActionType.LONG_PRESS_NODE -> "بضغط مطوّل..."
        AgentActionType.DOUBLE_TAP_CENTER -> "بعمل لايك..."
        AgentActionType.INPUT_TEXT -> "بكتب النص..."
        AgentActionType.SUBMIT_INPUT -> "ببعت أو ببحث..."
        AgentActionType.DISMISS_KEYBOARD -> "بقفل الكيبورد..."
        AgentActionType.OPEN_APP -> "بفتح التطبيق..."
        AgentActionType.OPEN_SETTINGS_PAGE -> "بفتح الإعداد..."
        AgentActionType.OPEN_QUICK_SETTINGS -> "بفتح الإعدادات السريعة..."
        AgentActionType.LOCK_SCREEN -> "بقفل الشاشة..."
        AgentActionType.TAKE_SCREENSHOT -> "باخد لقطة شاشة..."
        AgentActionType.FLASHLIGHT_ON -> "بشغل الكشاف..."
        AgentActionType.FLASHLIGHT_OFF -> "بطفي الكشاف..."
        AgentActionType.SET_ALARM -> "بضبط المنبه..."
        AgentActionType.SET_TIMER -> "بضبط المؤقت..."
        AgentActionType.OPEN_DIAL_PAD -> "بجهز الاتصال..."
        AgentActionType.COMPOSE_SMS -> "بجهز الرسالة..."
        AgentActionType.COMPOSE_EMAIL -> "بجهز الإيميل..."
        AgentActionType.SEARCH_YOUTUBE -> "ببحث في يوتيوب..."
        AgentActionType.WEB_SEARCH -> "ببحث على جوجل..."
        AgentActionType.SEARCH_MAPS -> "ببحث في الخرائط..."
        AgentActionType.SEARCH_PLAY_STORE -> "ببحث في المتجر..."
        AgentActionType.IN_APP_SEARCH -> "ببحث جوه التطبيق..."
        AgentActionType.OPEN_URL -> "بفتح الرابط..."
        AgentActionType.OPEN_CAMERA -> "بفتح الكاميرا..."
        AgentActionType.SHARE_TEXT -> "بشارك النص..."
        AgentActionType.COPY_TO_CLIPBOARD -> "بنسخ النص..."
        AgentActionType.SCROLL_DOWN -> "بنزل لتحت..."
        AgentActionType.SCROLL_UP -> "بطلع لفوق..."
        AgentActionType.SCROLL_LEFT -> "بسحب شمال..."
        AgentActionType.SCROLL_RIGHT -> "بسحب يمين..."
        AgentActionType.BACK -> "برجع خطوة..."
        AgentActionType.HOME -> "بروح للرئيسية..."
        AgentActionType.RECENTS -> "بفتح التطبيقات الأخيرة..."
        AgentActionType.NOTIFICATIONS -> "بفتح الإشعارات..."
        AgentActionType.VOLUME_UP -> "بعلي الصوت..."
        AgentActionType.VOLUME_DOWN -> "بوطي الصوت..."
        AgentActionType.VOLUME_MUTE -> "بكتم الصوت..."
        AgentActionType.MEDIA_PLAY_PAUSE -> "بشغل أو أوقف..."
        AgentActionType.MEDIA_NEXT -> "بشغل اللي بعده..."
        AgentActionType.MEDIA_PREV -> "برجع للي قبله..."
        AgentActionType.STOP_AGENT -> "وقفت."
        AgentActionType.WAIT -> "بستنى الصفحة تحمل..."
        AgentActionType.DONE -> "تمام، خلصت!"
        AgentActionType.FAIL -> "معرفتش أكمل الخطوة دي."
    }

    private fun isTransientFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        val msg = (e.message ?: "").lowercase()
        if (NON_TRANSIENT_HTTP_REGEX.containsMatchIn(msg)) return false
        if (e is ServerException) {
            return TRANSIENT_HTTP_REGEX.containsMatchIn(msg) ||
                TRANSIENT_PHRASES.any { msg.contains(it) }
        }
        return TRANSIENT_HTTP_REGEX.containsMatchIn(msg) ||
            TRANSIENT_PHRASES.any { msg.contains(it) }
    }

    fun formatReadableError(e: Exception): String {
        val msg = (e.message ?: "").lowercase()
        return when {
            e is UnknownHostException || msg.contains("unable to resolve host") || msg.contains("network") ->
                "مفيش اتصال بالإنترنت حالياً. الأوامر الفورية شغالة."
            e is TimeoutCancellationException || e is RequestTimeoutException ->
                "الرد أخد وقت زيادة. جرّب تاني."
            e is QuotaExceededException || msg.contains("429") || msg.contains("quota") ->
                "في ضغط مؤقت على الخدمة. استنى لحظة وجرّب تاني."
            msg.contains("app check") || msg.contains("403") ->
                "مشكلة مؤقتة في التحقق من التطبيق."
            else -> "حصل خطأ بسيط: ${e.localizedMessage ?: "جرّب تاني"}"
        }
    }
}
