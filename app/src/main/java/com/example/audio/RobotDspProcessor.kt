package com.example.audio

import com.example.data.DspParams
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class ProcessedRobotAudio(
    val wavBytes: ByteArray,
    val pcmSamples: ShortArray,
    val sampleRate: Int,
    val durationMs: Long,
    val waveformBars: List<Float>
)

/**
 * Pure Kotlin real-time DSP pipeline that turns raw speech PCM/WAV into a cheerful,
 * expressive robot voice formatted as 16kHz mono 16-bit PCM WAV (ready for ESP32 I2S DACs).
 */
object RobotDspProcessor {

    const val TARGET_SAMPLE_RATE = 16000

    private data class DecodedWav(
        val samples: FloatArray,
        val sampleRate: Int
    )

    fun processWavToRobot(
        inputWavBytes: ByteArray,
        params: DspParams
    ): ProcessedRobotAudio {
        val decoded = decodeWavToMonoFloat(inputWavBytes)
        return processSamples(
            inputSamples = decoded.samples,
            inputSampleRate = decoded.sampleRate,
            params = params,
            addIntroChirp = params.robotChirpEnabled,
            addOutroChirp = params.robotChirpEnabled,
            isChunk = false
        )
    }

    fun processWavChunkToRobot(
        inputWavBytes: ByteArray,
        params: DspParams,
        addIntroChirp: Boolean,
        addOutroChirp: Boolean
    ): ProcessedRobotAudio {
        val decoded = decodeWavToMonoFloat(inputWavBytes)
        return processSamples(
            inputSamples = decoded.samples,
            inputSampleRate = decoded.sampleRate,
            params = params,
            addIntroChirp = addIntroChirp && params.robotChirpEnabled,
            addOutroChirp = addOutroChirp && params.robotChirpEnabled,
            isChunk = true
        )
    }

    fun combineChunksToProcessedAudio(chunks: List<ProcessedRobotAudio>): ProcessedRobotAudio {
        if (chunks.isEmpty()) {
            val emptyPcm = ShortArray(0)
            return ProcessedRobotAudio(
                wavBytes = encodePcm16ToWav(emptyPcm, TARGET_SAMPLE_RATE),
                pcmSamples = emptyPcm,
                sampleRate = TARGET_SAMPLE_RATE,
                durationMs = 0L,
                waveformBars = List(24) { 0.08f }
            )
        }
        if (chunks.size == 1) return chunks.first()
        val totalSamples = chunks.sumOf { it.pcmSamples.size }
        val merged = ShortArray(totalSamples)
        var offset = 0
        for (chunk in chunks) {
            chunk.pcmSamples.copyInto(merged, offset)
            offset += chunk.pcmSamples.size
        }
        val wav = encodePcm16ToWav(merged, TARGET_SAMPLE_RATE)
        val durationMs = (merged.size * 1000L) / TARGET_SAMPLE_RATE
        return ProcessedRobotAudio(
            wavBytes = wav,
            pcmSamples = merged,
            sampleRate = TARGET_SAMPLE_RATE,
            durationMs = durationMs,
            waveformBars = extractWaveformBars(merged, 24)
        )
    }

    fun generateChirpOnly(
        params: DspParams,
        excited: Boolean = true
    ): ProcessedRobotAudio {
        val intro = synthesizeRobotChirp(TARGET_SAMPLE_RATE, rising = true)
        val gap = FloatArray((TARGET_SAMPLE_RATE * 0.08f).toInt())
        val outro = if (excited) synthesizeRobotChirp(TARGET_SAMPLE_RATE, rising = false, baseHz = 980f) else FloatArray(0)
        val combined = FloatArray(intro.size + gap.size + outro.size)
        intro.copyInto(combined, 0)
        gap.copyInto(combined, intro.size)
        outro.copyInto(combined, intro.size + gap.size)
        val shortPcm = floatToPcm16(normalizeAndLimit(combined, 0.85f))
        val wav = encodePcm16ToWav(shortPcm, TARGET_SAMPLE_RATE)
        val durationMs = (shortPcm.size * 1000L) / TARGET_SAMPLE_RATE
        return ProcessedRobotAudio(
            wavBytes = wav,
            pcmSamples = shortPcm,
            sampleRate = TARGET_SAMPLE_RATE,
            durationMs = durationMs,
            waveformBars = extractWaveformBars(shortPcm, 24)
        )
    }

