package com.example.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vosk.Recognizer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt

@Serializable
data class BargeInConfig(
    val enabled: Boolean = false,
    val useAecAndNs: Boolean = true,
    val duckVolume: Float = 0.20f,
    val marginDb: Float = 11.0f,
    val onsetMs: Int = 280,
    val confirmTimeoutMs: Long = 1600L,
    val requireKeyword: Boolean = true,
    val stopKeywords: String = DEFAULT_STOP_KEYWORDS,
    val wakePhrase: String = "",
    val allowVoiceCancelWithoutVosk: Boolean = false,
    val autoResumeListeningAfterInterrupt: Boolean = true
) {
    fun parsedGrammarPhrases(): List<String> {
        val base = stopKeywords.split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        val wake = wakePhrase.trim().lowercase().takeIf { it.isNotEmpty() }
        return buildList {
            if (wake != null) add(wake)
            addAll(base)
        }.distinct()
    }

    companion object {
        const val DEFAULT_STOP_KEYWORDS = "stop, wait, hold on, quiet, cancel, pause, never mind"
    }
}

enum class BargeInState(val label: String) {
    OFF("OFF"),
    STANDBY("READY"),
    ARMED("ARMED"),
    DUCKED("DUCKED"),
    INTERRUPTED("CUT IN")
}

data class BargeInTelemetry(
    val state: BargeInState = BargeInState.OFF,
    val aecAvailable: Boolean = AcousticEchoCanceler.isAvailable(),
    val aecActive: Boolean = false,
    val nsActive: Boolean = false,
    val voskGrammarActive: Boolean = false,
    val ducked: Boolean = false,
    val energyDbfs: Float = -72f,
    val thresholdDbfs: Float = -42f,
    val lastMatchedKeyword: String? = null,
    val interruptCount: Int = 0,
    val error: String? = null
)

/**
 * Hands-free voice barge-in engine designed to avoid self-triggering, noise, and background chat:
 *
 * 1. Echo cancellation: captures via [MediaRecorder.AudioSource.VOICE_COMMUNICATION] with
 *    hardware [AcousticEchoCanceler] + [NoiseSuppressor] when available.
 * 2. Bandpass speech conditioning (220 Hz - 3.6 kHz) + stricter adaptive VAD threshold.
 * 3. Two-stage duck-then-cancel: initial post-AEC VAD hit smoothly ducks TTS volume instead
 *    of harshly cutting audio; cancellation only fires once confirmed by the constrained Vosk
 *    stop-word / wake-phrase grammar (rejecting unrelated background conversations), or by
 *    strict sustained-speech fallback if explicitly enabled without Vosk.
 */
