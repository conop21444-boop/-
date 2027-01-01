package com.example.voice

data class FastCommandMatch(
    val action: AgentActionType,
    val targetQuery: String = "",
    val replyArabic: String,
    val actionBadge: String,
    val numberPrimary: Int? = null,
    val numberSecondary: Int? = null
)

/**
 * Pure Kotlin sub-millisecond router handling direct Egyptian colloquial Arabic commands locally
 * (0ms, zero network wait!) including apps, system toggles, alarms, timers, YouTube/web search,
 * dialer, camera, email draft, media, and scrolling.
 */
object FastCommandRouter {

    private val MULTI_STEP_CONNECTORS = listOf(
        "وبعدين", "ثم", "وبعدها", "وبعد", "وكمان",
        "وابحث", "وابحثلي", "ودور", "ودوّر", "وشغل", "واكتب", "واكتبله", "واكتبلو",
        "وابعت", "وابعتله", "وابعتلي", "وارسل", "وارسله", "وافتح", "وادخل", "واخش",
        "واضغط", "ودوس", "واعمل", "واعملي", "واختار", "وروح", "واقفل", "وقفل",
        "ولخص", "ولخصلي", "واقرا", "واقرأ", "واقرالي", "وقولي", "وقول", "وقوله",
        "وشوف", "وشوفلي", "واسال", "واسأل", "واسالو", "واسأله", "واعرض", "وجيب",
        "وجيبلي", "وطلع", "وهات", "وهاتلي", "وخلي", "وترجم", "وحلل", "وفسر",
        "وكلم", "ورد", "ورجع", "وسجل", "ونزل", "وحمل",
        "and", "then", "summarize", "read", "send", "write", "ask"
    )

    private val AI_OR_SMART_SINGLE_KEYWORDS = listOf(
        "لخص", "اقرا", "اقرأ", "اقرالي", "ترجم", "فسر", "حلل", "اشرح", "فهمني",
        "ايه المكتوب", "ايه اللي على الشاشه", "الرسايل", "الرسائل",
        "اسال", "اسأل", "اكتب", "قولي", "شوف"
    )

    private val NON_APP_TARGET_VERBS = setOf(
        "اعمل", "اعملي", "دور", "ابحث", "ابحثلي", "ابعت", "ارسل", "شغل",
        "اضغط", "دوس", "اختار", "روح", "هات", "جيب", "طلع", "سجل", "نزل",
        "حمل", "رد", "كلم", "خلي", "غير", "حط", "افتح", "اقفل", "وقف",
        "لخص", "اقرا", "اقرالي", "ترجم", "فسر", "حلل", "اشرح", "اسال",
        "اكتب", "قول", "قولي", "قوله", "شوف", "شوفلي", "كذا", "حاجة", "حاجه"
    )

    private val OPEN_PREFIXES = listOf(
        "افتح تطبيق ",
        "شغل تطبيق ",
        "افتح لي ",
        "افتحلي ",
        "افتح ",
        "شغل لي ",
        "شغلي ",
        "خش علي ",
        "خش على ",
        "خش ",
        "روح علي ",
        "روح على ",
        "روح ",
        "ادخل علي ",
        "ادخل على ",
        "ادخل ",
        "وديني ",
        "open "
    )

    private val KNOWN_PRELAUNCH_APPS = listOf(
        "واتساب" to "واتساب",
        "الواتس" to "واتساب",
        "واتس" to "واتساب",
        "whatsapp" to "واتساب",
        "كلود" to "كلود",
        "claude" to "كلود",
        "شات جي بي تي" to "شات جي بي تي",
        "chatgpt" to "شات جي بي تي",
        "جيميناي" to "جيميناي",
        "جيميني" to "جيميناي",
        "gemini" to "جيميناي",
        "يوتيوب" to "يوتيوب",
        "اليوتيوب" to "يوتيوب",
        "youtube" to "يوتيوب",
        "جيميل" to "جيميل",
        "الايميل" to "جيميل",
        "gmail" to "جيميل",
        "فيسبوك" to "فيسبوك",
        "الفيس" to "فيسبوك",
        "فيس" to "فيسبوك",
        "تيك توك" to "تيك توك",
        "تيكتوك" to "تيك توك",
        "انستجرام" to "انستجرام",
        "انستا" to "انستجرام",
        "تليجرام" to "تليجرام",
        "تلجرام" to "تليجرام",
        "ماسنجر" to "ماسنجر",
        "كروم" to "كروم",
        "خرائط" to "الخرائط",
        "ماب" to "الخرائط"
    )

