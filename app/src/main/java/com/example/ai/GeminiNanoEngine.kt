package com.example.ai

import android.util.Log
import com.example.data.NanoModelState
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.Feature
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.GenerateContentResponse
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Wrapper around the official ML Kit GenAI Prompt API (Gemini Nano on-device via AICore),
 * supporting both native function calling (`Feature.FUNCTION_CALLING` + `FunctionDeclaration`)
 * and multi-turn structured generation/streaming.
 */
class GeminiNanoEngine {

    companion object {
        private const val TAG = "GeminiNanoEngine"
    }

    private var model: GenerativeModel? = null

    private val _state = MutableStateFlow<NanoModelState>(NanoModelState.Checking)
    val state: StateFlow<NanoModelState> = _state.asStateFlow()

    @Volatile
    private var cachedSupportsFunctionCalling: Boolean? = null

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
        cachedSupportsFunctionCalling = null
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
                    cachedSupportsFunctionCalling = runCatching {
                        @OptIn(ExperimentalGenAiApi::class)
                        client.getAvailableFeatures().contains(Feature.FUNCTION_CALLING)
                    }.getOrDefault(false)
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

    suspend fun supportsFunctionCalling(): Boolean = withContext(Dispatchers.IO) {
        cachedSupportsFunctionCalling?.let { return@withContext it }
        val client = getOrCreateModel() ?: return@withContext false
        if (_state.value !is NanoModelState.Available) return@withContext false
        val supported = runCatching {
            @OptIn(ExperimentalGenAiApi::class)
            client.getAvailableFeatures().contains(Feature.FUNCTION_CALLING)
        }.getOrDefault(false)
        cachedSupportsFunctionCalling = supported
        supported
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
                        cachedSupportsFunctionCalling = null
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
     * Executes one turn using native ML Kit GenAI Prompt API function calling.
     */
    @OptIn(ExperimentalGenAiApi::class)
    suspend fun generateWithNativeTools(
        history: List<Content>,
        tools: List<FunctionDeclaration>
    ): GenerateContentResponse = withContext(Dispatchers.IO) {
        val client = ensureReadyClient()
        val builder = GenerateContentRequest.Builder(history)
        if (tools.isNotEmpty()) {
            builder.setTools(tools)
        }
        builder.temperature = 0.25f
        builder.topK = 20
        builder.maxOutputTokens = 256
        client.generateContent(builder.build())
    }

    /**
     * Executes a single raw turn for the structured multi-turn JSON tool-calling loop.
     */
    suspend fun generateRawPrompt(
        promptText: String,
        temperature: Float = 0.25f,
        maxTokens: Int = 256
    ): String = withContext(Dispatchers.IO) {
        val client = ensureReadyClient()
        val request = generateContentRequest(TextPart(promptText)) {
            this.temperature = temperature
            this.topK = 24
            this.maxOutputTokens = maxTokens
        }
        client.generateContent(request).candidates.firstOrNull()?.text.orEmpty().trim()
    }

    /**
     * Streams tokens from Gemini Nano on-device for the final user-facing reply.
     */
    suspend fun generatePromptStreaming(
        promptText: String,
        onChunk: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val client = ensureReadyClient()
        val request = generateContentRequest(TextPart(promptText)) {
            temperature = 0.5f
            topK = 24
            maxOutputTokens = 256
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

    /**
     * Convenience wrapper for single-turn replies.
     */
    suspend fun generateReplyStreaming(
        userPrompt: String,
        systemPersona: String,
        onChunk: (String) -> Unit
    ): String {
        val combinedPrompt = buildString {
            append(systemPersona.trim())
            append("\nUser: ")
            append(userPrompt.trim())
            append("\nAssistant:")
        }
        return generatePromptStreaming(combinedPrompt, onChunk)
    }

    private suspend fun ensureReadyClient(): GenerativeModel {
        val client = getOrCreateModel()
            ?: throw IllegalStateException("Gemini Nano client is unavailable on this device.")
        if (_state.value !is NanoModelState.Available) {
            val rechecked = checkStatus()
            if (rechecked !is NanoModelState.Available) {
                throw IllegalStateException("Gemini Nano is not ready (${statusCodeLabel(rechecked)}).")
            }
        }
        return client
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
        cachedSupportsFunctionCalling = null
    }
}
