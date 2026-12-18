package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.aegisDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "aegis_voice_preferences"
)

data class AegisSettings(
    val isPrivacyLockdown: Boolean = false,
    val isBiometricLockEnabled: Boolean = false,
    val dataRetentionDays: Int = 30,
    val saveConversationHistory: Boolean = true,
    val tempDownloadExpiresAtMs: Long = 0L,
    val ttsSpeechRate: Float = 1.0f,
    val ttsPitch: Float = 1.0f,
    val selectedTtsVoiceName: String = "",
    val autoSpeakResponses: Boolean = true,
    val preferredNavigationPackage: String = "com.google.android.apps.maps",
    val drivingVolumePercent: Int = 75,
    val hasCompletedOnboarding: Boolean = false,
    val selectedModelId: String = "",
    val activeSessionId: String = "default"
) {
    fun isTempDownloadActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        tempDownloadExpiresAtMs > nowMs
}

class AegisPreferences(private val context: Context) {
    private object Keys {
        val PRIVACY_LOCKDOWN = booleanPreferencesKey("privacy_lockdown")
        val BIOMETRIC_LOCK = booleanPreferencesKey("biometric_lock")
        val DATA_RETENTION_DAYS = intPreferencesKey("data_retention_days")
        val SAVE_HISTORY = booleanPreferencesKey("save_conversation_history")
        val TEMP_DOWNLOAD_EXPIRES = longPreferencesKey("temp_download_expires_ms")
        val TTS_RATE = floatPreferencesKey("tts_speech_rate")
        val TTS_PITCH = floatPreferencesKey("tts_pitch")
        val TTS_VOICE = stringPreferencesKey("tts_voice_name")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak_responses")
        val NAV_PACKAGE = stringPreferencesKey("preferred_nav_package")
        val DRIVING_VOLUME = intPreferencesKey("driving_volume_percent")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_completed")
        val SELECTED_MODEL_ID = stringPreferencesKey("selected_model_id")
        val ACTIVE_SESSION_ID = stringPreferencesKey("active_session_id")
    }

    val settingsFlow: Flow<AegisSettings> = context.aegisDataStore.data.map { prefs ->
        AegisSettings(
            isPrivacyLockdown = prefs[Keys.PRIVACY_LOCKDOWN] ?: false,
            isBiometricLockEnabled = prefs[Keys.BIOMETRIC_LOCK] ?: false,
            dataRetentionDays = prefs[Keys.DATA_RETENTION_DAYS] ?: 30,
            saveConversationHistory = prefs[Keys.SAVE_HISTORY] ?: true,
            tempDownloadExpiresAtMs = prefs[Keys.TEMP_DOWNLOAD_EXPIRES] ?: 0L,
            ttsSpeechRate = prefs[Keys.TTS_RATE] ?: 1.0f,
            ttsPitch = prefs[Keys.TTS_PITCH] ?: 1.0f,
            selectedTtsVoiceName = prefs[Keys.TTS_VOICE] ?: "",
            autoSpeakResponses = prefs[Keys.AUTO_SPEAK] ?: true,
            preferredNavigationPackage = prefs[Keys.NAV_PACKAGE] ?: "com.google.android.apps.maps",
            drivingVolumePercent = prefs[Keys.DRIVING_VOLUME] ?: 75,
            hasCompletedOnboarding = prefs[Keys.ONBOARDING_DONE] ?: false,
            selectedModelId = prefs[Keys.SELECTED_MODEL_ID] ?: "",
            activeSessionId = prefs[Keys.ACTIVE_SESSION_ID] ?: "default"
        )
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.aegisDataStore.edit { it[Keys.ONBOARDING_DONE] = completed }
    }

    suspend fun setPrivacyLockdown(enabled: Boolean) {
        context.aegisDataStore.edit { it[Keys.PRIVACY_LOCKDOWN] = enabled }
    }

    suspend fun setBiometricLockEnabled(enabled: Boolean) {
        context.aegisDataStore.edit { it[Keys.BIOMETRIC_LOCK] = enabled }
    }

    suspend fun setDataRetentionDays(days: Int) {
        context.aegisDataStore.edit { it[Keys.DATA_RETENTION_DAYS] = days }
    }

    suspend fun setSaveConversationHistory(enabled: Boolean) {
        context.aegisDataStore.edit { it[Keys.SAVE_HISTORY] = enabled }
    }

    suspend fun setTempDownloadExpiresAt(expiresAtMs: Long) {
        context.aegisDataStore.edit { it[Keys.TEMP_DOWNLOAD_EXPIRES] = expiresAtMs }
    }

    suspend fun setTtsSpeechRate(rate: Float) {
        context.aegisDataStore.edit { it[Keys.TTS_RATE] = rate.coerceIn(0.6f, 1.6f) }
    }

    suspend fun setTtsPitch(pitch: Float) {
        context.aegisDataStore.edit { it[Keys.TTS_PITCH] = pitch.coerceIn(0.7f, 1.4f) }
    }

    suspend fun setSelectedTtsVoiceName(voiceName: String) {
        context.aegisDataStore.edit { it[Keys.TTS_VOICE] = voiceName }
    }

    suspend fun setAutoSpeakResponses(enabled: Boolean) {
        context.aegisDataStore.edit { it[Keys.AUTO_SPEAK] = enabled }
    }

    suspend fun setPreferredNavigationPackage(pkg: String) {
        context.aegisDataStore.edit { it[Keys.NAV_PACKAGE] = pkg }
    }

    suspend fun setSelectedModelId(modelId: String) {
        context.aegisDataStore.edit { it[Keys.SELECTED_MODEL_ID] = modelId }
    }

    suspend fun setActiveSessionId(sessionId: String) {
        context.aegisDataStore.edit { it[Keys.ACTIVE_SESSION_ID] = sessionId }
    }

    suspend fun resetAllPreferences() {
        context.aegisDataStore.edit { it.clear() }
    }
}
