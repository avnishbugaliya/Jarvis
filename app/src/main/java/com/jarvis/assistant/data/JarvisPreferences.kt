package com.jarvis.assistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.JsonObject
import com.google.gson.JsonParser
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
    val userName: String = "",
    val seriousTitle: String = "",
    val namePromptShown: Boolean = false,
    val voiceName: String = JarvisConstants.DEFAULT_VOICE,
    val wakeWordEnabled: Boolean = true,
    val isDarkTheme: Boolean = true,
    val batteryPromptShown: Boolean = false,
    val voiceAuthEnabled: Boolean = false,
    val voiceEnrolledCount: Int = 0,
    val voiceAuthSensitivity: Float = com.jarvis.assistant.wake.SpeakerVerifier.DEFAULT_SENSITIVITY,
    val hasFallbackPin: Boolean = false,
    val focusModeEnabled: Boolean = false
)

object JarvisConstants {
    const val GEMINI_LIVE_MODEL = "models/gemini-3.1-flash-live-preview"
    const val DEFAULT_VOICE = "Kore"
    val WAKE_PHRASES = listOf("hey jarvis", "ok jarvis", "jarvis")
    const val REQUIRED_VOICE_SAMPLES = 4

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

    fun getUserName(): String = uiPrefs.getString(KEY_USER_NAME, "")?.trim().orEmpty()

    fun setUserName(name: String) {
        val clean = name.trim()
        uiPrefs.edit()
            .putString(KEY_USER_NAME, clean)
            .putBoolean(KEY_NAME_PROMPT_SHOWN, true)
            .apply()
        refresh()
    }

    fun getSeriousTitle(): String = uiPrefs.getString(KEY_SERIOUS_TITLE, "")?.trim().orEmpty()

    fun setSeriousTitle(title: String) {
        uiPrefs.edit().putString(KEY_SERIOUS_TITLE, title.trim()).apply()
        refresh()
    }

    fun hasShownNamePrompt(): Boolean = uiPrefs.getBoolean(KEY_NAME_PROMPT_SHOWN, false)

    fun markNamePromptShown() {
        uiPrefs.edit().putBoolean(KEY_NAME_PROMPT_SHOWN, true).apply()
        refresh()
    }

    fun isVoiceAuthEnabled(): Boolean = uiPrefs.getBoolean(KEY_VOICE_AUTH_ENABLED, false)

    fun setVoiceAuthEnabled(enabled: Boolean) {
        uiPrefs.edit().putBoolean(KEY_VOICE_AUTH_ENABLED, enabled).apply()
        refresh()
    }

    fun getVoiceAuthSensitivity(): Float = uiPrefs.getFloat(
        KEY_VOICE_AUTH_SENSITIVITY,
        com.jarvis.assistant.wake.SpeakerVerifier.DEFAULT_SENSITIVITY
    ).coerceIn(0f, 1f)

    fun setVoiceAuthSensitivity(sensitivity: Float) {
        uiPrefs.edit().putFloat(KEY_VOICE_AUTH_SENSITIVITY, sensitivity.coerceIn(0f, 1f)).apply()
        refresh()
    }

    fun saveVoiceProfile(profile: com.jarvis.assistant.wake.EnrolledVoiceProfile) {
        val obj = JsonObject().apply {
            add("mean", com.google.gson.JsonArray().apply { profile.meanVec.forEach { add(it) } })
            add("std", com.google.gson.JsonArray().apply { profile.stdVec.forEach { add(it) } })
            add("samples", com.google.gson.JsonArray().apply {
                profile.samples.forEach { sample ->
                    add(com.google.gson.JsonArray().apply { sample.forEach { add(it) } })
                }
            })
            addProperty("medianPitchHz", profile.medianPitchHz)
            addProperty("pitchStdHz", profile.pitchStdHz)
            addProperty("anchorCount", profile.anchorCount)
        }
        securePrefs.edit()
            .putString(KEY_VOICEPRINT_PROFILE, obj.toString())
            .putInt(KEY_VOICE_SAMPLE_COUNT, profile.samples.size)
            .apply()
        refresh()
    }

    fun getVoiceProfile(): com.jarvis.assistant.wake.EnrolledVoiceProfile? {
        val raw = securePrefs.getString(KEY_VOICEPRINT_PROFILE, null) ?: return null
        return runCatching {
            val obj = JsonParser.parseString(raw).asJsonObject
            val mean = obj.getAsJsonArray("mean").map { it.asFloat }.toFloatArray()
            val std = obj.getAsJsonArray("std").map { it.asFloat }.toFloatArray()
            val samples = obj.getAsJsonArray("samples").map { arr ->
                arr.asJsonArray.map { it.asFloat }.toFloatArray()
            }
            val medPitch = obj.get("medianPitchHz")?.asFloat ?: 0f
            val pitchStd = obj.get("pitchStdHz")?.asFloat ?: 18f
            val anchorCount = obj.get("anchorCount")?.asInt ?: samples.size
            if (mean.isEmpty() || std.size != mean.size || samples.isEmpty()) null
            else com.jarvis.assistant.wake.EnrolledVoiceProfile(
                meanVec = mean,
                stdVec = std,
                samples = samples,
                medianPitchHz = medPitch,
                pitchStdHz = pitchStd,
                anchorCount = anchorCount.coerceIn(1, samples.size)
            )
        }.getOrNull()
    }

    fun getVoiceSampleCount(): Int =
        if (getVoiceProfile() != null) securePrefs.getInt(KEY_VOICE_SAMPLE_COUNT, 0) else 0

    fun clearVoiceprint() {
        securePrefs.edit()
            .remove(KEY_VOICEPRINT_PROFILE)
            .remove(KEY_VOICEPRINT_VECTOR_LEGACY)
            .remove(KEY_VOICE_SAMPLE_COUNT)
            .apply()
        uiPrefs.edit().putBoolean(KEY_VOICE_AUTH_ENABLED, false).apply()
        refresh()
    }

