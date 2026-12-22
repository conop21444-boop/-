package com.example.media

import kotlin.math.max
import kotlin.math.min

/**
 * Adaptive background noise-floor tracker for digital YouTube playback.
 * Automatically tracks quiet podcasts vs videos with constant background music
 * so music beds don't trigger hallucinations and quiet speakers don't get dropped.
 */
class AdaptiveNoiseFloor(initialFloor: Double = 45.0) {
    var floorRms: Double = initialFloor.coerceIn(20.0, 900.0)
        private set

    /**
     * Updates the estimated background noise floor and returns whether the current
     * frame looks like genuine human speech.
     */
    fun classifySpeechFrame(
        speechBandRms: Double,
        peak: Int,
        zcr: Double,
        userBaseThreshold: Double
    ): Boolean {
        val effectiveThreshold = max(userBaseThreshold, min(floorRms * 1.60, userBaseThreshold * 2.4))
        val speechZcrOk = zcr in 0.012..0.42
        val isSpeech = speechBandRms >= effectiveThreshold &&
            peak >= (effectiveThreshold * 1.75) &&
            speechZcrOk

        // Update rolling floor gently: drop fast on quieter audio, rise slowly only on steady non-speech
        floorRms = when {
            speechBandRms < floorRms -> (floorRms * 0.72 + speechBandRms * 0.28).coerceIn(20.0, 900.0)
            !isSpeech -> (floorRms * 0.94 + speechBandRms * 0.06).coerceIn(20.0, 900.0)
            else -> floorRms
        }
        return isSpeech
    }

    fun reset(initialFloor: Double = 45.0) {
        floorRms = initialFloor.coerceIn(20.0, 900.0)
    }
}
