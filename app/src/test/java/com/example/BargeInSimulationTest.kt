package com.example

import com.example.audio.BargeInAction
import com.example.audio.BargeInConfig
import com.example.audio.BargeInFrameProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Simulated PCM tests exercising the real production [BargeInFrameProcessor] against
 * realistic speaker bleed, room noise, consonant gaps, knocks, soft voice, and live config flips.
 */
class BargeInSimulationTest {

    private val sampleRate = 16000
    private val frameSamples = 480 // 30 ms

    private data class SimResult(
        val everDucked: Boolean,
        val interrupted: Boolean,
        val restored: Boolean,
        val duckedAtMs: Long,
        val interruptedAtMs: Long,
        val maxEnergyDbfs: Float,
        val thresholdAtEnd: Float,
        val noiseFloorAtEnd: Float,
        val matchedKeyword: String?
    )

    private fun runProcessorSim(
        frames: List<ShortArray>,
        config: BargeInConfig = BargeInConfig(
            enabled = true,
            requireKeyword = false,
            allowVoiceCancelWithoutVosk = true
        ),
        aecActive: Boolean = true,
        duckedFrameOverride: ((frameIndex: Int, original: ShortArray) -> ShortArray)? = null,
        configOverrideAt: ((frameIndex: Int) -> BargeInConfig)? = null,
        grammarActive: Boolean = false,
        grammarMatchAt: ((frameIndex: Int) -> String?)? = null
    ): SimResult {
        val processor = BargeInFrameProcessor(
            sampleRate = sampleRate,
            frameMs = 30,
            aecActive = aecActive,
            initialConfig = config
        )

        var everDucked = false
        var interrupted = false
        var restored = false
        var duckedAtMs = -1L
        var interruptedAtMs = -1L
        var maxEnergy = -96f
        var lastThresh = -96f
        var lastFloor = -96f
        var matched: String? = null

        for (i in frames.indices) {
            val nowMs = i * 30L
            val activeCfg = configOverrideAt?.invoke(i) ?: config
            val raw = if (processor.isDucked && duckedFrameOverride != null) {
                duckedFrameOverride(i, frames[i])
            } else {
                frames[i]
            }
            val out = processor.processFrame(
                rawSamples = raw,
                count = raw.size,
                nowMs = nowMs,
                config = activeCfg,
                grammarActive = grammarActive,
                grammarMatchProvider = grammarMatchAt?.let { fn -> { fn(i) } }
            )
            if (!out.calibrating && out.energyDbfs > maxEnergy) maxEnergy = out.energyDbfs
            lastThresh = out.thresholdDbfs
            lastFloor = out.noiseFloorDbfs

            when (out.action) {
                BargeInAction.DUCK -> {
                    everDucked = true
                    if (duckedAtMs < 0) duckedAtMs = nowMs
                }
                BargeInAction.INTERRUPT -> {
                    interrupted = true
                    interruptedAtMs = nowMs
                    matched = out.matchedKeyword
                    break
                }
                BargeInAction.RESTORE -> {
                    restored = true
                }
                BargeInAction.NONE -> Unit
            }
        }

        return SimResult(
            everDucked = everDucked,
            interrupted = interrupted,
            restored = restored,
            duckedAtMs = duckedAtMs,
            interruptedAtMs = interruptedAtMs,
            maxEnergyDbfs = maxEnergy,
            thresholdAtEnd = lastThresh,
            noiseFloorAtEnd = lastFloor,
            matchedKeyword = matched
        )
    }

    private fun dbfsToAmp(dbfs: Float): Double = 10.0.pow(dbfs / 20.0) * 32767.0