    fun setFallbackPin(pin: String): Boolean {
        val clean = pin.trim()
        if (clean.length != 4 || !clean.all { it.isDigit() }) return false
        val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val hash = hashPin(salt, clean)
        securePrefs.edit()
            .putString(KEY_FALLBACK_PIN_SALT, android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
            .putString(KEY_FALLBACK_PIN_HASH, android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP))
            .apply()
        refresh()
        return true
    }

    fun hasFallbackPin(): Boolean =
        !securePrefs.getString(KEY_FALLBACK_PIN_HASH, null).isNullOrBlank()

    fun verifyFallbackPin(pin: String): Boolean {
        val clean = pin.trim()
        if (clean.length != 4 || !clean.all { it.isDigit() }) return false
        val saltB64 = securePrefs.getString(KEY_FALLBACK_PIN_SALT, null) ?: return false
        val hashB64 = securePrefs.getString(KEY_FALLBACK_PIN_HASH, null) ?: return false
        val salt = runCatching { android.util.Base64.decode(saltB64, android.util.Base64.NO_WRAP) }.getOrNull() ?: return false
        val expected = runCatching { android.util.Base64.decode(hashB64, android.util.Base64.NO_WRAP) }.getOrNull() ?: return false
        val candidate = hashPin(salt, clean)
        return java.security.MessageDigest.isEqual(expected, candidate)
    }

    fun isFocusModeEnabled(): Boolean = uiPrefs.getBoolean(KEY_FOCUS_MODE_ENABLED, false)

    fun setFocusModeEnabled(enabled: Boolean) {
        uiPrefs.edit().putBoolean(KEY_FOCUS_MODE_ENABLED, enabled).apply()
        refresh()
    }

    private fun hashPin(salt: ByteArray, pin: String): ByteArray {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        digest.update(pin.toByteArray(Charsets.UTF_8))
        return digest.digest()
    }

    fun getAppAliases(): Map<String, String> {
        val raw = uiPrefs.getString(KEY_APP_ALIASES, null) ?: return emptyMap()
        val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (entry in obj.entrySet()) {
            val k = entry.key.trim().lowercase()
            val v = runCatching { entry.value.asString.trim() }.getOrNull().orEmpty()
            if (k.isNotEmpty() && v.isNotEmpty()) {
                result[k] = v
            }
        }
        return result
    }

    fun setAppAlias(alias: String, targetApp: String) {
        val cleanAlias = alias.trim().lowercase()
        val cleanTarget = targetApp.trim()
        if (cleanAlias.isEmpty() || cleanTarget.isEmpty()) return
        val updated = LinkedHashMap(getAppAliases())
        updated[cleanAlias] = cleanTarget
        saveAliases(updated)
    }

    fun removeAppAlias(alias: String): Boolean {
        val cleanAlias = alias.trim().lowercase()
        if (cleanAlias.isEmpty()) return false
        val updated = LinkedHashMap(getAppAliases())
        val removed = updated.remove(cleanAlias) != null
        if (removed) {
            saveAliases(updated)
        }
        return removed
    }

    fun resolveAppAlias(query: String): String? {
        val norm = query.trim().lowercase()
        if (norm.isEmpty()) return null
        return getAppAliases()[norm]
    }

    private fun saveAliases(aliases: Map<String, String>) {
        val obj = JsonObject()
        for ((k, v) in aliases) {
            obj.addProperty(k, v)
        }
        uiPrefs.edit().putString(KEY_APP_ALIASES, obj.toString()).apply()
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
            userName = getUserName(),
            seriousTitle = getSeriousTitle(),
            namePromptShown = hasShownNamePrompt(),
            voiceName = getVoiceName(),
            wakeWordEnabled = isWakeWordEnabled(),
            isDarkTheme = isDarkTheme(),
            batteryPromptShown = hasShownBatteryPrompt(),
            voiceAuthEnabled = isVoiceAuthEnabled(),
            voiceEnrolledCount = getVoiceSampleCount(),
            voiceAuthSensitivity = getVoiceAuthSensitivity(),
            hasFallbackPin = hasFallbackPin(),
            focusModeEnabled = isFocusModeEnabled()
        )
    }

    companion object {
        private const val SECURE_PREFS_NAME = "jarvis_secure_prefs"
        private const val UI_PREFS_NAME = "jarvis_ui_prefs"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_SERIOUS_TITLE = "user_serious_title"
        private const val KEY_NAME_PROMPT_SHOWN = "name_prompt_shown"
        private const val KEY_VOICE = "selected_voice"
        private const val KEY_WAKE_WORD = "wake_word_enabled"
        private const val KEY_DARK_THEME = "dark_theme_enabled"
        private const val KEY_BATTERY_PROMPT_SHOWN = "battery_prompt_shown"
        private const val KEY_APP_ALIASES = "custom_app_aliases"
        private const val KEY_VOICE_AUTH_ENABLED = "voice_auth_enabled"
        private const val KEY_VOICE_AUTH_SENSITIVITY = "voice_auth_sensitivity"
        private const val KEY_VOICEPRINT_VECTOR_LEGACY = "voiceprint_vector"
        private const val KEY_VOICEPRINT_PROFILE = "voiceprint_profile_v2"
        private const val KEY_VOICE_SAMPLE_COUNT = "voice_sample_count"
        private const val KEY_FALLBACK_PIN_SALT = "fallback_pin_salt"
        private const val KEY_FALLBACK_PIN_HASH = "fallback_pin_hash"
        private const val KEY_FOCUS_MODE_ENABLED = "focus_mode_enabled"
    }
}
