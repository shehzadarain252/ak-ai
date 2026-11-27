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
        }
    }

    fun isReady(): Boolean = ready

    /**
     * Sets the spoken language. Returns true when the language is
     * supported on this device, false otherwise (caller must say so).
     */
    fun setLanguage(tag: String): Boolean {
        if (!ready) {
            pendingLanguageTag = tag
            return true
        }
        val locale = Locale.forLanguageTag(tag)
        val result = tts?.setLanguage(locale) ?: TextToSpeech.LANG_NOT_SUPPORTED
        return result != TextToSpeech.LANG_MISSING_DATA &&
            result != TextToSpeech.LANG_NOT_SUPPORTED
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
        if (!ready || text.isBlank()) return
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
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