class BargeInEngine(
    private val scope: CoroutineScope,
    private val voskEngine: VoskAsrEngine,
    private val onDuckChanged: (ducked: Boolean, duckVolume: Float) -> Unit,
    private val onInterruptConfirmed: (matchedKeyword: String) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var monitorJob: Job? = null
    @Volatile
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var activeAec: AcousticEchoCanceler? = null
    @Volatile
    private var activeNs: NoiseSuppressor? = null
    @Volatile
    private var activeAgc: AutomaticGainControl? = null
    @Volatile
    private var currentConfig: BargeInConfig = BargeInConfig()
    @Volatile
    private var isDucked = false

    private val _telemetry = MutableStateFlow(
        BargeInTelemetry(aecAvailable = AcousticEchoCanceler.isAvailable())
    )
    val telemetry: StateFlow<BargeInTelemetry> = _telemetry.asStateFlow()

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val FRAME_MS = 30
        private const val PRE_ROLL_FRAMES = 30 // ~900 ms ring buffer so Vosk catches start of "stop"
        private const val MIN_BARGE_ENERGY_DBFS = -45f
        private const val FALLBACK_CONFIRM_MS = 240L
        private const val DUCK_CONFIRM_MARGIN_RELAX_DB = 3.5f
        private const val DUCK_SILENCE_HANGOVER_FRAMES = 4 // ~120 ms gap tolerance between syllables
        private const val MAX_CONSECUTIVE_READ_ERRORS = 5
    }

    fun updateConfig(config: BargeInConfig) {
        currentConfig = config
        if (!config.enabled) {
            stop(keepStandby = false)
        } else if (monitorJob?.isActive != true && _telemetry.value.state == BargeInState.OFF) {
            _telemetry.value = _telemetry.value.copy(state = BargeInState.STANDBY, error = null)
        }
    }

    @SuppressLint("MissingPermission")
    fun startArming(config: BargeInConfig) {
        currentConfig = config
        if (!config.enabled) {
            stop(keepStandby = false)
            return
        }
        if (monitorJob?.isActive == true) return

        val frameSamples = ((SAMPLE_RATE * FRAME_MS) / 1000).coerceAtLeast(160)
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(frameSamples * 6)

        val audioSource = if (config.useAecAndNs) {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }

        val record = try {
            AudioRecord(
                audioSource,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )
        } catch (t: Throwable) {
            _telemetry.value = _telemetry.value.copy(
                state = BargeInState.STANDBY,
                error = t.localizedMessage ?: "Barge-in mic init failed."
            )
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            _telemetry.value = _telemetry.value.copy(
                state = BargeInState.STANDBY,
                error = "Could not initialize barge-in AudioRecord."
            )
            return
        }

        var aecActive = false
        var nsActive = false
        if (config.useAecAndNs) {
            val sessionId = record.audioSessionId
            if (AcousticEchoCanceler.isAvailable()) {
                runCatching {
                    activeAec = AcousticEchoCanceler.create(sessionId)?.apply {
                        enabled = true
                        aecActive = enabled
                    }
                }
            }
            if (NoiseSuppressor.isAvailable()) {
                runCatching {
                    activeNs = NoiseSuppressor.create(sessionId)?.apply {
                        enabled = true
                        nsActive = enabled
                    }
                }
            }
            // Avoid AGC: it boosts room noise and residual TTS bleed, collapsing SNR margin.
        }

        audioRecord = record
        monitorJob = scope.launch(Dispatchers.IO) {
            val rawBuf = ShortArray(frameSamples)
            val filteredBuf = ShortArray(frameSamples)
            val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES + 2)
            val bandpass = SpeechBandpassFilter(SAMPLE_RATE.toFloat())
            val vad = VoiceActivityDetector(
                VadConfig(
                    enabled = true,
                    sampleRate = SAMPLE_RATE,
                    frameMs = FRAME_MS,
                    marginDb = config.marginDb,
                    minEnergyDbfs = MIN_BARGE_ENERGY_DBFS,
                    onsetMs = config.onsetMs,
                    endSilenceMs = 500,
                    maxUtteranceMs = 5000,
                    zcrMin = 0.018f,
                    zcrMax = 0.48f,
                    maxNoiseFloorDbfs = if (aecActive) -32f else -28f,
                    floorUpAlpha = 0.012f
                )
            )

            var grammarRecognizer: Recognizer? = null
            val phrases = config.parsedGrammarPhrases()
            val wantKeyword = config.requireKeyword && phrases.isNotEmpty()
            if (wantKeyword) {
                grammarRecognizer = voskEngine.openGrammarRecognizer(phrases)
            }
            val grammarActive = grammarRecognizer != null
            val allowedSet = phrases.toSet()

            var duckedSinceMs = 0L
            var sustainedSpeechSinceDuckMs = 0L
            var duckSilenceStreak = 0
            var consecutiveReadErrors = 0
            var interrupts = _telemetry.value.interruptCount
            var lastEnergyEmitMs = 0L

            try {
                record.startRecording()
                setDucked(false, config.duckVolume)
                _telemetry.value = BargeInTelemetry(
                    state = BargeInState.ARMED,
                    aecAvailable = AcousticEchoCanceler.isAvailable(),
                    aecActive = aecActive,
                    nsActive = nsActive,
                    voskGrammarActive = grammarActive,
                    ducked = false,
                    interruptCount = interrupts,
                    lastMatchedKeyword = _telemetry.value.lastMatchedKeyword
                )

                while (isActive && currentConfig.enabled) {
                    val read = record.read(rawBuf, 0, rawBuf.size)
                    if (read < 0) {
                        consecutiveReadErrors++
                        if (consecutiveReadErrors >= MAX_CONSECUTIVE_READ_ERRORS) {
                            _telemetry.value = _telemetry.value.copy(
                                error = "Barge-in mic read error ($read)"
                            )
                            break
                        }
                        continue
                    }
                    if (read == 0) continue
                    consecutiveReadErrors = 0

                    val cfg = currentConfig
                    vad.config = vad.config.copy(
                        marginDb = cfg.marginDb,
                        onsetMs = cfg.onsetMs
                    )

                    // Light speech-band conditioning (120 Hz - 3.8 kHz) strips rumble/hiss while keeping fundamentals.
                    bandpass.filterInto(rawBuf, filteredBuf, read)
                    val vadRes = vad.processFrame(filteredBuf, read)
                    val frameBytes = shortsToLeBytes(rawBuf, read)
                    val now = System.currentTimeMillis()

                    if (!isDucked) {
                        if (preRoll.size >= PRE_ROLL_FRAMES) preRoll.removeFirst()
                        preRoll.addLast(frameBytes)

                        if (vadRes.triggeredStart) {
                            // Stage 1: smoothly duck TTS volume instead of abruptly cancelling.
                            setDucked(true, cfg.duckVolume)
                            duckedSinceMs = now
                            sustainedSpeechSinceDuckMs = if (vadRes.isSpeechFrame) FRAME_MS.toLong() else 0L
                            duckSilenceStreak = 0
                            // Replay pre-roll audio into Vosk so the start of "stop"/"wait" isn't clipped.
                            grammarRecognizer?.let { rec ->
                                runCatching { rec.reset() }
                                for (chunk in preRoll) {
                                    rec.acceptWaveForm(chunk, chunk.size)
                                }
                            }
                            _telemetry.value = _telemetry.value.copy(
                                state = BargeInState.DUCKED,
                                ducked = true,
                                energyDbfs = vadRes.energyDbfs,
                                thresholdDbfs = vadRes.thresholdDbfs
                            )
                        }
                    } else {
                        // Once TTS is ducked, speaker echo drops significantly so allow a slightly relaxed confirm gate
                        // plus a brief syllable-gap hangover so short words like "wait" or "hold on" reliably trigger.
                        val confirmThreshold = (vadRes.thresholdDbfs - DUCK_CONFIRM_MARGIN_RELAX_DB)
                            .coerceAtLeast(MIN_BARGE_ENERGY_DBFS)
                        val isConfirmedVoiceFrame = vadRes.isSpeechFrame || vadRes.energyDbfs >= confirmThreshold
                        if (isConfirmedVoiceFrame) {
                            sustainedSpeechSinceDuckMs += FRAME_MS
                            duckSilenceStreak = 0
                        } else {
                            duckSilenceStreak++
                            if (duckSilenceStreak > DUCK_SILENCE_HANGOVER_FRAMES) {
                                sustainedSpeechSinceDuckMs = (sustainedSpeechSinceDuckMs - FRAME_MS).coerceAtLeast(0L)
                            }
                        }

                        var matched: String? = null
                        if (grammarRecognizer != null) {
                            val accepted = grammarRecognizer.acceptWaveForm(frameBytes, frameBytes.size)
                            val rawText = if (accepted) {
                                parseVoskField(grammarRecognizer.result, "text")
                            } else {
                                parseVoskField(grammarRecognizer.partialResult, "partial")
                            }
                            matched = findMatchedPhrase(rawText, allowedSet)
                        } else if (!cfg.requireKeyword || cfg.allowVoiceCancelWithoutVosk) {
                            if (sustainedSpeechSinceDuckMs >= FALLBACK_CONFIRM_MS) {
                                matched = "voice"
                            }
                        }

                        if (matched != null) {
                            // Stage 2: confirmed barge-in!
                            interrupts++
                            setDucked(false, cfg.duckVolume)
                            _telemetry.value = _telemetry.value.copy(
                                state = BargeInState.INTERRUPTED,
                                ducked = false,
                                lastMatchedKeyword = matched,
                                interruptCount = interrupts,
                                energyDbfs = vadRes.energyDbfs,
                                thresholdDbfs = vadRes.thresholdDbfs
                            )
                            onInterruptConfirmed(matched)
                            break
                        }

                        // No confirmation within timeout -> smoothly restore TTS volume!
                        if (now - duckedSinceMs >= cfg.confirmTimeoutMs) {
                            setDucked(false, cfg.duckVolume)
                            preRoll.clear()
                            vad.reset()
                            _telemetry.value = _telemetry.value.copy(
                                state = BargeInState.ARMED,
                                ducked = false
                            )
                        }
                    }

                    if (now - lastEnergyEmitMs >= 100L) {
                        lastEnergyEmitMs = now
                        _telemetry.value = _telemetry.value.copy(
                            energyDbfs = vadRes.energyDbfs,
                            thresholdDbfs = vadRes.thresholdDbfs
                        )
                    }
                }
            } catch (t: Throwable) {
                _telemetry.value = _telemetry.value.copy(
                    state = if (currentConfig.enabled) BargeInState.STANDBY else BargeInState.OFF,
                    ducked = false,
                    error = t.localizedMessage ?: "Barge-in monitor stopped."
                )
            } finally {
                runCatching { grammarRecognizer?.close() }
                setDucked(false, currentConfig.duckVolume)
                releaseAudioObjects(record)
                val nextState = when {
                    !currentConfig.enabled -> BargeInState.OFF
                    _telemetry.value.state == BargeInState.INTERRUPTED -> BargeInState.INTERRUPTED
                    else -> BargeInState.STANDBY
                }
                _telemetry.value = _telemetry.value.copy(
                    state = nextState,
                    aecActive = false,
                    nsActive = false,
                    voskGrammarActive = false,
                    ducked = false
                )
            }
        }
    }

    fun stop(keepStandby: Boolean = currentConfig.enabled) {
        monitorJob?.cancel()
        monitorJob = null
        setDucked(false, currentConfig.duckVolume)
        audioRecord?.let { releaseAudioObjects(it) }
        _telemetry.value = _telemetry.value.copy(
            state = if (keepStandby && currentConfig.enabled) BargeInState.STANDBY else BargeInState.OFF,
            aecActive = false,
            nsActive = false,
            voskGrammarActive = false,
            ducked = false
        )
    }

    private fun setDucked(ducked: Boolean, volume: Float) {
        if (isDucked != ducked) {
            isDucked = ducked
            onDuckChanged(ducked, volume)
        }
    }

    private fun releaseAudioObjects(record: AudioRecord) {
        runCatching { activeAec?.release() }
        activeAec = null
        runCatching { activeNs?.release() }
        activeNs = null
        runCatching { activeAgc?.release() }
        activeAgc = null
        runCatching {
            record.stop()
            record.release()
        }
        if (audioRecord === record) audioRecord = null
    }

    private fun findMatchedPhrase(raw: String, allowed: Set<String>): String? {
        val clean = raw.lowercase()
            .replace("[unk]", "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isEmpty()) return null
        return allowed.firstOrNull { phrase ->
            clean == phrase ||
                clean.startsWith("$phrase ") ||
                clean.endsWith(" $phrase") ||
                clean.contains(" $phrase ")
        }
    }

    private fun parseVoskField(rawJson: String, field: String): String {
        return runCatching {
            json.parseToJsonElement(rawJson).jsonObject[field]?.jsonPrimitive?.contentOrNull.orEmpty()
        }.getOrDefault("")
    }

    private fun shortsToLeBytes(src: ShortArray, count: Int): ByteArray {
        val bb = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) bb.putShort(src[i])
        return bb.array()
    }

    /**
     * Lightweight 1-pole speech-band filter (~120 Hz HPF + ~3.8 kHz LPF) to strip low desk
     * thumps and high-frequency hiss while preserving male and female vocal fundamentals.
     */
    private class SpeechBandpassFilter(sampleRate: Float) {
        private val hpRc = 1.0f / (2f * PI.toFloat() * 120f)
        private val dt = 1.0f / sampleRate
        private val hpAlpha = hpRc / (hpRc + dt)
        private val lpRc = 1.0f / (2f * PI.toFloat() * 3800f)
        private val lpAlpha = dt / (lpRc + dt)

        private var prevIn = 0f
        private var prevHp = 0f
        private var prevLp = 0f

        fun filterInto(input: ShortArray, output: ShortArray, count: Int) {
            for (i in 0 until count) {
                val x = input[i].toFloat()
                val hp = hpAlpha * (prevHp + x - prevIn)
                prevIn = x
                prevHp = hp
                val lp = prevLp + lpAlpha * (hp - prevLp)
                prevLp = lp
                output[i] = lp.roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }
    }
}
