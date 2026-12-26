package com.example.eye

data class EyeFrameSample(
    val leftBlink: Float,
    val rightBlink: Float,
    val rightLookDown: Float,
    val rightLookUp: Float,
    val timestampMs: Long
)

data class EyeEngineOutput(
    val action: EyeAction? = null,
    val leftEyeClosed: Boolean = false,
    val rightEyeClosed: Boolean = false,
    val rightGaze: EyeGazeDirection = EyeGazeDirection.CENTER,
    val blinkCount: Int = 0
)

/**
 * Pure Kotlin state machine converting MediaPipe ARKit face blendshapes into deliberate,
 * low-false-positive eye controls:
 *
 * - 3 consecutive both-eye blinks -> LIKE_DOUBLE_TAP
 * - User's REAL LEFT eye closed + RIGHT eye looking DOWN (held briefly) -> NEXT_VIDEO
 * - User's REAL LEFT eye closed + RIGHT eye looking strongly UP (held briefly) -> PREVIOUS_VIDEO
 *
 * Accounts for two key real-world eye kinematics facts:
 * 1. Resting gaze angle differs per phone-holding angle, so we maintain a slow adaptive baseline.
 * 2. Looking downward naturally lowers the upper eyelid and raises MediaPipe's eyeBlinkRight score,
 *    so downward-gaze winks permit a higher right-eye blink score as long as the left eye is clearly
 *    more closed than the right eye.
 */
class EyeGestureEngine {

    private var sensitivity: EyeSensitivity = EyeSensitivity.BALANCED
    private var swapEyes: Boolean = false

    // Adaptive resting gaze baseline (updated gently when both eyes are relaxed & open)
    private var baselineDown: Float = 0.08f
    private var baselineUp: Float = 0.05f
    private var baselineInitialized: Boolean = false

    // Both-eye blink state (-1L sentinel so timestampMs = 0L works reliably in tests)
    private var bothClosedStartMs: Long = NO_TIME
    private var isBothClosed: Boolean = false
    private var blinkCount: Int = 0
    private var lastBlinkCompletedMs: Long = NO_TIME

    // Wink + gaze state
    private var downHoldStartMs: Long = NO_TIME
    private var upHoldStartMs: Long = NO_TIME
    private var scrollArmedNeedsOpen: Boolean = false

    // Global cooldown after triggering any action
    private var cooldownUntilMs: Long = NO_TIME

    fun configure(sensitivity: EyeSensitivity, swapEyes: Boolean) {
        this.sensitivity = sensitivity
        this.swapEyes = swapEyes
    }

    fun reset() {
        baselineDown = 0.08f
        baselineUp = 0.05f
        baselineInitialized = false
        bothClosedStartMs = NO_TIME
        isBothClosed = false
        blinkCount = 0
        lastBlinkCompletedMs = NO_TIME
        downHoldStartMs = NO_TIME
        upHoldStartMs = NO_TIME
        scrollArmedNeedsOpen = false
        cooldownUntilMs = NO_TIME
    }

