package com.example

import com.example.voice.AgentActionType
import com.example.voice.FastCommandRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FastCommandRouterTest {

    @Test
    fun directScrollAndNavigationCommandsMatchInstantly() {
        assertEquals(AgentActionType.SCROLL_DOWN, FastCommandRouter.route("انزل تحت")?.action)
        assertEquals(AgentActionType.SCROLL_DOWN, FastCommandRouter.route("الفيديو اللي بعده")?.action)
        assertEquals(AgentActionType.SCROLL_UP, FastCommandRouter.route("اطلع فوق")?.action)
        assertEquals(AgentActionType.BACK, FastCommandRouter.route("ارجع")?.action)
        assertEquals(AgentActionType.HOME, FastCommandRouter.route("الصفحة الرئيسية")?.action)
        assertEquals(AgentActionType.NOTIFICATIONS, FastCommandRouter.route("افتح الإشعارات")?.action)
        assertEquals(AgentActionType.DOUBLE_TAP_CENTER, FastCommandRouter.route("اعمل لايك")?.action)
        assertEquals(AgentActionType.VOLUME_UP, FastCommandRouter.route("علي الصوت")?.action)
        assertEquals(AgentActionType.VOLUME_DOWN, FastCommandRouter.route("وطي الصوت")?.action)
        assertEquals(AgentActionType.VOLUME_MUTE, FastCommandRouter.route("اكتم الصوت")?.action)
        assertEquals(AgentActionType.FLASHLIGHT_ON, FastCommandRouter.route("شغل الكشاف")?.action)
        assertEquals(AgentActionType.FLASHLIGHT_OFF, FastCommandRouter.route("اطفي الكشاف")?.action)
        assertEquals(AgentActionType.TAKE_SCREENSHOT, FastCommandRouter.route("خد اسكرين شوت")?.action)
        assertEquals(AgentActionType.LOCK_SCREEN, FastCommandRouter.route("اقفل الشاشة")?.action)
        assertEquals(AgentActionType.OPEN_QUICK_SETTINGS, FastCommandRouter.route("الإعدادات السريعة")?.action)
        assertEquals(AgentActionType.OPEN_SETTINGS_PAGE, FastCommandRouter.route("افتح الواي فاي")?.action)
        assertEquals(AgentActionType.OPEN_SETTINGS_PAGE, FastCommandRouter.route("افتح البلوتوث")?.action)
        assertEquals(AgentActionType.MEDIA_PLAY_PAUSE, FastCommandRouter.route("وقف الفيديو")?.action)
        assertEquals(AgentActionType.STOP_AGENT, FastCommandRouter.route("اقف")?.action)
        assertEquals(AgentActionType.STOP_AGENT, FastCommandRouter.route("وقف كله")?.action)
    }

    @Test
    fun singleStepOpenAppMatchesColloquialAndAiApps() {
        val yt = FastCommandRouter.route("افتح يوتيوب")
        assertNotNull(yt)
        assertEquals(AgentActionType.OPEN_APP, yt?.action)
        assertEquals("يوتيوب", yt?.targetQuery)

        val wa = FastCommandRouter.route("يا صيد افتح واتساب لو سمحت")
        assertNotNull(wa)
        assertEquals(AgentActionType.OPEN_APP, wa?.action)
        assertEquals("واتساب", wa?.targetQuery)

        val claude = FastCommandRouter.route("خش على كلود")
        assertNotNull(claude)
        assertEquals(AgentActionType.OPEN_APP, claude?.action)
        assertEquals("كلود", claude?.targetQuery)
    }

    @Test
    fun complexReadingSummarizingEmailingAndClaudeTasksAlwaysRouteToGemini() {
        assertNull(FastCommandRouter.route("خش الواتس ولخص الرسايل اللي جاتلي"))
        assertNull(FastCommandRouter.route("افتح واتساب وشوف مين بعتلي وقولي"))
        assertNull(FastCommandRouter.route("افتح كلود واكتبله خطة مذاكرة"))
        assertNull(FastCommandRouter.route("خش كلود اعمل كذا"))
        assertNull(FastCommandRouter.route("ابعت ايميل لاحمد"))
        assertNull(FastCommandRouter.route("لخص الشاشة"))
        assertNull(FastCommandRouter.route("اقرالي اللي على الشاشة"))
        assertNull(FastCommandRouter.route("ترجم الرسالة دي"))
        assertNull(FastCommandRouter.route("دور على اول فيديو وشغله وبعدين علي الصوت"))
        assertNull(FastCommandRouter.route("خش واتساب كلم احمد"))
        assertNull(FastCommandRouter.route("اضغط على زرار البحث"))
        assertNull(FastCommandRouter.route("اكتب مرحبا في الرسالة"))
    }

    @Test
    fun instantSearchAlarmTimerAndPrelaunchWorkLocally() {
        val yt = FastCommandRouter.route("افتح يوتيوب وابحث عن قرآن كريم")
        assertNotNull(yt)
        assertEquals(AgentActionType.SEARCH_YOUTUBE, yt?.action)
        assertEquals("قران كريم", yt?.targetQuery)

        val ytDirect = FastCommandRouter.route("ابحث في يوتيوب عن درس فيزياء")
        assertEquals(AgentActionType.SEARCH_YOUTUBE, ytDirect?.action)
        assertEquals("درس فيزياء", ytDirect?.targetQuery)

        val web = FastCommandRouter.route("ابحث في جوجل عن مواعيد القطار")
        assertEquals(AgentActionType.WEB_SEARCH, web?.action)
        assertEquals("مواعيد القطار", web?.targetQuery)

        val alarmAm = FastCommandRouter.route("اضبط منبه الساعة ٧ ونص الصبح")
        assertEquals(AgentActionType.SET_ALARM, alarmAm?.action)
        assertEquals(7, alarmAm?.numberPrimary)
        assertEquals(30, alarmAm?.numberSecondary)

        val alarmPm = FastCommandRouter.route("صحيني بمنبه الساعة 8 الا ربع بالليل")
        assertEquals(AgentActionType.SET_ALARM, alarmPm?.action)
        assertEquals(19, alarmPm?.numberPrimary)
        assertEquals(45, alarmPm?.numberSecondary)

        val timer = FastCommandRouter.route("شغل مؤقت نص ساعة")
        assertEquals(AgentActionType.SET_TIMER, timer?.action)
        assertEquals(1800, timer?.numberPrimary)

        val timerMin = FastCommandRouter.route("اعمل تايمر دقيقتين")
        assertEquals(AgentActionType.SET_TIMER, timerMin?.action)
        assertEquals(120, timerMin?.numberPrimary)

        assertEquals("واتساب", FastCommandRouter.detectPrelaunchApp("خش الواتس ولخص الرسايل اللي جاتلي"))
        assertEquals("كلود", FastCommandRouter.detectPrelaunchApp("افتح كلود واكتبله خطة مذاكرة"))
        assertNull(FastCommandRouter.detectPrelaunchApp("لخص الشاشة"))

        val maps = FastCommandRouter.route("فين أقرب صيدلية")
        assertEquals(AgentActionType.SEARCH_MAPS, maps?.action)
        assertEquals("صيدليه", maps?.targetQuery)

        val store = FastCommandRouter.route("نزل تطبيق تليجرام")
        assertEquals(AgentActionType.SEARCH_PLAY_STORE, store?.action)
        assertEquals("تليجرام", store?.targetQuery)

        val inApp = FastCommandRouter.route("ابحث هنا عن قرآن")
        assertEquals(AgentActionType.IN_APP_SEARCH, inApp?.action)
        assertEquals("قران", inApp?.targetQuery)
    }
}
