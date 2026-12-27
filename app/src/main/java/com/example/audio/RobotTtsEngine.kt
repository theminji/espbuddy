package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.data.DspParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.math.sqrt

data class SynthesisResult(
    val audioId: String,
    val audio: ProcessedRobotAudio,
    val ttsMs: Long,
    val dspMs: Long,
    val engineLabel: String,
    val spokenText: String
)

class RobotTtsEngine(private val context: Context) {

    private var tts: TextToSpeech? = null
    private val readyFlow = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = readyFlow.asStateFlow()

    private val speakingFlow = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = speakingFlow.asStateFlow()

    private val levelFlow = MutableStateFlow(0f)
    val playbackLevel: StateFlow<Float> = levelFlow.asStateFlow()

    private val listeners = ConcurrentHashMap<String, (Boolean) -> Unit>()
    private val cancelPlaybackFlag = AtomicBoolean(false)
    private val synthMutex = Mutex()
    @Volatile
    private var currentTrack: AudioTrack? = null
    @Volatile
    private var targetGain: Float = 1.0f
    @Volatile
    private var currentGain: Float = 1.0f
    private val audioManager by lazy {
        context.applicationContext.getSystemService(AudioManager::class.java)
    }
    @Volatile
    private var commModeActive: Boolean = false
    @Volatile
    private var savedAudioMode: Int = AudioManager.MODE_NORMAL
    @Volatile
    private var savedSpeakerphoneOn: Boolean = false

    init {
        initializeEngine()
    }

