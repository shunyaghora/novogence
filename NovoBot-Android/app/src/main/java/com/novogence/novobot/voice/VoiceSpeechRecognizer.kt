package com.novogence.novobot.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class VoiceListenState(
    val isListening: Boolean = false,
    val partialText: String = "",
    val rmsDb: Float = 0f,
    val errorMessage: String? = null
)

/**
 * Wraps Android's SpeechRecognizer on the main thread for in-app STT and continuous Hands-Free Mode.
 * Explicitly selects a real device RecognitionService (never NovoBot's own stub service) and uses
 * a fresh instance + session guard per listen cycle to avoid stale ERROR_CLIENT / ERROR_SPEECH_TIMEOUT.
 */
class VoiceSpeechRecognizer(
    private val appContext: Context,
    private val onFinalTranscript: (String) -> Unit,
    private val onListenError: (String) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var sessionId = 0

    private val _state = MutableStateFlow(VoiceListenState())
    val state: StateFlow<VoiceListenState> = _state.asStateFlow()

    fun isAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(appContext) || resolveExternalServiceComponent() != null

    fun startListening(languageTag: String = Locale.getDefault().toLanguageTag()) {
        mainHandler.post {
            if (!isAvailable()) {
                val msg = "Speech recognition is not available on this device."
                _state.value = VoiceListenState(isListening = false, errorMessage = msg)
                onListenError(msg)
                return@post
            }

            // Bump session id so any late callbacks from the previous instance are ignored.
            val currentSession = ++sessionId
            destroyRecognizerInternal()

            val serviceComponent = resolveExternalServiceComponent()
            val sr = try {
                if (serviceComponent != null) {
                    SpeechRecognizer.createSpeechRecognizer(appContext, serviceComponent)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(appContext)
                }
            } catch (e: Exception) {
                val msg = e.localizedMessage ?: "Failed to initialize speech recognizer."
                _state.value = VoiceListenState(isListening = false, errorMessage = msg)
                onListenError(msg)
                return@post
            }
            recognizer = sr

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (currentSession != sessionId) return
                    _state.value = VoiceListenState(isListening = true, partialText = "", errorMessage = null)
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    if (currentSession != sessionId) return
                    _state.value = _state.value.copy(rmsDb = rmsdB)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    if (currentSession != sessionId) return
                    _state.value = _state.value.copy(isListening = false)
                }

                override fun onError(error: Int) {
                    if (currentSession != sessionId) return
                    val partial = _state.value.partialText.trim()
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                        SpeechRecognizer.ERROR_CLIENT -> "Speech recognizer reset — please try again."
                        SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "Speech recognition network error."
                        SpeechRecognizer.ERROR_NO_MATCH -> "No speech detected."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out — no speech detected."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy — please wait a moment."
                        else -> "Speech recognition error ($error)."
                    }
                    _state.value = VoiceListenState(isListening = false, partialText = "", errorMessage = msg)
                    destroyRecognizerInternal()
                    if (partial.isNotEmpty() && (
                            error == SpeechRecognizer.ERROR_NO_MATCH ||
                                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                                error == SpeechRecognizer.ERROR_CLIENT
                            )
                    ) {
                        onFinalTranscript(partial)
                    } else {
                        onListenError(msg)
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (currentSession != sessionId) return
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull()?.trim().orEmpty()
                    val fallback = _state.value.partialText.trim()
                    val final = best.ifEmpty { fallback }
                    _state.value = VoiceListenState(isListening = false, partialText = "", errorMessage = null)
                    destroyRecognizerInternal()
                    if (final.isNotEmpty()) {
                        onFinalTranscript(final)
                    } else {
                        onListenError("No speech detected.")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (currentSession != sessionId) return
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val partial = matches?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty()) {
                        _state.value = _state.value.copy(partialText = partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            }
            _state.value = VoiceListenState(isListening = true, partialText = "", errorMessage = null)
            try {
                sr.startListening(intent)
            } catch (e: Exception) {
                val msg = e.localizedMessage ?: "Failed to start speech recognizer."
                _state.value = VoiceListenState(isListening = false, errorMessage = msg)
                destroyRecognizerInternal()
                onListenError(msg)
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            sessionId++
            try {
                recognizer?.stopListening()
            } catch (_: Exception) {
                // Ignore
            }
            destroyRecognizerInternal()
            _state.value = _state.value.copy(isListening = false)
        }
    }

    private fun destroyRecognizerInternal() {
        val sr = recognizer ?: return
        recognizer = null
        try {
            sr.cancel()
        } catch (_: Exception) {
            // Ignore
        }
        try {
            sr.destroy()
        } catch (_: Exception) {
            // Ignore
        }
    }

    /**
     * Resolves a real device RecognitionService, explicitly excluding NovoBot's own stub
     * service so setting NovoBot as the Default Digital Assistant never breaks in-app STT.
     */
    private fun resolveExternalServiceComponent(): ComponentName? {
        return try {
            val intent = Intent(RecognitionService.SERVICE_INTERFACE)
            val services = appContext.packageManager.queryIntentServices(intent, 0)
                .filter { it.serviceInfo.packageName != appContext.packageName }
            if (services.isEmpty()) return null

            val preferredPackages = listOf(
                "com.google.android.tts",
                "com.google.android.googlequicksearchbox",
                "com.google.android.as",
                "com.samsung.android.bixby.agent"
            )
            val chosen = preferredPackages.firstNotNullOfOrNull { pkg ->
                services.firstOrNull { it.serviceInfo.packageName == pkg }
            } ?: services.first()
            ComponentName(chosen.serviceInfo.packageName, chosen.serviceInfo.name)
        } catch (_: Exception) {
            null
        }
    }

    fun destroy() {
        mainHandler.post {
            sessionId++
            destroyRecognizerInternal()
            _state.value = _state.value.copy(isListening = false)
        }
    }
}
