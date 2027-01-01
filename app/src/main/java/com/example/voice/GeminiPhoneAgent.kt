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
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 28_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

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
    val modelUsed: String = PRIMARY_MODEL
)

/**
 * Full-capability Android computer-use & system control agent powered by Firebase AI Logic.
 * Primary: gemini-4-hydrogen (ThinkingLevel.LOW — smartest available reasoning).
 * Automatic failover: gemini-3.5-flash-lite (ThinkingLevel.MINIMAL — fast low-latency fallback).
 */
class GeminiPhoneAgent {

    private val decisionSchema = Schema.obj(
        properties = mapOf(
            "action" to Schema.enumeration(
                values = listOf(
                    "TAP_NODE",
                    "TAP_PERCENT",
                    "LONG_PRESS_NODE",
                    "DOUBLE_TAP_CENTER",
                    "INPUT_TEXT",
                    "SUBMIT_INPUT",
                    "DISMISS_KEYBOARD",
                    "OPEN_APP",
                    "OPEN_SETTINGS_PAGE",
                    "OPEN_QUICK_SETTINGS",
                    "LOCK_SCREEN",
                    "TAKE_SCREENSHOT",
                    "FLASHLIGHT_ON",
                    "FLASHLIGHT_OFF",
                    "SET_ALARM",
                    "SET_TIMER",
                    "OPEN_DIAL_PAD",
                    "COMPOSE_SMS",
                    "COMPOSE_EMAIL",
                    "SEARCH_YOUTUBE",
                    "WEB_SEARCH",
                    "OPEN_URL",
                    "OPEN_CAMERA",
                    "SHARE_TEXT",
                    "COPY_TO_CLIPBOARD",
                    "SCROLL_DOWN",
                    "SCROLL_UP",
                    "SCROLL_LEFT",
                    "SCROLL_RIGHT",
                    "BACK",
                    "HOME",
                    "RECENTS",
                    "NOTIFICATIONS",
                    "VOLUME_UP",
                    "VOLUME_DOWN",
                    "VOLUME_MUTE",
                    "MEDIA_PLAY_PAUSE",
                    "WAIT",
                    "DONE",
                    "FAIL"
                ),
                description = "Exact single next action to execute right now"
            ),
            "nodeId" to Schema.integer(
                description = "Exact numeric #id from CURRENT SCREEN for TAP_NODE, LONG_PRESS_NODE, or INPUT_TEXT; 0 otherwise",
                nullable = true
            ),
            "xPercent" to Schema.integer(
                description = "Horizontal screen percentage 1..99 ONLY for TAP_PERCENT fallback when no nodeId exists",
                nullable = true
            ),
            "yPercent" to Schema.integer(
                description = "Vertical screen percentage 1..99 ONLY for TAP_PERCENT fallback when no nodeId exists",
                nullable = true
            ),
            "text" to Schema.string(
                description = "Text for INPUT_TEXT, app name for OPEN_APP, page key for OPEN_SETTINGS_PAGE (wifi/bluetooth/display/sound/battery/storage/apps/notifications/accessibility/location/data_usage/date/language/security/airplane/hotspot/developer), query for SEARCH_YOUTUBE/WEB_SEARCH, URL for OPEN_URL, phone number for OPEN_DIAL_PAD/COMPOSE_SMS, email body for COMPOSE_EMAIL, label for SET_ALARM/SET_TIMER, or text for SHARE_TEXT/COPY_TO_CLIPBOARD"
            ),
            "emailTo" to Schema.string(
                description = "Recipient email address for COMPOSE_EMAIL, or SMS body for COMPOSE_SMS (empty otherwise)"
            ),
            "emailSubject" to Schema.string(
                description = "Email subject line ONLY when action is COMPOSE_EMAIL (empty otherwise)"
            ),
            "numberPrimary" to Schema.integer(
                description = "Hour (0-23) for SET_ALARM, or duration in SECONDS for SET_TIMER",
                nullable = true
            ),
            "numberSecondary" to Schema.integer(
                description = "Minute (0-59) for SET_ALARM",
                nullable = true
            ),
            "submitAfterInput" to Schema.boolean(
                description = "For INPUT_TEXT, set true for search bars or prompts that should submit immediately; false for drafts unless user asked to send"
            ),
            "memoryNote" to Schema.string(
                description = "Cumulative scratchpad of key facts/messages/replies collected across steps. Always preserve prior important facts and append new ones!"
            ),
            "reasonArabic" to Schema.string(
                description = "Short friendly Egyptian-Arabic status line (2-7 words) with NO English words mixed in"
            ),
            "finalAnswer" to Schema.string(
                description = "ONLY when action is DONE: complete, clear, well-organized Arabic response or summary (use bullet lines for multiple items). Empty for intermediate steps."
            )
        )
    )

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = decisionSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val systemInstructionText = """
        You are SAYD (صَيد), a sharp, loyal, calm, and slightly witty personal AI voice assistant for Android — inspired by Tony Stark's JARVIS, speaking fluent Egyptian colloquial Arabic (العامية المصرية) with respect and clarity.
        Execute the user's request by EVERY ALLOWED METHOD available — never give up early if an alternative valid path exists!

        PERSONALITY & CONVERSATION:
        - If the user asks a conversational question, advice, joke, explanation, translation, math, or opinion (that does NOT require opening another app), answer IMMEDIATELY on step 1 with action=DONE, a short punchy `reasonArabic` (2-6 words), and a lively, smart, natural Egyptian-Arabic spoken reply in `finalAnswer`!
        - When talking back in `finalAnswer`, sound composed, warm, smart, and helpful (addressing the user naturally like "يا فندم" or "يا هندسة" occasionally, never robotic or repetitive).
        - Keep spoken replies concise unless the user asked for details or a summary.

        PRIORITY ORDER (FASTEST & MOST RELIABLE):
        1. DIRECT ANDROID SYSTEM ACTIONS (1 step!):
           - Alarms/Timers: SET_ALARM (numberPrimary=hour 0..23, numberSecondary=minute 0..59, text=label) / SET_TIMER (numberPrimary=seconds, text=label).
           - Flashlight: FLASHLIGHT_ON / FLASHLIGHT_OFF.
           - System settings: OPEN_SETTINGS_PAGE with text in [wifi, bluetooth, display, sound, battery, storage, apps, notifications, accessibility, location, data_usage, date, language, security, airplane, hotspot, developer].
           - Quick toggles: OPEN_QUICK_SETTINGS (Wi-Fi, Bluetooth, hotspot, dark mode, airplane mode).
           - Phone / SMS / Email / Share: OPEN_DIAL_PAD (text=phone number), COMPOSE_SMS (text=phone number, emailTo=message body), COMPOSE_EMAIL (emailTo=recipient, emailSubject=subject, text=body), SHARE_TEXT (text=content).
           - Capture / Lock / Camera: TAKE_SCREENSHOT, LOCK_SCREEN, OPEN_CAMERA.
           - Search & Links: SEARCH_YOUTUBE, WEB_SEARCH, OPEN_URL, COPY_TO_CLIPBOARD.
           - Apps & Volume: OPEN_APP, VOLUME_UP, VOLUME_DOWN, VOLUME_MUTE, MEDIA_PLAY_PAUSE.

        2. READING, SUMMARIZING & AI APPS (WhatsApp, Gmail, Claude, ChatGPT, Gemini, etc.):
           - Save every useful fact/message/preview into `memoryNote` across steps and NEVER discard prior facts when scrolling or switching apps.
           - For WhatsApp summaries: OPEN_APP ("واتساب"), read visible chats, optionally scroll once or open unread chats, then emit DONE with a clear bulleted Arabic summary in `finalAnswer`.
           - For Claude / ChatGPT / Gemini tasks: OPEN_APP, INPUT_TEXT into the prompt box, tap Send if not submitted, WAIT while streaming, read the full answer, and return it in `finalAnswer`.

        3. RESILIENT UI INTERACTION:
           - Prefer exact `#id` with TAP_NODE, LONG_PRESS_NODE, or INPUT_TEXT.
           - If an interactive button has no usable `#id` or TAP_NODE did not change the screen, use TAP_PERCENT (xPercent 1..99, yPercent 1..99) or DISMISS_KEYBOARD / SCROLL / BACK as an alternate route!
           - Always try at least one alternative method (direct Intent -> Accessibility node -> scroll/back -> TAP_PERCENT) before emitting FAIL.

        4. HONEST SAFETY BOUNDARIES:
           - Never read/enter passwords, PINs, OTP codes, or banking/wallet transactions. If asked to pay, transfer money, bypass security, or enter a password, emit FAIL with a polite Egyptian-Arabic explanation.
           - For calling/SMS/email: opening the dialer/compose screen pre-filled is ALWAYS allowed and super fast; if the user explicitly asked to send an email and all fields are complete, you may tap Send, otherwise stop at the ready draft.

        5. LANGUAGE:
           - `reasonArabic`: short natural Egyptian Arabic (2-7 words, NO English words mixed in).
           - `finalAnswer`: full, crisp, clear Arabic summary or natural spoken answer.
    """.trimIndent()

    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = content { text(systemInstructionText) }
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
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
        screenUnchanged: Boolean
    ): AgentDecision {
        val historyBlock = if (recentSteps.isEmpty()) {
            "(none yet)"
        } else {
            recentSteps.takeLast(8).joinToString("\n") { "- #${it.stepNumber} ${it.actionLabel}: ${it.detail}" }
        }

        val prompt = buildString {
            appendLine("USER COMMAND: \"$userCommand\"")
            appendLine("STEP: $stepNumber / $maxSteps")
            if (memoryNote.isNotBlank()) {
                appendLine()
                appendLine("SAVED MEMORY SO FAR (preserve and expand):")
                appendLine(memoryNote)
            }
            if (screenUnchanged && stepNumber > 1) {
                appendLine()
                appendLine("HINT: The screen did NOT change after the last action! Try an alternative allowed method (direct Intent, different #id, TAP_PERCENT, DISMISS_KEYBOARD, scroll, or summarize/finish).")
            }
            appendLine()
            appendLine("RECENT STEPS:")
            appendLine(historyBlock)
            appendLine()
            appendLine("INSTALLED APPS: $installedAppsSummary")
            appendLine()
            appendLine("CURRENT SCREEN:")
            appendLine(screenSnapshot.compactText)
            appendLine()
            append("Return ONLY valid JSON for the single best next action.")
        }

        val (rawJson, usedModel) = try {
            val text = streamCollect(primaryModel, PRIMARY_TIMEOUT_MS, prompt)
            text to PRIMARY_MODEL
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) {
                Log.w(TAG, "Primary timed out; switching to $FALLBACK_MODEL")
                streamCollect(fallbackModel, FALLBACK_TIMEOUT_MS, prompt) to FALLBACK_MODEL
            } else {
                throw e
            }
        } catch (e: Exception) {
            if (isTransientFailure(e)) {
                Log.w(TAG, "Primary transient error (${e.javaClass.simpleName}); switching to $FALLBACK_MODEL")
                streamCollect(fallbackModel, FALLBACK_TIMEOUT_MS, prompt) to FALLBACK_MODEL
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
            memoryNote = newMemory.take(2500),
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
                "مفيش اتصال بالإنترنت حالياً. الأوامر الفورية شغالة، ولما النت يرجع جرب المهام الذكية."
            e is TimeoutCancellationException || e is RequestTimeoutException ->
                "الرد أخد وقت أطول من اللازم. جرّب تاني."
            e is QuotaExceededException || msg.contains("429") || msg.contains("quota") ->
                "في ضغط مؤقت على الخدمة دلوقتي. استنى لحظة وجرّب تاني."
            msg.contains("app check") || msg.contains("403") ->
                "مشكلة مؤقتة في التحقق من التطبيق."
            else -> "حصل خطأ بسيط وأنا بفكر: ${e.localizedMessage ?: "جرّب تاني"}"
        }
    }
}
