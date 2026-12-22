package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "etkalem_settings")

data class AppSettings(
    val defaultDialect: DisplayDialect = DisplayDialect.BALADI,
    val vadSensitivity: Int = 3, // 1 (strictest) .. 5 (sensitive for quiet videos)
    val themeMode: String = "system", // system | light | dark
    val hasCompletedOnboarding: Boolean = false
) {
    /**
     * Converts sensitivity level (1..5) to high-passed 16-bit PCM RMS threshold.
     * Calibrated for clean digital internal YouTube playback so silence/hiss never floods Gemini.
     */
    fun vadRmsThreshold(): Double = when (vadSensitivity.coerceIn(1, 5)) {
        1 -> 450.0
        2 -> 320.0
        3 -> 200.0
        4 -> 125.0
        else -> 75.0
    }
}

class SettingsRepository(private val context: Context) {
    private object Keys {
        val DEFAULT_DIALECT = stringPreferencesKey("default_dialect")
        val VAD_SENSITIVITY = intPreferencesKey("vad_sensitivity")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("has_completed_onboarding")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            defaultDialect = DisplayDialect.fromKey(prefs[Keys.DEFAULT_DIALECT] ?: "baladi"),
            vadSensitivity = (prefs[Keys.VAD_SENSITIVITY] ?: 3).coerceIn(1, 5),
            themeMode = prefs[Keys.THEME_MODE] ?: "system",
            hasCompletedOnboarding = prefs[Keys.HAS_COMPLETED_ONBOARDING] ?: false
        )
    }

    suspend fun setDefaultDialect(dialect: DisplayDialect) {
        context.dataStore.edit { it[Keys.DEFAULT_DIALECT] = dialect.storageKey }
    }

    suspend fun setVadSensitivity(level: Int) {
        context.dataStore.edit { it[Keys.VAD_SENSITIVITY] = level.coerceIn(1, 5) }
    }

    suspend fun setThemeMode(mode: String) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { it[Keys.HAS_COMPLETED_ONBOARDING] = completed }
    }
}