    private val STOP_PHRASES = setOf(
        "وقف", "اقف", "بس", "كفاية", "كفايه", "الغاء", "إلغاء", "الغي", "اسكت", "خلاص وقف", "وقف كله", "stop", "cancel"
    )

    private val SCROLL_DOWN_PHRASES = setOf(
        "انزل", "انزل تحت", "انزل لتحت", "نزل تحت", "اسحب لتحت", "سكرول تحت", "سكرول لتحت",
        "اللي بعده", "الفيديو التالي", "الفيديو اللي بعده", "الفيديو الجاي", "التالي", "تحت",
        "scroll down", "next video", "swipe down"
    )

    private val SCROLL_UP_PHRASES = setOf(
        "اطلع", "اطلع فوق", "اطلع لفوق", "طلع فوق", "اسحب لفوق", "سكرول فوق", "سكرول لفوق",
        "اللي قبله", "الفيديو السابق", "الفيديو اللي قبله", "السابق", "فوق",
        "scroll up", "previous video", "swipe up"
    )

    private val SCROLL_LEFT_PHRASES = setOf(
        "اسحب شمال", "لف شمال", "يمين لشمال", "scroll left", "swipe left"
    )

    private val SCROLL_RIGHT_PHRASES = setOf(
        "اسحب يمين", "لف يمين", "شمال ليمين", "scroll right", "swipe right"
    )

    private val LIKE_PHRASES = setOf(
        "لايك", "اعمل لايك", "حط لايك", "ادي لايك", "قلب", "اعمل قلب", "حط قلب", "اضغط مرتين", "double tap", "like"
    )

    private val BACK_PHRASES = setOf(
        "ارجع", "رجوع", "ارجع ورا", "خطوة لورا", "خطوه لورا", "go back", "back"
    )

    private val HOME_PHRASES = setOf(
        "الهوم", "الرئيسية", "الصفحة الرئيسية", "الصفحه الرئيسيه", "اطلع بره", "الشاشة الرئيسية", "البيت", "home"
    )

    private val RECENTS_PHRASES = setOf(
        "التطبيقات الاخيرة", "التطبيقات الأخيرة", "البرامج المفتوحة", "البرامج المفتوحه", "المفتوحه", "recents"
    )

    private val NOTIF_PHRASES = setOf(
        "الاشعارات", "الإشعارات", "افتح الاشعارات", "افتح الإشعارات", "نزل الشريط", "نزل الاشعارات", "notifications"
    )

    private val VOLUME_UP_PHRASES = setOf(
        "علي الصوت", "ارفع الصوت", "الصوت اعلى", "الصوت أعلى", "زود الصوت", "volume up", "louder"
    )

    private val VOLUME_DOWN_PHRASES = setOf(
        "وطي الصوت", "قلل الصوت", "نزل الصوت", "اخفض الصوت", "volume down"
    )

    private val MEDIA_PLAY_PAUSE_PHRASES = setOf(
        "وقف الفيديو", "اوقف الفيديو", "ايقاف الفيديو", "شغل الفيديو", "كمل الفيديو",
        "بوز", "وقف الاغنية", "وقف الأغنية", "شغل الاغنية", "pause", "play"
    )

    private val MEDIA_NEXT_PHRASES = setOf(
        "غير الاغنية", "غير الأغنية", "اللي بعدها", "تخطي", "skip", "next song"
    )

    private val MEDIA_PREV_PHRASES = setOf(
        "الاغنية اللي قبلها", "الأغنية اللي قبلها", "ارجع للاغنية", "previous song"
    )

