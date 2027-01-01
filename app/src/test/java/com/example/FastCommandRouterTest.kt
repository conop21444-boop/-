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
        assertNull(FastCommandRouter.route("افتح يوتيوب وابحث عن قرآن كريم"))
        assertNull(FastCommandRouter.route("دور على اول فيديو وشغله وبعدين علي الصوت"))
        assertNull(FastCommandRouter.route("اضغط على زرار البحث"))
        assertNull(FastCommandRouter.route("اكتب مرحبا في الرسالة"))
    }
}
