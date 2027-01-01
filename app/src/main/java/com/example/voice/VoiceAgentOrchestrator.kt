package com.example.voice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import com.example.data.SaydSettings
import com.example.data.SettingsRepository
import com.example.data.VoiceHistoryRepository
import com.example.eye.SaydAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified executor supporting instant Egyptian-Arabic commands, direct Android system/hardware
 * intents (flashlight, screenshot, lock, settings pages, alarms, timers, dial, SMS, email, share,
 * YouTube/web search), and full multi-step Gemini computer-use loops with persistent memory.
 */
class VoiceAgentOrchestrator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settingsRepository: SettingsRepository,
    private val historyRepository: VoiceHistoryRepository,
    private val onSpeak: (text: String, autoListenAfter: Boolean) -> Unit = { _, _ -> },
    private val onStopSpeak: () -> Unit = {},
    private val onCommandSaved: (VoiceTaskRecord) -> Unit = {}
) {
    private val appLauncher = InstalledAppLauncher(context)
    private val geminiAgent = GeminiPhoneAgent()
    private val recentConversation = ArrayDeque<Pair<String, String>>()
    private var activeJob: Job? = null

    fun cancelActiveTask(reason: String = "تم إيقاف الأمر.") {
        onStopSpeak()
        val hadJob = activeJob?.isActive == true
        activeJob?.cancel()
        activeJob = null
        if (hadJob) {
            VoiceAgentStateBus.finishSuccess(reason)
        }
    }

    fun runCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isBlank()) return

        val fastMatch = FastCommandRouter.route(command)
        if (fastMatch?.action == AgentActionType.STOP_AGENT) {
            cancelActiveTask(fastMatch.replyArabic)
            scope.launch {
                val s = runCatching { settingsRepository.settings.first() }.getOrDefault(SaydSettings())
                val reply = JarvisPersona.decorateFastReply(AgentActionType.STOP_AGENT, fastMatch.replyArabic, s.assistantStyle == "jarvis")
                if (s.speakReplies) onSpeak(reply, false)
            }
            return
        }

        onStopSpeak()
        activeJob?.cancel()
        activeJob = scope.launch(Dispatchers.Default) {
            val startedAt = System.currentTimeMillis()
            val settings = runCatching { settingsRepository.settings.first() }.getOrDefault(SaydSettings())
            val isJarvis = settings.assistantStyle == "jarvis"
            val autoListen = settings.continuousConversation
            val steps = mutableListOf<VoiceStepLog>()

            VoiceAgentStateBus.beginCommand(command, settings.maxAgentSteps)

            try {
                // PATH 0: Instant zero-network JARVIS chat reply (time, date, greetings, thanks, identity)
                val quickChat = JarvisPersona.quickChatReply(command, isJarvis)
                if (quickChat != null) {
                    val step = VoiceStepLog(1, "رد فوري", quickChat, usedAi = false)
                    steps += step
                    VoiceAgentStateBus.recordStep(step, quickChat, AgentPhase.DONE)
                    VoiceAgentStateBus.finishSuccess(quickChat, fullAnswer = quickChat)
                    if (settings.speakReplies) onSpeak(quickChat, autoListen)
                    saveHistory(command, true, quickChat, quickChat, usedAi = false, steps, System.currentTimeMillis() - startedAt)
                    return@launch
                }

                // PATH 1: Sub-millisecond local Egyptian-Arabic execution
                if (fastMatch != null) {
                    val result = withContext(Dispatchers.Main.immediate) {
                        executeAction(
                            action = fastMatch.action,
                            nodeId = null,
                            xPercent = null,
                            yPercent = null,
                            text = fastMatch.targetQuery,
                            emailTo = "",
                            emailSubject = "",
                            numberPrimary = fastMatch.numberPrimary,
                            numberSecondary = fastMatch.numberSecondary,
                            submit = false
                        )
                    }
                    val ok = result.first
                    val msg = if (ok) {
                        if (fastMatch.action == AgentActionType.OPEN_APP && result.second.isNotBlank()) {
                            if (isJarvis) "تحت أمرك، فتحت ${result.second}." else "فتحت ${result.second}."
                        } else {
                            JarvisPersona.decorateFastReply(fastMatch.action, fastMatch.replyArabic, isJarvis)
                        }
                    } else {
                        result.second.ifBlank { "فعّل خدمة إمكانية الوصول الأول عشان أنفذ الأمر." }
                    }

                    val step = VoiceStepLog(1, fastMatch.actionBadge, msg, usedAi = false)
                    steps += step
                    VoiceAgentStateBus.recordStep(step, msg, if (ok) AgentPhase.DONE else AgentPhase.ERROR)
                    if (ok) VoiceAgentStateBus.finishSuccess(msg) else VoiceAgentStateBus.finishError(msg)
                    if (settings.speakReplies) onSpeak(msg, ok && autoListen)
                    saveHistory(command, ok, msg, "", usedAi = false, steps, System.currentTimeMillis() - startedAt)
                    return@launch
                }

                // PATH 2: Full Multi-Step Gemini Agent (conversational Q&A OR cross-app control)
                val accessibility = SaydAccessibilityService.instance
                if (accessibility == null) {
                    // Still allow pure conversational voice replies even before Accessibility is enabled!
                    val decision = geminiAgent.decideNextStep(
                        userCommand = command,
                        screenSnapshot = ScreenSnapshot("", false, emptyList(), "[بدون شاشة — أجب على سؤال المستخدم مباشرة لو سؤال عام، أو اطلب تفعيل إمكانية الوصول لو يحتاج لمس الشاشة]", 0, ""),
                        recentSteps = emptyList(),
                        memoryNote = "",
                        installedAppsSummary = appLauncher.getInstalledAppNamesSummary(),
                        stepNumber = 1,
                        maxSteps = 1,
                        screenUnchanged = false,
                        recentConversation = recentConversation.toList()
                    )
                    if (decision.action == AgentActionType.DONE) {
                        val full = decision.finalAnswer.ifBlank { decision.reasonArabic }
                        val shortReply = decision.reasonArabic.ifBlank { "تحت أمرك." }
                        VoiceAgentStateBus.finishSuccess(shortReply, fullAnswer = full)
                        if (settings.speakReplies) onSpeak(if (full.length <= 650) full else shortReply, autoListen)
                        saveHistory(command, true, shortReply, full, usedAi = true, listOf(VoiceStepLog(1, "رد ذكي", shortReply, true)), System.currentTimeMillis() - startedAt)
                        return@launch
                    }
                    val msg = "لازم تفعّل خدمة إمكانية الوصول الأول عشان أقدر أتحكم في كل التطبيقات والشاشة."
                    VoiceAgentStateBus.finishError(msg)
                    if (settings.speakReplies) onSpeak(msg, false)
                    saveHistory(command, false, msg, "", usedAi = false, steps, System.currentTimeMillis() - startedAt)
                    return@launch
                }

                // Pre-launch target app in 0ms to save an entire AI roundtrip!
                val prelaunchApp = FastCommandRouter.detectPrelaunchApp(command)
                if (prelaunchApp != null) {
                    val beforeSig = accessibility.captureScreenSnapshot().signature
                    val (opened, label) = withContext(Dispatchers.Main.immediate) {
                        appLauncher.launchByQuery(prelaunchApp).fold(
                            onSuccess = { true to it },
                            onFailure = { false to "" }
                        )
                    }
                    if (opened) {
                        val s0 = VoiceStepLog(0, "فتح تطبيق", "فتحت $label ✓", usedAi = false)
                        steps += s0
                        VoiceAgentStateBus.recordStep(s0, "فتحت $label…", AgentPhase.ACTING)
                        waitForScreenChange(accessibility, beforeSig, maxWaitMs = 900L)
                    }
                }

                val appsSummary = appLauncher.getInstalledAppNamesSummary(40)
                var lastSignature = 0
                var screenUnchanged = false
                val seenActionCounts = HashMap<String, Int>()
                var memoryNote = ""
                var spokeOpeningAck = false
                val maxSteps = settings.maxAgentSteps.coerceIn(4, 16)

                for (stepNum in 1..maxSteps) {
                    val snapshot = accessibility.captureScreenSnapshot()
                    if (snapshot.isBlockedSensitiveApp) {
                        val msg = "وقفت عشان ده تطبيق بنكي أو محفظة محمية."
                        VoiceAgentStateBus.finishError(msg)
                        if (settings.speakReplies) onSpeak(msg, false)
                        saveHistory(command, false, msg, "", usedAi = true, steps, System.currentTimeMillis() - startedAt)
                        return@launch
                    }

                    screenUnchanged = stepNum > 1 && snapshot.signature == lastSignature && snapshot.signature != 0

                    VoiceAgentStateBus.setThinking(
                        if (stepNum == 1) "بفهم وبنفذ…" else "خطوة $stepNum من $maxSteps…",
                        stepNum
                    )

                    val wantsDeepReasoning = listOf("لخص", "ترجم", "اشرح", "اقرا", "اكتبله", "ايميل", "خطة", "حلل")
                        .any { command.contains(it) }
                    val decision = geminiAgent.decideNextStep(
                        userCommand = command,
                        screenSnapshot = snapshot,
                        recentSteps = steps,
                        memoryNote = memoryNote,
                        installedAppsSummary = appsSummary,
                        stepNumber = stepNum,
                        maxSteps = maxSteps,
                        screenUnchanged = screenUnchanged,
                        preferSmart = screenUnchanged || wantsDeepReasoning,
                        recentConversation = recentConversation.toList()
                    )

                    if (decision.memoryNote.isNotBlank()) {
                        memoryNote = decision.memoryNote
                        VoiceAgentStateBus.updateMemory(memoryNote)
                    }

                    when (decision.action) {
                        AgentActionType.DONE -> {
                            val full = decision.finalAnswer.ifBlank { decision.reasonArabic }
                            val shortReply = if (decision.reasonArabic.isNotBlank()) decision.reasonArabic else "تمام، خلصت!"
                            val step = VoiceStepLog(stepNum, "تم", shortReply, usedAi = true)
                            steps += step
                            VoiceAgentStateBus.finishSuccess(shortReply, fullAnswer = full)
                            if (settings.speakReplies) {
                                val spoken = if (full.length <= 650) full else shortReply
                                onSpeak(spoken, autoListen)
                            }
                            saveHistory(command, true, shortReply, full, usedAi = true, steps, System.currentTimeMillis() - startedAt)
                            return@launch
                        }
                        AgentActionType.FAIL -> {
                            val msg = decision.finalAnswer.ifBlank { decision.reasonArabic }
                            val step = VoiceStepLog(stepNum, "تعذّر", decision.reasonArabic, usedAi = true)
                            steps += step
                            VoiceAgentStateBus.finishError(msg)
                            if (settings.speakReplies) onSpeak(decision.reasonArabic, false)
                            saveHistory(command, false, decision.reasonArabic, msg, usedAi = true, steps, System.currentTimeMillis() - startedAt)
                            return@launch
                        }
                        else -> Unit
                    }

                    val fingerprint = "${decision.action}:${decision.nodeId}:${decision.xPercent}:${decision.yPercent}:${decision.text}:${snapshot.signature}"
                    val attempts = (seenActionCounts[fingerprint] ?: 0) + 1
                    seenActionCounts[fingerprint] = attempts
                    if (attempts >= 2 && decision.action != AgentActionType.WAIT) {
                        val hasMemory = memoryNote.isNotBlank()
                        val msg = if (hasMemory) "ده اللي قدرت أجمعه قبل ما الشاشة تقف." else "وقفت عشان نفس الخطوة اتكررت بدون تغيير."
                        if (hasMemory) VoiceAgentStateBus.finishSuccess(msg, memoryNote) else VoiceAgentStateBus.finishError(msg)
                        if (settings.speakReplies) onSpeak(msg, false)
                        saveHistory(command, hasMemory, msg, memoryNote, usedAi = true, steps, System.currentTimeMillis() - startedAt)
                        return@launch
                    }

                    if (!spokeOpeningAck && settings.speakReplies && isJarvis && prelaunchApp == null) {
                        spokeOpeningAck = true
                        onSpeak(JarvisPersona.openingAck(true), false)
                    }

                    val badge = actionLabelArabic(decision.action)
                    VoiceAgentStateBus.recordStep(
                        VoiceStepLog(stepNum, badge, decision.reasonArabic, usedAi = true),
                        decision.reasonArabic,
                        AgentPhase.ACTING
                    )

                    val (ok, info) = withContext(Dispatchers.Main.immediate) {
                        executeAction(
                            action = decision.action,
                            nodeId = decision.nodeId,
                            xPercent = decision.xPercent,
                            yPercent = decision.yPercent,
                            text = decision.text,
                            emailTo = decision.emailTo,
                            emailSubject = decision.emailSubject,
                            numberPrimary = decision.numberPrimary,
                            numberSecondary = decision.numberSecondary,
                            submit = decision.submitAfterInput
                        )
                    }

                    // Log REAL outcome so Gemini never blindly repeats a failed tap!
                    val outcomeText = if (ok) {
                        if (info.isNotBlank()) "✓ ${decision.reasonArabic} ($info)" else "✓ ${decision.reasonArabic}"
                    } else {
                        "✗ فشل: ${info.ifBlank { "المحاولة معملتش تأثير" }}"
                    }
                    steps += VoiceStepLog(stepNum, badge, outcomeText, usedAi = true)

                    if (!ok && info.isNotBlank() && decision.action in setOf(
                            AgentActionType.OPEN_APP,
                            AgentActionType.COMPOSE_EMAIL,
                            AgentActionType.OPEN_URL,
                            AgentActionType.FLASHLIGHT_ON,
                            AgentActionType.FLASHLIGHT_OFF,
                            AgentActionType.SET_ALARM,
                            AgentActionType.SET_TIMER
                        )
                    ) {
                        VoiceAgentStateBus.finishError(info)
                        if (settings.speakReplies) onSpeak(info, false)
                        saveHistory(command, false, info, "", usedAi = true, steps, System.currentTimeMillis() - startedAt)
                        return@launch
                    }

                    lastSignature = snapshot.signature

                    val maxWaitMs = when (decision.action) {
                        AgentActionType.OPEN_APP, AgentActionType.OPEN_SETTINGS_PAGE, AgentActionType.OPEN_CAMERA -> 950L
                        AgentActionType.COMPOSE_EMAIL, AgentActionType.COMPOSE_SMS, AgentActionType.OPEN_DIAL_PAD -> 800L
                        AgentActionType.SEARCH_YOUTUBE, AgentActionType.WEB_SEARCH, AgentActionType.SEARCH_MAPS,
                        AgentActionType.SEARCH_PLAY_STORE, AgentActionType.OPEN_URL -> 1000L
                        AgentActionType.IN_APP_SEARCH -> 750L
                        AgentActionType.INPUT_TEXT -> 360L
                        AgentActionType.SUBMIT_INPUT -> 850L
                        AgentActionType.WAIT -> 1150L
                        AgentActionType.SCROLL_DOWN, AgentActionType.SCROLL_UP -> 360L
                        else -> 420L
                    }
                    if (decision.action == AgentActionType.WAIT) {
                        delay(maxWaitMs)
                    } else {
                        waitForScreenChange(accessibility, snapshot.signature, maxWaitMs)
                    }
                }

                val hasMemory = memoryNote.isNotBlank()
                val msg = if (hasMemory) "ده ملخص اللي جمعته:" else "وصلت للحد الأقصى ($maxSteps خطوات). قولي لو تحب أكمل."
                VoiceAgentStateBus.finishSuccess(msg, fullAnswer = memoryNote)
                if (settings.speakReplies) onSpeak(msg, autoListen)
                saveHistory(command, true, msg, memoryNote, usedAi = true, steps, System.currentTimeMillis() - startedAt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = geminiAgent.formatReadableError(e)
                VoiceAgentStateBus.finishError(msg)
                if (settings.speakReplies) onSpeak(msg, false)
                saveHistory(command, false, msg, "", usedAi = true, steps, System.currentTimeMillis() - startedAt)
            }
        }
    }

    private fun executeAction(
        action: AgentActionType,
        nodeId: Int?,
        xPercent: Int?,
        yPercent: Int?,
        text: String,
        emailTo: String,
        emailSubject: String,
        numberPrimary: Int?,
        numberSecondary: Int?,
        submit: Boolean
    ): Pair<Boolean, String> {
        val acc = SaydAccessibilityService.instance
        val audio = context.getSystemService(AudioManager::class.java)

        return when (action) {
            AgentActionType.OPEN_APP -> {
                appLauncher.launchByQuery(text).fold(
                    onSuccess = { appName -> true to appName },
                    onFailure = { err -> false to (err.message ?: "ملقتش التطبيق ده على الموبايل.") }
                )
            }
            AgentActionType.OPEN_SETTINGS_PAGE -> openSettingsPage(text)
            AgentActionType.OPEN_QUICK_SETTINGS -> (acc?.performQuickSettings() == true) to ""
            AgentActionType.LOCK_SCREEN -> (acc?.performLockScreen() == true) to "الميزة دي بتحتاج أندرويد ٩ أو أحدث وتفعيل إمكانية الوصول."
            AgentActionType.TAKE_SCREENSHOT -> (acc?.performTakeScreenshot() == true) to "الميزة دي بتحتاج أندرويد ٩ أو أحدث وتفعيل إمكانية الوصول."
            AgentActionType.FLASHLIGHT_ON -> setTorch(true)
            AgentActionType.FLASHLIGHT_OFF -> setTorch(false)
            AgentActionType.SET_ALARM -> setAlarm(numberPrimary ?: 7, numberSecondary ?: 0, text)
            AgentActionType.SET_TIMER -> setTimer(numberPrimary ?: 60, text)
            AgentActionType.OPEN_DIAL_PAD -> openDialPad(text)
            AgentActionType.COMPOSE_SMS -> composeSms(text, emailTo)
            AgentActionType.COMPOSE_EMAIL -> launchEmailCompose(emailTo, emailSubject, text)
            AgentActionType.SEARCH_YOUTUBE -> launchYouTubeSearch(text)
            AgentActionType.WEB_SEARCH -> launchWebSearch(text)
            AgentActionType.SEARCH_MAPS -> launchMapsSearch(text)
            AgentActionType.SEARCH_PLAY_STORE -> launchPlayStoreSearch(text)
            AgentActionType.IN_APP_SEARCH -> {
                if (acc == null) false to "فعّل إمكانية الوصول الأول للبحث داخل التطبيق"
                else acc.quickSearchOnCurrentScreen(text) to if (text.isNotBlank()) "تم البحث عن $text" else ""
            }
            AgentActionType.OPEN_URL -> launchUrl(text)
            AgentActionType.OPEN_CAMERA -> openCamera()
            AgentActionType.SHARE_TEXT -> shareText(text)
            AgentActionType.COPY_TO_CLIPBOARD -> copyToClipboard(text)
            AgentActionType.VOLUME_UP -> {
                audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                true to "تم رفع الصوت"
            }
            AgentActionType.VOLUME_DOWN -> {
                audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                true to "تم خفض الصوت"
            }
            AgentActionType.VOLUME_MUTE -> {
                audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                true to "تم كتم الصوت"
            }
            AgentActionType.MEDIA_PLAY_PAUSE -> dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            AgentActionType.MEDIA_NEXT -> dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_NEXT)
            AgentActionType.MEDIA_PREV -> dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            AgentActionType.WAIT -> true to "انتظار"
            AgentActionType.BACK -> (acc?.performBack() == true) to ""
            AgentActionType.HOME -> (acc?.performHome() == true) to ""
            AgentActionType.RECENTS -> (acc?.performRecents() == true) to ""
            AgentActionType.NOTIFICATIONS -> (acc?.performNotifications() == true) to ""
            AgentActionType.DISMISS_KEYBOARD -> (acc?.dismissKeyboard() == true) to ""
            AgentActionType.SCROLL_DOWN -> (acc?.scrollDown() == true) to ""
            AgentActionType.SCROLL_UP -> (acc?.scrollUp() == true) to ""
            AgentActionType.SCROLL_LEFT -> (acc?.scrollLeft() == true) to ""
            AgentActionType.SCROLL_RIGHT -> (acc?.scrollRight() == true) to ""
            AgentActionType.DOUBLE_TAP_CENTER -> (acc?.performCenterDoubleTap() == true) to ""
            AgentActionType.TAP_NODE -> {
                if (acc == null || nodeId == null) false to "تعذّر تحديد الزرار"
                else acc.tapNodeById(nodeId) to ""
            }
            AgentActionType.TAP_PERCENT -> {
                if (acc == null || xPercent == null || yPercent == null) false to "تعذّر تحديد المكان"
                else acc.tapPercent(xPercent.toFloat(), yPercent.toFloat()) to ""
            }
            AgentActionType.LONG_PRESS_NODE -> {
                if (acc == null || nodeId == null) false to "تعذّر الضغط المطوّل"
                else acc.longPressNodeById(nodeId) to ""
            }
            AgentActionType.INPUT_TEXT -> {
                if (acc == null) false to "خدمة إمكانية الوصول غير مفعّلة"
                else acc.inputTextOnNode(nodeId, text, submit) to ""
            }
            AgentActionType.SUBMIT_INPUT -> {
                if (acc == null) false to "خدمة إمكانية الوصول غير مفعّلة"
                else acc.submitFocusedInput() to ""
            }
            AgentActionType.STOP_AGENT, AgentActionType.DONE, AgentActionType.FAIL -> true to ""
        }
    }

    private fun setTorch(enabled: Boolean): Pair<Boolean, String> {
        return runCatching {
            val cm = context.getSystemService(CameraManager::class.java)
                ?: return false to "الكشاف غير متاح."
            val torchId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false to "الجهاز مفيهوش فلاش."
            cm.setTorchMode(torchId, enabled)
            true to if (enabled) "شغّلت الكشاف." else "طفيت الكشاف."
        }.getOrElse {
            false to "تعذّر التحكم في الكشاف حالياً."
        }
    }

    private fun openSettingsPage(rawKey: String): Pair<Boolean, String> {
        val action = when (rawKey.lowercase().trim()) {
            "wifi", "واي فاي", "الواي فاي" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth", "بلوتوث", "البلوتوث" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "الشاشه", "الشاشة" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "الصوت" -> Settings.ACTION_SOUND_SETTINGS
            "battery", "البطاريه", "البطارية" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "storage", "المساحه", "التخزين" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "apps", "التطبيقات" -> Settings.ACTION_APPLICATION_SETTINGS
            "notifications", "الاشعارات" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Settings.ACTION_APP_NOTIFICATION_SETTINGS else Settings.ACTION_SETTINGS
            "accessibility", "امكانيه الوصول" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "location", "الموقع" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "data_usage", "البيانات", "الباقه" -> Settings.ACTION_DATA_USAGE_SETTINGS
            "date", "الوقت", "التاريخ" -> Settings.ACTION_DATE_SETTINGS
            "language", "اللغه" -> Settings.ACTION_LOCALE_SETTINGS
            "security", "الامان" -> Settings.ACTION_SECURITY_SETTINGS
            "airplane", "الطيران" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "hotspot", "نقطه الاتصال" -> Settings.ACTION_WIRELESS_SETTINGS
            "developer", "المطور" -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).apply {
            if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم فتح الإعدادات"
        }.getOrElse {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true to "تم فتح الإعدادات"
            }.getOrElse { false to "تعذّر فتح الإعدادات." }
        }
    }

    private fun setAlarm(hour: Int, minute: Int, label: String): Pair<Boolean, String> {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم تجهيز المنبه"
        }.getOrElse { false to "ملقتش تطبيق ساعة لضبط المنبه." }
    }

    private fun setTimer(seconds: Int, label: String): Pair<Boolean, String> {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceAtLeast(1))
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم تجهيز المؤقت"
        }.getOrElse { false to "ملقتش تطبيق ساعة لضبط المؤقت." }
    }

    private fun openDialPad(phone: String): Pair<Boolean, String> {
        val clean = phone.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم فتح لوحة الاتصال"
        }.getOrElse { false to "تعذّر فتح تطبيق الهاتف." }
    }

    private fun composeSms(phone: String, body: String): Pair<Boolean, String> {
        val clean = phone.filter { it.isDigit() || it == '+' }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$clean")).apply {
            if (body.isNotBlank()) putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم فتح الرسائل"
        }.getOrElse { false to "ملقتش تطبيق رسائل على الجهاز." }
    }

    private fun openCamera(): Pair<Boolean, String> {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم فتح الكاميرا"
        }.getOrElse { false to "تعذّر فتح الكاميرا." }
    }

    private fun shareText(text: String): Pair<Boolean, String> {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, "مشاركة عبر").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(chooser)
            true to "تم فتح قائمة المشاركة"
        }.getOrElse { false to "تعذّر فتح المشاركة." }
    }

    private fun launchEmailCompose(to: String, subject: String, body: String): Pair<Boolean, String> {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            if (to.isNotBlank()) putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
            if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
            if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم فتح شاشة كتابة الإيميل"
        }.getOrElse { false to "ملقتش تطبيق إيميل جاهز على الموبايل." }
    }

    private fun launchYouTubeSearch(query: String): Pair<Boolean, String> {
        val uri = Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.youtube")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم البحث في يوتيوب"
        }.getOrElse { launchUrl(uri.toString()) }
    }

    private fun launchWebSearch(query: String): Pair<Boolean, String> =
        launchUrl("https://www.google.com/search?q=${Uri.encode(query)}")

    private fun launchMapsSearch(query: String): Pair<Boolean, String> {
        val geo = Uri.parse("geo:0,0?q=${Uri.encode(query)}")
        val intent = Intent(Intent.ACTION_VIEW, geo).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم البحث في الخرائط"
        }.getOrElse {
            launchUrl("https://www.google.com/maps/search/?api=1&query=${Uri.encode(query)}")
        }
    }

    private fun launchPlayStoreSearch(query: String): Pair<Boolean, String> {
        val market = Uri.parse("market://search?q=${Uri.encode(query)}&c=apps")
        val intent = Intent(Intent.ACTION_VIEW, market).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "تم البحث في متجر التطبيقات"
        }.getOrElse {
            launchUrl("https://play.google.com/store/search?q=${Uri.encode(query)}&c=apps")
        }
    }

    private suspend fun waitForScreenChange(
        acc: SaydAccessibilityService,
        previousSignature: Int,
        maxWaitMs: Long,
        pollMs: Long = 130L
    ) {
        var elapsed = 0L
        while (elapsed < maxWaitMs) {
            delay(pollMs)
            elapsed += pollMs
            val sig = acc.captureScreenSnapshot().signature
            if (sig != 0 && sig != previousSignature) {
                delay(90L)
                return
            }
        }
    }

    private fun launchUrl(rawUrl: String): Pair<Boolean, String> {
        val clean = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
        val uri = runCatching { Uri.parse(clean) }.getOrNull() ?: return false to "الرابط غير صالح."
        if (uri.scheme != "https" && uri.scheme != "http") return false to "الرابط غير مدعوم."
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true to "تم فتح الرابط"
        }.getOrElse { false to "ملقتش متصفح يفتح الرابط." }
    }

    private fun copyToClipboard(text: String): Pair<Boolean, String> {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return false to "تعذّر النسخ"
        return runCatching {
            cm.setPrimaryClip(ClipData.newPlainText("SAYD", text))
            true to "اتنسخ النص"
        }.getOrElse { false to "تعذّر النسخ" }
    }

    private fun dispatchMediaKey(audio: AudioManager?, keyCode: Int): Pair<Boolean, String> {
        if (audio == null) return false to "تعذّر التحكم في الصوت"
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return true to "تم"
    }

    private fun actionLabelArabic(action: AgentActionType): String = when (action) {
        AgentActionType.TAP_NODE -> "ضغط"
        AgentActionType.TAP_PERCENT -> "ضغط بالمكان"
        AgentActionType.LONG_PRESS_NODE -> "ضغط مطوّل"
        AgentActionType.DOUBLE_TAP_CENTER -> "لايك"
        AgentActionType.INPUT_TEXT -> "كتابة"
        AgentActionType.SUBMIT_INPUT -> "إرسال/بحث"
        AgentActionType.DISMISS_KEYBOARD -> "إغلاق الكيبورد"
        AgentActionType.OPEN_APP -> "فتح تطبيق"
        AgentActionType.OPEN_SETTINGS_PAGE -> "فتح إعداد"
        AgentActionType.OPEN_QUICK_SETTINGS -> "إعدادات سريعة"
        AgentActionType.LOCK_SCREEN -> "قفل الشاشة"
        AgentActionType.TAKE_SCREENSHOT -> "لقطة شاشة"
        AgentActionType.FLASHLIGHT_ON -> "تشغيل الكشاف"
        AgentActionType.FLASHLIGHT_OFF -> "إطفاء الكشاف"
        AgentActionType.SET_ALARM -> "منبه"
        AgentActionType.SET_TIMER -> "مؤقت"
        AgentActionType.OPEN_DIAL_PAD -> "اتصال"
        AgentActionType.COMPOSE_SMS -> "رسالة"
        AgentActionType.COMPOSE_EMAIL -> "تجهيز إيميل"
        AgentActionType.SEARCH_YOUTUBE -> "بحث يوتيوب"
        AgentActionType.WEB_SEARCH -> "بحث جوجل"
        AgentActionType.SEARCH_MAPS -> "بحث خرائط"
        AgentActionType.SEARCH_PLAY_STORE -> "بحث متجر"
        AgentActionType.IN_APP_SEARCH -> "بحث سريع"
        AgentActionType.OPEN_URL -> "فتح رابط"
        AgentActionType.OPEN_CAMERA -> "فتح الكاميرا"
        AgentActionType.SHARE_TEXT -> "مشاركة"
        AgentActionType.COPY_TO_CLIPBOARD -> "نسخ"
        AgentActionType.SCROLL_DOWN -> "نزول"
        AgentActionType.SCROLL_UP -> "طلوع"
        AgentActionType.SCROLL_LEFT -> "سحب شمال"
        AgentActionType.SCROLL_RIGHT -> "سحب يمين"
        AgentActionType.BACK -> "رجوع"
        AgentActionType.HOME -> "الرئيسية"
        AgentActionType.RECENTS -> "الأخيرة"
        AgentActionType.NOTIFICATIONS -> "الإشعارات"
        AgentActionType.VOLUME_UP -> "رفع الصوت"
        AgentActionType.VOLUME_DOWN -> "خفض الصوت"
        AgentActionType.VOLUME_MUTE -> "كتم الصوت"
        AgentActionType.MEDIA_PLAY_PAUSE -> "تشغيل/إيقاف"
        AgentActionType.MEDIA_NEXT -> "التالي"
        AgentActionType.MEDIA_PREV -> "السابق"
        AgentActionType.WAIT -> "انتظار"
        AgentActionType.DONE -> "تم"
        AgentActionType.FAIL -> "تعذّر"
        AgentActionType.STOP_AGENT -> "إيقاف"
    }

    private suspend fun saveHistory(
        command: String,
        succeeded: Boolean,
        summary: String,
        fullAnswer: String,
        usedAi: Boolean,
        steps: List<VoiceStepLog>,
        durationMs: Long
    ) {
        val record = VoiceTaskRecord(
            command = command,
            succeeded = succeeded,
            summary = summary,
            fullAnswer = fullAnswer,
            usedAi = usedAi,
            steps = steps,
            durationMs = durationMs
        )
        synchronized(recentConversation) {
            if (recentConversation.size >= 4) recentConversation.removeFirst()
            recentConversation.addLast(command to (fullAnswer.ifBlank { summary }))
        }
        runCatching { historyRepository.addRecord(record) }
        runCatching { onCommandSaved(record) }
    }
}
