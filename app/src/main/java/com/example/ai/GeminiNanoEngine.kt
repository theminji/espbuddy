package com.example.ai

import android.util.Log
import com.example.data.NanoModelState
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Wrapper around the official ML Kit GenAI Prompt API (Gemini Nano on-device via AICore).
 * Requires minSdk 26+ and a Gemini Nano-supported device for live inference.
 */
class GeminiNanoEngine {

    companion object {
        private const val TAG = "GeminiNanoEngine"
    }

    private var model: GenerativeModel? = null

    private val _state = MutableStateFlow<NanoModelState>(NanoModelState.Checking)
    val state: StateFlow<NanoModelState> = _state.asStateFlow()

    private fun getOrCreateModel(): GenerativeModel? {
        return try {
            model ?: Generation.getClient().also { model = it }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize ML Kit GenAI client", t)
            null
        }
    }

    suspend fun checkStatus(): NanoModelState = withContext(Dispatchers.IO) {
        _state.value = NanoModelState.Checking
        val client = getOrCreateModel()
        if (client == null) {
            val unavailable = NanoModelState.Unavailable(
                "AICore client could not initialize on this device build."
            )
            _state.value = unavailable
            return@withContext unavailable
        }
        val next = try {
            when (client.checkStatus()) {
                FeatureStatus.AVAILABLE -> {
                    runCatching { client.warmup() }
                    NanoModelState.Available
                }
                FeatureStatus.DOWNLOADABLE -> NanoModelState.Downloadable
                FeatureStatus.DOWNLOADING -> NanoModelState.Downloading(0L)
                FeatureStatus.UNAVAILABLE -> NanoModelState.Unavailable(
                    "Gemini Nano / AICore is not supported or not provisioned on this device."
                )
                else -> NanoModelState.Unavailable("Unknown AICore status.")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "AICore checkStatus failed", t)
            NanoModelState.Unavailable(
                t.localizedMessage ?: "AICore service unavailable on this device."
            )
        }
        _state.value = next
        next
    }

    suspend fun downloadModel() = withContext(Dispatchers.IO) {
        val client = getOrCreateModel() ?: run {
            _state.value = NanoModelState.Unavailable("AICore client unavailable.")
            return@withContext
        }
        try {
            client.download().collect { status ->
                when (status) {
                    is DownloadStatus.DownloadStarted -> {
                        _state.value = NanoModelState.Downloading(0L)
                    }
                    is DownloadStatus.DownloadProgress -> {
                        _state.value = NanoModelState.Downloading(status.totalBytesDownloaded)
                    }
                    is DownloadStatus.DownloadCompleted -> {
                        runCatching { client.warmup() }
                        _state.value = NanoModelState.Available
                    }
                    is DownloadStatus.DownloadFailed -> {
                        _state.value = NanoModelState.Error(
                            status.e.localizedMessage ?: "Gemini Nano download failed."
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            _state.value = NanoModelState.Error(t.localizedMessage ?: "Download error.")
        }
    }

    /**
     * Streams tokens from Gemini Nano on-device.
     * Throws IllegalStateException if Gemini Nano is not currently AVAILABLE.
     */
    suspend fun generateReplyStreaming(
        userPrompt: String,
        systemPersona: String,
        onChunk: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val client = getOrCreateModel()
            ?: throw IllegalStateException("Gemini Nano client is unavailable on this device.")
        if (_state.value !is NanoModelState.Available) {
            val rechecked = checkStatus()
            if (rechecked !is NanoModelState.Available) {
                throw IllegalStateException("Gemini Nano is not ready (${statusCodeLabel(rechecked)}).")
            }
        }

        val combinedPrompt = buildString {
            append(systemPersona.trim())
            append("\nUser: ")
            append(userPrompt.trim())
            append("\nRobot:")
        }

        val request = generateContentRequest(TextPart(combinedPrompt)) {
            temperature = 0.65f
            topK = 24
            maxOutputTokens = 96
        }

        val accumulator = StringBuilder()
        client.generateContentStream(request).collect { chunk ->
            val piece = chunk.candidates.firstOrNull()?.text.orEmpty()
            if (piece.isNotEmpty()) {
                accumulator.append(piece)
                onChunk(accumulator.toString())
            }
        }
        accumulator.toString().trim()
    }

    fun statusCodeLabel(state: NanoModelState = _state.value): String = when (state) {
        NanoModelState.Checking -> "CHECKING"
        NanoModelState.Available -> "AVAILABLE"
        NanoModelState.Downloadable -> "DOWNLOADABLE"
        is NanoModelState.Downloading -> "DOWNLOADING"
        is NanoModelState.Unavailable -> "UNAVAILABLE"
        is NanoModelState.Error -> "ERROR"
    }

    fun close() {
        runCatching { model?.close() }
        model = null
    }
}
