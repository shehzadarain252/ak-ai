package com.akai.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import java.util.UUID

/**
 * Thin wrapper around Android's TextToSpeech.
 *
 * The voice the user picks in Settings is stored by name; if that voice
 * is not on the device any more (or the language has no voice), the
 * system default voice for the language is used instead and the caller
 * is told so.
 */
class TtsManager(context: Context) : TextToSpeech.OnInitListener {

    var onSpeechStart: (() -> Unit)? = null
    var onSpeechDone: (() -> Unit)? = null

    private var tts: TextToSpeech? = null
    private var ready = false
    private var pendingLanguageTag: String? = null
    private var pendingSpeak: String? = null
    /** Last language the caller asked for that this phone cannot speak. */
    var unavailableLanguageTag: String? = null
        private set

    init {
        tts = TextToSpeech(context.applicationContext, this)
    }

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (ready) {
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { onSpeechStart?.invoke() }
                override fun onDone(utteranceId: String?) { onSpeechDone?.invoke() }
                override fun onError(utteranceId: String?) { onSpeechDone?.invoke() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?, errorCode: Int) { onSpeechDone?.invoke() }
            })
            pendingLanguageTag?.let { setLanguage(it) }
            pendingLanguageTag = null
            pendingSpeak?.let { text ->
                pendingSpeak = null
                speak(text)
            }
        }
    }

    fun isReady(): Boolean = ready

    /**
     * Sets the spoken language. Returns true when the language is
     * supported on this device, false otherwise — in that case the
     * engine falls back to US English so speech keeps working instead
     * of going silent, and [unavailableLanguageTag] records the tag
     * so the UI can tell the user why.
     */
    fun setLanguage(tag: String): Boolean {
        if (!ready) {
            pendingLanguageTag = tag
            return true
        }
        val locale = Locale.forLanguageTag(tag)
        val result = tts?.setLanguage(locale) ?: TextToSpeech.LANG_NOT_SUPPORTED
        if (result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            // Try the bare language ("en" for "en-PK") before giving up —
            // many phones have generic English but no en-PK voice.
            val bare = tts?.setLanguage(Locale(locale.language))
                ?: TextToSpeech.LANG_NOT_SUPPORTED
            if (bare != TextToSpeech.LANG_MISSING_DATA &&
                bare != TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                unavailableLanguageTag = null
                return true
            }
            unavailableLanguageTag = tag
            // Fall back to a voice this phone definitely has, so the
            // assistant keeps speaking instead of going silent.
            tts?.setLanguage(Locale.US)
            return false
        }
        unavailableLanguageTag = null
        return true
    }

    /** Voices installed on this device for the given language tag. */
    fun availableVoices(languageTag: String): List<Voice> {
        val engine = tts ?: return emptyList()
        val locale = Locale.forLanguageTag(languageTag)
        return engine.voices
            ?.filter { it.locale.language == locale.language }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    /** Select a voice by name. Returns false when the voice is not found. */
    fun setVoice(name: String): Boolean {
        val engine = tts ?: return false
        val voice = engine.voices?.firstOrNull { it.name == name } ?: return false
        engine.voice = voice
        return true
    }

    fun setSpeechRate(rate: Float) {
        tts?.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
    }

    fun setPitch(pitch: Float) {
        tts?.setPitch(pitch.coerceIn(0.5f, 2.0f))
    }

    fun speak(text: String) {
        if (text.isBlank()) return
        if (!ready) {
            // TTS is still starting up — queue the reply instead of
            // dropping it silently; onInit speaks it.
            pendingSpeak = text
            return
        }
        val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
        if (result == TextToSpeech.ERROR) {
            // The current language failed to speak (e.g. missing voice
            // data) — retry once in US English instead of staying silent.
            tts?.setLanguage(Locale.US)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
        }
    }

    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }
}
