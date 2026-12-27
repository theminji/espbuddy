package com.example.audio

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

@Serializable
data class VadConfig(
    val enabled: Boolean = true,
    val sampleRate: Int = 16000,
    val frameMs: Int = 30,
    val marginDb: Float = 8.0f,        // dB above adaptive noise floor to classify speech
    val minEnergyDbfs: Float = -46.0f, // absolute lower gate to avoid digital floor hiss
    val onsetMs: Int = 120,            // continuous speech needed to enter SPEECH state
    val endSilenceMs: Int = 850,       // trailing silence before emitting END_OF_SPEECH
    val maxUtteranceMs: Int = 15000,
    val zcrMin: Float = 0.02f,         // filters DC/very low desk thumps
    val zcrMax: Float = 0.48f,         // filters pure white-noise hiss
    val autoTriggerAsr: Boolean = false,
    val maxNoiseFloorDbfs: Float = -20f,
    val floorUpAlpha: Float = 0.025f,
    val onsetHangoverMs: Int = 0
)

enum class VadState {
    IDLE,
    ONSET,
    SPEECH,
    TRAILING_SILENCE,
    END_OF_SPEECH
}

data class VadFrameResult(
    val state: VadState,
    val isSpeechFrame: Boolean,
    val energyDbfs: Float,
    val noiseFloorDbfs: Float,
    val thresholdDbfs: Float,
    val zcr: Float,
    val speechDurationMs: Long,
    val silenceDurationMs: Long,
    val triggeredStart: Boolean,
    val triggeredEnd: Boolean
)

@Serializable
data class VadSegment(
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long
)

@Serializable
data class VadBufferReport(
    val speechDetected: Boolean,
    val vadState: String,
    val shouldStopStreaming: Boolean,
    val peakDbfs: Float,
    val noiseFloorDbfs: Float,
    val thresholdDbfs: Float,
    val totalDurationMs: Long,
    val speechDurationMs: Long,
    val trailingSilenceMs: Long,
    val segments: List<VadSegment>
)

/**
 * Pure Kotlin real-time Voice Activity Detector for 16kHz mono 16-bit PCM audio.
 * Combines short-time RMS energy (dBFS), an adaptive noise floor tracker, zero-crossing rate
 * filtering, and onset/hangover state transitions so it handles room noise reliably.
 */