    /** Multi-harmonic vowel-like speech tone (male ~140-165 Hz or female ~210-230 Hz). */
    private fun makeSpeechFrame(
        frameIndex: Int,
        targetDbfs: Float,
        f0Hz: Float = 160f,
        noiseFloorDbfs: Float = -55f,
        rng: Random = Random(frameIndex)
    ): ShortArray {
        val raw = DoubleArray(frameSamples)
        var sumSq = 0.0
        for (i in 0 until frameSamples) {
            val t = (frameIndex * frameSamples + i).toDouble() / sampleRate
            val v = 0.55 * sin(2 * PI * f0Hz * t) +
                0.30 * sin(2 * PI * f0Hz * 2.5 * t) +
                0.15 * sin(2 * PI * f0Hz * 5.0 * t)
            raw[i] = v
            sumSq += v * v
        }
        val rms = sqrt(sumSq / frameSamples).coerceAtLeast(1e-6)
        val scale = (10.0.pow(targetDbfs / 20.0) * 32767.0) / rms
        val nAmp = dbfsToAmp(noiseFloorDbfs) * 1.4
        return ShortArray(frameSamples) { i ->
            val n = (rng.nextDouble() * 2.0 - 1.0) * nAmp
            (raw[i] * scale + n).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun makeNoiseFrame(
        frameIndex: Int,
        targetDbfs: Float,
        rng: Random = Random(1000 + frameIndex)
    ): ShortArray {
        val amp = dbfsToAmp(targetDbfs) * sqrt(3.0)
        return ShortArray(frameSamples) {
            ((rng.nextDouble() * 2.0 - 1.0) * amp).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    /** Realistic "stop!": 120ms /s/ hiss, 90ms closure gap, 180ms vowel /o/, 90ms /p/ release. */
    private fun makeStopWordFrames(
        startFrame: Int,
        vowelDbfs: Float = -24f,
        floorDbfs: Float = -55f
    ): List<ShortArray> {
        val out = mutableListOf<ShortArray>()
        repeat(4) { out.add(makeNoiseFrame(startFrame + out.size, floorDbfs + 14f)) }
        repeat(3) { out.add(makeNoiseFrame(startFrame + out.size, floorDbfs)) }
        repeat(6) { out.add(makeSpeechFrame(startFrame + out.size, vowelDbfs, f0Hz = 165f, noiseFloorDbfs = floorDbfs)) }
        repeat(3) { out.add(makeNoiseFrame(startFrame + out.size, vowelDbfs - 14f)) }
        return out
    }

    @Test
    fun simulateAllProductionScenarios() {
        val scenarios = linkedMapOf<String, Pair<SimResult, Boolean>>()

        // 1. Quiet room (-55 dB) + saying "stop!" (-24 dB vowel)
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(40) { frames.add(makeNoiseFrame(it, -55f)) }
            frames.addAll(makeStopWordFrames(frames.size, vowelDbfs = -24f, floorDbfs = -55f))
            repeat(30) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            scenarios["1_quiet_say_stop_-24dB"] = runProcessorSim(frames) to true
        }

        // 2. Quiet room (-55 dB) + "hey wait hold on" with 60ms gaps
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(40) { frames.add(makeNoiseFrame(it, -55f)) }
            repeat(6) { frames.add(makeSpeechFrame(frames.size, -26f, noiseFloorDbfs = -55f)) }
            repeat(2) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            repeat(7) { frames.add(makeSpeechFrame(frames.size, -25f, noiseFloorDbfs = -55f)) }
            repeat(2) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            repeat(10) { frames.add(makeSpeechFrame(frames.size, -25f, noiseFloorDbfs = -55f)) }
            repeat(30) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            scenarios["2_quiet_hey_wait_hold_on_-25dB"] = runProcessorSim(frames) to true
        }

        // 3. Quiet room (-55 dB) + continuous loud voice (-22 dB)
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(40) { frames.add(makeNoiseFrame(it, -55f)) }
            repeat(24) { frames.add(makeSpeechFrame(frames.size, -22f, noiseFloorDbfs = -55f)) }
            repeat(20) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            scenarios["3_quiet_continuous_loud_-22dB"] = runProcessorSim(frames) to true
        }

        // 4. Moderate TTS bleed (-34 dB, AEC on) + normal user voice (-24 dB)
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(120) { frames.add(makeSpeechFrame(it, -34f, f0Hz = 210f, noiseFloorDbfs = -55f)) }
            repeat(28) { frames.add(makeSpeechFrame(frames.size, -24f, f0Hz = 150f, noiseFloorDbfs = -34f)) }
            repeat(20) { frames.add(makeSpeechFrame(frames.size, -34f, f0Hz = 210f, noiseFloorDbfs = -55f)) }
            scenarios["4_bleed_-34dB_aecOn_voice_-24dB"] = runProcessorSim(frames, aecActive = true) to true
        }

        // 5. Same bleed (-34 dB, AEC off) + normal user voice (-24 dB)
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(120) { frames.add(makeSpeechFrame(it, -34f, f0Hz = 210f, noiseFloorDbfs = -55f)) }
            repeat(28) { frames.add(makeSpeechFrame(frames.size, -24f, f0Hz = 150f, noiseFloorDbfs = -34f)) }
            repeat(20) { frames.add(makeSpeechFrame(frames.size, -34f, f0Hz = 210f, noiseFloorDbfs = -55f)) }
            scenarios["5_bleed_-34dB_aecOff_voice_-24dB"] = runProcessorSim(frames, aecActive = false) to true
        }

