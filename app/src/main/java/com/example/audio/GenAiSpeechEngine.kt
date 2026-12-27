package com.example.audio

import android.content.Context
import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

sealed interface GenAiSpeechState {
    data object Checking : GenAiSpeechState
    data class Available(val modeLabel: String, val isAdvanced: Boolean) : GenAiSpeechState
    data object Downloadable : GenAiSpeechState
    data class Downloading(val bytesDownloaded: Long) : GenAiSpeechState
    data class Unavailable(val reason: String) : GenAiSpeechState
    data class Error(val message: String) : GenAiSpeechState
}

/**
 * On-device ML Kit GenAI Speech Recognition wrapper (uses Gemini Nano-backed `MODE_ADVANCED`
 * when supported by the device, gracefully falling back to `MODE_BASIC`).
 *
 * Used to run a dedicated transcription call on saved user voice WAV clips completely separate
 * from the conversational Gemini Nano prompt history.
 */
class GenAiSpeechEngine(private val context: Context) {

    companion object {
        private const val TAG = "GenAiSpeechEngine"
        private const val VOICE_DIR = "voice_turns"
        private const val MAX_SAVED_CLIPS = 60
    }

    private var recognizer: SpeechRecognizer? = null
    private var activeModeAdvanced = true
    private val mutex = Mutex()

    private val _state = MutableStateFlow<GenAiSpeechState>(GenAiSpeechState.Checking)
    val state: StateFlow<GenAiSpeechState> = _state.asStateFlow()

    private fun buildClient(preferredMode: Int): SpeechRecognizer {
        val options = speechRecognizerOptions {
            locale = Locale.US
            this.preferredMode = preferredMode
        }
        return SpeechRecognition.getClient(options)
    }

    private suspend fun getOrCreateClient(): SpeechRecognizer? = mutex.withLock {
        recognizer?.let { return@withLock it }
        return@withLock runCatching {
            buildClient(SpeechRecognizerOptions.Mode.MODE_ADVANCED).also {
                recognizer = it
                activeModeAdvanced = true
            }
        }.getOrElse { err ->
            Log.w(TAG, "MODE_ADVANCED init failed, trying MODE_BASIC", err)
            runCatching {
                buildClient(SpeechRecognizerOptions.Mode.MODE_BASIC).also {
                    recognizer = it
                    activeModeAdvanced = false
                }
            }.getOrNull()
        }
    }

    suspend fun checkStatus(): GenAiSpeechState = withContext(Dispatchers.IO) {
        _state.value = GenAiSpeechState.Checking
        val client = getOrCreateClient()
        if (client == null) {
            val unavailable = GenAiSpeechState.Unavailable(
                "ML Kit GenAI Speech Recognition is unavailable on this device."
            )
            _state.value = unavailable
            return@withContext unavailable
        }
        val next = try {
            val status = client.checkStatus()
            when (status) {
                FeatureStatus.AVAILABLE -> {
                    runCatching { client.warmup() }
                    val label = if (activeModeAdvanced) "Nano (Advanced)" else "On-device (Basic)"
                    GenAiSpeechState.Available(label, isAdvanced = activeModeAdvanced)
                }
                FeatureStatus.DOWNLOADABLE -> GenAiSpeechState.Downloadable
                FeatureStatus.DOWNLOADING -> GenAiSpeechState.Downloading(0L)
                FeatureStatus.UNAVAILABLE -> {
                    if (activeModeAdvanced) {
                        // Retry with MODE_BASIC on devices without Gemini Nano speech model
                        mutex.withLock {
                            runCatching { client.close() }
                            recognizer = null
                            activeModeAdvanced = false
                        }
                        val basic = runCatching {
                            buildClient(SpeechRecognizerOptions.Mode.MODE_BASIC)
                        }.getOrNull()
                        if (basic != null) {
                            mutex.withLock { recognizer = basic }
                            when (runCatching { basic.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)) {
                                FeatureStatus.AVAILABLE -> {
                                    runCatching { basic.warmup() }
                                    GenAiSpeechState.Available("On-device (Basic)", isAdvanced = false)
                                }
                                FeatureStatus.DOWNLOADABLE -> GenAiSpeechState.Downloadable
                                FeatureStatus.DOWNLOADING -> GenAiSpeechState.Downloading(0L)
                                else -> GenAiSpeechState.Unavailable("Speech recognition pack unavailable on this device.")
                            }
                        } else {
                            GenAiSpeechState.Unavailable("Speech recognition unavailable on this device.")
                        }
                    } else {
                        GenAiSpeechState.Unavailable("Speech recognition unavailable on this device.")
                    }
                }
                else -> GenAiSpeechState.Unavailable("Unknown speech recognition status ($status).")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "GenAI Speech checkStatus failed", t)
            GenAiSpeechState.Unavailable(t.localizedMessage ?: "GenAI Speech service unavailable.")
        }
        _state.value = next
        next
    }

