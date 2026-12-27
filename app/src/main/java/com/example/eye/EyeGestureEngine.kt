package com.example.eye

data class EyeFrameSample(
    val leftBlink: Float,
    val rightBlink: Float,
    val timestampMs: Long
)

data class EyeEngineOutput(
    val action: EyeAction? = null,
    val leftEyeClosed: Boolean = false,
    val rightEyeClosed: Boolean = false,
    val blinkCount: Int = 0
)

/**
 * Fast, forgiving, low-effort eye control state machine:
 *
 * - Outside YouTube:
 *     - 2 consecutive both-eye blinks -> LIKE_DOUBLE_TAP (fires immediately)
 *     - Quick left-eye wink -> NEXT_VIDEO (swipe up)
 *     - Quick right-eye wink -> PREVIOUS_VIDEO (swipe down)
 *
 * - Inside YouTube (tripleBlinkEnabled = true):
 *     - 2 consecutive both-eye blinks (pause without 3rd) -> LIKE_DOUBLE_TAP
 *     - 3 consecutive both-eye blinks -> YOUTUBE_TOGGLE_QUALITY (144p <-> 720p/480p)
 *     - Quick left/right winks still scroll videos cleanly
 */
class EyeGestureEngine {

    private var sensitivity: EyeSensitivity = EyeSensitivity.BALANCED
    private var swapEyes: Boolean = false
    private var tripleBlinkEnabled: Boolean = false

    // Both-eye multi-blink tracking
    private var bothClosedStartMs: Long = NO_TIME
    private var isBothClosed: Boolean = false
    private var blinkCount: Int = 0
    private var lastBlinkCompletedMs: Long = NO_TIME
    private var pendingLikeAtMs: Long = NO_TIME

    // Single-eye wink tracking (supports hold-trigger AND crisp release-trigger)
    private var leftWinkStartMs: Long = NO_TIME
    private var leftWinkLastActiveMs: Long = NO_TIME
    private var leftWinkPeakAdvantage: Float = 0f
    private var leftWinkPeakScore: Float = 0f
    private var leftNeedsOpen: Boolean = false

    private var rightWinkStartMs: Long = NO_TIME
    private var rightWinkLastActiveMs: Long = NO_TIME
    private var rightWinkPeakAdvantage: Float = 0f
    private var rightWinkPeakScore: Float = 0f
    private var rightNeedsOpen: Boolean = false

    // Cooldowns to prevent accidental double-triggers while keeping scrolling snappy
    private var cooldownUntilMs: Long = NO_TIME

    fun configure(
        sensitivity: EyeSensitivity,
        swapEyes: Boolean,
        tripleBlinkEnabled: Boolean = this.tripleBlinkEnabled
    ) {
        this.sensitivity = sensitivity
        this.swapEyes = swapEyes
        if (this.tripleBlinkEnabled && !tripleBlinkEnabled) {
            pendingLikeAtMs = NO_TIME
        }
        this.tripleBlinkEnabled = tripleBlinkEnabled
    }

    fun setTripleBlinkEnabled(enabled: Boolean) {
        if (this.tripleBlinkEnabled && !enabled) {
            pendingLikeAtMs = NO_TIME
        }
        this.tripleBlinkEnabled = enabled
    }

    fun reset() {
        bothClosedStartMs = NO_TIME
        isBothClosed = false
        blinkCount = 0
        lastBlinkCompletedMs = NO_TIME
        pendingLikeAtMs = NO_TIME
        resetLeftWink()
        resetRightWink()
        leftNeedsOpen = false
        rightNeedsOpen = false
        cooldownUntilMs = NO_TIME
    }

    private fun resetLeftWink() {
        leftWinkStartMs = NO_TIME
        leftWinkLastActiveMs = NO_TIME
        leftWinkPeakAdvantage = 0f
        leftWinkPeakScore = 0f
    }

