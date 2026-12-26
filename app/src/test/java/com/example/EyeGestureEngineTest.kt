package com.example

import com.example.eye.EyeAction
import com.example.eye.EyeFrameSample
import com.example.eye.EyeGestureEngine
import com.example.eye.EyeSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EyeGestureEngineTest {

    private fun warmUpNeutral(engine: EyeGestureEngine, startMs: Long = 0L): Long {
        var t = startMs
        repeat(6) {
            val out = engine.process(
                EyeFrameSample(
                    leftBlink = 0.05f,
                    rightBlink = 0.05f,
                    rightLookDown = 0.08f,
                    rightLookUp = 0.05f,
                    timestampMs = t
                )
            )
            assertNull(out.action)
            t += 50L
        }
        return t
    }

    @Test
    fun threeConsecutiveBlinks_triggerLikeOnce() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = warmUpNeutral(engine, startMs = 0L)
        var likeCount = 0

        repeat(3) { blinkIndex ->
            // Close both eyes for 100ms
            engine.process(EyeFrameSample(0.85f, 0.85f, 0.08f, 0.05f, t))
            t += 50L
            engine.process(EyeFrameSample(0.85f, 0.85f, 0.08f, 0.05f, t))
            t += 50L
            // Open both eyes
            val out = engine.process(EyeFrameSample(0.05f, 0.05f, 0.08f, 0.05f, t))
            if (blinkIndex < 2) {
                assertNull("Should not fire before 3rd blink", out.action)
                assertEquals(blinkIndex + 1, out.blinkCount)
            } else {
                assertEquals(EyeAction.LIKE_DOUBLE_TAP, out.action)
                likeCount++
                assertEquals(0, out.blinkCount)
            }
            t += 150L
        }
        assertEquals(1, likeCount)
    }

    @Test
    fun twoBlinksWithLongGap_doNotTriggerLike() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = warmUpNeutral(engine)

        repeat(2) {
            engine.process(EyeFrameSample(0.85f, 0.85f, 0.08f, 0.05f, t))
            t += 80L
            engine.process(EyeFrameSample(0.05f, 0.05f, 0.08f, 0.05f, t))
            t += 100L
        }
        // Long pause exceeding BLINK_MAX_GAP_MS (1050ms)
        t += 1300L
        engine.process(EyeFrameSample(0.85f, 0.85f, 0.08f, 0.05f, t))
        t += 80L
        val out = engine.process(EyeFrameSample(0.05f, 0.05f, 0.08f, 0.05f, t))
        assertNull(out.action)
        assertEquals(1, out.blinkCount)
    }

    @Test
    fun leftWinkWithDownGaze_andNaturalEyelidDroop_triggersNextVideoOnce() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = warmUpNeutral(engine, startMs = 0L)
        var fired: EyeAction? = null

        // Real-world MediaPipe values: left eye firmly shut (0.85), right eye looking down
        // causes upper eyelid droop (rightBlink = 0.44), rightLookDown = 0.48
        repeat(6) {
            val out = engine.process(
                EyeFrameSample(
                    leftBlink = 0.85f,
                    rightBlink = 0.44f,
                    rightLookDown = 0.48f,
                    rightLookUp = 0.02f,
                    timestampMs = t
                )
            )
            if (out.action != null) {
                assertNull("Should trigger only once per wink", fired)
                fired = out.action
            }
            t += 55L
        }
        assertEquals(EyeAction.NEXT_VIDEO, fired)

        // Holding past cooldown without reopening left eye must NOT re-trigger
        t += 1500L
        val heldOut = engine.process(
            EyeFrameSample(0.85f, 0.44f, 0.48f, 0.02f, t)
        )
        assertNull(heldOut.action)
    }

    @Test
    fun leftWinkWithSlightUpGlance_doesNotTriggerPreviousVideo() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = warmUpNeutral(engine)

        repeat(8) {
            val out = engine.process(
                EyeFrameSample(
                    leftBlink = 0.85f,
                    rightBlink = 0.08f,
                    rightLookDown = 0.02f,
                    rightLookUp = 0.22f, // Slight upward glance (delta ~0.17 < 0.34)
                    timestampMs = t
                )
            )
            assertNull("Slight upward glance must NOT trigger previous video", out.action)
            t += 60L
        }
    }

    @Test
    fun leftWinkWithStrongUpGaze_triggersPreviousVideo() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = warmUpNeutral(engine)
        var fired: EyeAction? = null

        repeat(6) {
            val out = engine.process(
                EyeFrameSample(
                    leftBlink = 0.85f,
                    rightBlink = 0.08f,
                    rightLookDown = 0.02f,
                    rightLookUp = 0.56f, // Strong deliberate upward gaze
                    timestampMs = t
                )
            )
            if (out.action != null) fired = out.action
            t += 55L
        }
        assertEquals(EyeAction.PREVIOUS_VIDEO, fired)
    }

    @Test
    fun rightEyeClosedWithLeftOpen_neverTriggersScroll() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = false)
        var t = warmUpNeutral(engine)

        repeat(8) {
            val out = engine.process(
                EyeFrameSample(
                    leftBlink = 0.08f,
                    rightBlink = 0.88f,
                    rightLookDown = 0.65f,
                    rightLookUp = 0.02f,
                    timestampMs = t
                )
            )
            assertNull("Right-eye wink must NOT trigger scroll", out.action)
            t += 60L
        }
    }

    @Test
    fun swapEyes_flipsWhichClosedEyeTriggersScroll() {
        val engine = EyeGestureEngine()
        engine.configure(EyeSensitivity.BALANCED, swapEyes = true)
        var t = warmUpNeutral(engine)
        var fired: EyeAction? = null

        repeat(6) {
            val out = engine.process(
                EyeFrameSample(
                    leftBlink = 0.10f,
                    rightBlink = 0.86f, // Treated as left eye when swapEyes = true
                    rightLookDown = 0.52f,
                    rightLookUp = 0.02f,
                    timestampMs = t
                )
            )
            if (out.action != null) fired = out.action
            t += 55L
        }
        assertEquals(EyeAction.NEXT_VIDEO, fired)
    }
}