    suspend fun downloadModel(): Result<Unit> = withContext(Dispatchers.IO) {
        val client = getOrCreateClient()
            ?: return@withContext Result.failure(IllegalStateException("Speech recognizer unavailable"))
        try {
            var failedMessage: String? = null
            client.download().collect { status ->
                when (status) {
                    is DownloadStatus.DownloadStarted -> {
                        _state.value = GenAiSpeechState.Downloading(0L)
                    }
                    is DownloadStatus.DownloadProgress -> {
                        _state.value = GenAiSpeechState.Downloading(status.totalBytesDownloaded)
                    }
                    is DownloadStatus.DownloadCompleted -> {
                        runCatching { client.warmup() }
                        val label = if (activeModeAdvanced) "Nano (Advanced)" else "On-device (Basic)"
                        _state.value = GenAiSpeechState.Available(label, isAdvanced = activeModeAdvanced)
                    }
                    is DownloadStatus.DownloadFailed -> {
                        val msg = status.e.localizedMessage ?: "Speech model download failed."
                        failedMessage = msg
                        _state.value = GenAiSpeechState.Error(msg)
                    }
                }
            }
            if (failedMessage != null) {
                Result.failure(IllegalStateException(failedMessage))
            } else {
                Result.success(Unit)
            }
        } catch (t: Throwable) {
            val msg = t.localizedMessage ?: "Speech model download error."
            _state.value = GenAiSpeechState.Error(msg)
            Result.failure(t)
        }
    }

    /**
     * Runs an isolated on-device transcription call on the given WAV file via ML Kit GenAI
     * Speech Recognition without injecting raw audio into the Gemini Nano chat context.
     */
    suspend fun transcribeWavFile(wavFile: File): Result<String> = withContext(Dispatchers.IO) {
        if (!wavFile.exists() || wavFile.length() <= 44L) {
            return@withContext Result.success("")
        }
        val current = _state.value
        if (current !is GenAiSpeechState.Available) {
            return@withContext Result.failure(
                IllegalStateException("GenAI Speech model not ready ($current)")
            )
        }
        val client = getOrCreateClient()
            ?: return@withContext Result.failure(IllegalStateException("GenAI Speech client unavailable"))

        mutex.withLock {
            val audioSource = try {
                AudioSource.fromFile(wavFile)
            } catch (t: Throwable) {
                return@withLock Result.failure(t)
            }
            val finals = mutableListOf<String>()
            var lastPartial = ""
            var firstError: Throwable? = null
            try {
                audioSource.use { src ->
                    val request = speechRecognizerRequest {
                        this.audioSource = src
                    }
                    client.startRecognition(request).collect { response ->
                        when (response) {
                            is SpeechRecognizerResponse.FinalTextResponse -> {
                                val t = response.text.trim()
                                if (t.isNotEmpty()) finals.add(t)
                            }
                            is SpeechRecognizerResponse.PartialTextResponse -> {
                                val p = response.text.trim()
                                if (p.isNotEmpty()) lastPartial = p
                            }
                            is SpeechRecognizerResponse.ErrorResponse -> {
                                firstError = response.e
                            }
                            is SpeechRecognizerResponse.CompletedResponse -> Unit
                            is SpeechRecognizerResponse.AudioLevelResponse -> Unit
                        }
                    }
                }
            } catch (t: Throwable) {
                firstError = t
            }

            val transcript = finals.joinToString(" ").trim().ifBlank { lastPartial }
            val err = firstError
            if (transcript.isNotEmpty()) {
                Result.success(transcript)
            } else if (err != null) {
                Result.failure(err)
            } else {
                Result.success("")
            }
        }
    }

    /**
     * Saves captured 16-bit LE mono PCM audio as a persistent WAV clip inside app-private storage,
     * pruning oldest clips past [MAX_SAVED_CLIPS] so storage stays bounded.
     */
    fun saveUserVoiceClip(pcmBytes: ByteArray, sampleRate: Int): File? {
        if (pcmBytes.size < 640) return null // Ignore tiny <20ms clicks
        return runCatching {
            val dir = File(context.filesDir, VOICE_DIR).apply { mkdirs() }
            val (samples, sr) = VoiceActivityDetector.decodePcmOrWav(pcmBytes, sampleRate)
            if (samples.isEmpty()) return null
            val wavBytes = RobotDspProcessor.encodePcm16ToWav(samples, sr)
            val file = File(dir, "u_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.wav")
            file.writeBytes(wavBytes)
            pruneOldClips(dir)
            file
        }.getOrNull()
    }

    private fun pruneOldClips(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.extension == "wav" } ?: return
        if (files.size <= MAX_SAVED_CLIPS) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_SAVED_CLIPS)
            .forEach { runCatching { it.delete() } }
    }

    fun close() {
        runCatching { recognizer?.close() }
        recognizer = null
    }
}
