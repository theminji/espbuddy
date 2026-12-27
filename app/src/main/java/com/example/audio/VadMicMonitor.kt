package com.example.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class VadTelemetry(
    val isMonitoring: Boolean = false,
    val state: VadState = VadState.IDLE,
    val isSpeech: Boolean = false,
    val energyDbfs: Float = -72f,
    val noiseFloorDbfs: Float = -54f,
    val thresholdDbfs: Float = -46f,
    val zcr: Float = 0f,
    val speechDurationMs: Long = 0L,
    val silenceDurationMs: Long = 0L,
    val completedUtterances: Int = 0,
    val error: String? = null
)

/**
 * Captures real 16kHz mono 16-bit PCM frames from AudioRecord and feeds them through
 * VoiceActivityDetector for live telemetry and optional hands-free ASR triggering.
 */
class VadMicMonitor(
    private val scope: CoroutineScope,
    private val onSpeechTriggered: () -> Unit,
    private val onSpeechEnded: () -> Unit,
    private val onUtteranceCaptured: (ByteArray, Int) -> Unit = { _, _ -> }
) {
    private val detector = VoiceActivityDetector()
    private var captureJob: Job? = null
    @Volatile
    private var audioRecord: AudioRecord? = null

    private val _telemetry = MutableStateFlow(VadTelemetry())
    val telemetry: StateFlow<VadTelemetry> = _telemetry.asStateFlow()

    companion object {
        private const val PRE_ROLL_MAX_FRAMES = 25 // ~750 ms pre-roll so first syllable isn't clipped
        private const val UTTERANCE_MAX_FRAMES = 500 // ~15 s cap
    }

    fun updateConfig(config: VadConfig) {
        detector.config = config
    }

    @SuppressLint("MissingPermission")
    fun start(config: VadConfig) {
        if (captureJob?.isActive == true) {
            detector.config = config
            return
        }
        detector.config = config
        detector.reset()

        val sampleRate = config.sampleRate
        val frameSize = ((sampleRate * config.frameMs) / 1000).coerceAtLeast(160)
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(frameSize * 4)

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )
        } catch (t: Throwable) {
            _telemetry.value = VadTelemetry(error = t.localizedMessage ?: "AudioRecord init failed.")
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            _telemetry.value = VadTelemetry(error = "Microphone could not initialize for VAD.")
            return
        }

        audioRecord = record
        captureJob = scope.launch(Dispatchers.IO) {
            val frameBuf = ShortArray(frameSize)
            val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_MAX_FRAMES + 2)
            val utterance = mutableListOf<ByteArray>()
            var capturingUtterance = false
            var utterances = _telemetry.value.completedUtterances
            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    _telemetry.value = _telemetry.value.copy(
                        isMonitoring = false,
                        error = "Mic busy — could not start VAD."
                    )
                    return@launch
                }
                _telemetry.value = _telemetry.value.copy(isMonitoring = true, error = null)

                while (isActive) {
                    val read = record.read(frameBuf, 0, frameBuf.size)
                    if (read <= 0) continue

                    val result = detector.processFrame(frameBuf, read)
                    if (result.triggeredEnd) utterances++

                    if (detector.config.autoTriggerAsr) {
                        val frameBytes = shortsToLeBytes(frameBuf, read)
                        if (result.state == VadState.IDLE && !capturingUtterance) {
                            if (preRoll.size >= PRE_ROLL_MAX_FRAMES) preRoll.removeFirst()
                            preRoll.addLast(frameBytes)
                        } else if (!capturingUtterance && (result.state == VadState.ONSET || result.state == VadState.SPEECH)) {
                            capturingUtterance = true
                            utterance.clear()
                            utterance.addAll(preRoll)
                            utterance.add(frameBytes)
                        } else if (capturingUtterance) {
                            if (utterance.size < UTTERANCE_MAX_FRAMES) {
                                utterance.add(frameBytes)
                            }
                            if (result.state == VadState.IDLE && !result.triggeredEnd) {
                                // False onset (too short to become SPEECH) — fold back into pre-roll
                                capturingUtterance = false
                                utterance.clear()
                                if (preRoll.size >= PRE_ROLL_MAX_FRAMES) preRoll.removeFirst()
                                preRoll.addLast(frameBytes)
                            }
                        }
                    } else if (capturingUtterance || preRoll.isNotEmpty()) {
                        capturingUtterance = false
                        utterance.clear()
                        preRoll.clear()
                    }

                    _telemetry.value = VadTelemetry(
                        isMonitoring = true,
                        state = result.state,
                        isSpeech = result.isSpeechFrame,
                        energyDbfs = result.energyDbfs,
                        noiseFloorDbfs = result.noiseFloorDbfs,
                        thresholdDbfs = result.thresholdDbfs,
                        zcr = result.zcr,
                        speechDurationMs = result.speechDurationMs,
                        silenceDurationMs = result.silenceDurationMs,
                        completedUtterances = utterances,
                        error = null
                    )

                    if (result.triggeredStart) {
                        onSpeechTriggered()
                    }
                    if (result.triggeredEnd) {
                        if (capturingUtterance && utterance.isNotEmpty()) {
                            val merged = mergeChunks(utterance)
                            capturingUtterance = false
                            utterance.clear()
                            preRoll.clear()
                            onUtteranceCaptured(merged, sampleRate)
                        }
                        onSpeechEnded()
                    }
                }
            } catch (t: Throwable) {
                _telemetry.value = _telemetry.value.copy(
                    isMonitoring = false,
                    error = t.localizedMessage ?: "VAD capture stopped."
                )
            } finally {
                runCatching {
                    record.stop()
                    record.release()
                }
                if (audioRecord === record) audioRecord = null
                _telemetry.value = _telemetry.value.copy(isMonitoring = false, state = VadState.IDLE, isSpeech = false)
            }
        }
    }

    fun stop() {
        captureJob?.cancel()
        captureJob = null
        audioRecord?.let { r ->
            runCatching {
                r.stop()
                r.release()
            }
        }
        audioRecord = null
        _telemetry.value = _telemetry.value.copy(isMonitoring = false, state = VadState.IDLE, isSpeech = false)
    }

    private fun shortsToLeBytes(src: ShortArray, count: Int): ByteArray {
        val bb = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) bb.putShort(src[i])
        return bb.array()
    }

    private fun mergeChunks(chunks: List<ByteArray>): ByteArray {
        val total = chunks.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (c in chunks) {
            c.copyInto(out, offset)
            offset += c.size
        }
        return out
    }
}
