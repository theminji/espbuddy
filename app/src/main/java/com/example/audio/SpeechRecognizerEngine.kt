package com.example.audio

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SttUiState(
    val isListening: Boolean = false,
    val isAvailable: Boolean = true,
    val isOnDevice: Boolean = false,
    val partialText: String = "",
    val rmsLevel: Float = 0f,
    val lastError: String? = null
)

/**
 * Manages live Android speech-to-text transcription. Must be invoked on the main thread.
 */
class SpeechRecognizerEngine(
    private val context: Context,
    private val onFinalTranscript: (String, Long) -> Unit,
    private val onErrorCallback: (Int) -> Unit = {}
) {

    private var recognizer: SpeechRecognizer? = null
    private var listenStartMs: Long = 0L

    private val _state = MutableStateFlow(
        SttUiState(
            isAvailable = SpeechRecognizer.isRecognitionAvailable(context) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)),
            isOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        )
    )
    val state: StateFlow<SttUiState> = _state.asStateFlow()

    private fun ensureRecognizer(): SpeechRecognizer? {
        recognizer?.let { return it }
        val created = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            ) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else if (SpeechRecognizer.isRecognitionAvailable(context)) {
                SpeechRecognizer.createSpeechRecognizer(context)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
        created?.setRecognitionListener(buildListener())
        recognizer = created
        return created
    }

    fun startListening() {
        val sr = ensureRecognizer()
        if (sr == null) {
            _state.value = _state.value.copy(
                isAvailable = false,
                isListening = false,
                lastError = "No speech recognition service is installed on this device."
            )
            return
        }
        listenStartMs = System.currentTimeMillis()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        _state.value = _state.value.copy(
            isListening = true,
            partialText = "",
            rmsLevel = 0f,
            lastError = null
        )
        runCatching { sr.startListening(intent) }.onFailure { err ->
            _state.value = _state.value.copy(
                isListening = false,
                lastError = err.localizedMessage ?: "Could not start microphone transcription."
            )
        }
    }

    fun stopListening(forceCancel: Boolean = false) {
        if (forceCancel) {
            runCatching { recognizer?.cancel() }
        } else {
            runCatching { recognizer?.stopListening() }
        }
        _state.value = _state.value.copy(isListening = false, rmsLevel = 0f)
    }

    fun destroy() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        _state.value = _state.value.copy(isListening = false, rmsLevel = 0f)
    }

    private fun buildListener() = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _state.value = _state.value.copy(isListening = true, lastError = null)
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _state.value = _state.value.copy(rmsLevel = normalized)
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            _state.value = _state.value.copy(isListening = false, rmsLevel = 0f)
        }

        override fun onError(error: Int) {
            val message = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "Microphone audio error."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "Speech service network timeout (try offline pack)."
                SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch any speech—try again."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy."
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                else -> "Speech error code $error."
            }
            _state.value = _state.value.copy(isListening = false, rmsLevel = 0f, lastError = message)
            onErrorCallback(error)
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = matches?.firstOrNull()?.trim().orEmpty()
            val elapsed = (System.currentTimeMillis() - listenStartMs).coerceAtLeast(0L)
            _state.value = _state.value.copy(isListening = false, rmsLevel = 0f, partialText = best)
            if (best.isNotEmpty()) {
                onFinalTranscript(best, elapsed)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            if (partial.isNotBlank()) {
                _state.value = _state.value.copy(partialText = partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