    private fun initializeEngine() {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { resultCode ->
                val ok = resultCode == TextToSpeech.SUCCESS
                if (ok) {
                    tts?.language = Locale.US
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            utteranceId?.let { listeners.remove(it)?.invoke(true) }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            utteranceId?.let { listeners.remove(it)?.invoke(false) }
                        }
                        override fun onError(utteranceId: String?, errorCode: Int) {
                            utteranceId?.let { listeners.remove(it)?.invoke(false) }
                        }
                    })
                }
                readyFlow.value = ok
            }
        }
    }

    suspend fun synthesize(
        text: String,
        params: DspParams,
        activeOnnxLabel: String? = null,
        preprocessText: Boolean = true
    ): SynthesisResult = synthesizeInternal(
        text = text,
        params = params,
        activeOnnxLabel = activeOnnxLabel,
        preprocessText = preprocessText,
        isChunk = false,
        addIntroChirp = params.robotChirpEnabled,
        addOutroChirp = params.robotChirpEnabled
    )

    suspend fun synthesizeChunk(
        text: String,
        params: DspParams,
        addIntroChirp: Boolean,
        addOutroChirp: Boolean,
        activeOnnxLabel: String? = null,
        preprocessText: Boolean = true
    ): SynthesisResult = synthesizeInternal(
        text = text,
        params = params,
        activeOnnxLabel = activeOnnxLabel,
        preprocessText = preprocessText,
        isChunk = true,
        addIntroChirp = addIntroChirp,
        addOutroChirp = addOutroChirp
    )

    private suspend fun synthesizeInternal(
        text: String,
        params: DspParams,
        activeOnnxLabel: String?,
        preprocessText: Boolean,
        isChunk: Boolean,
        addIntroChirp: Boolean,
        addOutroChirp: Boolean
    ): SynthesisResult = withContext(Dispatchers.IO) {
        val clean = if (preprocessText) {
            TtsTextNormalizer.normalize(text).ifBlank { "Ready" }
        } else {
            text.replace(Regex("[*_#`~]"), " ").replace(Regex("\\s+"), " ").trim().ifBlank { "Ready" }
        }
        val clipId = UUID.randomUUID().toString().take(8)
        val wavFile = File(context.cacheDir, "bot_tts_$clipId.wav")

        val t0 = System.currentTimeMillis()
        val ok = synthMutex.withLock {
            if (readyFlow.value && tts != null) {
                tts?.setSpeechRate(params.speakingRate.coerceIn(0.65f, 1.8f))
                tts?.setPitch(1.08f)
                withTimeoutOrNull(12_000L) {
                    renderToFile(clean, wavFile, clipId)
                } ?: false
            } else {
                false
            }
        }
        val ttsDuration = System.currentTimeMillis() - t0

        val d0 = System.currentTimeMillis()
        val output = if (ok && wavFile.exists() && wavFile.length() > 44L) {
            val raw = wavFile.readBytes()
            runCatching { wavFile.delete() }
            if (isChunk) {
                RobotDspProcessor.processWavChunkToRobot(
                    inputWavBytes = raw,
                    params = params,
                    addIntroChirp = addIntroChirp,
                    addOutroChirp = addOutroChirp
                )
            } else {
                RobotDspProcessor.processWavToRobot(raw, params)
            }
        } else {
            runCatching { wavFile.delete() }
            RobotDspProcessor.generateChirpOnly(params, excited = true)
        }
        val dspDuration = System.currentTimeMillis() - d0

        val label = when {
            !ok -> "Chirp Fallback (No TTS voice)"
            activeOnnxLabel != null -> "TTS + DSP (ONNX loaded)"
            else -> "Robot DSP 16kHz"
        }

        SynthesisResult(
            audioId = clipId,
            audio = output,
            ttsMs = ttsDuration,
            dspMs = dspDuration,
            engineLabel = label,
            spokenText = clean
        )
    }

    private suspend fun renderToFile(
        text: String,
        file: File,
        id: String
    ): Boolean = suspendCancellableCoroutine { cont ->
        listeners[id] = { success ->
            if (cont.isActive) cont.resume(success)
        }
        cont.invokeOnCancellation {
            listeners.remove(id)
            runCatching { tts?.stop() }
        }
        val code = tts?.synthesizeToFile(text, null, file, id) ?: TextToSpeech.ERROR
        if (code != TextToSpeech.SUCCESS) {
            listeners.remove(id)
            if (cont.isActive) cont.resume(false)
        }
    }

    /**
     * Keeps a single MODE_STREAM AudioTrack open across consecutive sentence chunks so playback
     * starts immediately on chunk 0 without clicks or re-initialization overhead.
     */
    inner class StreamingPlaybackSession(
        private val sampleRate: Int = RobotDspProcessor.TARGET_SAMPLE_RATE,
        private val useVoiceCommunication: Boolean = false
    ) {
        private var player: AudioTrack? = null
        private var started = false

        private fun ensureStarted(): AudioTrack? {
            if (cancelPlaybackFlag.get()) return null
            player?.let { return it }
            val bufSize = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val usage = if (useVoiceCommunication) {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            } else {
                AudioAttributes.USAGE_MEDIA
            }

            val created = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufSize)
                .build()

            if (useVoiceCommunication) {
                enterCommAudioMode()
            }

            player = created
            currentTrack = created
            runCatching { created.setVolume(currentGain.coerceIn(0f, 1f)) }
            speakingFlow.value = true
            created.play()
            started = true
            return created
        }

        suspend fun writeChunk(audio: ProcessedRobotAudio) = withContext(Dispatchers.IO) {
            if (audio.pcmSamples.isEmpty() || cancelPlaybackFlag.get()) return@withContext
            val track = ensureStarted() ?: return@withContext
            val step = 800
            var pos = 0
            while (!cancelPlaybackFlag.get() && pos < audio.pcmSamples.size) {
                val end = min(audio.pcmSamples.size, pos + step)
                val count = end - pos
                var energy = 0.0
                for (i in pos until end) {
                    val sample = audio.pcmSamples[i] / 32768.0
                    energy += sample * sample
                }
                // Smoothly ramp AudioTrack volume toward targetGain (no click/pop during duck/restore)
                val desired = targetGain.coerceIn(0.02f, 1.0f)
                val cur = currentGain
                if (kotlin.math.abs(cur - desired) > 0.01f) {
                    val alpha = if (desired < cur) 0.45f else 0.20f // duck fast, restore smoothly
                    val next = cur + (desired - cur) * alpha
                    currentGain = if (kotlin.math.abs(next - desired) <= 0.01f) desired else next
                    runCatching { track.setVolume(currentGain) }
                }
                levelFlow.value = (sqrt(energy / count).toFloat() * 3.0f * currentGain).coerceIn(0f, 1f)
                track.write(audio.pcmSamples, pos, count)
                pos = end
            }
        }

        suspend fun close() = withContext(Dispatchers.IO) {
            if (started && !cancelPlaybackFlag.get()) delay(90)
            player?.let { track ->
                runCatching {
                    track.pause()
                    track.flush()
                    track.stop()
                    track.release()
                }
                if (currentTrack === track) currentTrack = null
            }
            player = null
            started = false
            targetGain = 1.0f
            currentGain = 1.0f
            levelFlow.value = 0f
            speakingFlow.value = false
            if (useVoiceCommunication) {
                restoreCommAudioMode()
            }
        }
    }

    fun setDucking(ducked: Boolean, duckVolume: Float = 0.20f) {
        val desired = if (ducked) duckVolume.coerceIn(0.05f, 0.6f) else 1.0f
        targetGain = desired
        // Apply an immediate partial nudge for instant perceived ducking without abrupt cut
        if (ducked) {
            currentGain = desired
            runCatching { currentTrack?.setVolume(desired) }
        }
    }

    fun openStreamingPlayback(
        sampleRate: Int = RobotDspProcessor.TARGET_SAMPLE_RATE,
        useVoiceCommunication: Boolean = false
    ): StreamingPlaybackSession {
        stopPlayback()
        cancelPlaybackFlag.set(false)
        targetGain = 1.0f
        currentGain = 1.0f
        return StreamingPlaybackSession(sampleRate, useVoiceCommunication)
    }

    suspend fun playProcessedAudio(audio: ProcessedRobotAudio, useVoiceCommunication: Boolean = false) {
        val session = openStreamingPlayback(audio.sampleRate, useVoiceCommunication)
        try {
            session.writeChunk(audio)
        } finally {
            session.close()
        }
    }

    fun stopPlayback() {
        cancelPlaybackFlag.set(true)
        targetGain = 1.0f
        currentGain = 1.0f
        currentTrack?.let { player ->
            runCatching {
                player.pause()
                player.flush()
                player.stop()
                player.release()
            }
        }
        currentTrack = null
        levelFlow.value = 0f
        speakingFlow.value = false
        restoreCommAudioMode()
    }

    private fun enterCommAudioMode() {
        val am = audioManager ?: return
        if (commModeActive) return
        runCatching {
            savedAudioMode = am.mode
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            val hasExternalOutput = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            }
            if (!hasExternalOutput) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speaker = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speaker != null) {
                        am.setCommunicationDevice(speaker)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    savedSpeakerphoneOn = am.isSpeakerphoneOn
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = true
                }
            }
            commModeActive = true
        }
    }

    private fun restoreCommAudioMode() {
        val am = audioManager ?: return
        if (!commModeActive) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = savedSpeakerphoneOn
            }
            am.mode = savedAudioMode
        }
        commModeActive = false
    }

    fun shutdown() {
        stopPlayback()
        listeners.clear()
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        readyFlow.value = false
    }
}
