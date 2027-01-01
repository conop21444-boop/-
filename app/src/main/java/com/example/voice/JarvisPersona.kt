package com.example.voice

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure-Kotlin persona layer giving SAYD a calm, sharp, friendly Egyptian-Arabic voice
 * inspired by a loyal high-tech personal assistant (JARVIS style).
 */
object JarvisPersona {

    fun quickChatReply(rawCommand: String, jarvisStyle: Boolean, nowMillis: Long = System.currentTimeMillis()): String? {
        val norm = FastCommandRouter.normalize(rawCommand)
            .removePrefix("يا صيد ")
            .removePrefix("صيد ")
            .removePrefix("يا جارفيس ")
            .removePrefix("جارفيس ")
            .trim()
        if (norm.isBlank()) return null

        val timeReply = setOf("الساعه كام", "الساعه دلوقتي كام", "الوقت كام", "كام الساعه", "time", "what time is it")
        if (norm in timeReply.map(FastCommandRouter::normalize)) {
            val formatted = SimpleDateFormat("hh:mm a", Locale("ar", "EG")).format(Date(nowMillis))
                .replace("AM", "الصبح")
                .replace("PM", "بالليل")
            return if (jarvisStyle) "الساعة دلوقتي $formatted يا هندسة." else "الساعة $formatted."
        }

        val dateReply = setOf("النهارده ايه", "النهاردة ايه", "التاريخ كام", "تاريخ النهارده", "يوم ايه النهارده", "date")
        if (norm in dateReply.map(FastCommandRouter::normalize)) {
            val formatted = SimpleDateFormat("EEEE، d MMMM yyyy", Locale("ar", "EG")).format(Date(nowMillis))
            return if (jarvisStyle) "النهارده $formatted، جاهز ليوم جديد معاك." else "النهارده $formatted."
        }

        val greetings = setOf("ازيك", "عامل ايه", "اخبارك", "السلام عليكم", "سلام عليكم", "هاي", "اهلا", "هلو", "hello", "hi")
        if (norm in greetings.map(FastCommandRouter::normalize)) {
            return if (jarvisStyle) {
                "أهلاً بيك يا فندم، كل الأنظمة تمام وتحت أمرك. نبدأ بإيه؟"
            } else {
                "أهلاً بيك، جاهز لتنفيذ أمرك."
            }
        }

        val morning = setOf("صباح الخير", "صباح الفل", "صباح النور")
        if (norm in morning.map(FastCommandRouter::normalize)) {
            return if (jarvisStyle) "صباح النور يا فندم، يومك موفق بإذن الله. تحب أبدألك بملخص الرسايل؟" else "صباح الخير، جاهز."
        }

        val evening = setOf("مساء الخير", "مساء الفل", "مساء النور")
        if (norm in evening.map(FastCommandRouter::normalize)) {
            return if (jarvisStyle) "مساء النور يا فندم، معاك وتحت أمرك." else "مساء الخير، جاهز."
        }

        val thanks = setOf("شكرا", "تسلم", "تسلم ايدك", "الله ينور", "برافو", "ممتاز", "جامد", "عاش", "thank you", "thanks")
        if (norm in thanks.map(FastCommandRouter::normalize)) {
            return if (jarvisStyle) "في خدمتك دايماً يا فندم، أي وقت." else "العفو، تحت أمرك."
        }

        val identity = setOf("انت مين", "اسمك ايه", "عرفني بنفسك", "who are you")
        if (norm in identity.map(FastCommandRouter::normalize)) {
            return if (jarvisStyle) {
                "أنا صَيد، مساعدك الصوتي الشخصي. أفتح تطبيقاتك، ألخص رسايلك، أجهز إيميلاتك، وأرد عليك بالصوت في أي وقت."
            } else {
                "أنا صَيد، مساعدك الصوتي للتحكم في الهاتف."
            }
        }

        val bye = setOf("تصبح على خير", "سلام", "باي", "مع السلامه")
        if (norm in bye.map(FastCommandRouter::normalize)) {
            return if (jarvisStyle) "وإنت من أهله يا فندم، لو احتجتني أنا هنا بضغطة." else "مع السلامة."
        }

        return null
    }

    fun decorateFastReply(action: AgentActionType, defaultReply: String, jarvisStyle: Boolean): String {
        if (!jarvisStyle) return defaultReply
        return when (action) {
            AgentActionType.SCROLL_DOWN -> "حاضر، نزلت لتحت."
            AgentActionType.SCROLL_UP -> "تمام، طلعت لفوق."
            AgentActionType.BACK -> "رجعنا خطوة."
            AgentActionType.HOME -> "تحت أمرك، دي الرئيسية."
            AgentActionType.NOTIFICATIONS -> "اتفضل، دي الإشعارات."
            AgentActionType.OPEN_QUICK_SETTINGS -> "فتحتلك الإعدادات السريعة."
            AgentActionType.DOUBLE_TAP_CENTER -> "اتعمل اللايك يا فندم."
            AgentActionType.VOLUME_UP -> "علّيت الصوت."
            AgentActionType.VOLUME_DOWN -> "وطّيت الصوت."
            AgentActionType.VOLUME_MUTE -> "تم كتم الصوت."
            AgentActionType.FLASHLIGHT_ON -> "تحت أمرك، الكشاف نور."
            AgentActionType.FLASHLIGHT_OFF -> "تمام، طفيت الكشاف."
            AgentActionType.TAKE_SCREENSHOT -> "لقطت الشاشة حالا."
            AgentActionType.LOCK_SCREEN -> "قفلت الشاشة، في حفظ الله."
            AgentActionType.STOP_AGENT -> "وقفت كل حاجة فوراً، تحت أمرك."
            else -> defaultReply
        }
    }

    fun openingAck(jarvisStyle: Boolean): String {
        return if (jarvisStyle) "تحت أمرك، شغال عليها حالاً." else "جاري التنفيذ."
    }
}
