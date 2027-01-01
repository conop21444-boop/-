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
    val speakReplies: Boolean = true,
    val continuousConversation: Boolean = false,
    val assistantStyle: String = "jarvis", // "jarvis" or "concise"
    val voiceTone: String = "deep",        // "deep", "normal", "fast"
    val maxAgentSteps: Int = 14,
    val orbSizeDp: Int = 56,
    val orbOpacity: Float = 0.90f,
    val themeMode: String = "system"
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val SPEAK_REPLIES = booleanPreferencesKey("speak_replies")
        val CONTINUOUS_CONVERSATION = booleanPreferencesKey("continuous_conversation")
        val ASSISTANT_STYLE = stringPreferencesKey("assistant_style")
        val VOICE_TONE = stringPreferencesKey("voice_tone")
        val MAX_AGENT_STEPS = intPreferencesKey("max_agent_steps")
        val ORB_SIZE_DP = intPreferencesKey("orb_size_dp")
        val ORB_OPACITY = floatPreferencesKey("orb_opacity")
        val THEME_MODE = stringPreferencesKey("theme_mode")
    }

    val settings: Flow<SaydSettings> = context.saydDataStore.data.map { prefs ->
        SaydSettings(
            speakReplies = prefs[Keys.SPEAK_REPLIES] ?: true,
            continuousConversation = prefs[Keys.CONTINUOUS_CONVERSATION] ?: false,
            assistantStyle = prefs[Keys.ASSISTANT_STYLE] ?: "jarvis",
            voiceTone = prefs[Keys.VOICE_TONE] ?: "deep",
            maxAgentSteps = (prefs[Keys.MAX_AGENT_STEPS] ?: 14).coerceIn(6, 25),
            orbSizeDp = (prefs[Keys.ORB_SIZE_DP] ?: 56).coerceIn(48, 68),
            orbOpacity = (prefs[Keys.ORB_OPACITY] ?: 0.90f).coerceIn(0.50f, 1.0f),
            themeMode = prefs[Keys.THEME_MODE] ?: "system"
        )
    }

    suspend fun setSpeakReplies(enabled: Boolean) {
        context.saydDataStore.edit { it[Keys.SPEAK_REPLIES] = enabled }
    }

    suspend fun setContinuousConversation(enabled: Boolean) {
        context.saydDataStore.edit { it[Keys.CONTINUOUS_CONVERSATION] = enabled }
    }

    suspend fun setAssistantStyle(style: String) {
        val safe = if (style == "concise") "concise" else "jarvis"
        context.saydDataStore.edit { it[Keys.ASSISTANT_STYLE] = safe }
    }

    suspend fun setVoiceTone(tone: String) {
        val safe = when (tone) {
            "normal", "fast" -> tone
            else -> "deep"
        }
        context.saydDataStore.edit { it[Keys.VOICE_TONE] = safe }
    }

    suspend fun setMaxAgentSteps(steps: Int) {
        context.saydDataStore.edit { it[Keys.MAX_AGENT_STEPS] = steps.coerceIn(6, 25) }
    }

    suspend fun setOrbSizeDp(sizeDp: Int) {
        context.saydDataStore.edit { it[Keys.ORB_SIZE_DP] = sizeDp.coerceIn(48, 68) }
    }

    suspend fun setOrbOpacity(opacity: Float) {
        context.saydDataStore.edit { it[Keys.ORB_OPACITY] = opacity.coerceIn(0.50f, 1.0f) }
    }

    suspend fun setThemeMode(mode: String) {
        context.saydDataStore.edit { it[Keys.THEME_MODE] = mode }
    }
}