        // 6. Real-world louder TTS bleed (-30 dB, AEC on) + normal user voice (-20 dB)
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(120) { frames.add(makeSpeechFrame(it, -30f, f0Hz = 210f, noiseFloorDbfs = -52f)) }
            repeat(28) { frames.add(makeSpeechFrame(frames.size, -20f, f0Hz = 150f, noiseFloorDbfs = -30f)) }
            repeat(20) { frames.add(makeSpeechFrame(frames.size, -30f, f0Hz = 210f, noiseFloorDbfs = -52f)) }
            scenarios["6_bleed_-30dB_aecOn_voice_-20dB"] = runProcessorSim(frames, aecActive = true) to true
        }

        // 7. Quiet room (-55 dB) + soft voice (-36 dB)
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(50) { frames.add(makeNoiseFrame(it, -55f)) }
            repeat(28) { frames.add(makeSpeechFrame(frames.size, -36f, f0Hz = 180f, noiseFloorDbfs = -55f)) }
            repeat(20) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            scenarios["7_quiet_soft_voice_-36dB"] = runProcessorSim(frames) to true
        }

        // 8. TTS ducks sharply (-34 -> -46 dB) while user keeps speaking (-24 dB)
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(80) { frames.add(makeSpeechFrame(it, -34f, f0Hz = 210f, noiseFloorDbfs = -55f)) }
            repeat(28) { frames.add(makeSpeechFrame(frames.size, -24f, f0Hz = 150f, noiseFloorDbfs = -34f)) }
            repeat(20) { frames.add(makeSpeechFrame(frames.size, -34f, f0Hz = 210f, noiseFloorDbfs = -55f)) }
            val res = runProcessorSim(
                frames = frames,
                duckedFrameOverride = { idx, orig ->
                    if (idx >= 80) makeSpeechFrame(idx, -24f, f0Hz = 150f, noiseFloorDbfs = -46f) else orig
                }
            )
            scenarios["8_user_speaks_while_tts_ducks"] = res to true
        }

        // 9. Mid-utterance toggle: requireKeyword switches true -> false while Vosk grammar was open
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(40) { frames.add(makeNoiseFrame(it, -55f)) }
            repeat(28) { frames.add(makeSpeechFrame(frames.size, -24f, f0Hz = 160f, noiseFloorDbfs = -55f)) }
            val res = runProcessorSim(
                frames = frames,
                config = BargeInConfig(enabled = true, requireKeyword = true, allowVoiceCancelWithoutVosk = false),
                grammarActive = true,
                grammarMatchAt = { null }, // Vosk returns no keyword match
                configOverrideAt = { idx ->
                    if (idx >= 42) {
                        BargeInConfig(enabled = true, requireKeyword = false, allowVoiceCancelWithoutVosk = true)
                    } else {
                        BargeInConfig(enabled = true, requireKeyword = true, allowVoiceCancelWithoutVosk = false)
                    }
                }
            )
            scenarios["9_mid_utterance_disable_keyword"] = res to true
        }

        // 10. Negative: steady room hum (-38 dB)
        run {
            val frames = List(180) { makeNoiseFrame(it, -38f) }
            scenarios["10_neg_room_hum_-38dB"] = runProcessorSim(frames) to false
        }

        // 11. Negative: single sharp knock/clap (60ms at -10 dB)
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(50) { frames.add(makeNoiseFrame(it, -55f)) }
            repeat(2) { frames.add(makeNoiseFrame(frames.size, -10f)) }
            repeat(50) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            scenarios["11_neg_short_knock_60ms"] = runProcessorSim(frames) to false
        }

        // 12. Negative: double-tap knock (30ms + 60ms gap + 30ms)
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(50) { frames.add(makeNoiseFrame(it, -55f)) }
            frames.add(makeNoiseFrame(frames.size, -10f))
            repeat(2) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            frames.add(makeNoiseFrame(frames.size, -10f))
            repeat(50) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            scenarios["12_neg_double_tap_knock"] = runProcessorSim(frames) to false
        }

        // 13. Negative: steady continuous TTS bleed (-34 dB), NO user speaking
        run {
            val frames = List(180) { makeSpeechFrame(it, -34f, f0Hz = 210f, noiseFloorDbfs = -55f) }
            scenarios["13_neg_steady_tts_bleed_-34dB"] = runProcessorSim(frames) to false
        }

        // 14. Negative: brief 180ms burst that goes silent after ducking -> must RESTORE without interrupting
        run {
            val frames = mutableListOf<ShortArray>()
            repeat(50) { frames.add(makeNoiseFrame(it, -55f)) }
            repeat(6) { frames.add(makeSpeechFrame(frames.size, -24f, noiseFloorDbfs = -55f)) }
            repeat(80) { frames.add(makeNoiseFrame(frames.size, -55f)) }
            val res = runProcessorSim(frames)
            assertTrue("Expected brief burst to duck first", res.everDucked)
            assertTrue("Expected brief burst to restore TTS after confirm timeout", res.restored)
            assertFalse("Expected brief burst NOT to interrupt", res.interrupted)
            scenarios["14_neg_brief_burst_ducks_and_restores"] = res to false
        }

        val failures = mutableListOf<String>()
        for ((name, pair) in scenarios) {
            val (r, expectInterrupt) = pair
            val ok = r.interrupted == expectInterrupt
            println(
                "[${if (ok) "PASS" else "FAIL"}] $name | expect=$expectInterrupt " +
                    "ducked=${r.everDucked}@${r.duckedAtMs}ms interrupted=${r.interrupted}@${r.interruptedAtMs}ms " +
                    "restored=${r.restored} kw=${r.matchedKeyword} " +
                    "maxE=${"%.1f".format(r.maxEnergyDbfs)}dB thresh=${"%.1f".format(r.thresholdAtEnd)}dB " +
                    "floor=${"%.1f".format(r.noiseFloorAtEnd)}dB"
            )
            if (!ok) failures.add(name)
        }
        assertTrue("Failed scenarios: $failures", failures.isEmpty())
    }

    @Test
    fun legacySavedConfig_margin11_onset280_stillInterruptsQuietSpeech() {
        // Users upgrading from older builds may still have marginDb=11f, onsetMs=280 persisted in DataStore.
        val legacyCfg = BargeInConfig(
            enabled = true,
            marginDb = 11.0f,
            onsetMs = 280,
            requireKeyword = false,
            allowVoiceCancelWithoutVosk = true
        )
        val frames = mutableListOf<ShortArray>()
        repeat(40) { frames.add(makeNoiseFrame(it, -55f)) }
        frames.addAll(makeStopWordFrames(frames.size, vowelDbfs = -24f, floorDbfs = -55f))
        repeat(30) { frames.add(makeNoiseFrame(frames.size, -55f)) }

        val res = runProcessorSim(frames, config = legacyCfg)
        assertTrue("Expected legacy config to interrupt on 'stop!' (ducked=${res.everDucked}, maxE=${res.maxEnergyDbfs}, thr=${res.thresholdAtEnd})", res.interrupted)
        assertEquals("voice", res.matchedKeyword)
    }
}
