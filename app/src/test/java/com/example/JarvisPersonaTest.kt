package com.example

import com.example.voice.AgentActionType
import com.example.voice.JarvisPersona
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisPersonaTest {

    @Test
    fun quickChatReplyReturnsTimeAndDate() {
        val fixedTime = 1735732800000L // 2025-01-01 12:00 UTC
        val timeJarvis = JarvisPersona.quickChatReply("الساعة كام", jarvisStyle = true, nowMillis = fixedTime)
        val timeConcise = JarvisPersona.quickChatReply("يا صيد الوقت كام", jarvisStyle = false, nowMillis = fixedTime)
        val dateJarvis = JarvisPersona.quickChatReply("النهاردة إيه", jarvisStyle = true, nowMillis = fixedTime)

        assertNotNull(timeJarvis)
        assertTrue(timeJarvis!!.contains("الساعة"))
        assertNotNull(timeConcise)
        assertTrue(timeConcise!!.contains("الساعة"))
        assertNotNull(dateJarvis)
        assertTrue(dateJarvis!!.contains("النهارده"))
    }

    @Test
    fun quickChatReplyHandlesGreetingsThanksIdentityAndBye() {
        val greeting = JarvisPersona.quickChatReply("إزيك", jarvisStyle = true)
        val salam = JarvisPersona.quickChatReply("السلام عليكم", jarvisStyle = true)
        val morning = JarvisPersona.quickChatReply("صباح الخير", jarvisStyle = true)
        val thanks = JarvisPersona.quickChatReply("تسلم إيدك", jarvisStyle = true)
        val identity = JarvisPersona.quickChatReply("إنت مين", jarvisStyle = true)
        val bye = JarvisPersona.quickChatReply("مع السلامة", jarvisStyle = true)

        assertNotNull(greeting)
        assertNotNull(salam)
        assertNotNull(morning)
        assertNotNull(thanks)
        assertNotNull(identity)
        assertTrue(identity!!.contains("صَيد"))
        assertNotNull(bye)
    }

    @Test
    fun quickChatReplyReturnsNullForDeviceActions() {
        assertNull(JarvisPersona.quickChatReply("افتح يوتيوب", jarvisStyle = true))
        assertNull(JarvisPersona.quickChatReply("خش الواتس ولخص الرسايل", jarvisStyle = true))
        assertNull(JarvisPersona.quickChatReply("شغل الكشاف", jarvisStyle = true))
        assertNull(JarvisPersona.quickChatReply("   ", jarvisStyle = true))
    }

    @Test
    fun decorateFastReplyRespectsJarvisStyle() {
        val jarvis = JarvisPersona.decorateFastReply(
            AgentActionType.FLASHLIGHT_ON,
            "تم تشغيل الكشاف",
            jarvisStyle = true
        )
        val concise = JarvisPersona.decorateFastReply(
            AgentActionType.FLASHLIGHT_ON,
            "تم تشغيل الكشاف",
            jarvisStyle = false
        )

        assertTrue(jarvis.contains("الكشاف"))
        assertEquals("تم تشغيل الكشاف", concise)
    }
}