    private fun resetRightWink() {
        rightWinkStartMs = NO_TIME
        rightWinkLastActiveMs = NO_TIME
        rightWinkPeakAdvantage = 0f
        rightWinkPeakScore = 0f
    }

    fun process(sample: EyeFrameSample): EyeEngineOutput {
        val now = sample.timestampMs
        val leftBlink = (if (swapEyes) sample.rightBlink else sample.leftBlink).coerceIn(0f, 1f)
        val rightBlink = (if (swapEyes) sample.leftBlink else sample.rightBlink).coerceIn(0f, 1f)

        val t = thresholdsFor(sensitivity)

        val leftClosed = leftBlink >= t.winkCloseThreshold
        val rightClosed = rightBlink >= t.winkCloseThreshold
        val bothOpenNow = leftBlink <= t.eyeOpenThreshold && rightBlink <= t.eyeOpenThreshold
        val bothClosedNow =
            leftBlink >= t.blinkCloseThreshold && rightBlink >= t.blinkCloseThreshold

        val leftOpenedNow = leftBlink <= t.eyeOpenThreshold
        val rightOpenedNow = rightBlink <= t.eyeOpenThreshold
        if (leftOpenedNow) leftNeedsOpen = false
        if (rightOpenedNow) rightNeedsOpen = false

        // If user stopped at 2 blinks in YouTube (no 3rd blink started), fire Like cleanly
        if (pendingLikeAtMs != NO_TIME && !bothClosedNow && !isBothClosed &&
            now - pendingLikeAtMs >= DOUBLE_BLINK_GRACE_MS
        ) {
            pendingLikeAtMs = NO_TIME
            blinkCount = 0
            lastBlinkCompletedMs = NO_TIME
            cooldownUntilMs = now + LIKE_COOLDOWN_MS
            return EyeEngineOutput(
                action = EyeAction.LIKE_DOUBLE_TAP,
                leftEyeClosed = leftClosed,
                rightEyeClosed = rightClosed,
                blinkCount = 0
            )
        }

        // Expire stale blink sequence
        if (blinkCount > 0 && pendingLikeAtMs == NO_TIME &&
            lastBlinkCompletedMs != NO_TIME && now - lastBlinkCompletedMs > BLINK_MAX_GAP_MS
        ) {
            blinkCount = 0
            lastBlinkCompletedMs = NO_TIME
        }

        if (cooldownUntilMs != NO_TIME && now < cooldownUntilMs) {
            isBothClosed = bothClosedNow
            if (bothClosedNow) bothClosedStartMs = NO_TIME
            resetLeftWink()
            resetRightWink()
            return EyeEngineOutput(
                action = null,
                leftEyeClosed = leftClosed,
                rightEyeClosed = rightClosed,
                blinkCount = blinkCount
            )
        }

        val leftAdvantage = leftBlink - rightBlink
        val rightAdvantage = rightBlink - leftBlink

        val isLeftWinkNow = leftClosed &&
            rightBlink <= t.otherEyeOpenMax &&
            leftAdvantage >= t.winkAsymmetryMin

        val isRightWinkNow = rightClosed &&
            leftBlink <= t.otherEyeOpenMax &&
            rightAdvantage >= t.winkAsymmetryMin

        var firedAction: EyeAction? = null

        // 1. Track BOTH-eye blinks (2 = Like, 3 inside YouTube = Toggle Quality)
        if (bothClosedNow && !isLeftWinkNow && !isRightWinkNow) {
            resetLeftWink()
            resetRightWink()
            if (!isBothClosed) {
                isBothClosed = true
                bothClosedStartMs = now
            }
        } else if (isBothClosed && bothOpenNow) {
            val closedDuration = if (bothClosedStartMs != NO_TIME) now - bothClosedStartMs else 0L
            isBothClosed = false
            bothClosedStartMs = NO_TIME
            resetLeftWink()
            resetRightWink()

            if (closedDuration in BLINK_MIN_DURATION_MS..BLINK_MAX_DURATION_MS) {
                val withinGap = lastBlinkCompletedMs != NO_TIME && now - lastBlinkCompletedMs <= BLINK_MAX_GAP_MS
                blinkCount = if (withinGap) blinkCount + 1 else 1
                lastBlinkCompletedMs = now

                if (!tripleBlinkEnabled) {
                    if (blinkCount >= 2) {
                        firedAction = EyeAction.LIKE_DOUBLE_TAP
                        clearBlinkSequence()
                        cooldownUntilMs = now + LIKE_COOLDOWN_MS
                    }
                } else {
                    when {
                        blinkCount >= 3 -> {
                            firedAction = EyeAction.YOUTUBE_TOGGLE_QUALITY
                            clearBlinkSequence()
                            cooldownUntilMs = now + YOUTUBE_QUALITY_COOLDOWN_MS
                        }
                        blinkCount == 2 -> {
                            // Hold briefly to see if a 3rd blink arrives for YouTube quality toggle
                            pendingLikeAtMs = now
                        }
                    }
                }
            }
        } else if (!bothClosedNow && bothClosedStartMs != NO_TIME && now - bothClosedStartMs > BLINK_MAX_DURATION_MS) {
            isBothClosed = false
            bothClosedStartMs = NO_TIME
        }

        // 2. Track quick single-eye winks (fire on hold OR crisp asymmetric release)
        if (firedAction == null && !isBothClosed && pendingLikeAtMs == NO_TIME) {
            if (isLeftWinkNow && !leftNeedsOpen) {
                resetRightWink()
                if (leftWinkStartMs == NO_TIME) {
                    leftWinkStartMs = now
                }
                leftWinkLastActiveMs = now
                if (leftAdvantage > leftWinkPeakAdvantage) leftWinkPeakAdvantage = leftAdvantage
                if (leftBlink > leftWinkPeakScore) leftWinkPeakScore = leftBlink

                if (now - leftWinkStartMs >= t.winkHoldMs) {
                    firedAction = EyeAction.NEXT_VIDEO
                    leftNeedsOpen = true
                    resetLeftWink()
                    clearBlinkSequence()
                    cooldownUntilMs = now + SCROLL_COOLDOWN_MS
                }
            } else if (leftWinkStartMs != NO_TIME) {
                val heldMs = leftWinkLastActiveMs - leftWinkStartMs
                val totalSpanMs = now - leftWinkStartMs
                val crispReleaseWink = leftOpenedNow &&
                    rightOpenedNow &&
                    totalSpanMs in MIN_RELEASE_SPAN_MS..WINK_MAX_RELEASE_MS &&
                    (heldMs >= t.winkReleaseMinHoldMs || leftWinkPeakScore >= t.strongSingleFrameThreshold) &&
                    leftWinkPeakAdvantage >= t.winkAsymmetryMin

                if (crispReleaseWink && !leftNeedsOpen) {
                    firedAction = EyeAction.NEXT_VIDEO
                    resetLeftWink()
                    clearBlinkSequence()
                    cooldownUntilMs = now + SCROLL_COOLDOWN_MS
                } else {
                    resetLeftWink()
                }
            }

            if (firedAction == null) {
                if (isRightWinkNow && !rightNeedsOpen) {
                    resetLeftWink()
                    if (rightWinkStartMs == NO_TIME) {
                        rightWinkStartMs = now
                    }
                    rightWinkLastActiveMs = now
                    if (rightAdvantage > rightWinkPeakAdvantage) rightWinkPeakAdvantage = rightAdvantage
                    if (rightBlink > rightWinkPeakScore) rightWinkPeakScore = rightBlink

                    if (now - rightWinkStartMs >= t.winkHoldMs) {
                        firedAction = EyeAction.PREVIOUS_VIDEO
                        rightNeedsOpen = true
                        resetRightWink()
                        clearBlinkSequence()
                        cooldownUntilMs = now + SCROLL_COOLDOWN_MS
                    }
                } else if (rightWinkStartMs != NO_TIME) {
                    val heldMs = rightWinkLastActiveMs - rightWinkStartMs
                    val totalSpanMs = now - rightWinkStartMs
                    val crispReleaseWink = rightOpenedNow &&
                        leftOpenedNow &&
                        totalSpanMs in MIN_RELEASE_SPAN_MS..WINK_MAX_RELEASE_MS &&
                        (heldMs >= t.winkReleaseMinHoldMs || rightWinkPeakScore >= t.strongSingleFrameThreshold) &&
                        rightWinkPeakAdvantage >= t.winkAsymmetryMin

                    if (crispReleaseWink && !rightNeedsOpen) {
                        firedAction = EyeAction.PREVIOUS_VIDEO
                        resetRightWink()
                        clearBlinkSequence()
                        cooldownUntilMs = now + SCROLL_COOLDOWN_MS
                    } else {
                        resetRightWink()
                    }
                }
            }
        }

        return EyeEngineOutput(
            action = firedAction,
            leftEyeClosed = leftClosed,
            rightEyeClosed = rightClosed,
            blinkCount = blinkCount
        )
    }