class VoiceActivityDetector(
    @Volatile var config: VadConfig = VadConfig()
) {
    private var state: VadState = VadState.IDLE
    private var noiseFloorDbfs: Float = -54f
    private var onsetAccumMs: Long = 0L
    private var onsetSilenceMs: Long = 0L
    private var speechAccumMs: Long = 0L
    private var silenceAccumMs: Long = 0L

    fun reset() {
        state = VadState.IDLE
        noiseFloorDbfs = -54f
        onsetAccumMs = 0L
        onsetSilenceMs = 0L
        speechAccumMs = 0L
        silenceAccumMs = 0L
    }

    fun seedNoiseFloor(dbfs: Float) {
        val cfg = config
        noiseFloorDbfs = dbfs.coerceIn(-75f, cfg.maxNoiseFloorDbfs.coerceIn(-50f, -15f))
        state = VadState.IDLE
        onsetAccumMs = 0L
        onsetSilenceMs = 0L
        speechAccumMs = 0L
        silenceAccumMs = 0L
    }

    fun processFrame(samples: ShortArray, count: Int = samples.size): VadFrameResult {
        val cfg = config
        val n = count.coerceIn(1, samples.size)
        val frameMs = ((n * 1000L) / max(1, cfg.sampleRate)).coerceAtLeast(1L)

        var sumSq = 0.0
        var zeroCrossings = 0
        var prev = samples[0].toInt()
        for (i in 0 until n) {
            val s = samples[i].toInt()
            val norm = s / 32768.0
            sumSq += norm * norm
            if ((s >= 0 && prev < 0) || (s < 0 && prev >= 0)) {
                zeroCrossings++
            }
            prev = s
        }

        val rms = sqrt(sumSq / n).coerceAtLeast(1e-6)
        val energyDbfs = (20.0 * log10(rms)).toFloat().coerceIn(-96f, 0f)
        val zcr = zeroCrossings.toFloat() / n.toFloat()

        // Slowly adapt noise floor only while firmly idle (never climb on user's own onset frames)
        if (state == VadState.IDLE) {
            val alpha = if (energyDbfs < noiseFloorDbfs) 0.18f else cfg.floorUpAlpha.coerceIn(0.002f, 0.1f)
            noiseFloorDbfs = (noiseFloorDbfs * (1f - alpha) + energyDbfs * alpha)
                .coerceIn(-75f, cfg.maxNoiseFloorDbfs.coerceIn(-50f, -15f))
        }

        val thresholdDbfs = max(cfg.minEnergyDbfs, noiseFloorDbfs + cfg.marginDb)
        val energyHit = energyDbfs >= thresholdDbfs
        val zcrOk = zcr in cfg.zcrMin..cfg.zcrMax
        // Strong energy overrides ZCR gate for loud vowels
        val isSpeechFrame = energyHit && (zcrOk || energyDbfs >= thresholdDbfs + 8f)

        var triggeredStart = false
        var triggeredEnd = false

        when (state) {
            VadState.IDLE, VadState.END_OF_SPEECH -> {
                if (isSpeechFrame) {
                    state = VadState.ONSET
                    onsetAccumMs = frameMs
                    onsetSilenceMs = 0L
                    speechAccumMs = frameMs
                    silenceAccumMs = 0L
                    if (onsetAccumMs >= cfg.onsetMs) {
                        state = VadState.SPEECH
                        triggeredStart = true
                    }
                } else {
                    state = VadState.IDLE
                    onsetAccumMs = 0L
                    onsetSilenceMs = 0L
                    speechAccumMs = 0L
                    silenceAccumMs = 0L
                }
            }

            VadState.ONSET -> {
                if (isSpeechFrame) {
                    onsetAccumMs += frameMs
                    onsetSilenceMs = 0L
                    speechAccumMs += frameMs
                    if (onsetAccumMs >= cfg.onsetMs) {
                        state = VadState.SPEECH
                        triggeredStart = true
                    }
                } else {
                    onsetSilenceMs += frameMs
                    if (cfg.onsetHangoverMs > 0 && onsetSilenceMs <= cfg.onsetHangoverMs) {
                        // Tolerate brief consonant/stop closures inside a word like "s-[gap]-top"
                        speechAccumMs += frameMs
                    } else {
                        state = VadState.IDLE
                        onsetAccumMs = 0L
                        onsetSilenceMs = 0L
                        speechAccumMs = 0L
                    }
                }
            }

            VadState.SPEECH -> {
                speechAccumMs += frameMs
                if (isSpeechFrame) {
                    silenceAccumMs = 0L
                } else {
                    state = VadState.TRAILING_SILENCE
                    silenceAccumMs = frameMs
                }
                if ((!isSpeechFrame && silenceAccumMs >= cfg.endSilenceMs) || speechAccumMs >= cfg.maxUtteranceMs) {
                    state = VadState.END_OF_SPEECH
                    triggeredEnd = true
                }
            }

            VadState.TRAILING_SILENCE -> {
                speechAccumMs += frameMs
                if (isSpeechFrame) {
                    state = VadState.SPEECH
                    silenceAccumMs = 0L
                } else {
                    silenceAccumMs += frameMs
                    if (silenceAccumMs >= cfg.endSilenceMs || speechAccumMs >= cfg.maxUtteranceMs) {
                        state = VadState.END_OF_SPEECH
                        triggeredEnd = true
                    }
                }
            }
        }

        return VadFrameResult(
            state = state,
            isSpeechFrame = isSpeechFrame,
            energyDbfs = energyDbfs,
            noiseFloorDbfs = noiseFloorDbfs,
            thresholdDbfs = thresholdDbfs,
            zcr = zcr,
            speechDurationMs = speechAccumMs,
            silenceDurationMs = silenceAccumMs,
            triggeredStart = triggeredStart,
            triggeredEnd = triggeredEnd
        )
    }

    companion object {
        /**
         * Stateless analysis for uploaded ESP32 PCM or WAV packets.
         * Returns detected speech segments, noise floor, and end-of-speech recommendation.
         */
        fun analyzeAudioBuffer(bytes: ByteArray, config: VadConfig = VadConfig()): VadBufferReport {
            val (samples, sampleRate) = decodePcmOrWav(bytes, config.sampleRate)
            if (samples.isEmpty()) {
                return VadBufferReport(
                    speechDetected = false,
                    vadState = VadState.IDLE.name,
                    shouldStopStreaming = false,
                    peakDbfs = -96f,
                    noiseFloorDbfs = -54f,
                    thresholdDbfs = config.minEnergyDbfs,
                    totalDurationMs = 0L,
                    speechDurationMs = 0L,
                    trailingSilenceMs = 0L,
                    segments = emptyList()
                )
            }

            val detector = VoiceActivityDetector(config.copy(sampleRate = sampleRate))
            val frameSize = max(1, (sampleRate * config.frameMs) / 1000)
            val segments = mutableListOf<VadSegment>()

            var peakDbfs = -96f
            var lastResult: VadFrameResult? = null
            var activeStartMs: Long? = null
            var ended = false
            var totalSpeechMs = 0L
            var pos = 0

            while (pos < samples.size) {
                val end = minOf(samples.size, pos + frameSize)
                val slice = samples.copyOfRange(pos, end)
                val frameEndMs = (end * 1000L) / sampleRate
                val res = detector.processFrame(slice, slice.size)
                // An upload can contain more silent frames after the detector returns to idle.
                if (res.isSpeechFrame) ended = false
                if (res.triggeredEnd) ended = true
                lastResult = res
                if (res.energyDbfs > peakDbfs) peakDbfs = res.energyDbfs
                if (res.isSpeechFrame) totalSpeechMs += ((slice.size * 1000L) / sampleRate)

                if (res.triggeredStart && activeStartMs == null) {
                    activeStartMs = (frameEndMs - res.speechDurationMs).coerceAtLeast(0L)
                }
                if (res.triggeredEnd && activeStartMs != null) {
                    val segEnd = (frameEndMs - res.silenceDurationMs).coerceAtLeast(activeStartMs)
                    segments.add(VadSegment(activeStartMs, segEnd, segEnd - activeStartMs))
                    activeStartMs = null
                }
                pos = end
            }

            val totalMs = (samples.size * 1000L) / sampleRate
            if (activeStartMs != null) {
                segments.add(VadSegment(activeStartMs, totalMs, totalMs - activeStartMs))
            }

            val finalState = if (ended) VadState.END_OF_SPEECH else lastResult?.state ?: VadState.IDLE
            val speechDetected = segments.isNotEmpty() || totalSpeechMs >= config.onsetMs
            val shouldStop = finalState == VadState.END_OF_SPEECH

            return VadBufferReport(
                speechDetected = speechDetected,
                vadState = finalState.name,
                shouldStopStreaming = shouldStop,
                peakDbfs = peakDbfs,
                noiseFloorDbfs = lastResult?.noiseFloorDbfs ?: -54f,
                thresholdDbfs = lastResult?.thresholdDbfs ?: config.minEnergyDbfs,
                totalDurationMs = totalMs,
                speechDurationMs = totalSpeechMs,
                trailingSilenceMs = if (ended) totalMs - segments.last().endMs else lastResult?.silenceDurationMs ?: 0L,
                segments = segments
            )
        }

        fun decodePcmOrWav(bytes: ByteArray, defaultSampleRate: Int): Pair<ShortArray, Int> {
            val (buffer, sampleRate) = RobotDspProcessor.pcmData(bytes, defaultSampleRate)
            val samples = ShortArray(buffer.remaining() / 2)
            buffer.asShortBuffer().get(samples)
            return samples to sampleRate
        }
    }
}