    fun process(sample: EyeFrameSample): EyeEngineOutput {
        val now = sample.timestampMs
        val leftBlink = if (swapEyes) sample.rightBlink else sample.leftBlink
        val rightBlink = if (swapEyes) sample.leftBlink else sample.rightBlink
        val rightDown = sample.rightLookDown.coerceIn(0f, 1f)
        val rightUp = sample.rightLookUp.coerceIn(0f, 1f)

        val thresholds = thresholdsFor(sensitivity)

        val leftClosed = leftBlink >= thresholds.winkCloseThreshold
        val rightClosed = rightBlink >= thresholds.winkCloseThreshold
        val bothClosedNow =
            leftBlink >= thresholds.blinkCloseThreshold && rightBlink >= thresholds.blinkCloseThreshold
        val bothOpenNow =
            leftBlink <= thresholds.eyeOpenThreshold && rightBlink <= thresholds.eyeOpenThreshold

        // Expire stale blink sequence
        if (blinkCount > 0 && lastBlinkCompletedMs != NO_TIME && now - lastBlinkCompletedMs > BLINK_MAX_GAP_MS) {
            blinkCount = 0
        }

        // Update resting baseline ONLY when both eyes are open and looking near center
        if (bothOpenNow && leftBlink < 0.25f && rightBlink < 0.25f && rightDown < 0.35f && rightUp < 0.28f) {
            if (!baselineInitialized) {
                baselineDown = rightDown.coerceIn(0f, 0.35f)
                baselineUp = rightUp.coerceIn(0f, 0.22f)
                baselineInitialized = true
            } else {
                val alpha = 0.04f
                baselineDown = baselineDown * (1f - alpha) + rightDown.coerceIn(0f, 0.35f) * alpha
                baselineUp = baselineUp * (1f - alpha) + rightUp.coerceIn(0f, 0.22f) * alpha
            }
        }

        // Re-arm scroll once the user opens their left eye clearly
        if (leftBlink <= thresholds.eyeOpenThreshold) {
            scrollArmedNeedsOpen = false
            downHoldStartMs = NO_TIME
            upHoldStartMs = NO_TIME
        }

        val downDelta = (rightDown - baselineDown).coerceAtLeast(0f)
        val upDelta = (rightUp - baselineUp).coerceAtLeast(0f)

        // When looking downward, eyelid naturally droops and increases rightBlink;
        // distinguish genuine downward gaze from both eyes shut via blink asymmetry.
        val leftClearlyMoreClosed = (leftBlink - rightBlink) >= thresholds.winkAsymmetryMin
        val rightEyeUsableForDown =
            rightBlink <= thresholds.rightOpenMaxForDownGaze && (rightBlink <= thresholds.rightOpenMaxForWink || leftClearlyMoreClosed)
        val rightEyeUsableForUp =
            rightBlink <= thresholds.rightOpenMaxForWink

        val currentGaze = when {
            upDelta >= thresholds.upGazeThreshold && upDelta > downDelta && rightEyeUsableForUp ->
                EyeGazeDirection.UP
            downDelta >= thresholds.downGazeThreshold && downDelta > upDelta && rightEyeUsableForDown ->
                EyeGazeDirection.DOWN
            rightClosed && !leftClearlyMoreClosed ->
                EyeGazeDirection.NONE
            else ->
                EyeGazeDirection.CENTER
        }

        if (cooldownUntilMs != NO_TIME && now < cooldownUntilMs) {
            isBothClosed = bothClosedNow
            return EyeEngineOutput(
                action = null,
                leftEyeClosed = leftClosed,
                rightEyeClosed = rightClosed,
                rightGaze = currentGaze,
                blinkCount = blinkCount
            )
        }

        // 1. Check 3 consecutive BOTH-eye blinks -> LIKE (Double Tap)
        var firedAction: EyeAction? = null
        if (bothClosedNow && !leftClearlyMoreClosed) {
            downHoldStartMs = NO_TIME
            upHoldStartMs = NO_TIME
            if (!isBothClosed) {
                isBothClosed = true
                bothClosedStartMs = now
            }
        } else if (isBothClosed && bothOpenNow) {
            val closedDuration = if (bothClosedStartMs != NO_TIME) now - bothClosedStartMs else 0L
            isBothClosed = false
            bothClosedStartMs = NO_TIME
            if (closedDuration in BLINK_MIN_DURATION_MS..BLINK_MAX_DURATION_MS) {
                if (lastBlinkCompletedMs != NO_TIME && now - lastBlinkCompletedMs <= BLINK_MAX_GAP_MS) {
                    blinkCount++
                } else {
                    blinkCount = 1
                }
                lastBlinkCompletedMs = now
                if (blinkCount >= 3) {
                    firedAction = EyeAction.LIKE_DOUBLE_TAP
                    blinkCount = 0
                    lastBlinkCompletedMs = NO_TIME
                    cooldownUntilMs = now + LIKE_COOLDOWN_MS
                }
            }
        } else if (!bothClosedNow && bothClosedStartMs != NO_TIME && now - bothClosedStartMs > BLINK_MAX_DURATION_MS) {
            isBothClosed = false
            bothClosedStartMs = NO_TIME
        }

        // 2. Check deliberate LEFT-eye wink + RIGHT-eye vertical gaze (if no like just fired)
        val isLeftWinkActiveForDown = leftClosed && rightEyeUsableForDown && leftClearlyMoreClosed
        val isLeftWinkActiveForUp = leftClosed && rightEyeUsableForUp && leftClearlyMoreClosed
        val isAnyLeftWinkActive = isLeftWinkActiveForDown || isLeftWinkActiveForUp

        if (firedAction == null && isAnyLeftWinkActive && !scrollArmedNeedsOpen) {
            // Cancel partial blink count so winks never confuse the 3-blink like trigger
            blinkCount = 0
            lastBlinkCompletedMs = NO_TIME

            when (currentGaze) {
                EyeGazeDirection.DOWN -> if (isLeftWinkActiveForDown) {
                    upHoldStartMs = NO_TIME
                    if (downHoldStartMs == NO_TIME) {
                        downHoldStartMs = now
                    } else if (now - downHoldStartMs >= thresholds.downHoldMs) {
                        firedAction = EyeAction.NEXT_VIDEO
                        scrollArmedNeedsOpen = true
                        downHoldStartMs = NO_TIME
                        cooldownUntilMs = now + SCROLL_COOLDOWN_MS
                    }
                } else {
                    downHoldStartMs = NO_TIME
                }

                EyeGazeDirection.UP -> if (isLeftWinkActiveForUp) {
                    downHoldStartMs = NO_TIME
                    if (upHoldStartMs == NO_TIME) {
                        upHoldStartMs = now
                    } else if (now - upHoldStartMs >= thresholds.upHoldMs) {
                        firedAction = EyeAction.PREVIOUS_VIDEO
                        scrollArmedNeedsOpen = true
                        upHoldStartMs = NO_TIME
                        cooldownUntilMs = now + SCROLL_COOLDOWN_MS
                    }
                } else {
                    upHoldStartMs = NO_TIME
                }

                else -> {
                    downHoldStartMs = NO_TIME
                    upHoldStartMs = NO_TIME
                }
            }
        } else if (!isAnyLeftWinkActive) {
            downHoldStartMs = NO_TIME
            upHoldStartMs = NO_TIME
        }

        return EyeEngineOutput(
            action = firedAction,
            leftEyeClosed = leftClosed,
            rightEyeClosed = rightClosed,
            rightGaze = currentGaze,
            blinkCount = blinkCount
        )
    }

