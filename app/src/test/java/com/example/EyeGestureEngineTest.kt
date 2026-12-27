package com.example

import com.example.eye.EyeAction
import com.example.eye.EyeFrameSample
import com.example.eye.EyeGestureEngine
import com.example.eye.EyeSensitivity
import com.example.eye.YouTubeQualityMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EyeGestureEngineTest {

    @Test
    fun twoConsecutiveBlinks_triggerLikeOnce() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = 0L

        // Blink 1
        engine.process(EyeFrameSample(0.85f, 0.85f, t))
        t += 80L
        val afterFirst = engine.process(EyeFrameSample(0.08f, 0.08f, t))
        assertNull("1st blink must not fire like", afterFirst.action)
        assertEquals(1, afterFirst.blinkCount)

        t += 160L

        // Blink 2 -> LIKE!
        engine.process(EyeFrameSample(0.82f, 0.84f, t))
        t += 75L
        val afterSecond = engine.process(EyeFrameSample(0.06f, 0.07f, t))
        assertEquals(EyeAction.LIKE_DOUBLE_TAP, afterSecond.action)
        assertEquals(0, afterSecond.blinkCount)
    }

    @Test
    fun twoBlinksWithLongGap_doNotTriggerLike() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = 0L

        engine.process(EyeFrameSample(0.85f, 0.85f, t))
        t += 80L
        assertNull(engine.process(EyeFrameSample(0.05f, 0.05f, t)).action)

        // Pause longer than BLINK_MAX_GAP_MS (850ms)
        t += 1100L
        engine.process(EyeFrameSample(0.85f, 0.85f, t))
        t += 80L
        val out = engine.process(EyeFrameSample(0.05f, 0.05f, t))
        assertNull(out.action)
        assertEquals(1, out.blinkCount)
    }

    @Test
    fun quickLeftWink_triggersNextVideoOnce() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = 0L
        var fired: EyeAction? = null

        repeat(5) {
            val out = engine.process(EyeFrameSample(leftBlink = 0.82f, rightBlink = 0.08f, timestampMs = t))
            if (out.action != null) {
                assertNull("Should trigger only once per wink", fired)
                fired = out.action
            }
            t += 50L
        }
        assertEquals(EyeAction.NEXT_VIDEO, fired)

        // Still held past cooldown -> must NOT re-trigger until eye opens
        t += 900L
        assertNull(engine.process(EyeFrameSample(0.82f, 0.08f, t)).action)

        // Re-open left eye, then wink again -> fires again!
        engine.process(EyeFrameSample(0.08f, 0.08f, t + 50L))
        var t2 = t + 120L
        var firedAgain: EyeAction? = null
        repeat(5) {
            val out = engine.process(EyeFrameSample(0.82f, 0.08f, t2))
            if (out.action != null) firedAgain = out.action
            t2 += 50L
        }
        assertEquals(EyeAction.NEXT_VIDEO, firedAgain)
    }

    @Test
    fun quickRightWink_triggersPreviousVideoOnce() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = 0L
        var fired: EyeAction? = null

        repeat(5) {
            val out = engine.process(EyeFrameSample(leftBlink = 0.08f, rightBlink = 0.84f, timestampMs = t))
            if (out.action != null) fired = out.action
            t += 50L
        }
        assertEquals(EyeAction.PREVIOUS_VIDEO, fired)
    }

    @Test
    fun oneFrameJitterDuringBothEyeBlink_doesNotTriggerWink() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = 0L

        // Frame 1: left eyelid drops slightly before right (normal blink jitter)
        assertNull(engine.process(EyeFrameSample(0.75f, 0.15f, t)).action)
        t += 35L
        // Frame 2: both eyes shut cleanly
        assertNull(engine.process(EyeFrameSample(0.88f, 0.86f, t)).action)
        t += 65L
        // Frame 3: both open
        val out = engine.process(EyeFrameSample(0.06f, 0.06f, t))
        assertNull("Should count as 1st blink, NOT scroll", out.action)
        assertEquals(1, out.blinkCount)
    }

    @Test
    fun swapEyes_flipsLeftAndRightWinkActions() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = true)
        var t = 0L
        var fired: EyeAction? = null

        repeat(5) {
            val out = engine.process(EyeFrameSample(leftBlink = 0.08f, rightBlink = 0.85f, timestampMs = t))
            if (out.action != null) fired = out.action
            t += 50L
        }
        assertEquals(EyeAction.NEXT_VIDEO, fired)
    }

    @Test
    fun relaxedOpenEyes_neverTriggerAction() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.EASY, swapEyes = false)
        var t = 0L
        repeat(20) {
            assertNull(engine.process(EyeFrameSample(0.10f, 0.12f, t)).action)
            t += 50L
        }
    }

    @Test
    fun crispFastReleaseLeftWink_triggersNextVideoOnBudgetFps() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        // Frame 1: open
        assertNull(engine.process(EyeFrameSample(0.08f, 0.08f, 0L)).action)
        // Frame 2: single crisp asymmetric wink frame (12 FPS ~ 83ms gap)
        assertNull(engine.process(EyeFrameSample(0.84f, 0.09f, 83L)).action)
        // Frame 3: snapped back open -> fires immediately on release!
        val out = engine.process(EyeFrameSample(0.08f, 0.08f, 166L))
        assertEquals(EyeAction.NEXT_VIDEO, out.action)
    }

    @Test
    fun crispFastReleaseRightWink_triggersPreviousVideoOnBudgetFps() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        assertNull(engine.process(EyeFrameSample(0.08f, 0.08f, 0L)).action)
        assertNull(engine.process(EyeFrameSample(0.09f, 0.86f, 80L)).action)
        val out = engine.process(EyeFrameSample(0.08f, 0.08f, 160L))
        assertEquals(EyeAction.PREVIOUS_VIDEO, out.action)
    }

    @Test
    fun fastDoubleBlink_withPartialOpenHysteresis_triggersLike() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        // Blink 1
        engine.process(EyeFrameSample(0.82f, 0.82f, 0L))
        val mid = engine.process(EyeFrameSample(0.30f, 0.30f, 80L))
        assertEquals(1, mid.blinkCount)
        // Blink 2 (rapidly after partial open)
        engine.process(EyeFrameSample(0.80f, 0.79f, 200L))
        val done = engine.process(EyeFrameSample(0.28f, 0.29f, 280L))
        assertEquals(EyeAction.LIKE_DOUBLE_TAP, done.action)
    }

    @Test
    fun threeBlinksInYouTube_triggerQualityToggleWithoutLike() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false, tripleBlinkEnabled = true)
        var t = 0L

        // Blink 1
        engine.process(EyeFrameSample(0.85f, 0.85f, t))
        t += 70L
        assertNull(engine.process(EyeFrameSample(0.08f, 0.08f, t)).action)
        t += 160L

        // Blink 2 -> holds briefly waiting for optional 3rd blink
        engine.process(EyeFrameSample(0.85f, 0.85f, t))
        t += 70L
        assertNull(engine.process(EyeFrameSample(0.08f, 0.08f, t)).action)
        t += 180L

        // Blink 3 -> fires YOUTUBE_TOGGLE_QUALITY!
        engine.process(EyeFrameSample(0.85f, 0.85f, t))
        t += 70L
        val out = engine.process(EyeFrameSample(0.08f, 0.08f, t))
        assertEquals(EyeAction.YOUTUBE_TOGGLE_QUALITY, out.action)
    }

    @Test
    fun twoBlinksInYouTube_followedByPause_stillTriggerLike() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false, tripleBlinkEnabled = true)
        var t = 0L

        engine.process(EyeFrameSample(0.85f, 0.85f, t))
        t += 70L
        engine.process(EyeFrameSample(0.08f, 0.08f, t))
        t += 160L

        engine.process(EyeFrameSample(0.85f, 0.85f, t))
        t += 70L
        assertNull(engine.process(EyeFrameSample(0.08f, 0.08f, t)).action)

        // Wait past DOUBLE_BLINK_GRACE_MS (550ms) with eyes open
        t += 600L
        val out = engine.process(EyeFrameSample(0.08f, 0.08f, t))
        assertEquals(EyeAction.LIKE_DOUBLE_TAP, out.action)
    }

    @Test
    fun youtubeQualityMatcher_handlesArabicAndEnglishLabels() {
        assertEquals(144, YouTubeQualityMatcher.extractQualityNumber("144p"))
        assertEquals(144, YouTubeQualityMatcher.extractQualityNumber("١٤٤ بكسل"))
        assertEquals(480, YouTubeQualityMatcher.extractQualityNumber("٤٨٠p"))
        assertEquals(720, YouTubeQualityMatcher.extractQualityNumber("720p60"))
        assertEquals(true, YouTubeQualityMatcher.isQualityLabel("الجودة"))
        assertEquals(true, YouTubeQualityMatcher.isAdvancedLabel("خيارات متقدمة"))
        assertEquals(true, YouTubeQualityMatcher.isSettingsLabel("الإعدادات"))
    }
}
