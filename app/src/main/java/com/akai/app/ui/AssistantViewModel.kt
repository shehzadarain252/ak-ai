package com.akai.app.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.akai.app.data.AssistantState
import com.akai.app.data.BackendRepository
import com.akai.app.data.ChatMessage
import com.akai.app.data.ChatStore
import com.akai.app.data.PendingAction
import com.akai.app.data.Reminder
import com.akai.app.data.ReminderStore
import com.akai.app.data.SettingsStore
import com.akai.app.data.WeatherRepository
import com.akai.app.engine.CommandEngine
import com.akai.app.engine.EngineOutcome
import com.akai.app.voice.SpeechManager
import com.akai.app.voice.TtsManager
import com.akai.app.voice.WakeWordService
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/** Events the ViewModel cannot perform itself (permission dialogs, etc.). */
sealed interface UiEvent {
    data class RequestPermission(val permission: String) : UiEvent
    data class RequestPermissions(val permissions: List<String>) : UiEvent
}

data class AssistantUiState(
    val state: AssistantState = AssistantState.IDLE,
    val messages: List<ChatMessage> = emptyList(),
    val transcript: String = "",
    val rmsDb: Float = 0f,
    val pending: PendingAction? = null,
    val pendingPrompt: String? = null,
    val error: String? = null,
    val language: String = "auto",
    val ttsVoice: String = "",
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val continuous: Boolean = false,
    val wakeWord: Boolean = false,
    val rememberContext: Boolean = false,
    val backendUrl: String = "",
    val confirmCalls: Boolean = true,
    val confirmSms: Boolean = true,
    val backendStatus: String? = null,
    val availableVoices: List<String> = emptyList()
)

/**
 * The assistant's brain: owns the state machine (IDLE → LISTENING →
 * PROCESSING → SPEAKING), wires SpeechRecognizer → CommandEngine →
 * TextToSpeech, handles confirmations, permission retries, the
 * optional Gemini backend, and chat persistence.
 */
class AssistantViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext
    private val settings = SettingsStore(context)
    private val weatherRepository = WeatherRepository()
    private val backendRepository = BackendRepository()
    private val reminderStore = ReminderStore(context)
    private val chatStore = ChatStore(context)
    private val engine = CommandEngine(context, settings, weatherRepository, reminderStore)
    private val speechManager = SpeechManager(context)
    private val ttsManager = TtsManager(context)

    private val _uiState = MutableStateFlow(AssistantUiState())
    val uiState: StateFlow<AssistantUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<UiEvent>()
    val events = _events.asSharedFlow()

    val reminders: StateFlow<List<Reminder>> = reminderStore.reminders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Retried after a permission is granted (engine RequestPermission). */
    private var retryCommand: String? = null
    private var retryPending: PendingAction? = null

    /** The permission most recently asked for via the single launcher. */
    private var lastRequestedPermission: String? = null

    /** True when the user tapped the mic and is waiting on a grant. */
    private var resumeListeningAfterGrant = false

    /** True when the user enabled the wake word and is waiting on a grant. */
    private var startWakeWordAfterGrant = false

    /** The recognizer was stopped by the user — ignore the error callback. */
    private var userStoppedListening = false

    /** The last turn came from voice (drives continuous mode). */
    private var lastInputWasVoice = false

    init {
        speechManager.listener = object : SpeechManager.Listener {
            override fun onReady() {
                _uiState.update { it.copy(state = AssistantState.LISTENING, error = null) }
            }

            override fun onPartial(text: String) {
                _uiState.update { it.copy(transcript = text) }
            }

            override fun onFinal(text: String) {
                _uiState.update { it.copy(transcript = "") }
                processInput(text, fromVoice = true)
            }

            override fun onRmsChanged(rmsDb: Float) {
                _uiState.update { it.copy(rmsDb = rmsDb) }
            }

            override fun onError(message: String) {
                if (userStoppedListening) {
                    userStoppedListening = false
                    return
                }
                _uiState.update { it.copy(state = AssistantState.IDLE, transcript = "") }
                val text = translateSpeechError(message)
                addAssistantMessage(text)
                speak(text)
            }
        }
        ttsManager.onSpeechStart = {
            _uiState.update { it.copy(state = AssistantState.SPEAKING) }
        }
        ttsManager.onSpeechDone = {
            _uiState.update { it.copy(state = AssistantState.IDLE) }
            // Continuous conversation: listen again after the reply.
            if (_uiState.value.continuous && lastInputWasVoice) {
                startListening()
            }
        }

        viewModelScope.launch {
            combine(
                settings.language, settings.ttsVoice, settings.speechRate, settings.pitch,
                settings.continuous, settings.wakeWord, settings.rememberContext,
                settings.backendUrl, settings.confirmCalls, settings.confirmSms
            ) { values ->
                AssistantUiState(
                    language = values[0] as String,
                    ttsVoice = values[1] as String,
                    speechRate = values[2] as Float,
                    pitch = values[3] as Float,
                    continuous = values[4] as Boolean,
                    wakeWord = values[5] as Boolean,
                    rememberContext = values[6] as Boolean,
                    backendUrl = values[7] as String,
                    confirmCalls = values[8] as Boolean,
                    confirmSms = values[9] as Boolean
                )
            }.collect { partial ->
                val current = _uiState.value
                _uiState.value = current.copy(
                    language = partial.language,
                    ttsVoice = partial.ttsVoice,
                    speechRate = partial.speechRate,
                    pitch = partial.pitch,
                    continuous = partial.continuous,
                    wakeWord = partial.wakeWord,
                    rememberContext = partial.rememberContext,
                    backendUrl = partial.backendUrl,
                    confirmCalls = partial.confirmCalls,
                    confirmSms = partial.confirmSms
                )
                applyTtsSettings()
            }
        }

        viewModelScope.launch {
            val remember = settings.rememberContext.first()
            val loaded = if (remember) chatStore.load() else emptyList()
            val greeting = if (loaded.isEmpty()) {
                listOf(
                    ChatMessage(
                        role = "assistant",
                        text = "Hi, I'm AK AI. Tap the microphone and speak, or type a command below. " +
                            "Try “open YouTube”, “what time is it”, or “weather in Lahore”."
                    )
                )
            } else {
                loaded
            }
            _uiState.update { it.copy(messages = greeting) }
            refreshVoices()
        }
    }

    // ------------------------------------------------------------------
    // Listening
    // ------------------------------------------------------------------

    fun toggleListening() {
        if (_uiState.value.state == AssistantState.LISTENING) {
            stopListening()
        } else {
            startListening()
        }
    }

    fun startListening() {
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
            resumeListeningAfterGrant = true
            emitEvent(UiEvent.RequestPermission(Manifest.permission.RECORD_AUDIO))
            return
        }
        if (!speechManager.isAvailable()) {
            val message = "Speech recognition is not available on this device."
            addAssistantMessage(message)
            speak(message)
            return
        }
        userStoppedListening = false
        lastInputWasVoice = true
        _uiState.update { it.copy(error = null, transcript = "") }
        speechManager.startListening(resolveLanguage(_uiState.value.language))
    }

    fun stopListening() {
        userStoppedListening = true
        speechManager.stopListening()
        ttsManager.stop()
        _uiState.update { it.copy(state = AssistantState.IDLE, transcript = "") }
    }

    /** "auto" = device locale first, US English fallback (see SpeechManager). */
    private fun resolveLanguage(tag: String): String {
        if (tag != "auto") return tag
        val deviceTag = Locale.getDefault().toLanguageTag()
        return if (deviceTag.isNotBlank()) deviceTag else "en-US"
    }

    // ------------------------------------------------------------------
    // Command pipeline (voice and typed text share this)
    // ------------------------------------------------------------------

    /** Typed commands go through the exact same pipeline as voice. */
    fun processTextCommand(text: String) {
        lastInputWasVoice = false
        processInput(text, fromVoice = false)
    }

    private fun processInput(text: String, fromVoice: Boolean) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        lastInputWasVoice = fromVoice
        addUserMessage(clean)
        _uiState.update { it.copy(state = AssistantState.PROCESSING) }
        viewModelScope.launch {
            val pending = _uiState.value.pending
            val outcome = engine.handle(clean, pending)
            applyOutcome(outcome)
        }
    }

    private suspend fun applyOutcome(outcome: EngineOutcome) {
        when (outcome) {
            is EngineOutcome.Reply -> {
                clearPending()
                addAssistantMessage(outcome.text)
                speak(outcome.text)
            }
            is EngineOutcome.Confirm -> {
                _uiState.update { it.copy(pending = outcome.pending, pendingPrompt = outcome.prompt) }
                addAssistantMessage(outcome.prompt)
                speak(outcome.prompt)
            }
            is EngineOutcome.AskAi -> {
                clearPending()
                answerWithAi(outcome.question)
            }
            is EngineOutcome.RequestPermission -> {
                retryCommand = outcome.retryCommand
                retryPending = outcome.retryPending
                emitEvent(UiEvent.RequestPermission(outcome.permission))
                addAssistantMessage(outcome.rationale)
                speak(outcome.rationale)
            }
        }
    }

    private suspend fun answerWithAi(question: String) {
        val backendUrl = _uiState.value.backendUrl
        if (backendUrl.isBlank()) {
            val message = if (isUrduLanguage()) {
                "Maine abhi AI backend set nahi kiya, is liye is sawal ka jawab nahi de sakta. " +
                    "Main phir bhi apps khol sakta hoon, call kar sakta hoon, alarm laga sakta hoon aur mausam bata sakta hoon — " +
                    "poori AI chat ke liye Settings mein backend URL daalo."
            } else {
                "I don't have an AI backend set up, so I can't answer that yet. " +
                    "I can still open apps, call people, set alarms, and check the weather — " +
                    "or add a backend URL in Settings for full AI chat."
            }
            addAssistantMessage(message)
            speak(message)
            return
        }
        val result = backendRepository.ask(backendUrl, question, _uiState.value.messages)
        result.fold(
            onSuccess = { answer ->
                addAssistantMessage(answer)
                speak(answer)
            },
            onFailure = { error ->
                val message = if (isUrduLanguage()) {
                    "AI backend tak nahi pahunch saka: ${error.message ?: "pata nahi kyun"}. " +
                        "Settings mein backend URL aur internet connection check karo."
                } else {
                    "I couldn't reach the AI backend: ${error.message ?: "unknown error"}. " +
                        "Check the backend URL in Settings and your internet connection."
                }
                addAssistantMessage(message)
                speak(message)
            }
        )
    }

    // ------------------------------------------------------------------
    // Confirmations
    // ------------------------------------------------------------------

    fun confirmPending() {
        val pending = _uiState.value.pending ?: return
        clearPending()
        viewModelScope.launch {
            applyOutcome(engine.executePending(pending))
        }
    }

    fun cancelPending() {
        if (_uiState.value.pending == null) return
        clearPending()
        val message = "Okay, cancelled."
        addAssistantMessage(message)
        speak(message)
    }

    private fun clearPending() {
        _uiState.update { it.copy(pending = null, pendingPrompt = null) }
    }

    // ------------------------------------------------------------------
    // Speech output
    // ------------------------------------------------------------------

    private fun speak(text: String) {
        ttsManager.speak(text)
    }

    private fun applyTtsSettings() {
        val state = _uiState.value
        val tag = resolveLanguage(state.language)
        val ok = ttsManager.setLanguage(tag)
        ttsManager.setSpeechRate(state.speechRate)
        ttsManager.setPitch(state.pitch)
        if (state.ttsVoice.isNotBlank()) ttsManager.setVoice(state.ttsVoice)
        refreshVoices()
        // The phone has no voice data for this language: say so once,
        // in the user's language, instead of going silent.
        if (!ok && languageWarningTag != tag) {
            languageWarningTag = tag
            val langName = when {
                tag.startsWith("ur", ignoreCase = true) -> "Urdu"
                tag.startsWith("hi", ignoreCase = true) -> "Hindi"
                tag.startsWith("ar", ignoreCase = true) -> "Arabic"
                else -> tag
            }
            val message = if (tag.startsWith("ur", ignoreCase = true)) {
                "Is phone par $langName ki awaaz installed nahi hai, is liye main English mein bol raha hoon. " +
                    "$langName awaaz ke liye Google TTS settings mein $langName voice data install karo."
            } else {
                "This phone has no voice data for $langName, so I'm speaking in English. " +
                    "Install $langName voice data in Google TTS settings to hear it."
            }
            addAssistantMessage(message)
            speak(message)
        } else if (ok) {
            languageWarningTag = null
        }
    }

    /** Last language tag we already warned about, so the notice shows once. */
    private var languageWarningTag: String? = null

    /** True when the user speaks Urdu (setting or device locale). */
    private fun isUrduLanguage(): Boolean {
        val tag = _uiState.value.language
        return tag.startsWith("ur", ignoreCase = true) ||
            (tag == "auto" && Locale.getDefault().language == "ur")
    }

    /** Speech-recognizer errors, in the user's language. */
    private fun translateSpeechError(message: String): String {
        if (!isUrduLanguage()) return message
        return when (message) {
            "I didn't catch that. Please try again." ->
                "Samajh nahi aaya. Dobara saaf bolo."
            "I didn't hear anything. Tap the microphone and try again." ->
                "Maine kuch nahi suna. Mic par tap karo aur dobara koshish karo."
            "No internet connection for speech recognition. Check your connection and try again." ->
                "Speech ke liye internet nahi hai. Connection check karo aur dobara koshish karo."
            "Microphone permission is missing. Please allow it in Settings." ->
                "Mic ki permission nahi hai. Settings mein allow karo."
            "Speech recognition is not available on this device." ->
                "Is phone par speech recognition nahi hai."
            "Microphone permission is required to listen." ->
                "Sunne ke liye mic ki permission chahiye."
            "Speech recognition stopped unexpectedly." ->
                "Speech recognition achanak band ho gaya."
            "The speech recognizer is busy. Please try again in a moment." ->
                "Recognizer busy hai. Thodi der mein dobara koshish karo."
            "The speech service had an error. Please try again." ->
                "Speech service mein error aaya. Dobara koshish karo."
            "Speech recognition failed. Please try again." ->
                "Speech recognition fail ho gaya. Dobara koshish karo."
            "Microphone error. Please try again." ->
                "Mic mein error hai. Dobara koshish karo."
            else -> message
        }
    }

    private fun refreshVoices() {
        viewModelScope.launch {
            val language = resolveLanguage(_uiState.value.language)
            val names = ttsManager.availableVoices(language).map { it.name }
            _uiState.update { it.copy(availableVoices = names) }
        }
    }

    // ------------------------------------------------------------------
    // Messages & persistence
    // ------------------------------------------------------------------

    private fun addUserMessage(text: String) {
        val updated = _uiState.value.messages + ChatMessage(role = "user", text = text)
        _uiState.update { it.copy(messages = updated) }
        persistIfEnabled(updated)
    }

    private fun addAssistantMessage(text: String) {
        val updated = _uiState.value.messages + ChatMessage(role = "assistant", text = text)
        _uiState.update { it.copy(messages = updated) }
        persistIfEnabled(updated)
    }

    private fun persistIfEnabled(messages: List<ChatMessage>) {
        if (_uiState.value.rememberContext) chatStore.save(messages)
    }

    fun clearHistory() {
        _uiState.update { it.copy(messages = emptyList()) }
        chatStore.clear()
    }

    // ------------------------------------------------------------------
    // Settings actions
    // ------------------------------------------------------------------

    fun setLanguage(tag: String) = viewModelScope.launch {
        settings.setLanguage(tag)
        refreshVoices()
    }

    fun setTtsVoice(name: String) = viewModelScope.launch {
        settings.setTtsVoice(name)
        ttsManager.setVoice(name)
    }

    fun setSpeechRate(rate: Float) = viewModelScope.launch {
        settings.setSpeechRate(rate)
        ttsManager.setSpeechRate(rate)
    }

    fun setPitch(pitch: Float) = viewModelScope.launch {
        settings.setPitch(pitch)
        ttsManager.setPitch(pitch)
    }

    fun setContinuous(enabled: Boolean) = viewModelScope.launch {
        settings.setContinuous(enabled)
    }

    fun setWakeWord(enabled: Boolean) {
        viewModelScope.launch {
            if (!enabled) {
                WakeWordService.stop(context)
                settings.setWakeWord(false)
                return@launch
            }
            val needed = mutableListOf<String>()
            if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
                needed.add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (needed.isNotEmpty()) {
                startWakeWordAfterGrant = true
                emitEvent(UiEvent.RequestPermissions(needed))
                return@launch
            }
            WakeWordService.start(context)
            settings.setWakeWord(true)
        }
    }

    fun setRememberContext(enabled: Boolean) = viewModelScope.launch {
        settings.setRememberContext(enabled)
        if (!enabled) chatStore.clear() else chatStore.save(_uiState.value.messages)
    }

    fun setBackendUrl(url: String) = viewModelScope.launch {
        settings.setBackendUrl(url)
        _uiState.update { it.copy(backendStatus = "Backend URL saved.") }
    }

    fun testBackend() = viewModelScope.launch {
        val url = _uiState.value.backendUrl
        if (url.isBlank()) {
            _uiState.update { it.copy(backendStatus = "Enter a backend URL first.") }
            return@launch
        }
        _uiState.update { it.copy(backendStatus = "Testing…") }
        val result = backendRepository.test(url)
        result.fold(
            onSuccess = { health ->
                _uiState.update {
                    it.copy(
                        backendStatus = if (health.aiConfigured == true) {
                            "Backend reachable, Gemini AI is configured."
                        } else {
                            "Backend reachable, but Gemini is NOT configured on it (no API key)."
                        }
                    )
                }
            },
            onFailure = { error ->
                _uiState.update {
                    it.copy(backendStatus = "Backend unreachable: ${error.message ?: "unknown error"}")
                }
            }
        )
    }

    fun setConfirmCalls(enabled: Boolean) = viewModelScope.launch {
        settings.setConfirmCalls(enabled)
    }

    fun setConfirmSms(enabled: Boolean) = viewModelScope.launch {
        settings.setConfirmSms(enabled)
    }

    fun deleteReminder(id: Long) = viewModelScope.launch {
        reminderStore.remove(id)
    }

    // ------------------------------------------------------------------
    // Permissions
    // ------------------------------------------------------------------

    fun requestPermission(permission: String) {
        emitEvent(UiEvent.RequestPermission(permission))
    }

    /** Single-permission launcher callback (see MainActivity). */
    fun onLastPermissionResult(granted: Boolean) {
        val permission = lastRequestedPermission ?: return
        lastRequestedPermission = null
        if (granted) onPermissionGranted(permission) else onPermissionDenied(permission)
    }

    fun onPermissionGranted(permission: String) {
        when {
            resumeListeningAfterGrant && permission == Manifest.permission.RECORD_AUDIO -> {
                resumeListeningAfterGrant = false
                startListening()
            }
            startWakeWordAfterGrant -> {
                val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    needed.add(Manifest.permission.POST_NOTIFICATIONS)
                }
                val stillMissing = needed.any { !hasPermission(it) }
                if (!stillMissing) {
                    startWakeWordAfterGrant = false
                    WakeWordService.start(context)
                    viewModelScope.launch { settings.setWakeWord(true) }
                }
            }
            retryPending != null -> {
                val pending = retryPending
                retryPending = null
                retryCommand = null
                viewModelScope.launch {
                    if (pending != null) applyOutcome(engine.executePending(pending))
                }
            }
            retryCommand != null -> {
                val command = retryCommand
                retryCommand = null
                retryPending = null
                if (command != null) processInput(command, fromVoice = lastInputWasVoice)
            }
        }
    }

    fun onPermissionDenied(permission: String) {
        resumeListeningAfterGrant = false
        startWakeWordAfterGrant = false
        retryCommand = null
        retryPending = null
        val message = when (permission) {
            Manifest.permission.RECORD_AUDIO ->
                "Microphone permission was denied, so I can't listen. You can allow it from the Permissions screen."
            Manifest.permission.READ_CONTACTS ->
                "Contacts permission was denied, so I can't find people by name."
            Manifest.permission.CALL_PHONE ->
                "Phone permission was denied, so I can't place the call."
            Manifest.permission.SEND_SMS ->
                "SMS permission was denied, so I can't send the message."
            else -> "Permission was denied."
        }
        addAssistantMessage(message)
        speak(message)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun emitEvent(event: UiEvent) {
        if (event is UiEvent.RequestPermission) {
            lastRequestedPermission = event.permission
        }
        viewModelScope.launch { _events.emit(event) }
    }

    override fun onCleared() {
        speechManager.stopListening()
        ttsManager.shutdown()
        super.onCleared()
    }
}