    private fun clearBlinkSequence() {
        blinkCount = 0
        lastBlinkCompletedMs = NO_TIME
        pendingLikeAtMs = NO_TIME
        isBothClosed = false
        bothClosedStartMs = NO_TIME
    }

    private data class Thresholds(
        val blinkCloseThreshold: Float,
        val winkCloseThreshold: Float,
        val eyeOpenThreshold: Float,
        val otherEyeOpenMax: Float,
        val winkAsymmetryMin: Float,
        val winkHoldMs: Long,
        val winkReleaseMinHoldMs: Long,
        val strongSingleFrameThreshold: Float
    )

    private fun thresholdsFor(level: EyeSensitivity): Thresholds = when (level) {
        EyeSensitivity.STRICT -> Thresholds(
            blinkCloseThreshold = 0.52f,
            winkCloseThreshold = 0.58f,
            eyeOpenThreshold = 0.30f,
            otherEyeOpenMax = 0.28f,
            winkAsymmetryMin = 0.28f,
            winkHoldMs = 190L,
            winkReleaseMinHoldMs = 95L,
            strongSingleFrameThreshold = 0.80f
        )
        EyeSensitivity.BALANCED -> Thresholds(
            blinkCloseThreshold = 0.44f,
            winkCloseThreshold = 0.48f,
            eyeOpenThreshold = 0.32f,
            otherEyeOpenMax = 0.36f,
            winkAsymmetryMin = 0.22f,
            winkHoldMs = 125L,
            winkReleaseMinHoldMs = 50L,
            strongSingleFrameThreshold = 0.70f
        )
        EyeSensitivity.EASY -> Thresholds(
            blinkCloseThreshold = 0.40f,
            winkCloseThreshold = 0.42f,
            eyeOpenThreshold = 0.32f,
            otherEyeOpenMax = 0.40f,
            winkAsymmetryMin = 0.18f,
            winkHoldMs = 90L,
            winkReleaseMinHoldMs = 35L,
            strongSingleFrameThreshold = 0.62f
        )
    }

    companion object {
        private const val NO_TIME = -1L
        private const val BLINK_MIN_DURATION_MS = 35L
        private const val BLINK_MAX_DURATION_MS = 520L
        private const val BLINK_MAX_GAP_MS = 950L
        private const val DOUBLE_BLINK_GRACE_MS = 550L
        private const val MIN_RELEASE_SPAN_MS = 35L
        private const val WINK_MAX_RELEASE_MS = 520L
        private const val SCROLL_COOLDOWN_MS = 720L
        private const val LIKE_COOLDOWN_MS = 980L
        private const val YOUTUBE_QUALITY_COOLDOWN_MS = 2200L
    }
}