    fun normalize(raw: String): String {
        return raw.trim()
            .lowercase()
            .map { ch ->
                when (ch) {
                    '٠' -> '0'; '١' -> '1'; '٢' -> '2'; '٣' -> '3'; '٤' -> '4'
                    '٥' -> '5'; '٦' -> '6'; '٧' -> '7'; '٨' -> '8'; '٩' -> '9'
                    else -> ch
                }
            }
            .joinToString("")
            .replace(Regex("[ًٌٍَُِّْـ]"), "")
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ة', 'ه')
            .replace('ى', 'ي')
            .replace(Regex("[.,،!؟?;:()\"']"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * For multi-step commands like "خش الواتس ولخص الرسايل" or "افتح كلود واكتبله ...",
     * extracts the target app name so the orchestrator can launch it in 0ms on step 0!
     */
    fun detectPrelaunchApp(rawCommand: String): String? {
        val norm = normalize(rawCommand)
            .removePrefix("يا صيد ")
            .removePrefix("صيد ")
            .trim()
        for (prefix in OPEN_PREFIXES.map(::normalize)) {
            if (norm.startsWith(prefix)) {
                val rest = norm.removePrefix(prefix).trim()
                for ((alias, canonical) in KNOWN_PRELAUNCH_APPS) {
                    val normAlias = normalize(alias)
                    if (rest == normAlias || rest.startsWith("$normAlias ")) {
                        return canonical
                    }
                }
            }
        }
        return null
    }

    fun route(rawCommand: String): FastCommandMatch? {
        val norm = normalize(rawCommand)
        if (norm.isBlank()) return null

        val cleaned = norm
            .removePrefix("يا صيد ")
            .removePrefix("صيد ")
            .removePrefix("لو سمحت ")
            .removePrefix("ممكن ")
            .removePrefix("بسرعه ")
            .removeSuffix(" لو سمحت")
            .removeSuffix(" بسرعه")
            .trim()

        if (cleaned in STOP_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.STOP_AGENT, replyArabic = "تمام، وقفت.", actionBadge = "إيقاف")
        }

        // Instant zero-latency YouTube search
        matchYouTubeSearch(cleaned)?.let { return it }

        // Instant zero-latency Maps & Play Store search
        matchMapsSearch(cleaned)?.let { return it }
        matchPlayStoreSearch(cleaned)?.let { return it }

        // Instant zero-latency in-app search on current screen
        matchInAppSearch(cleaned)?.let { return it }

        // Instant zero-latency Google search
        matchWebSearch(cleaned)?.let { return it }

        // Instant zero-latency Alarm / Timer
        matchAlarm(cleaned)?.let { return it }
        matchTimer(cleaned)?.let { return it }

        // Instant zero-latency Dialer
        matchDial(cleaned)?.let { return it }

        // Instant zero-latency Camera & Email draft
        if (cleaned in setOf("افتح الكاميرا", "شغل الكاميرا", "كاميرا", "camera").map(::normalize)) {
            return FastCommandMatch(AgentActionType.OPEN_CAMERA, replyArabic = "فتحت الكاميرا.", actionBadge = "الكاميرا")
        }
        if (cleaned in setOf("ايميل جديد", "ابعت ايميل", "ارسل ايميل", "افتح ايميل جديد").map(::normalize)) {
            return FastCommandMatch(AgentActionType.COMPOSE_EMAIL, replyArabic = "فتحتلك شاشة كتابة الإيميل.", actionBadge = "إيميل")
        }

        val tokens = cleaned.split(" ").filter { it.isNotBlank() }
        val connectorNorms = MULTI_STEP_CONNECTORS.map(::normalize).toSet()
        if (tokens.any { it in connectorNorms }) {
            return null
        }

        // Route any summarizing/reading/asking/writing prompt straight to Gemini
        if (AI_OR_SMART_SINGLE_KEYWORDS.any { cleaned.contains(normalize(it)) }) {
            return null
        }

        if (cleaned in SCROLL_DOWN_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.SCROLL_DOWN, replyArabic = "نزلت لتحت.", actionBadge = "تمرير للأسفل")
        }
        if (cleaned in SCROLL_UP_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.SCROLL_UP, replyArabic = "طلعت لفوق.", actionBadge = "تمرير للأعلى")
        }
        if (cleaned in SCROLL_LEFT_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.SCROLL_LEFT, replyArabic = "سحبت شمال.", actionBadge = "سحب شمال")
        }
        if (cleaned in SCROLL_RIGHT_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.SCROLL_RIGHT, replyArabic = "سحبت يمين.", actionBadge = "سحب يمين")
        }
        if (cleaned in LIKE_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.DOUBLE_TAP_CENTER, replyArabic = "عملت لايك.", actionBadge = "لايك")
        }
        if (cleaned in BACK_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.BACK, replyArabic = "رجعت.", actionBadge = "رجوع")
        }
        if (cleaned in HOME_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.HOME, replyArabic = "رحت للشاشة الرئيسية.", actionBadge = "الرئيسية")
        }
        if (cleaned in RECENTS_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.RECENTS, replyArabic = "فتحت التطبيقات المفتوحة.", actionBadge = "الأخيرة")
        }
        if (cleaned in NOTIF_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.NOTIFICATIONS, replyArabic = "فتحت الإشعارات.", actionBadge = "الإشعارات")
        }
        if (cleaned in VOLUME_UP_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.VOLUME_UP, replyArabic = "علّيت الصوت.", actionBadge = "رفع الصوت")
        }
        if (cleaned in VOLUME_DOWN_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.VOLUME_DOWN, replyArabic = "وطّيت الصوت.", actionBadge = "خفض الصوت")
        }
        if (cleaned in setOf("اكتم", "اكتم الصوت", "كتم", "كتم الصوت", "صامت", "mute").map(::normalize)) {
            return FastCommandMatch(AgentActionType.VOLUME_MUTE, replyArabic = "بدّلت كتم الصوت.", actionBadge = "كتم الصوت")
        }
        if (cleaned in setOf("شغل الفلاش", "شغل الكشاف", "افتح الفلاش", "افتح الكشاف", "نور الكشاف", "الكشاف", "فلاش", "flashlight on").map(::normalize)) {
            return FastCommandMatch(AgentActionType.FLASHLIGHT_ON, replyArabic = "شغّلت الكشاف.", actionBadge = "تشغيل الكشاف")
        }
        if (cleaned in setOf("طفي الفلاش", "اطفي الفلاش", "اقفل الفلاش", "طفي الكشاف", "اطفي الكشاف", "اقفل الكشاف", "flashlight off").map(::normalize)) {
            return FastCommandMatch(AgentActionType.FLASHLIGHT_OFF, replyArabic = "طفيت الكشاف.", actionBadge = "إطفاء الكشاف")
        }
        if (cleaned in setOf("خد اسكرين شوت", "اسكرين شوت", "صور الشاشه", "لقطه شاشه", "screenshot").map(::normalize)) {
            return FastCommandMatch(AgentActionType.TAKE_SCREENSHOT, replyArabic = "خدت لقطة شاشة.", actionBadge = "لقطة شاشة")
        }
        if (cleaned in setOf("اقفل الشاشه", "سكر الشاشه", "اقفل الموبايل", "lock screen").map(::normalize)) {
            return FastCommandMatch(AgentActionType.LOCK_SCREEN, replyArabic = "قفلت الشاشة.", actionBadge = "قفل الشاشة")
        }
        if (cleaned in setOf("الاعدادات السريعه", "افتح الاعدادات السريعه", "نزل الكويك سيتنج", "quick settings").map(::normalize)) {
            return FastCommandMatch(AgentActionType.OPEN_QUICK_SETTINGS, replyArabic = "فتحت الإعدادات السريعة.", actionBadge = "إعدادات سريعة")
        }

        // Settings pages (0ms)
        matchSettingsPage(cleaned)?.let { return it }

        if (cleaned in MEDIA_PLAY_PAUSE_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.MEDIA_PLAY_PAUSE, replyArabic = "تم.", actionBadge = "تشغيل/إيقاف")
        }
        if (cleaned in MEDIA_NEXT_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.MEDIA_NEXT, replyArabic = "شغلت اللي بعده.", actionBadge = "التالي")
        }
        if (cleaned in MEDIA_PREV_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.MEDIA_PREV, replyArabic = "رجعت للي قبله.", actionBadge = "السابق")
        }

        // Single-step "open <app>" command
        for (prefix in OPEN_PREFIXES.map(::normalize)) {
            if (cleaned.startsWith(prefix)) {
                val target = cleaned.removePrefix(prefix).trim()
                val targetTokens = target.split(" ").filter { it.isNotBlank() }
                val verbNorms = NON_APP_TARGET_VERBS.map(::normalize).toSet()
                if (target.isNotBlank() && targetTokens.size <= 3 &&
                    targetTokens.none { it in verbNorms } &&
                    !target.contains("اللي") &&
                    !target.contains("عن ") &&
                    !target.contains("عشان ") &&
                    !target.contains(" وا")
                ) {
                    return FastCommandMatch(
                        action = AgentActionType.OPEN_APP,
                        targetQuery = target,
                        replyArabic = "بفتح $target...",
                        actionBadge = "فتح تطبيق"
                    )
                }
            }
        }

        return null
    }

    private fun matchYouTubeSearch(cleaned: String): FastCommandMatch? {
        val patterns = listOf(
            Regex("(?:افتح\\s+اليوتيوب|افتح\\s+يوتيوب|خش\\s+يوتيوب|خش\\s+اليوتيوب)?\\s*(?:و)?(?:ابحث|ابحثلي|دور|شغل|هات|هاتلي)\\s+(?:في\\s+يوتيوب|علي\\s+يوتيوب|في\\s+اليوتيوب|علي\\s+اليوتيوب)\\s+(?:عن\\s+)?(.+)"),
            Regex("(?:افتح\\s+اليوتيوب|افتح\\s+يوتيوب|خش\\s+يوتيوب|خش\\s+اليوتيوب)\\s+و?(?:ابحث|دور)\\s+(?:عن\\s+)?(.+)"),
            Regex("(?:ابحث|دور)\\s+(?:عن\\s+)?(.+?)\\s+(?:في|علي)\\s+(?:يوتيوب|اليوتيوب)$"),
            Regex("(?:شغل|هات)\\s+(.+?)\\s+(?:علي|في)\\s+(?:يوتيوب|اليوتيوب)$")
        )
        val followUpMarkers = listOf("وبعدين", "وبعدها", "ثم", "وشغل", "واضغط", "ودوس", "وافتح", "ولخص", "اول فيديو", "وقولي", "واكتب")
        for (p in patterns) {
            val q = p.find(cleaned)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (q.isNotBlank() && followUpMarkers.none { q.contains(normalize(it)) }) {
                return FastCommandMatch(
                    action = AgentActionType.SEARCH_YOUTUBE,
                    targetQuery = q,
                    replyArabic = "ببحثلك في يوتيوب عن $q.",
                    actionBadge = "بحث يوتيوب"
                )
            }
        }
        return null
    }

    private fun matchMapsSearch(cleaned: String): FastCommandMatch? {
        val followUpMarkers = listOf("وبعدين", "وبعدها", "ثم", "وقولي", "ولخص")
        if (followUpMarkers.any { cleaned.contains(normalize(it)) }) return null
        val prefixes = listOf(
            "افتح الخرائط وابحث عن ",
            "ابحث في الخرائط عن ",
            "دور في الخرائط على ",
            "فين اقرب ",
            "اقرب ",
            "الطريق ل ",
            "وديني عند "
        )
        for (pre in prefixes.map(::normalize)) {
            if (cleaned.startsWith(pre)) {
                val q = cleaned.removePrefix(pre).trim()
                if (q.isNotBlank()) {
                    return FastCommandMatch(
                        action = AgentActionType.SEARCH_MAPS,
                        targetQuery = q,
                        replyArabic = "بفتحلك الخرائط على $q.",
                        actionBadge = "بحث خرائط"
                    )
                }
            }
        }
        return null
    }

    private fun matchPlayStoreSearch(cleaned: String): FastCommandMatch? {
        val followUpMarkers = listOf("وبعدين", "وبعدها", "ثم")
        if (followUpMarkers.any { cleaned.contains(normalize(it)) }) return null
        val prefixes = listOf(
            "نزل تطبيق ",
            "حمل تطبيق ",
            "ابحث في المتجر عن ",
            "دور في المتجر على ",
            "افتح المتجر وابحث عن "
        )
        for (pre in prefixes.map(::normalize)) {
            if (cleaned.startsWith(pre)) {
                val q = cleaned.removePrefix(pre).trim()
                if (q.isNotBlank()) {
                    return FastCommandMatch(
                        action = AgentActionType.SEARCH_PLAY_STORE,
                        targetQuery = q,
                        replyArabic = "بفتحلك المتجر على $q.",
                        actionBadge = "بحث متجر"
                    )
                }
            }
        }
        return null
    }

    private fun matchInAppSearch(cleaned: String): FastCommandMatch? {
        val followUpMarkers = listOf("وبعدين", "وبعدها", "ثم", "وشغل", "ولخص")
        if (followUpMarkers.any { cleaned.contains(normalize(it)) }) return null
        val prefixes = listOf(
            "ابحث هنا عن ",
            "دور هنا على ",
            "ابحث في التطبيق عن ",
            "دور جوه التطبيق على ",
            "ابحث جوه التطبيق عن "
        )
        for (pre in prefixes.map(::normalize)) {
            if (cleaned.startsWith(pre)) {
                val q = cleaned.removePrefix(pre).trim()
                if (q.isNotBlank()) {
                    return FastCommandMatch(
                        action = AgentActionType.IN_APP_SEARCH,
                        targetQuery = q,
                        replyArabic = "ببحثلك جوه التطبيق عن $q.",
                        actionBadge = "بحث سريع"
                    )
                }
            }
        }
        return null
    }

    private fun matchWebSearch(cleaned: String): FastCommandMatch? {
        val followUpMarkers = listOf("وبعدين", "وبعدها", "ثم", "وشغل", "واضغط", "ودوس", "وافتح", "ولخص", "واكتب", "وابعت")
        val prefixes = listOf("ابحث في جوجل عن ", "ابحث علي جوجل عن ", "دور في جوجل على ", "ابحث عن ", "ابحثلي عن ", "دور علي ", "دور على ", "جوجل ")
        for (pre in prefixes.map(::normalize)) {
            if (cleaned.startsWith(pre)) {
                val q = cleaned.removePrefix(pre).trim()
                if (q.isNotBlank() && !q.contains("يوتيوب") && followUpMarkers.none { q.contains(normalize(it)) }) {
                    return FastCommandMatch(
                        action = AgentActionType.WEB_SEARCH,
                        targetQuery = q,
                        replyArabic = "ببحثلك على جوجل عن $q.",
                        actionBadge = "بحث جوجل"
                    )
                }
            }
        }
        return null
    }

    private fun matchAlarm(cleaned: String): FastCommandMatch? {
        val hasAlarmWord = listOf("منبه", "المنبه", "صحيني", "صحييني", "فوقني").any { cleaned.contains(it) }
        if (!hasAlarmWord) return null
        val hourMatch = Regex("(\\d{1,2})(?:[:.](\\d{2}))?").find(cleaned) ?: return null
        var hour = hourMatch.groupValues[1].toIntOrNull() ?: return null
        var minute = hourMatch.groupValues[2].toIntOrNull() ?: 0
        if (cleaned.contains("ونص")) minute = 30
        else if (cleaned.contains("وربع")) minute = 15
        else if (cleaned.contains("الا ربع")) {
            minute = 45
            hour = (hour - 1).coerceAtLeast(0)
        }
        val isPm = cleaned.contains("بالليل") || cleaned.contains("بليل") || cleaned.contains("مساء") || cleaned.contains("المسا") || cleaned.contains("الظهر") || cleaned.contains("العصر")
        val isAm = cleaned.contains("الصبح") || cleaned.contains("صباحا") || cleaned.contains("الفجر")
        if (isPm && hour in 1..11) hour += 12
        if (isAm && hour == 12) hour = 0
        return FastCommandMatch(
            action = AgentActionType.SET_ALARM,
            targetQuery = "منبه",
            replyArabic = "جهزتلك المنبه الساعة $hour:${minute.toString().padStart(2, '0')}.",
            actionBadge = "منبه",
            numberPrimary = hour.coerceIn(0, 23),
            numberSecondary = minute.coerceIn(0, 59)
        )
    }

    private fun matchTimer(cleaned: String): FastCommandMatch? {
        val hasTimerWord = listOf("مؤقت", "تايمر", "المؤقت", "التايمر").any { cleaned.contains(it) }
        if (!hasTimerWord) return null
        val num = Regex("(\\d+)").find(cleaned)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val seconds = when {
            cleaned.contains("نص ساعه") -> 1800
            cleaned.contains("ربع ساعه") -> 900
            cleaned.contains("دقيقتين") -> 120
            cleaned.contains("دقيقه") && num == null -> 60
            cleaned.contains("ساعتين") -> 7200
            cleaned.contains("ساعه") && num == null -> 3600
            num != null && (cleaned.contains("ساعه") || cleaned.contains("ساعات")) -> num * 3600
            num != null && (cleaned.contains("ثاني") || cleaned.contains("ثوان")) -> num
            num != null -> num * 60
            else -> return null
        }
        return FastCommandMatch(
            action = AgentActionType.SET_TIMER,
            targetQuery = "مؤقت",
            replyArabic = "شغّلتلك مؤقت.",
            actionBadge = "مؤقت",
            numberPrimary = seconds.coerceAtLeast(1)
        )
    }

    private fun matchDial(cleaned: String): FastCommandMatch? {
        if (!cleaned.startsWith("اتصل") && !cleaned.startsWith("رن علي") && !cleaned.startsWith("كلم ")) return null
        val digits = cleaned.filter { it.isDigit() || it == '+' }
        if (digits.length < 3) return null
        return FastCommandMatch(
            action = AgentActionType.OPEN_DIAL_PAD,
            targetQuery = digits,
            replyArabic = "فتحتلك لوحة الاتصال.",
            actionBadge = "اتصال"
        )
    }

    private fun matchSettingsPage(cleaned: String): FastCommandMatch? {
        val map = listOf(
            "wifi" to listOf("افتح الواي فاي", "اعدادات الواي فاي", "الواي فاي", "wifi"),
            "bluetooth" to listOf("افتح البلوتوث", "اعدادات البلوتوث", "البلوتوث", "bluetooth"),
            "display" to listOf("اعدادات الشاشه", "السطوع", "الشاشه"),
            "sound" to listOf("اعدادات الصوت"),
            "battery" to listOf("افتح البطاريه", "اعدادات البطاريه", "البطاريه", "battery"),
            "storage" to listOf("المساحه", "التخزين", "اعدادات التخزين"),
            "location" to listOf("افتح الموقع", "اعدادات الموقع", "الموقع", "جي بي اس"),
            "airplane" to listOf("وضع الطيران", "الطيران"),
            "hotspot" to listOf("نقطه الاتصال", "الهوت سبوت"),
            "apps" to listOf("اعدادات التطبيقات")
        )
        for ((key, phrases) in map) {
            if (cleaned in phrases.map(::normalize)) {
                return FastCommandMatch(
                    action = AgentActionType.OPEN_SETTINGS_PAGE,
                    targetQuery = key,
                    replyArabic = "فتحتلك الإعدادات.",
                    actionBadge = "إعدادات"
                )
            }
        }
        return null
    }
}