    fun processSamples(
        inputSamples: FloatArray,
        inputSampleRate: Int,
        params: DspParams,
        addIntroChirp: Boolean = params.robotChirpEnabled,
        addOutroChirp: Boolean = params.robotChirpEnabled,
        isChunk: Boolean = false
    ): ProcessedRobotAudio {
        val pitchFactor = params.pitchShift.coerceIn(0.75f, 1.65f)
        // Resample to 16kHz while also applying cheerful pitch shift
        val resampleRatio = (inputSampleRate.toFloat() / TARGET_SAMPLE_RATE.toFloat()) * pitchFactor
        val outLen = max(1, (inputSamples.size / resampleRatio).toInt())
        var work = FloatArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * resampleRatio
            val idx = srcPos.toInt()
            val frac = srcPos - idx
            val s0 = if (idx < inputSamples.size) inputSamples[idx] else 0f
            val s1 = if (idx + 1 < inputSamples.size) inputSamples[idx + 1] else s0
            work[i] = s0 + (s1 - s0) * frac
        }

        // Subtle robot ring modulation (metallic harmonic shimmer)
        val ringMix = params.ringModMix.coerceIn(0f, 0.9f)
        val ringHz = params.ringModHz.coerceIn(0f, 320f)
        if (ringMix > 0.005f && ringHz > 1f) {
            val twoPiOverSr = (2.0 * PI) / TARGET_SAMPLE_RATE
            for (i in work.indices) {
                val carrier = sin(twoPiOverSr * ringHz * i).toFloat()
                // Blend symmetric ring mod with a half-rectified sparkle to keep speech super intelligible
                val wet = work[i] * (0.35f + 0.65f * carrier)
                work[i] = work[i] * (1f - ringMix) + wet * ringMix
            }
        }

        // Tiny metallic chassis comb filter echo
        val combMix = params.combMix.coerceIn(0f, 0.65f)
        if (combMix > 0.005f) {
            val delaySamples = ((params.combDelayMs.coerceIn(3f, 30f) / 1000f) * TARGET_SAMPLE_RATE).toInt().coerceAtLeast(16)
            val feedback = 0.36f
            val delayed = FloatArray(work.size)
            for (i in work.indices) {
                val prev = if (i >= delaySamples) delayed[i - delaySamples] else 0f
                val y = work[i] + prev * feedback
                delayed[i] = y
            }
            for (i in work.indices) {
                work[i] = work[i] * (1f - combMix) + delayed[i] * combMix
            }
        }

        // Optional cute bitcrusher (16 bits = bypass)
        val bits = params.bitcrushBits.coerceIn(4, 16)
        if (bits < 16) {
            val steps = 2f.pow(bits - 1)
            for (i in work.indices) {
                work[i] = (work[i] * steps).roundToInt() / steps
            }
        }

        // Prepend/append joyful tiny robot chirp blips selectively so streamed clauses stay seamless
        if (addIntroChirp || addOutroChirp) {
            val intro = if (addIntroChirp) synthesizeRobotChirp(TARGET_SAMPLE_RATE, rising = true, baseHz = 680f) else FloatArray(0)
            val outro = if (addOutroChirp) synthesizeRobotChirp(TARGET_SAMPLE_RATE, rising = false, baseHz = 920f) else FloatArray(0)
            val leadGap = if (addIntroChirp) FloatArray((TARGET_SAMPLE_RATE * 0.035f).toInt()) else FloatArray(0)
            val trailGap = if (addOutroChirp) FloatArray((TARGET_SAMPLE_RATE * 0.035f).toInt()) else FloatArray(0)
            val framed = FloatArray(intro.size + leadGap.size + work.size + trailGap.size + outro.size)
            var offset = 0
            if (intro.isNotEmpty()) { intro.copyInto(framed, offset); offset += intro.size }
            if (leadGap.isNotEmpty()) { leadGap.copyInto(framed, offset); offset += leadGap.size }
            work.copyInto(framed, offset); offset += work.size
            if (trailGap.isNotEmpty()) { trailGap.copyInto(framed, offset); offset += trailGap.size }
            if (outro.isNotEmpty()) { outro.copyInto(framed, offset) }
            work = framed
        } else if (isChunk) {
            // Brief soft breath pad between streamed clauses
            val pad = FloatArray((TARGET_SAMPLE_RATE * 0.028f).toInt())
            val padded = FloatArray(work.size + pad.size)
            work.copyInto(padded, 0)
            work = padded
        }

