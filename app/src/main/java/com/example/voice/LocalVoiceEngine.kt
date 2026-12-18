package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

data class LocalVoiceOption(
    val name: String,
    val label: String,
    val localeTag: String,
    val isOffline: Boolean
)

data class VoiceEngineStatus(
    val isSttAvailable: Boolean = false,
    val isTtsReady: Boolean = false,
    val activeVoiceLabel: String = "System Local Voice",
    val offlineVoiceCount: Int = 0
)

class LocalVoiceEngine(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var allVoices: List<Voice> = emptyList()

    private val _status = MutableStateFlow(
        VoiceEngineStatus(
            isSttAvailable = SpeechRecognizer.isRecognitionAvailable(context)
        )
    )
    val status: StateFlow<VoiceEngineStatus> = _status.asStateFlow()

    private val _voiceOptions = MutableStateFlow<List<LocalVoiceOption>>(emptyList())
    val voiceOptions: StateFlow<List<LocalVoiceOption>> = _voiceOptions.asStateFlow()

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    private var onSpeakingStarted: (() -> Unit)? = null
    private var onSpeakingDone: (() -> Unit)? = null
    private var onSpeakingError: ((String) -> Unit)? = null

    private var currentSpeechRate: Float = 1.0f
    private var currentPitch: Float = 1.0f

    init {
        initTextToSpeech()
    }

    private fun initTextToSpeech() {
        runCatching {
            textToSpeech = TextToSpeech(context.applicationContext) { initCode ->
                if (initCode == TextToSpeech.SUCCESS) {
                    val tts = textToSpeech ?: return@TextToSpeech
                    tts.language = Locale.getDefault()
                    tts.setSpeechRate(currentSpeechRate)
                    tts.setPitch(currentPitch)
                    val available = runCatching { tts.voices?.toList().orEmpty() }.getOrDefault(emptyList())
                    allVoices = available
                    val offlineVoices = available
                        .filter { !it.isNetworkConnectionRequired }
                        .sortedBy { it.locale.displayName }

                    val preferred = offlineVoices.firstOrNull {
                        it.locale.language == Locale.getDefault().language
                    } ?: offlineVoices.firstOrNull()
                    if (preferred != null) {
                        runCatching { tts.voice = preferred }
                    }

                    _voiceOptions.value = offlineVoices.take(20).map { voice ->
                        LocalVoiceOption(
                            name = voice.name,
                            label = "${voice.locale.displayLanguage} (${voice.locale.country.ifBlank { "Local" }})",
                            localeTag = voice.locale.toLanguageTag(),
                            isOffline = !voice.isNetworkConnectionRequired
                        )
                    }

                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            mainHandler.post { onSpeakingStarted?.invoke() }
                        }

                        override fun onDone(utteranceId: String?) {
                            mainHandler.post { onSpeakingDone?.invoke() }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            mainHandler.post { onSpeakingError?.invoke("Speech playback interrupted.") }
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            mainHandler.post { onSpeakingError?.invoke("Speech playback error ($errorCode).") }
                        }
                    })

                    _status.value = _status.value.copy(
                        isTtsReady = true,
                        activeVoiceLabel = preferred?.locale?.displayName?.let { "$it (Offline)" } ?: "System Local",
                        offlineVoiceCount = offlineVoices.size
                    )
                } else {
                    _status.value = _status.value.copy(isTtsReady = false)
                }
            }
        }
    }

    fun configureSpeech(rate: Float, pitch: Float, voiceName: String) {
        currentSpeechRate = rate.coerceIn(0.6f, 1.6f)
        currentPitch = pitch.coerceIn(0.7f, 1.4f)
        val tts = textToSpeech ?: return
        runCatching {
            tts.setSpeechRate(currentSpeechRate)
            tts.setPitch(currentPitch)
            if (voiceName.isNotBlank()) {
                val match = allVoices.firstOrNull { it.name == voiceName }
                if (match != null) {
                    tts.voice = match
                    _status.value = _status.value.copy(
                        activeVoiceLabel = "${match.locale.displayName} (Offline)"
                    )
                }
            }
        }
    }

    fun startListening(
        onReady: () -> Unit,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            stopSpeaking()
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onError("Offline speech recognition service is not installed on this device. Use quick text input instead.")
                return@post
            }
            destroyRecognizer()
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _amplitude.value = 0.15f
                    onReady()
                }

                override fun onBeginningOfSpeech() {
                    _amplitude.value = 0.35f
                }

                override fun onRmsChanged(rmsdB: Float) {
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1f)
                    _amplitude.value = normalized
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    _amplitude.value = 0f
                }

                override fun onError(error: Int) {
                    _amplitude.value = 0f
                    val message = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Audio capture failed. Check your microphone."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required for voice commands."
                        SpeechRecognizer.ERROR_NO_MATCH -> "I didn't catch that clearly. Try speaking again or type your command."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected. Tap the orb whenever you're ready."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy. Please try again."
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Offline speech pack unavailable for this language. Install an offline voice pack in Android settings or use text input."
                        else -> "Voice recognition couldn't complete (code $error). Try again or use text input."
                    }
                    onError(message)
                }

                override fun onResults(results: Bundle?) {
                    _amplitude.value = 0f
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val transcript = matches?.firstOrNull()?.trim().orEmpty()
                    if (transcript.isNotBlank()) {
                        onFinal(transcript)
                    } else {
                        onError("No spoken words were captured. Try again or type a command.")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotBlank()) {
                        onPartial(partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            }
            runCatching {
                recognizer.startListening(intent)
            }.onFailure { err ->
                onError("Unable to start local speech recognition: ${err.message ?: "unavailable"}.")
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            _amplitude.value = 0f
            runCatching {
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
            }
        }
    }

    fun speak(
        text: String,
        onStart: () -> Unit = {},
        onComplete: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val tts = textToSpeech
        if (tts == null || !_status.value.isTtsReady) {
            onComplete()
            return
        }
        onSpeakingStarted = onStart
        onSpeakingDone = onComplete
        onSpeakingError = onError
        val utteranceId = UUID.randomUUID().toString()
        val result = runCatching {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (result == TextToSpeech.ERROR) {
            onComplete()
        }
    }

    fun stopSpeaking() {
        runCatching { textToSpeech?.stop() }
    }

    fun emergencyStopAll() {
        stopListening()
        stopSpeaking()
        mainHandler.post { destroyRecognizer() }
    }

    private fun destroyRecognizer() {
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    fun release() {
        emergencyStopAll()
        runCatching {
            textToSpeech?.shutdown()
        }
        textToSpeech = null
    }
}
