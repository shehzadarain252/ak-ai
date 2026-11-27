package com.akai.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "ak_ai_settings")

/**
 * All user settings, stored locally with DataStore. Nothing leaves the
 * device except the optional backend URL the user types in themselves.
 */
class SettingsStore(private val context: Context) {

    companion object {
        val LANGUAGE = stringPreferencesKey("language")           // "auto" or a BCP-47 tag
        val TTS_VOICE = stringPreferencesKey("tts_voice")         // voice name, "" = default
        val SPEECH_RATE = floatPreferencesKey("speech_rate")       // 0.5 .. 2.0
        val PITCH = floatPreferencesKey("pitch")                   // 0.5 .. 2.0
        val CONTINUOUS = booleanPreferencesKey("continuous")       // keep listening after each reply
        val WAKE_WORD = booleanPreferencesKey("wake_word")         // "Hey AK" listener
        val REMEMBER_CONTEXT = booleanPreferencesKey("remember_context")
        val BACKEND_URL = stringPreferencesKey("backend_url")      // "" = offline engine only
        val CONFIRM_CALLS = booleanPreferencesKey("confirm_calls")
        val CONFIRM_SMS = booleanPreferencesKey("confirm_sms")
        val LAST_CITY = stringPreferencesKey("last_city")

        /** Languages offered in the picker. "auto" = device locale first. */
        val SUPPORTED_LANGUAGES = listOf(
            "auto" to "Auto-detect (device language)",
            "en-US" to "English (US)",
            "en-GB" to "English (UK)",
            "ur-PK" to "Urdu (Pakistan)",
            "hi-IN" to "Hindi (India)",
            "ar-SA" to "Arabic (Saudi Arabia)",
            "es-ES" to "Spanish (Spain)",
            "fr-FR" to "French (France)",
            "de-DE" to "German (Germany)",
            "tr-TR" to "Turkish (Türkiye)",
            "fa-IR" to "Persian (Iran)",
            "bn-IN" to "Bengali (India)",
            "pa-IN" to "Punjabi (India)"
        )
    }

    val language: Flow<String> = context.dataStore.data.map { it[LANGUAGE] ?: "auto" }
    val ttsVoice: Flow<String> = context.dataStore.data.map { it[TTS_VOICE] ?: "" }
    val speechRate: Flow<Float> = context.dataStore.data.map { it[SPEECH_RATE] ?: 1.0f }
    val pitch: Flow<Float> = context.dataStore.data.map { it[PITCH] ?: 1.0f }
    val continuous: Flow<Boolean> = context.dataStore.data.map { it[CONTINUOUS] ?: false }
    val wakeWord: Flow<Boolean> = context.dataStore.data.map { it[WAKE_WORD] ?: false }
    val rememberContext: Flow<Boolean> = context.dataStore.data.map { it[REMEMBER_CONTEXT] ?: false }
    val backendUrl: Flow<String> = context.dataStore.data.map { it[BACKEND_URL] ?: "" }
    val confirmCalls: Flow<Boolean> = context.dataStore.data.map { it[CONFIRM_CALLS] ?: true }
    val confirmSms: Flow<Boolean> = context.dataStore.data.map { it[CONFIRM_SMS] ?: true }
    val lastCity: Flow<String> = context.dataStore.data.map { it[LAST_CITY] ?: "" }

    suspend fun setLanguage(tag: String) = set(LANGUAGE, tag)
    suspend fun setTtsVoice(name: String) = set(TTS_VOICE, name)
    suspend fun setSpeechRate(rate: Float) = set(SPEECH_RATE, rate.coerceIn(0.5f, 2.0f))
    suspend fun setPitch(pitch: Float) = set(PITCH, pitch.coerceIn(0.5f, 2.0f))
    suspend fun setContinuous(enabled: Boolean) = set(CONTINUOUS, enabled)
    suspend fun setWakeWord(enabled: Boolean) = set(WAKE_WORD, enabled)
    suspend fun setRememberContext(enabled: Boolean) = set(REMEMBER_CONTEXT, enabled)
    suspend fun setBackendUrl(url: String) = set(BACKEND_URL, url.trim())
    suspend fun setConfirmCalls(enabled: Boolean) = set(CONFIRM_CALLS, enabled)
    suspend fun setConfirmSms(enabled: Boolean) = set(CONFIRM_SMS, enabled)
    suspend fun setLastCity(city: String) = set(LAST_CITY, city.trim())

    private suspend fun <T> set(key: Preferences.Key<T>, value: T) {
        context.dataStore.edit { it[key] = value }
    }
}
