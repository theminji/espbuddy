package com.example.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.roundToInt

@Serializable
data class BargeInConfig(
    val enabled: Boolean = false,
    val useAecAndNs: Boolean = true,
    val duckVolume: Float = 0.20f,
    val marginDb: Float = 8.5f,
    val onsetMs: Int = 180,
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

internal enum class BargeInAction {
    NONE,
    DUCK,
    INTERRUPT,
    RESTORE
}

internal data class BargeInFrameOutput(
    val action: BargeInAction,
    val matchedKeyword: String? = null,
    val energyDbfs: Float,
    val thresholdDbfs: Float,
    val noiseFloorDbfs: Float,
    val ducked: Boolean,
    val calibrating: Boolean
)

/**
 * Pure-Kotlin real-time frame processor for barge-in detection.
 *
 * Extracted from [BargeInEngine] so automated JVM simulations exercise the exact production
 * bandpass filter, baseline calibration, onset consonant-gap hangover, ducking, and confirmation
 * logic without needing a physical microphone.
 */
internal class BargeInFrameProcessor(
    private val sampleRate: Int = 16000,
    private val frameMs: Int = 30,
    private val aecActive: Boolean = false,
    initialConfig: BargeInConfig = BargeInConfig()
) {
    private val bandpass = SpeechBandpassFilter(sampleRate.toFloat())
    private val maxFloorDbfs = if (aecActive) -30f else -26f
    private val vad = VoiceActivityDetector(
        VadConfig(
            enabled = true,
            sampleRate = sampleRate,
            frameMs = frameMs,
            marginDb = initialConfig.marginDb,
            minEnergyDbfs = MIN_BARGE_ENERGY_DBFS,
            onsetMs = effectiveOnsetMs(initialConfig),
            endSilenceMs = 500,
            maxUtteranceMs = 5000,
            zcrMin = 0.018f,
            zcrMax = 0.48f,
            maxNoiseFloorDbfs = maxFloorDbfs,
            floorUpAlpha = 0.010f,
            onsetHangoverMs = ONSET_HANGOVER_MS
        )
    )

    private var filteredBuf = ShortArray(0)
    private var calibratedMs = 0L
    private var calibrationSumDb = 0f
    private var calibrationCount = 0
    private var calibrationDone = false

    var isDucked: Boolean = false
        private set
    private var duckedSinceMs = 0L
    private var sustainedSpeechSinceDuckMs = 0L
    private var duckSilenceStreak = 0

    fun reset(config: BargeInConfig) {
        vad.config = vad.config.copy(
            marginDb = config.marginDb,
            onsetMs = effectiveOnsetMs(config),
            onsetHangoverMs = ONSET_HANGOVER_MS
        )
        vad.reset()
        bandpass.reset()
        isDucked = false
        duckedSinceMs = 0L
        sustainedSpeechSinceDuckMs = 0L
        duckSilenceStreak = 0
        calibratedMs = 0L
        calibrationSumDb = 0f
        calibrationCount = 0
        calibrationDone = false
    }

    /**
     * Processes one PCM-16 mono frame.
     *
     * @param grammarMatchProvider invoked when ducked and keyword matching is active; returns the
     *   matched phrase or null. Pass null when Vosk keyword grammar is unavailable or disabled.
     */
    fun processFrame(
        rawSamples: ShortArray,
        count: Int,
        nowMs: Long,
        config: BargeInConfig,
        grammarActive: Boolean,
        grammarMatchProvider: (() -> String?)? = null
    ): BargeInFrameOutput {
        if (filteredBuf.size < count) {
            filteredBuf = ShortArray(count)
        }
        vad.config = vad.config.copy(
            marginDb = config.marginDb,
            onsetMs = effectiveOnsetMs(config),
            onsetHangoverMs = ONSET_HANGOVER_MS
        )

        // Light speech-band conditioning (120 Hz - 3.8 kHz) strips rumble/hiss while keeping fundamentals.
        bandpass.filterInto(rawSamples, filteredBuf, count)
        val vadRes = vad.processFrame(filteredBuf, count)

        // Calibrate baseline from the first ~270 ms of playback so steady TTS speaker bleed
        // doesn't immediately false-trigger before the noise floor converges.
        if (!calibrationDone) {
            calibratedMs += frameMs
            calibrationSumDb += vadRes.energyDbfs
            calibrationCount++
            if (calibratedMs >= CALIBRATION_MS) {
                val avgFloor = (calibrationSumDb / calibrationCount.coerceAtLeast(1))
                    .coerceIn(-70f, maxFloorDbfs)
                vad.seedNoiseFloor(avgFloor)
                calibrationDone = true
            }
            return BargeInFrameOutput(
                action = BargeInAction.NONE,
                matchedKeyword = null,
                energyDbfs = vadRes.energyDbfs,
                thresholdDbfs = vadRes.thresholdDbfs,
                noiseFloorDbfs = vadRes.noiseFloorDbfs,
                ducked = false,
                calibrating = true
            )
        }

        if (!isDucked) {
            if (vadRes.triggeredStart) {
                isDucked = true
                duckedSinceMs = nowMs
                sustainedSpeechSinceDuckMs = if (vadRes.isSpeechFrame) frameMs.toLong() else 0L
                duckSilenceStreak = 0
                return BargeInFrameOutput(
                    action = BargeInAction.DUCK,
                    matchedKeyword = null,
                    energyDbfs = vadRes.energyDbfs,
                    thresholdDbfs = vadRes.thresholdDbfs,
                    noiseFloorDbfs = vadRes.noiseFloorDbfs,
                    ducked = true,
                    calibrating = false
                )
            }
            return BargeInFrameOutput(
                action = BargeInAction.NONE,
                matchedKeyword = null,
                energyDbfs = vadRes.energyDbfs,
                thresholdDbfs = vadRes.thresholdDbfs,
                noiseFloorDbfs = vadRes.noiseFloorDbfs,
                ducked = false,
                calibrating = false
            )
        }

        // Once TTS is ducked, speaker echo drops sharply, so relax the confirmation gate and
        // allow brief syllable gaps so words like "stop", "wait", or "hold on" reliably confirm.
        val confirmThreshold = (vadRes.thresholdDbfs - DUCK_CONFIRM_MARGIN_RELAX_DB)
            .coerceAtLeast(MIN_BARGE_ENERGY_DBFS)
        val isConfirmedVoiceFrame = vadRes.isSpeechFrame || vadRes.energyDbfs >= confirmThreshold
        if (isConfirmedVoiceFrame) {
            sustainedSpeechSinceDuckMs += frameMs
            duckSilenceStreak = 0
        } else {
            duckSilenceStreak++
            if (duckSilenceStreak > DUCK_SILENCE_HANGOVER_FRAMES) {
                sustainedSpeechSinceDuckMs = (sustainedSpeechSinceDuckMs - frameMs).coerceAtLeast(0L)
            }
        }

        val useGrammar = grammarActive && config.requireKeyword && grammarMatchProvider != null
        val matched: String? = if (useGrammar) {
            grammarMatchProvider.invoke()
        } else if (!config.requireKeyword || config.allowVoiceCancelWithoutVosk) {
            if (sustainedSpeechSinceDuckMs >= FALLBACK_CONFIRM_MS) "voice" else null
        } else {
            null
        }

        if (matched != null) {
            isDucked = false
            return BargeInFrameOutput(
                action = BargeInAction.INTERRUPT,
                matchedKeyword = matched,
                energyDbfs = vadRes.energyDbfs,
                thresholdDbfs = vadRes.thresholdDbfs,
                noiseFloorDbfs = vadRes.noiseFloorDbfs,
                ducked = false,
                calibrating = false
            )
        }

        if (nowMs - duckedSinceMs >= config.confirmTimeoutMs) {
            isDucked = false
            // Re-seed from current noise floor rather than wiping back down to -54 dBFS
            val keepFloor = vadRes.noiseFloorDbfs
            vad.seedNoiseFloor(keepFloor)
            sustainedSpeechSinceDuckMs = 0L
            duckSilenceStreak = 0
            return BargeInFrameOutput(
                action = BargeInAction.RESTORE,
                matchedKeyword = null,
                energyDbfs = vadRes.energyDbfs,
                thresholdDbfs = vadRes.thresholdDbfs,
                noiseFloorDbfs = keepFloor,
                ducked = false,
                calibrating = false
            )
        }

        return BargeInFrameOutput(
            action = BargeInAction.NONE,
            matchedKeyword = null,
            energyDbfs = vadRes.energyDbfs,
            thresholdDbfs = vadRes.thresholdDbfs,
            noiseFloorDbfs = vadRes.noiseFloorDbfs,
            ducked = true,
            calibrating = false
        )
    }

    private fun effectiveOnsetMs(cfg: BargeInConfig): Int {
        // Keep keyword-free mode snappy enough for single short words like "stop!" or "wait!"
        return if (!cfg.requireKeyword) {
            cfg.onsetMs.coerceIn(120, 150)
        } else {
            cfg.onsetMs.coerceIn(150, 240)
        }
    }

    companion object {
        const val MIN_BARGE_ENERGY_DBFS = -45f
        const val CALIBRATION_MS = 270L
        const val ONSET_HANGOVER_MS = 90
        const val FALLBACK_CONFIRM_MS = 150L
        const val DUCK_CONFIRM_MARGIN_RELAX_DB = 4.0f
        const val DUCK_SILENCE_HANGOVER_FRAMES = 4 // ~120 ms gap tolerance between syllables
    }
}

/**
 * Lightweight 1-pole speech-band filter (~120 Hz HPF + ~3.8 kHz LPF) to strip low desk
 * thumps and high-frequency hiss while preserving male and female vocal fundamentals.
 */
internal class SpeechBandpassFilter(sampleRate: Float) {
    private val hpRc = 1.0f / (2f * PI.toFloat() * 120f)
    private val dt = 1.0f / sampleRate
    private val hpAlpha = hpRc / (hpRc + dt)
    private val lpRc = 1.0f / (2f * PI.toFloat() * 3800f)
    private val lpAlpha = dt / (lpRc + dt)

    private var prevIn = 0f
    private var prevHp = 0f
    private var prevLp = 0f

    fun reset() {
        prevIn = 0f
        prevHp = 0f
        prevLp = 0f
    }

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

/**
 * Hands-free voice barge-in engine designed to avoid self-triggering, noise, and background chat:
 *
 * 1. Echo cancellation: captures via [MediaRecorder.AudioSource.VOICE_COMMUNICATION] with
 *    hardware [AcousticEchoCanceler] + [NoiseSuppressor] when available.
 * 2. Bandpass speech conditioning (120 Hz - 3.8 kHz) + baseline-calibrated adaptive VAD with
 *    consonant-gap onset hangover.
 * 3. Two-stage duck-then-cancel: initial post-AEC VAD hit smoothly ducks TTS volume instead
 *    of harshly cutting audio; cancellation fires once confirmed by the constrained Vosk
 *    stop-word / wake-phrase grammar, or by sustained speech when keyword mode is off or
 *    no-Vosk fallback is explicitly enabled.
 */
class BargeInEngine(
    private val scope: CoroutineScope,
    private val voskEngine: VoskAsrEngine,
    private val onDuckChanged: (ducked: Boolean, duckVolume: Float) -> Unit,
    private val onInterruptConfirmed: (matchedKeyword: String) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val sessionSeq = AtomicLong(0L)
    private var monitorJob: Job? = null
    @Volatile
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var activeAec: AcousticEchoCanceler? = null
    @Volatile
    private var activeNs: NoiseSuppressor? = null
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
        private const val MAX_CONSECUTIVE_READ_ERRORS = 5
        private const val MAX_ALL_ZERO_FRAMES = 25 // ~750 ms of exact digital zeros warns of mic conflict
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

        val mySessionId = sessionSeq.incrementAndGet()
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
            val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES + 2)
            val processor = BargeInFrameProcessor(
                sampleRate = SAMPLE_RATE,
                frameMs = FRAME_MS,
                aecActive = aecActive,
                initialConfig = config
            )

            var grammarRecognizer: Recognizer? = null
            val phrases = config.parsedGrammarPhrases()
            val wantKeyword = config.requireKeyword && phrases.isNotEmpty()
            if (wantKeyword) {
                grammarRecognizer = voskEngine.openGrammarRecognizer(phrases)
            }
            val grammarActive = grammarRecognizer != null
            val allowedSet = phrases.toSet()

            var consecutiveReadErrors = 0
            var allZeroFrames = 0
            var warnedSilence = false
            var interrupts = _telemetry.value.interruptCount
            var lastEnergyEmitMs = 0L

            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    _telemetry.value = _telemetry.value.copy(
                        state = BargeInState.STANDBY,
                        error = "Mic busy — barge-in could not start recording."
                    )
                    return@launch
                }
                setDucked(false, config.duckVolume)
                if (sessionSeq.get() == mySessionId) {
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
                }

                while (isActive && currentConfig.enabled && sessionSeq.get() == mySessionId) {
                    val read = record.read(rawBuf, 0, rawBuf.size)
                    if (read < 0) {
                        consecutiveReadErrors++
                        if (consecutiveReadErrors >= MAX_CONSECUTIVE_READ_ERRORS) {
                            if (sessionSeq.get() == mySessionId) {
                                _telemetry.value = _telemetry.value.copy(
                                    error = "Barge-in mic read error ($read)"
                                )
                            }
                            break
                        }
                        continue
                    }
                    if (read == 0) continue
                    consecutiveReadErrors = 0

                    var anyNonZero = false
                    for (i in 0 until read) {
                        if (rawBuf[i].toInt() != 0) {
                            anyNonZero = true
                            break
                        }
                    }
                    if (!anyNonZero) {
                        allZeroFrames++
                        if (!warnedSilence && allZeroFrames >= MAX_ALL_ZERO_FRAMES && sessionSeq.get() == mySessionId) {
                            warnedSilence = true
                            _telemetry.value = _telemetry.value.copy(
                                error = "Mic returning silence (another app or recognizer may hold mic)"
                            )
                        }
                    } else {
                        allZeroFrames = 0
                        if (warnedSilence && sessionSeq.get() == mySessionId) {
                            warnedSilence = false
                            _telemetry.value = _telemetry.value.copy(error = null)
                        }
                    }

                    val cfg = currentConfig
                    val frameBytes = shortsToLeBytes(rawBuf, read)
                    val now = System.currentTimeMillis()
                    val wasDucked = processor.isDucked

                    if (!wasDucked) {
                        if (preRoll.size >= PRE_ROLL_FRAMES) preRoll.removeFirst()
                        preRoll.addLast(frameBytes)
                    }

                    val out = processor.processFrame(
                        rawSamples = rawBuf,
                        count = read,
                        nowMs = now,
                        config = cfg,
                        grammarActive = grammarActive,
                        grammarMatchProvider = grammarRecognizer?.let { rec ->
                            {
                                val accepted = rec.acceptWaveForm(frameBytes, frameBytes.size)
                                val rawText = if (accepted) {
                                    parseVoskField(rec.result, "text")
                                } else {
                                    parseVoskField(rec.partialResult, "partial")
                                }
                                findMatchedPhrase(rawText, allowedSet)
                            }
                        }
                    )

                    when (out.action) {
                        BargeInAction.DUCK -> {
                            setDucked(true, cfg.duckVolume)
                            // Replay pre-roll audio into Vosk so the start of "stop"/"wait" isn't clipped.
                            if (cfg.requireKeyword) {
                                grammarRecognizer?.let { rec ->
                                    runCatching { rec.reset() }
                                    for (chunk in preRoll) {
                                        rec.acceptWaveForm(chunk, chunk.size)
                                    }
                                }
                            }
                            if (sessionSeq.get() == mySessionId) {
                                _telemetry.value = _telemetry.value.copy(
                                    state = BargeInState.DUCKED,
                                    ducked = true,
                                    energyDbfs = out.energyDbfs,
                                    thresholdDbfs = out.thresholdDbfs
                                )
                            }
                        }

                        BargeInAction.INTERRUPT -> {
                            interrupts++
                            setDucked(false, cfg.duckVolume)
                            val kw = out.matchedKeyword ?: "voice"
                            if (sessionSeq.get() == mySessionId) {
                                _telemetry.value = _telemetry.value.copy(
                                    state = BargeInState.INTERRUPTED,
                                    ducked = false,
                                    lastMatchedKeyword = kw,
                                    interruptCount = interrupts,
                                    energyDbfs = out.energyDbfs,
                                    thresholdDbfs = out.thresholdDbfs
                                )
                            }
                            onInterruptConfirmed(kw)
                            break
                        }

                        BargeInAction.RESTORE -> {
                            setDucked(false, cfg.duckVolume)
                            preRoll.clear()
                            if (sessionSeq.get() == mySessionId) {
                                _telemetry.value = _telemetry.value.copy(
                                    state = BargeInState.ARMED,
                                    ducked = false,
                                    energyDbfs = out.energyDbfs,
                                    thresholdDbfs = out.thresholdDbfs
                                )
                            }
                        }

                        BargeInAction.NONE -> {
                            if (now - lastEnergyEmitMs >= 100L && sessionSeq.get() == mySessionId) {
                                lastEnergyEmitMs = now
                                _telemetry.value = _telemetry.value.copy(
                                    energyDbfs = out.energyDbfs,
                                    thresholdDbfs = out.thresholdDbfs
                                )
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                if (sessionSeq.get() == mySessionId) {
                    _telemetry.value = _telemetry.value.copy(
                        state = if (currentConfig.enabled) BargeInState.STANDBY else BargeInState.OFF,
                        ducked = false,
                        error = t.localizedMessage ?: "Barge-in monitor stopped."
                    )
                }
            } finally {
                runCatching { grammarRecognizer?.close() }
                releaseAudioObjects(record)
                // Never let a cancelled previous session overwrite a newer active session's state/ducking.
                if (sessionSeq.get() == mySessionId) {
                    setDucked(false, currentConfig.duckVolume)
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
    }

    fun stop(keepStandby: Boolean = currentConfig.enabled) {
        sessionSeq.incrementAndGet()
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
}
