package com.example.ui

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.agent.AutonomousAgent
import com.example.agent.memory.RoomConversationMemoryStore
import com.example.agent.tools.DefaultAndroidTools
import com.example.agent.tools.ToolExecutionContext
import com.example.ai.DeviceCapabilityProfiler
import com.example.ai.DeviceHardwareProfile
import com.example.ai.LiteRtLmRuntime
import com.example.ai.LocalModelSpec
import com.example.ai.ModelCatalog
import com.example.ai.ModelRecommendation
import com.example.data.AegisRepository
import com.example.data.crypto.LocalVaultCipher
import com.example.data.db.AegisDatabase
import com.example.data.db.CommandHistoryEntity
import com.example.data.db.CommandSource
import com.example.data.db.ExecutionOutcome
import com.example.data.db.ReminderEntity
import com.example.data.prefs.AegisPreferences
import com.example.data.prefs.AegisSettings
import com.example.engine.AgentOutcome
import com.example.engine.ContactMatch
import com.example.engine.DeviceSettingTarget
import com.example.engine.ExecutionStatus
import com.example.engine.PermissionRequestKey
import com.example.engine.PermissionSnapshot
import com.example.engine.RealAndroidCapabilityBridge
import com.example.system.AegisPolicyCache
import com.example.system.DeviceController
import com.example.system.LocalModelManager
import com.example.system.ModelDownloadState
import com.example.ui.screens.ChatTurn
import com.example.voice.LocalVoiceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val localModelManager = LocalModelManager(application)
    private val llmRuntime = LiteRtLmRuntime(application)
    private val toolRegistry = DefaultAndroidTools.createRegistry()
    private val memoryStore = RoomConversationMemoryStore(
        repository = repository,
        sessionIdProvider = { settings.value.activeSessionId }
    )

    private var hardwareProfile: DeviceHardwareProfile = DeviceCapabilityProfiler.inspect(application)
    private val initialRecommendation: ModelRecommendation = DeviceCapabilityProfiler.recommend(hardwareProfile)

    private val _modelRecommendation = MutableStateFlow(initialRecommendation)
    val modelRecommendation: StateFlow<ModelRecommendation> = _modelRecommendation.asStateFlow()

    private val _activeModelSpec = MutableStateFlow(initialRecommendation.recommended)
    val activeModelSpec: StateFlow<LocalModelSpec> = _activeModelSpec.asStateFlow()

    private val _installedModelIds = MutableStateFlow(
        localModelManager.getInstalledModels().map { it.id }.toSet()
    )
    val installedModelIds: StateFlow<Set<String>> = _installedModelIds.asStateFlow()

    private val _downloadState = MutableStateFlow<ModelDownloadState>(ModelDownloadState.Idle)
    val downloadState: StateFlow<ModelDownloadState> = _downloadState.asStateFlow()

    private val _isModelReady = MutableStateFlow(false)
    val isModelReady: StateFlow<Boolean> = _isModelReady.asStateFlow()

    private val _isModelLoading = MutableStateFlow(false)
    val isModelLoading: StateFlow<Boolean> = _isModelLoading.asStateFlow()

    private val modelLoadMutex = Mutex()

    private val toolExecutionContext = ToolExecutionContext(
        bridge = capabilityBridge,
        onPersistReminder = { title, triggerAtMs ->
            repository.addReminder(title, triggerAtMs)
        },
        onListReminders = {
            repository.getActiveReminders().map { it.title to it.triggerAtMs }
        },
        onSaveNote = { title, body ->
            repository.saveNote(title = title, body = body, tag = "Assistant")
        },
        onSearchNotes = { query ->
            val all = repository.getAllDecryptedNotes()
            val q = query?.trim()?.lowercase().orEmpty()
            all.filter {
                q.isBlank() || it.title.lowercase().contains(q) || it.body.lowercase().contains(q)
            }.map { it.title to it.body }
        },
        isProtectedPackage = { pkg, label ->
            AegisPolicyCache.isProtected(pkg, label)
        }
    )

    private val agent = AutonomousAgent(
        runtime = llmRuntime,
        registry = toolRegistry,
        memory = memoryStore,
        execContext = toolExecutionContext,
        maxContextTokensProvider = { _activeModelSpec.value.maxContextTokens },
        isPrivacyLockdown = { AegisPolicyCache.isPrivacyLockdown },
        shouldSaveHistory = { settings.value.saveConversationHistory }
    )

    private val turnIdGenerator = AtomicLong(1L)
    private var activeExecutionJob: Job? = null
    private var activeDownloadJob: Job? = null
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
            refreshInstalledModels()

            val restored = memoryStore.getRecentMessages(limit = 30)
            if (restored.isNotEmpty() && _turns.value.isEmpty()) {
                _turns.value = restored.map { msg ->
                    ChatTurn(
                        id = turnIdGenerator.getAndIncrement(),
                        isUser = msg.role == "user",
                        text = msg.content,
                        status = msg.status?.let { runCatching { ExecutionStatus.valueOf(it) }.getOrNull() },
                        statusLabel = msg.statusLabel
                    )
                }
            }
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

                val desiredSpec = ModelCatalog.findById(current.selectedModelId)
                    ?: _modelRecommendation.value.recommended
                if (_activeModelSpec.value.id != desiredSpec.id) {
                    _activeModelSpec.value = desiredSpec
                }

                if (!llmRuntime.isLoaded || llmRuntime.loadedModelId != desiredSpec.id) {
                    if (localModelManager.isModelInstalled(desiredSpec) && !_isModelLoading.value) {
                        launch { loadModel(desiredSpec) }
                    }
                }
            }
        }
    }

    fun refreshPermissions() {
        _permissions.value = capabilityBridge.getPermissions()
    }

    fun refreshHardwareProfile() {
        hardwareProfile = DeviceCapabilityProfiler.inspect(getApplication())
        _modelRecommendation.value = DeviceCapabilityProfiler.recommend(hardwareProfile)
        refreshInstalledModels()
    }

    private fun refreshInstalledModels() {
        _installedModelIds.value = localModelManager.getInstalledModels().map { it.id }.toSet()
    }

    fun startModelDownload(spec: LocalModelSpec = _activeModelSpec.value) {
        refreshPermissions()
        if (!_permissions.value.isNetworkOnline) {
            postSnackbar("Connect to Wi-Fi or mobile data to download the offline model.")
            return
        }
        if (activeDownloadJob?.isActive == true) {
            postSnackbar("A model download is already in progress.")
            return
        }

        activeDownloadJob = viewModelScope.launch {
            _downloadState.value = ModelDownloadState.Downloading(spec.id, 0L, spec.sizeBytes)
            val result = localModelManager.downloadModel(spec) { downloaded, total ->
                _downloadState.value = ModelDownloadState.Downloading(spec.id, downloaded, total)
            }

            result.fold(
                onSuccess = { file ->
                    _downloadState.value = ModelDownloadState.Verifying(spec.id)
                    refreshInstalledModels()
                    repository.setSelectedModelId(spec.id)
                    _activeModelSpec.value = spec
                    val loaded = loadModel(spec)
                    if (loaded) {
                        _downloadState.value = ModelDownloadState.Ready(spec.id, file.absolutePath)
                        postSnackbar("${spec.tier.displayName} model is ready for offline use.")
                    } else {
                        _downloadState.value = ModelDownloadState.Error(
                            spec.id,
                            "Model downloaded, but couldn't initialize on this device."
                        )
                    }
                },
                onFailure = { err ->
                    if (err !is CancellationException) {
                        _downloadState.value = ModelDownloadState.Error(
                            spec.id,
                            err.message ?: "Download failed."
                        )
                    }
                }
            )
        }
    }

    fun cancelModelDownload(deletePartial: Boolean = false) {
        val current = _downloadState.value
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        if (deletePartial && current is ModelDownloadState.Downloading) {
            ModelCatalog.findById(current.modelId)?.let { localModelManager.deletePartialDownload(it) }
        }
        _downloadState.value = ModelDownloadState.Idle
    }

    fun selectModel(spec: LocalModelSpec) {
        viewModelScope.launch {
            repository.setSelectedModelId(spec.id)
            _activeModelSpec.value = spec
            if (localModelManager.isModelInstalled(spec)) {
                loadModel(spec)
            } else {
                unloadRuntime()
            }
        }
    }

    fun deleteModel(spec: LocalModelSpec) {
        viewModelScope.launch(Dispatchers.IO) {
            if (llmRuntime.loadedModelId == spec.id) {
                unloadRuntime()
            }
            localModelManager.deleteModel(spec)
            refreshInstalledModels()
            if (_downloadState.value is ModelDownloadState.Ready) {
                _downloadState.value = ModelDownloadState.Idle
            }
            postSnackbar("${spec.tier.displayName} model removed.")
        }
    }

    fun onMemoryPressure(level: Int) {
        val isSevere = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        if (isSevere && llmRuntime.isLoaded) {
            unloadRuntime()
        }
    }

    private fun unloadRuntime() {
        agent.resetSession()
        llmRuntime.unload()
        _isModelReady.value = false
    }

    private suspend fun loadModel(spec: LocalModelSpec): Boolean = modelLoadMutex.withLock {
        val file = localModelManager.getInstalledModelFile(spec) ?: run {
            _isModelReady.value = false
            return false
        }
        if (llmRuntime.isLoaded && llmRuntime.loadedModelId == spec.id) {
            _isModelReady.value = true
            return true
        }
        _isModelLoading.value = true
        return try {
            agent.resetSession()
            val profile = DeviceCapabilityProfiler.inspect(getApplication())
            hardwareProfile = profile
            val preferCpu = DeviceCapabilityProfiler.shouldPreferCpuForThermals(profile)
            llmRuntime.loadModel(spec, file.absolutePath, preferCpuOnly = preferCpu)
            _isModelReady.value = true
            true
        } catch (t: Throwable) {
            _isModelReady.value = false
            postSnackbar("Could not start the local AI model: ${t.message ?: "check available memory"}")
            false
        } finally {
            _isModelLoading.value = false
        }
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
            val spec = _activeModelSpec.value
            if (!llmRuntime.isLoaded) {
                if (localModelManager.isModelInstalled(spec)) {
                    _liveStatusText.value = "Preparing assistant…"
                    val loaded = loadModel(spec)
                    if (!loaded) {
                        applyOutcome(
                            clean,
                            source,
                            AgentOutcome(
                                status = ExecutionStatus.FAILED,
                                message = "The offline assistant couldn't initialize right now. Try freeing a bit of memory or switching to a lighter model in Settings.",
                                statusLabel = "Could not start"
                            )
                        )
                        return@launch
                    }
                }
            }

            _liveStatusText.value = "Thinking…"
            val outcome = withContext(Dispatchers.IO) {
                agent.handleUserMessage(
                    userText = clean,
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
                agent.confirmPending(
                    onStatusUpdate = { status -> _liveStatusText.value = status }
                )
            }
            applyOutcome("Confirm", CommandSource.TEXT, outcome)
        }
    }

    fun cancelPendingAction() {
        stopVoice()
        activeExecutionJob?.cancel()
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { agent.cancelPending() }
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
                agent.selectContact(
                    contact = contact,
                    onStatusUpdate = { status -> _liveStatusText.value = status }
                )
            }
            applyOutcome(contact.name, CommandSource.TEXT, outcome)
        }
    }

    fun executeAlternativeTool(toolName: String, arguments: Map<String, Any?>) {
        stopVoice()
        refreshPermissions()
        activeExecutionJob?.cancel()
        activeExecutionJob = viewModelScope.launch {
            _liveStatusText.value = "Executing…"
            val outcome = withContext(Dispatchers.IO) {
                agent.executeRecoveryTool(
                    toolName = toolName,
                    arguments = arguments,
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
                PermissionRequestKey.ACCESSIBILITY ->
                    "Screen Assistant is off. Enable it in Settings if you want help with screen content."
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
        agent.resetSession()
        pendingRetryCommand = null
        _liveStatusText.value = null
        _turns.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            memoryStore.clearConversationOnly()
        }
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
            withContext(Dispatchers.IO) {
                memoryStore.clearAll()
            }
            agent.resetSession()
            pendingRetryCommand = null
            _liveStatusText.value = null
            _turns.value = emptyList()
            postSnackbar("Conversation memory and history cleared.")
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
        outcome: AgentOutcome
    ) {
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
        activeDownloadJob?.cancel()
        voiceEngine.release()
        agent.resetSession()
        llmRuntime.close()
    }
}
