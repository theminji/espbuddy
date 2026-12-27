package com.example

import com.example.audio.RobotDspProcessor
import com.example.audio.TtsTextNormalizer
import com.example.audio.VadConfig
import com.example.audio.VadSegment
import com.example.audio.VoiceActivityDetector
import org.junit.Assert.*
import org.junit.Test

class AudioRegressionTest {
    private val config = VadConfig(onsetMs = 60, endSilenceMs = 60)

    // Each character represents 30 ms of little-endian PCM16 at 16 kHz.
    private fun analyze(frames: String, settings: VadConfig = config) = VoiceActivityDetector.analyzeAudioBuffer(
        ByteArray(frames.length * 960) { i ->
            if (frames[i / 960] == 'x' && i % 2 == 1) 64 else 0
        }, settings
    )

    @Test
    fun segmentBoundariesIncludeTheTriggerFrame() {
        assertEquals(listOf(VadSegment(60, 150, 90)), analyze("..xxx..").segments)
    }

    @Test
    fun extraSilenceKeepsStopSignalUntilSpeechResumes() {
        val report = analyze("xxx.....")
        assertTrue(report.shouldStopStreaming)
        assertEquals(150L, report.trailingSilenceMs)
        assertFalse(analyze("xxx.....xx").shouldStopStreaming)
        assertFalse(analyze(".......").shouldStopStreaming)
    }

    @Test
    fun negativeMeasurementsKeepTheirSign() {
        assertEquals("minus five degrees Fahrenheit", TtsTextNormalizer.normalize("-5°F"))
        assertEquals("minus two point five percent", TtsTextNormalizer.normalize("-2.5%"))
    }

    @Test
    fun linkFragmentsAndUnderscoresStaySilent() {
        assertEquals("Visit link now", TtsTextNormalizer.normalize("Visit https://example.org/a_b#part now"))
    }

    @Test
    fun emptyWavDoesNotTurnHeadersOrMetadataIntoSpeech() {
        val empty = RobotDspProcessor.encodePcm16ToWav(shortArrayOf(), 16000)
        assertEquals(0f, RobotDspProcessor.computeWavRms(empty), 0f)
        val annotated = empty + "JUNK".toByteArray() + byteArrayOf(2, 0, 0, 0, 1, 2)
        annotated[4] = (annotated.size - 8).toByte()
        assertEquals(0f, RobotDspProcessor.computeWavRms(annotated), 0f)
        assertTrue(VoiceActivityDetector.decodePcmOrWav(annotated, 16000).first.isEmpty())
    }

    @Test
    fun rawAndWavMeasurementsAgreeForOneSample() {
        val wav = RobotDspProcessor.encodePcm16ToWav(shortArrayOf(16384), 22050)
        assertEquals(0.5f, RobotDspProcessor.computeWavRms(byteArrayOf(0, 64)), 0f)
        assertEquals(0.5f, RobotDspProcessor.computeWavRms(wav), 0f)
        val (samples, rate) = VoiceActivityDetector.decodePcmOrWav(wav, 16000)
        assertEquals(22050, rate)
        assertArrayEquals(shortArrayOf(16384), samples)
    }

    @Test
    fun oneFrameOfSilenceCanEndSpeech() {
        assertTrue(analyze("xxx.", config.copy(endSilenceMs = 30)).shouldStopStreaming)
    }

    @Test
    fun oddLengthMetadataBeforeAudioIsSkippedWithItsPadding() {
        val wav = RobotDspProcessor.encodePcm16ToWav(shortArrayOf(-16384), 16000)
        val chunk = "JUNK".toByteArray() + byteArrayOf(1, 0, 0, 0, 42, 0)
        val padded = wav.copyOf(36) + chunk + wav.copyOfRange(36, wav.size)
        padded[4] = (padded.size - 8).toByte()
        assertEquals(0.5f, RobotDspProcessor.computeWavRms(padded), 0f)
        assertArrayEquals(shortArrayOf(-16384), VoiceActivityDetector.decodePcmOrWav(padded, 16000).first)
    }
}
