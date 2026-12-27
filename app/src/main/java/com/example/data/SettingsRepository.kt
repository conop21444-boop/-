package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.saydDataStore: DataStore<Preferences> by preferencesDataStore(name = "sayd_settings")

data class SaydSettings(
    val burstCount: Int = 2,
    val saveThumbnails: Boolean = true,
    val buttonSizeDp: Int = 50,
    val buttonOpacity: Float = 0.78f,
    val headsUpForHigh: Boolean = true,
    val themeMode: String = "system",
    val eyeSensitivity: String = "BALANCED",
    val eyeSwapEyes: Boolean = false,
    val eyeYoutubeHighQuality: Int = 720
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val BURST_COUNT = intPreferencesKey("burst_count")
        val SAVE_THUMBNAILS = booleanPreferencesKey("save_thumbnails")
        val BUTTON_SIZE_DP = intPreferencesKey("button_size_dp")
        val BUTTON_OPACITY = floatPreferencesKey("button_opacity")
        val HEADS_UP_FOR_HIGH = booleanPreferencesKey("heads_up_for_high")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val EYE_SENSITIVITY = stringPreferencesKey("eye_sensitivity")
        val EYE_SWAP_EYES = booleanPreferencesKey("eye_swap_eyes")
        val EYE_YOUTUBE_HIGH_QUALITY = intPreferencesKey("eye_youtube_high_quality")
    }

    val settings: Flow<SaydSettings> = context.saydDataStore.data.map { prefs ->
        SaydSettings(
            burstCount = (prefs[Keys.BURST_COUNT] ?: 2).coerceIn(1, 3),
            saveThumbnails = prefs[Keys.SAVE_THUMBNAILS] ?: true,
            buttonSizeDp = (prefs[Keys.BUTTON_SIZE_DP] ?: 50).coerceIn(48, 60),
            buttonOpacity = (prefs[Keys.BUTTON_OPACITY] ?: 0.78f).coerceIn(0.45f, 0.95f),
            headsUpForHigh = prefs[Keys.HEADS_UP_FOR_HIGH] ?: true,
            themeMode = prefs[Keys.THEME_MODE] ?: "system",
            eyeSensitivity = prefs[Keys.EYE_SENSITIVITY] ?: "BALANCED",
            eyeSwapEyes = prefs[Keys.EYE_SWAP_EYES] ?: false,
            eyeYoutubeHighQuality = if ((prefs[Keys.EYE_YOUTUBE_HIGH_QUALITY] ?: 720) == 480) 480 else 720
        )
    }

    suspend fun setBurstCount(count: Int) {
        context.saydDataStore.edit { it[Keys.BURST_COUNT] = count.coerceIn(1, 3) }
    }

    suspend fun setSaveThumbnails(enabled: Boolean) {
        context.saydDataStore.edit { it[Keys.SAVE_THUMBNAILS] = enabled }
    }

    suspend fun setButtonSizeDp(sizeDp: Int) {
        context.saydDataStore.edit { it[Keys.BUTTON_SIZE_DP] = sizeDp.coerceIn(48, 60) }
    }

    suspend fun setButtonOpacity(opacity: Float) {
        context.saydDataStore.edit { it[Keys.BUTTON_OPACITY] = opacity.coerceIn(0.45f, 0.95f) }
    }

    suspend fun setHeadsUpForHigh(enabled: Boolean) {
        context.saydDataStore.edit { it[Keys.HEADS_UP_FOR_HIGH] = enabled }
    }

    suspend fun setThemeMode(mode: String) {
        context.saydDataStore.edit { it[Keys.THEME_MODE] = mode }
    }

    suspend fun setEyeSensitivity(level: String) {
        context.saydDataStore.edit { it[Keys.EYE_SENSITIVITY] = level }
    }

    suspend fun setEyeSwapEyes(swap: Boolean) {
        context.saydDataStore.edit { it[Keys.EYE_SWAP_EYES] = swap }
    }

    suspend fun setEyeYoutubeHighQuality(quality: Int) {
        val safe = if (quality == 480) 480 else 720
        context.saydDataStore.edit { it[Keys.EYE_YOUTUBE_HIGH_QUALITY] = safe }
    }
}
