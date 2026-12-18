package com.novogence.novobot.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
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
 */
class VoiceSpeechRecognizer(
    private val appContext: Context,
    private val onFinalTranscript: (String) -> Unit,
    private val onListenError: (String) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    private val _state = MutableStateFlow(VoiceListenState())
    val state: StateFlow<VoiceListenState> = _state.asStateFlow()

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun startListening(languageTag: String = Locale.getDefault().toLanguageTag()) {
        mainHandler.post {
            if (!isAvailable()) {
                val msg = "Speech recognition is not available on this device."
                _state.value = VoiceListenState(isListening = false, errorMessage = msg)
                onListenError(msg)
                return@post
            }

            stopInternal()
            val sr = recognizer ?: SpeechRecognizer.createSpeechRecognizer(appContext).also {
                recognizer = it
            }
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _state.value = VoiceListenState(isListening = true, partialText = "", errorMessage = null)
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    _state.value = _state.value.copy(rmsDb = rmsdB)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    _state.value = _state.value.copy(isListening = false)
                }

                override fun onError(error: Int) {
                    val partial = _state.value.partialText.trim()
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "Speech recognition network error."
                        SpeechRecognizer.ERROR_NO_MATCH -> "No speech detected."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy."
                        else -> "Speech recognition error ($error)."
                    }
                    _state.value = VoiceListenState(isListening = false, partialText = "", errorMessage = msg)
                    if (partial.isNotEmpty() && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                        onFinalTranscript(partial)
                    } else {
                        onListenError(msg)
                    }
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull()?.trim().orEmpty()
                    val fallback = _state.value.partialText.trim()
                    val final = best.ifEmpty { fallback }
                    _state.value = VoiceListenState(isListening = false, partialText = "", errorMessage = null)
                    if (final.isNotEmpty()) {
                        onFinalTranscript(final)
                    } else {
                        onListenError("No speech detected.")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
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
                onListenError(msg)
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            stopInternal()
        }
    }

    private fun stopInternal() {
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
        } catch (_: Exception) {
            // Ignore cleanup errors
        }
        _state.value = _state.value.copy(isListening = false)
    }

    fun destroy() {
        mainHandler.post {
            stopInternal()
            try {
                recognizer?.destroy()
            } catch (_: Exception) {
                // Ignore
            }
            recognizer = null
        }
    }
}
