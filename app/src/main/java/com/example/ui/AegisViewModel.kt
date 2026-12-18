package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AegisRepository
import com.example.data.crypto.LocalVaultCipher
import com.example.data.db.AegisDatabase
import com.example.data.db.CommandHistoryEntity
import com.example.data.db.CommandSource
import com.example.data.db.ExecutionOutcome
import com.example.data.db.ReminderEntity
import com.example.data.prefs.AegisPreferences
import com.example.data.prefs.AegisSettings
import com.example.engine.ActionExecutionEngine
import com.example.engine.ActionOutcome
import com.example.engine.AssistantAction
import com.example.engine.ContactMatch
import com.example.engine.ConversationContext
import com.example.engine.DeviceSettingTarget
import com.example.engine.ExecutionStatus
import com.example.engine.PermissionRequestKey
import com.example.engine.PermissionSnapshot
import com.example.engine.RealAndroidCapabilityBridge
import com.example.engine.RecoveryOption
import com.example.system.AegisPolicyCache
import com.example.system.DeviceController
import com.example.ui.screens.ChatTurn
import com.example.voice.LocalVoiceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

class AegisViewModel(application: Application) : AndroidViewModel(application) {

    private val database = AegisDatabase.getInstance(application)
    private val preferences = AegisPreferences(application)
    private val cipher = LocalVaultCipher()
    private val repository = AegisRepository(database.aegisDao(), preferences, cipher)

    val deviceController = DeviceController(application)
    private val capabilityBridge = RealAndroidCapabilityBridge(application, deviceController)
    private val voiceEngine = LocalVoiceEngine(application)

    private val actionEngine = ActionExecutionEngine(
        bridge = capabilityBridge,
        onPersistReminder = { title, triggerAtMs ->
            repository.addReminder(title, triggerAtMs)
        },
        isProtectedPackage = { pkg, label ->
            AegisPolicyCache.isProtected(pkg, label)
        }
    )

    private val turnIdGenerator = AtomicLong(1L)
    private var conversationContext = ConversationContext()
    private var activeExecutionJob: Job? = null
    private var pendingRetryCommand: Pair<PermissionRequestKey, String>? = null

    val micAmplitude: StateFlow<Float> = voiceEngine.amplitude

    private val _isSettingsLoaded = MutableStateFlow(false)
    val isSettingsLoaded: StateFlow<Boolean> = _isSettingsLoaded.asStateFlow()