    private data class Thresholds(
        val blinkCloseThreshold: Float,
        val winkCloseThreshold: Float,
        val eyeOpenThreshold: Float,
        val rightOpenMaxForWink: Float,
        val rightOpenMaxForDownGaze: Float,
        val winkAsymmetryMin: Float,
        val downGazeThreshold: Float,
        val upGazeThreshold: Float,
        val downHoldMs: Long,
        val upHoldMs: Long
    )

    private fun thresholdsFor(level: EyeSensitivity): Thresholds = when (level) {
        EyeSensitivity.STRICT -> Thresholds(
            blinkCloseThreshold = 0.56f,
            winkCloseThreshold = 0.62f,
            eyeOpenThreshold = 0.25f,
            rightOpenMaxForWink = 0.30f,
            rightOpenMaxForDownGaze = 0.54f,
            winkAsymmetryMin = 0.22f,
            downGazeThreshold = 0.32f,
            upGazeThreshold = 0.42f,
            downHoldMs = 210L,
            upHoldMs = 240L
        )
        EyeSensitivity.BALANCED -> Thresholds(
            blinkCloseThreshold = 0.48f,
            winkCloseThreshold = 0.54f,
            eyeOpenThreshold = 0.28f,
            rightOpenMaxForWink = 0.36f,
            rightOpenMaxForDownGaze = 0.60f,
            winkAsymmetryMin = 0.18f,
            downGazeThreshold = 0.24f,
            upGazeThreshold = 0.34f,
            downHoldMs = 155L,
            upHoldMs = 185L
        )
        EyeSensitivity.EASY -> Thresholds(
            blinkCloseThreshold = 0.40f,
            winkCloseThreshold = 0.46f,
            eyeOpenThreshold = 0.32f,
            rightOpenMaxForWink = 0.42f,
            rightOpenMaxForDownGaze = 0.64f,
            winkAsymmetryMin = 0.14f,
            downGazeThreshold = 0.19f,
            upGazeThreshold = 0.27f,
            downHoldMs = 115L,
            upHoldMs = 145L
        )
    }

    companion object {
        private const val NO_TIME = -1L
        private const val BLINK_MIN_DURATION_MS = 45L
        private const val BLINK_MAX_DURATION_MS = 520L
        private const val BLINK_MAX_GAP_MS = 1050L
        private const val SCROLL_COOLDOWN_MS = 1150L
        private const val LIKE_COOLDOWN_MS = 1450L
    }
}
