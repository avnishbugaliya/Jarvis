package com.jarvis.assistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VoiceOption(
    val name: String,
    val isFemale: Boolean
)

data class JarvisSettingsState(
    val hasApiKey: Boolean = false,
    val maskedApiKey: String = "not set",
    val voiceName: String = JarvisConstants.DEFAULT_VOICE,
    val wakeWordEnabled: Boolean = true,
    val isDarkTheme: Boolean = true,
    val batteryPromptShown: Boolean = false
)

object JarvisConstants {
    const val GEMINI_LIVE_MODEL = "models/gemini-3.1-flash-live-preview"
    const val DEFAULT_VOICE = "Kore"
    val WAKE_PHRASES = listOf("hey jarvis", "ok jarvis", "jarvis")

    val AVAILABLE_VOICES = listOf(
        VoiceOption("Aoede", isFemale = true),
        VoiceOption("Charon", isFemale = false),
        VoiceOption("Kore", isFemale = true),
        VoiceOption("Fenrir", isFemale = false),
        VoiceOption("Puck", isFemale = false),
        VoiceOption("Leda", isFemale = true),
        VoiceOption("Orus", isFemale = false),
        VoiceOption("Zephyr", isFemale = true)
    )

    fun isValidVoice(name: String): VoiceOption? =
        AVAILABLE_VOICES.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
}

class JarvisPreferences(context: Context) {

    private val appContext = context.applicationContext

    private val securePrefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            SECURE_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private val uiPrefs: SharedPreferences =
        appContext.getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(readState())
    val state: StateFlow<JarvisSettingsState> = _state.asStateFlow()

    fun getApiKey(): String = securePrefs.getString(KEY_API_KEY, "")?.trim().orEmpty()

    fun setApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            securePrefs.edit().remove(KEY_API_KEY).apply()
        } else {
            securePrefs.edit().putString(KEY_API_KEY, cleaned).apply()
        }
        refresh()
    }

    fun getVoiceName(): String =
        uiPrefs.getString(KEY_VOICE, JarvisConstants.DEFAULT_VOICE) ?: JarvisConstants.DEFAULT_VOICE

    fun setVoiceName(name: String) {
        val valid = JarvisConstants.isValidVoice(name)?.name ?: return
        uiPrefs.edit().putString(KEY_VOICE, valid).apply()
        refresh()
    }

    fun isWakeWordEnabled(): Boolean = uiPrefs.getBoolean(KEY_WAKE_WORD, true)

    fun setWakeWordEnabled(enabled: Boolean) {
        uiPrefs.edit().putBoolean(KEY_WAKE_WORD, enabled).apply()
        refresh()
    }

    fun isDarkTheme(): Boolean = uiPrefs.getBoolean(KEY_DARK_THEME, true)

    fun setDarkTheme(isDark: Boolean) {
        uiPrefs.edit().putBoolean(KEY_DARK_THEME, isDark).apply()
        refresh()
    }

    fun hasShownBatteryPrompt(): Boolean = uiPrefs.getBoolean(KEY_BATTERY_PROMPT_SHOWN, false)

    fun markBatteryPromptShown() {
        uiPrefs.edit().putBoolean(KEY_BATTERY_PROMPT_SHOWN, true).apply()
        refresh()
    }

    fun refresh() {
        _state.value = readState()
    }

    private fun readState(): JarvisSettingsState {
        val key = getApiKey()
        val masked = when {
            key.isEmpty() -> "not set"
            key.length <= 4 -> "........$key"
            else -> "........${key.takeLast(4)}"
        }
        return JarvisSettingsState(
            hasApiKey = key.isNotEmpty(),
            maskedApiKey = masked,
            voiceName = getVoiceName(),
            wakeWordEnabled = isWakeWordEnabled(),
            isDarkTheme = isDarkTheme(),
            batteryPromptShown = hasShownBatteryPrompt()
        )
    }

    companion object {
        private const val SECURE_PREFS_NAME = "jarvis_secure_prefs"
        private const val UI_PREFS_NAME = "jarvis_ui_prefs"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_VOICE = "selected_voice"
        private const val KEY_WAKE_WORD = "wake_word_enabled"
        private const val KEY_DARK_THEME = "dark_theme_enabled"
        private const val KEY_BATTERY_PROMPT_SHOWN = "battery_prompt_shown"
    }
}