    val settings: StateFlow<AegisSettings> = repository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AegisSettings()
    )

    val reminders: StateFlow<List<ReminderEntity>> = repository.reminders.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private val _turns = MutableStateFlow<List<ChatTurn>>(emptyList())
    val turns: StateFlow<List<ChatTurn>> = _turns.asStateFlow()

    private val _liveStatusText = MutableStateFlow<String?>(null)
    val liveStatusText: StateFlow<String?> = _liveStatusText.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _partialTranscript = MutableStateFlow("")
    val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private val _permissions = MutableStateFlow(capabilityBridge.getPermissions())
    val permissions: StateFlow<PermissionSnapshot> = _permissions.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            repository.ensureDefaultsSeeded()
            val apps = deviceController.discoverLaunchableApps()
            repository.syncInstalledApps(apps.map { it.packageName to it.label })
            refreshPermissions()
        }

        viewModelScope.launch {
            repository.appPolicies.collect { policies ->
                AegisPolicyCache.updatePolicies(policies)
            }
        }

        viewModelScope.launch {
            repository.settings.collect { current ->
                _isSettingsLoaded.value = true
                AegisPolicyCache.setLockdown(current.isPrivacyLockdown)
                voiceEngine.configureSpeech(
                    rate = current.ttsSpeechRate,
                    pitch = current.ttsPitch,
                    voiceName = current.selectedTtsVoiceName
                )
            }
        }
    }

    fun refreshPermissions() {
        _permissions.value = capabilityBridge.getPermissions()
    }

    /**
     * Unified execution entry point for both typed commands and voice transcripts.
     */
    fun submitCommand(rawInput: String, source: CommandSource = CommandSource.TEXT) {
        val clean = rawInput.trim()
        if (clean.isBlank()) return

        stopVoice()
        refreshPermissions()
        pendingRetryCommand = null

        appendTurn(
            ChatTurn(
                id = turnIdGenerator.getAndIncrement(),
                isUser = true,
                text = clean
            )
        )

        activeExecutionJob?.cancel()
        activeExecutionJob = viewModelScope.launch {
            _liveStatusText.value = "Understanding…"
            val outcome = withContext(Dispatchers.IO) {
                actionEngine.handleUserInput(
                    input = clean,
                    context = conversationContext,
                    onStatusUpdate = { status -> _liveStatusText.value = status }
                )
            }
            applyOutcome(clean, source, outcome)
        }
    }

    fun confirmPendingAction() {
        stopVoice()
        refreshPermissions()
        activeExecutionJob?.cancel()
        activeExecutionJob = viewModelScope.launch {
            _liveStatusText.value = "Executing…"
            val outcome = withContext(Dispatchers.IO) {
                actionEngine.executeConfirmedAction(
                    context = conversationContext,
                    onStatusUpdate = { status -> _liveStatusText.value = status }
                )
            }
            applyOutcome("Confirm", CommandSource.TEXT, outcome)
        }
    }

    fun cancelPendingAction() {
        stopVoice()
        val outcome = actionEngine.cancelPending(conversationContext)
        conversationContext = outcome.updatedContext
        _liveStatusText.value = null
        appendTurn(
            ChatTurn(
                id = turnIdGenerator.getAndIncrement(),
                isUser = false,
                text = outcome.message,
                status = outcome.status,
                statusLabel = outcome.statusLabel
            )
        )
    }

    fun selectContact(contact: ContactMatch) {
        stopVoice()
        refreshPermissions()
        appendTurn(
            ChatTurn(
                id = turnIdGenerator.getAndIncrement(),
                isUser = true,
                text = contact.name
            )
        )
        activeExecutionJob?.cancel()
        activeExecutionJob = viewModelScope.launch {
            _liveStatusText.value = "Preparing…"
            val outcome = withContext(Dispatchers.IO) {
                actionEngine.resolveSelectedContact(
                    contact = contact,
                    context = conversationContext,
                    onStatusUpdate = { status -> _liveStatusText.value = status }
                )
            }
            applyOutcome(contact.name, CommandSource.TEXT, outcome)
        }
    }

    fun executeAlternativeAction(action: AssistantAction) {
        stopVoice()
        refreshPermissions()
        activeExecutionJob?.cancel()
        activeExecutionJob = viewModelScope.launch {
            _liveStatusText.value = "Executing…"
            val outcome = withContext(Dispatchers.IO) {
                actionEngine.executeDirectAction(
                    action = action,
                    context = conversationContext,
                    confirmed = false,
                    onStatusUpdate = { status -> _liveStatusText.value = status }
                )
            }
            applyOutcome("Alternative action", CommandSource.TEXT, outcome)
        }
    }

    fun openDeviceSettings(target: DeviceSettingTarget) {
        val result = capabilityBridge.openSettingsScreen(target)
        appendTurn(
            ChatTurn(
                id = turnIdGenerator.getAndIncrement(),
                isUser = false,
                text = result.message,
                status = if (result.invoked) ExecutionStatus.OPENED_FOR_USER else ExecutionStatus.FAILED,
                statusLabel = if (result.invoked) "Opened Settings" else "Settings unavailable"
            )
        )
    }

    fun markPendingRetryForPermission(key: PermissionRequestKey) {
        val lastUserText = _turns.value.lastOrNull { it.isUser }?.text
        if (!lastUserText.isNullOrBlank()) {
            pendingRetryCommand = key to lastUserText
        }
    }

    fun onPermissionResult(key: PermissionRequestKey, granted: Boolean) {
        refreshPermissions()
        if (granted) {
            val pending = pendingRetryCommand
            if (pending != null && pending.first == key) {
                pendingRetryCommand = null
                submitCommand(pending.second, CommandSource.TEXT)
                return
            }
            if (key == PermissionRequestKey.MICROPHONE) {
                startVoiceListening()
            }
        } else {
            val message = when (key) {
                PermissionRequestKey.MICROPHONE ->
                    "Microphone access wasn't granted. You can still type any request below."
                PermissionRequestKey.CONTACTS ->
                    "Contacts access wasn't granted. You can still dial or message using a phone number directly."
                PermissionRequestKey.LOCATION ->
                    "Location access wasn't granted. Nearby searches may be less accurate."
                PermissionRequestKey.CAMERA ->
                    "Camera permission wasn't granted. Enable it in Settings whenever needed."
                PermissionRequestKey.POST_NOTIFICATIONS ->
                    "Notifications are off, so local reminder alerts won't pop up until enabled."
                PermissionRequestKey.NOTIFICATION_LISTENER ->
                    "Notification Reader is off. Enable it in Settings to read incoming notifications."
            }
            postSnackbar(message)
        }
    }

    fun startVoiceListening() {
        refreshPermissions()
        if (_isSpeaking.value) {
            voiceEngine.stopSpeaking()
            _isSpeaking.value = false
        }
        _partialTranscript.value = ""
        _isListening.value = true

        voiceEngine.startListening(
            onReady = {
                _isListening.value = true
            },
            onPartial = { partial ->
                _partialTranscript.value = partial
            },
            onFinal = { finalText ->
                _isListening.value = false
                _partialTranscript.value = ""
                submitCommand(finalText, CommandSource.VOICE)
            },
            onError = { errMsg ->
                _isListening.value = false
                _partialTranscript.value = ""
                postSnackbar(errMsg)
            }
        )
    }

    fun toggleVoiceListening() {
        if (_isListening.value) {
            stopVoice()
        } else {
            startVoiceListening()
        }
    }

    fun stopVoice() {
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()
        _isListening.value = false
        _isSpeaking.value = false
        _partialTranscript.value = ""
    }

    fun startNewConversation() {
        activeExecutionJob?.cancel()
        stopVoice()
        conversationContext = ConversationContext()
        pendingRetryCommand = null
        _liveStatusText.value = null
        _turns.value = emptyList()
    }

    fun completeOnboarding() {
        viewModelScope.launch {
            repository.setOnboardingCompleted(true)
        }
    }

    fun setAutoSpeak(enabled: Boolean) {
        viewModelScope.launch { repository.setAutoSpeakResponses(enabled) }
    }

    fun setTtsRate(rate: Float) {
        viewModelScope.launch { repository.setTtsSpeechRate(rate) }
    }

    fun deleteReminder(id: Long) {
        viewModelScope.launch {
            repository.deleteReminder(id)
            postSnackbar("Reminder removed.")
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearAllLocalData(
                includeNotes = false,
                includeHistory = true,
                includeReminders = false
            )
            startNewConversation()
            postSnackbar("Conversation history cleared.")
        }
    }

    fun postSnackbar(msg: String) {
        _snackbarMessage.value = msg
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    private fun applyOutcome(
        input: String,
        source: CommandSource,
        outcome: ActionOutcome
    ) {
        conversationContext = outcome.updatedContext
        _liveStatusText.value = null

        appendTurn(
            ChatTurn(
                id = turnIdGenerator.getAndIncrement(),
                isUser = false,
                text = outcome.message,
                status = outcome.status,
                statusLabel = outcome.statusLabel,
                pendingConfirmation = outcome.pendingConfirmation,
                pendingClarification = outcome.pendingClarification,
                recoveryOptions = outcome.recoveryOptions
            )
        )

        if (settings.value.autoSpeakResponses && outcome.spokenMessage.isNotBlank()) {
            voiceEngine.speak(
                text = outcome.spokenMessage,
                onStart = { _isSpeaking.value = true },
                onComplete = { _isSpeaking.value = false },
                onError = { _isSpeaking.value = false }
            )
        }

        // Silently log to local Room history if enabled
        if (settings.value.saveConversationHistory) {
            viewModelScope.launch(Dispatchers.IO) {
                val mappedOutcome = when (outcome.status) {
                    ExecutionStatus.COMPLETED,
                    ExecutionStatus.OPENED_FOR_USER -> ExecutionOutcome.SUCCESS
                    ExecutionStatus.AWAITING_CONFIRMATION,
                    ExecutionStatus.NEEDS_CLARIFICATION,
                    ExecutionStatus.IN_PROGRESS -> ExecutionOutcome.PARTIAL
                    ExecutionStatus.FAILED -> ExecutionOutcome.ERROR
                }
                repository.recordCommandHistory(
                    CommandHistoryEntity(
                        utterance = input,
                        source = source.name,
                        intentSummary = outcome.statusLabel,
                        responseText = outcome.message,
                        status = mappedOutcome.name
                    )
                )
            }
        }
    }

    private fun appendTurn(turn: ChatTurn) {
        _turns.update { it + turn }
    }

    override fun onCleared() {
        super.onCleared()
        activeExecutionJob?.cancel()
        voiceEngine.release()
    }
}