        // Gentle edge fade on streamed chunks to prevent clicks between AudioTrack writes
        if (isChunk && work.size > 160) {
            val fade = 80
            for (i in 0 until fade) {
                val env = i.toFloat() / fade
                work[i] *= env
                work[work.size - 1 - i] *= env
            }
        }

        val limited = normalizeAndLimit(work, targetPeak = if (isChunk) 0.84f else 0.88f)
        val pcm16 = floatToPcm16(limited)
        val wavBytes = encodePcm16ToWav(pcm16, TARGET_SAMPLE_RATE)
        val durationMs = (pcm16.size * 1000L) / TARGET_SAMPLE_RATE

        return ProcessedRobotAudio(
            wavBytes = wavBytes,
            pcmSamples = pcm16,
            sampleRate = TARGET_SAMPLE_RATE,
            durationMs = durationMs,
            waveformBars = extractWaveformBars(pcm16, 24)
        )
    }

    /**
     * Generates a short, upbeat two-note sci-fi companion chirp (like a tiny cheerful desk robot).
     */
    fun synthesizeRobotChirp(
        sampleRate: Int = TARGET_SAMPLE_RATE,
        rising: Boolean = true,
        baseHz: Float = 720f
    ): FloatArray {
        val durSec = if (rising) 0.135f else 0.11f
        val count = (sampleRate * durSec).toInt()
        val out = FloatArray(count)
        var phase = 0.0
        for (i in 0 until count) {
            val t = i.toFloat() / count.toFloat()
            val freq = if (rising) {
                if (t < 0.45f) baseHz + (t / 0.45f) * 420f
                else (baseHz + 360f) + ((t - 0.45f) / 0.55f) * 560f
            } else {
                baseHz + (1f - t) * 260f + sin(t * PI * 3f).toFloat() * 110f
            }
            phase += (2.0 * PI * freq) / sampleRate
            // Smooth raised envelope with crisp attack
            val env = sin(t * PI).toFloat().pow(0.7f)
            val tone = (sin(phase) * 0.72 + sin(phase * 2.0) * 0.22).toFloat()
            out[i] = tone * env * 0.42f
        }
        return out
    }

    fun computeWavRms(bytes: ByteArray): Float {
        val bb = pcmData(bytes).buffer
        var sumSq = 0.0
        var count = 0
        while (bb.remaining() >= 2) {
            val sample = bb.short / 32768.0
            sumSq += sample * sample
            count++
        }
        if (count == 0) return 0f
        return sqrt(sumSq / count).toFloat().coerceIn(0f, 1f)
    }

    fun extractWaveformBars(pcm: ShortArray, barCount: Int): List<Float> {
        if (pcm.isEmpty() || barCount <= 0) return List(max(1, barCount)) { 0.08f }
        val chunk = max(1, pcm.size / barCount)
        val raw = FloatArray(barCount)
        var maxRms = 0.01f
        for (b in 0 until barCount) {
            val start = b * chunk
            val end = min(pcm.size, start + chunk)
            var sumSq = 0.0
            for (i in start until end) {
                val v = pcm[i] / 32768.0
                sumSq += v * v
            }
            val rms = sqrt(sumSq / max(1, end - start)).toFloat()
            raw[b] = rms
            if (rms > maxRms) maxRms = rms
        }
        return raw.map { (it / maxRms).coerceIn(0.08f, 1f) }
    }

    private fun normalizeAndLimit(samples: FloatArray, targetPeak: Float): FloatArray {
        var peak = 0.001f
        for (s in samples) {
            val a = abs(s)
            if (a > peak) peak = a
        }
        val gain = (targetPeak / peak).coerceAtMost(4.5f)
        val out = FloatArray(samples.size)
        for (i in samples.indices) {
            out[i] = (samples[i] * gain).coerceIn(-0.98f, 0.98f)
        }
        return out
    }

    private fun floatToPcm16(samples: FloatArray): ShortArray {
        val out = ShortArray(samples.size)
        for (i in samples.indices) {
            out[i] = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        return out
    }

    private fun isWavHeader(bytes: ByteArray): Boolean {
        return bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
    }

    internal data class PcmData(
        val buffer: ByteBuffer,
        val sampleRate: Int,
        val channels: Int = 1,
        val bitsPerSample: Int = 16
    )

    internal fun pcmData(bytes: ByteArray, defaultRate: Int = TARGET_SAMPLE_RATE): PcmData {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (!isWavHeader(bytes)) return PcmData(bb, defaultRate)

        var pos = 12
        var channels = 1
        var sampleRate = defaultRate
        var bitsPerSample = 16
        while (bytes.size - pos >= 8) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = bb.getInt(pos + 4).toLong() and 0xffffffffL
            pos += 8
            val remaining = bytes.size - pos
            if (chunkId == "data") {
                // Streaming WAV writers may use an unknown length until recording stops.
                bb.position(pos)
                bb.limit(pos + minOf(size, remaining.toLong()).toInt())
                return PcmData(bb, sampleRate, channels, bitsPerSample)
            }
            if (size > remaining) break
            if (chunkId == "fmt " && size >= 16) {
                channels = bb.getShort(pos + 2).toInt().coerceAtLeast(1)
                sampleRate = bb.getInt(pos + 4).coerceIn(8000, 48000)
                bitsPerSample = bb.getShort(pos + 14).toInt()
            }
            val padded = size + size % 2
            if (padded > remaining) break
            pos += padded.toInt()
        }
        bb.limit(0)
        return PcmData(bb, sampleRate)
    }

    private fun decodeWavToMonoFloat(bytes: ByteArray): DecodedWav {
        val (bb, sampleRate, channels, bitsPerSample) = pcmData(bytes)
        val dataStart = bb.position()
        val dataSize = bb.remaining()
        val bytesPerSample = if (bitsPerSample == 8) 1 else max(2, bitsPerSample / 8)
        val frameSize = bytesPerSample * channels
        val frameCount = dataSize / frameSize
        val mono = FloatArray(frameCount)

        for (i in 0 until frameCount) {
            val framePos = dataStart + i * frameSize
            if (framePos + frameSize > bytes.size) break
            var acc = 0f
            for (c in 0 until channels) {
                val samplePos = framePos + c * bytesPerSample
                val v = when (bitsPerSample) {
                    16 -> bb.getShort(samplePos) / 32768f
                    8 -> ((bytes[samplePos].toInt() and 0xFF) - 128) / 128f
                    else -> bb.getShort(samplePos) / 32768f
                }
                acc += v
            }
            mono[i] = acc / channels
        }
        return DecodedWav(mono, sampleRate)
    }

    fun encodePcm16ToWav(pcm: ShortArray, sampleRate: Int): ByteArray {
        val dataBytes = pcm.size * 2
        val totalLen = 44 + dataBytes
        val out = ByteArrayOutputStream(totalLen)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM chunk size
        header.putShort(1) // PCM format
        header.putShort(1) // Mono
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2) // Byte rate
        header.putShort(2) // Block align
        header.putShort(16) // Bits per sample
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytes)
        out.write(header.array())

        val dataBuf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in pcm) {
            dataBuf.putShort(s)
        }
        out.write(dataBuf.array())
        return out.toByteArray()
    }
}
