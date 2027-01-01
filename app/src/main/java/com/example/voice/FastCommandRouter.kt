package com.example.voice

data class FastCommandMatch(
    val action: AgentActionType,
    val targetQuery: String = "",
    val replyArabic: String,
    val actionBadge: String
)

/**
 * Pure Kotlin sub-millisecond router for direct, single-step Egyptian colloquial Arabic commands.
 * Any request involving reading, summarizing, replying, emailing, searching, AI apps, or multiple
 * actions returns null so Gemini handles the full intelligent multi-step flow.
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
        "and", "then", "search", "summarize", "read", "send", "write", "ask"
    )

    private val AI_OR_SMART_SINGLE_KEYWORDS = listOf(
        "لخص", "اقرا", "اقرأ", "اقرالي", "ترجم", "فسر", "حلل", "اشرح", "فهمني",
        "ايه المكتوب", "ايه اللي على الشاشه", "الرسايل", "الرسائل", "ايميل", "الايميل",
        "ابحث", "دور على", "اسال", "اسأل", "اكتب", "ابعت", "ارسل", "قولي", "شوف"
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
        "روح علي ",
        "روح على ",
        "ادخل علي ",
        "ادخل على ",
        "وديني ",
        "open "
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

    fun route(rawCommand: String): FastCommandMatch? {
        val norm = normalize(rawCommand)
        if (norm.isBlank()) return null

        val tokens = norm.split(" ").filter { it.isNotBlank() }
        val connectorNorms = MULTI_STEP_CONNECTORS.map(::normalize).toSet()
        if (tokens.any { it in connectorNorms }) {
            return null
        }

        val cleaned = norm
            .removePrefix("يا صيد ")
            .removePrefix("صيد ")
            .removePrefix("لو سمحت ")
            .removePrefix("ممكن ")
            .removePrefix("بسرعه ")
            .removeSuffix(" لو سمحت")
            .removeSuffix(" بسرعة")
            .removeSuffix(" بسرعه")
            .trim()

        if (cleaned in STOP_PHRASES.map(::normalize)) {
            return FastCommandMatch(AgentActionType.STOP_AGENT, replyArabic = "تمام، وقفت.", actionBadge = "إيقاف")
        }

        // Route any summarizing/reading/emailing/searching/asking prompt straight to Gemini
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
        if (cleaned in setOf("شغل الفلاش", "شغل الكشاف", "افتح الفلاش", "افتح الكشاف", "نور الكشاف", "flashlight on").map(::normalize)) {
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
        if (cleaned in setOf("افتح الواي فاي", "اعدادات الواي فاي", "الواي فاي", "wifi").map(::normalize)) {
            return FastCommandMatch(AgentActionType.OPEN_SETTINGS_PAGE, targetQuery = "wifi", replyArabic = "فتحت إعدادات الواي فاي.", actionBadge = "الواي فاي")
        }
        if (cleaned in setOf("افتح البلوتوث", "اعدادات البلوتوث", "البلوتوث", "bluetooth").map(::normalize)) {
            return FastCommandMatch(AgentActionType.OPEN_SETTINGS_PAGE, targetQuery = "bluetooth", replyArabic = "فتحت إعدادات البلوتوث.", actionBadge = "البلوتوث")
        }
        if (cleaned in setOf("افتح البطاريه", "اعدادات البطاريه", "البطاريه", "battery").map(::normalize)) {
            return FastCommandMatch(AgentActionType.OPEN_SETTINGS_PAGE, targetQuery = "battery", replyArabic = "فتحت إعدادات البطارية.", actionBadge = "البطارية")
        }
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
                val wordCount = target.split(" ").count { it.isNotBlank() }
                if (target.isNotBlank() && wordCount <= 3 &&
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
}
