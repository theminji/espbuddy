package com.example.data

import kotlinx.serialization.Serializable

enum class DisplayStyle(val label: String, val resolution: String, val maxCols: Int, val maxRows: Int) {
    OLED_128X64("OLED 128×64", "SSD1306", 20, 4),
    TFT_240X240("TFT 240×240", "ST7789", 24, 5),
    LED_MATRIX("Matrix", "MAX7219", 18, 3)
}

enum class RobotEmotion(val tag: String, val label: String) {
    IDLE("idle", "Idle"),
    HAPPY("happy", "Happy"),
    EXCITED("excited", "Excited"),
    LISTENING("listening", "Listening"),
    THINKING("thinking", "Thinking"),
    SPEAKING("speaking", "Speaking"),
    CURIOUS("curious", "Curious"),
    SLEEPY("sleepy", "Standby"),
    ERROR("error", "Error");

    companion object {
        fun fromText(text: String): RobotEmotion {
            val lower = text.lowercase()
            return when {
                lower.contains("!") && (lower.contains("yay") || lower.contains("awesome") ||
                    lower.contains("great") || lower.contains("hooray")) -> EXCITED
                lower.contains("?") && !lower.contains("!") -> CURIOUS
                lower.contains("sorry") || lower.contains("error") || lower.contains("oops") ||
                    lower.contains("unavailable") || lower.contains("failed") -> ERROR
                lower.contains("hello") || lower.contains("hi ") || lower.contains("happy") ||
                    lower.contains("glad") || lower.contains("sure") -> HAPPY
                else -> HAPPY
            }
        }
    }
}

sealed interface NanoModelState {
    data object Checking : NanoModelState
    data object Available : NanoModelState
    data object Downloadable : NanoModelState
    data class Downloading(val bytesDownloaded: Long) : NanoModelState
    data class Unavailable(val reason: String) : NanoModelState
    data class Error(val message: String) : NanoModelState
}

@Serializable
data class DspParams(
    val pitchShift: Float = 1.24f,
    val ringModHz: Float = 72f,
    val ringModMix: Float = 0.28f,
    val bitcrushBits: Int = 11,
    val combMix: Float = 0.22f,
    val combDelayMs: Float = 11f,
    val robotChirpEnabled: Boolean = true,
    val speakingRate: Float = 1.12f
)

@Serializable
data class SavedVoicePreset(
    val id: String,
    val name: String,
    val note: String = "",
    val dsp: DspParams,
    val systemPrompt: String,
    val isBuiltIn: Boolean = false
)

const val DEFAULT_SYSTEM_PROMPT =
    "You are a cheerful, compact desk robot whose responses appear on a small ESP32 screen. Keep replies friendly and concise (under 28 words) without markdown formatting."

val BUILT_IN_PRESETS: List<SavedVoicePreset> = listOf(
    SavedVoicePreset(
        id = "pixie_bot",
        name = "Upbeat Bot",
        note = "Bright, quick & cheerful",
        dsp = DspParams(
            pitchShift = 1.28f,
            ringModHz = 84f,
            ringModMix = 0.24f,
            bitcrushBits = 12,
            combMix = 0.24f,
            combDelayMs = 9.5f,
            robotChirpEnabled = true,
            speakingRate = 1.14f
        ),
        systemPrompt = DEFAULT_SYSTEM_PROMPT,
        isBuiltIn = true
    ),
    SavedVoicePreset(
        id = "sprocket",
        name = "Metallic",
        note = "Warm ring-mod timbre",
        dsp = DspParams(
            pitchShift = 1.10f,
            ringModHz = 128f,
            ringModMix = 0.42f,
            bitcrushBits = 10,
            combMix = 0.30f,
            combDelayMs = 13f,
            robotChirpEnabled = true,
            speakingRate = 1.05f
        ),
        systemPrompt = "You are a helpful workshop robot displayed on an ESP32 screen. Be clear, witty, and upbeat in under 28 words. Plain text only.",
        isBuiltIn = true
    ),
    SavedVoicePreset(
        id = "retro_toy",
        name = "8-Bit",
        note = "Lo-fi quantized synth",
        dsp = DspParams(
            pitchShift = 1.35f,
            ringModHz = 62f,
            ringModMix = 0.20f,
            bitcrushBits = 7,
            combMix = 0.18f,
            combDelayMs = 8f,
            robotChirpEnabled = true,
            speakingRate = 1.18f
        ),
        systemPrompt = "You are a cheerful retro pocket robot on a small LED screen. Answer playfully in 1 or 2 very short sentences. No markdown.",
        isBuiltIn = true
    ),
    SavedVoicePreset(
        id = "synth_pop",
        name = "Clean Synth",
        note = "Subtle comb shimmer",
        dsp = DspParams(
            pitchShift = 1.04f,
            ringModHz = 48f,
            ringModMix = 0.16f,
            bitcrushBits = 14,
            combMix = 0.38f,
            combDelayMs = 16f,
            robotChirpEnabled = false,
            speakingRate = 1.02f
        ),
        systemPrompt = "You are a calm, polite synthetic assistant on a desk display. Reply directly and concisely in under 25 words.",
        isBuiltIn = true
    ),
    SavedVoicePreset(
        id = "raw",
        name = "Bypass",
        note = "Unprocessed TTS output",
        dsp = DspParams(
            pitchShift = 1.0f,
            ringModHz = 0f,
            ringModMix = 0f,
            bitcrushBits = 16,
            combMix = 0f,
            combDelayMs = 10f,
            robotChirpEnabled = false,
            speakingRate = 1.0f
        ),
        systemPrompt = "You are a concise voice assistant. Reply clearly in under 25 words without markdown.",
        isBuiltIn = true
    )
)

// Backwards-compatible alias for any callers referencing VoicePreset
enum class VoicePreset(
    val id: String,
    val label: String,
    val tagline: String,
    val dsp: DspParams
) {
    PIXIE_BOT("pixie_bot", "Upbeat Bot", "Bright, quick & cheerful", BUILT_IN_PRESETS[0].dsp),
    SPROCKET("sprocket", "Metallic", "Warm ring-mod timbre", BUILT_IN_PRESETS[1].dsp),
    RETRO_TOY("retro_toy", "8-Bit", "Lo-fi quantized synth", BUILT_IN_PRESETS[2].dsp),
    SYNTH_POP("synth_pop", "Clean Synth", "Subtle comb shimmer", BUILT_IN_PRESETS[3].dsp),
    RAW_MODEL("raw", "Bypass", "Unprocessed TTS output", BUILT_IN_PRESETS[4].dsp)
}

data class HuggingFaceModelRecommendation(
    val id: String,
    val name: String,
    val repoId: String,
    val architecture: String,
    val sizeLabel: String,
    val sampleRate: String,
    val summary: String,
    val tuningNote: String
)

val RECOMMENDED_HF_MODELS = listOf(
    HuggingFaceModelRecommendation(
        id = "kitten_nano",
        name = "KittenTTS Nano INT8",
        repoId = "KittenML/kitten-tts-nano-0.8-int8",
        architecture = "StyleTTS-lite ONNX",
        sizeLabel = "~24 MB",
        sampleRate = "24 kHz",
        summary = "15M-param CPU-first ONNX model. Fast enough for real-time phone synthesis with zero GPU.",
        tuningNote = "Use voice 'Kiki' or 'Rosie' + ~22% ring-mod and 1.2x pitch shift."
    ),
    HuggingFaceModelRecommendation(
        id = "kitten_2_nano",
        name = "KittenTTS-2 Nano (INT4/8)",
        repoId = "KittenML/kitten-tts-2-nano",
        architecture = "ONNX CPU Multilingual",
        sizeLabel = "8.8–17.4 MB",
        sampleRate = "24 kHz",
        summary = "Compact per-language ONNX weights (~17M params). Minimal RAM overhead alongside Gemini Nano.",
        tuningNote = "Comb shimmer (10ms) + short intro chirp gives a crisp synthetic feel."
    ),
    HuggingFaceModelRecommendation(
        id = "piper_glados",
        name = "Piper GLaDOS",
        repoId = "csukuangfj/vits-piper-en_US-glados",
        architecture = "VITS / Piper ONNX",
        sizeLabel = "~61 MB",
        sampleRate = "22.05 kHz",
        summary = "Distinctive synthetic robot voice formatted for sherpa-onnx / ONNX Runtime on Android.",
        tuningNote = "Bump pitch to ~1.18x and rate to ~1.10x for a brighter, friendlier tone."
    ),
    HuggingFaceModelRecommendation(
        id = "kokoro_82m",
        name = "Kokoro-82M Quantized",
        repoId = "onnx-community/Kokoro-82M-v1.0-ONNX",
        architecture = "Kokoro ONNX (Q8)",
        sizeLabel = "~90 MB",
        sampleRate = "24 kHz",
        summary = "Strong prosody and fast ARM CPU inference. Good base when you want expressive cadence.",
        tuningNote = "Blend 30% ring-mod + 10-bit crush so it stays clearly mechanical."
    ),
    HuggingFaceModelRecommendation(
        id = "piper_low_16k",
        name = "Piper Low 16kHz Voices",
        repoId = "rhasspy/piper-voices",
        architecture = "VITS / Piper ONNX",
        sizeLabel = "15–35 MB",
        sampleRate = "16 kHz",
        summary = "Native 16 kHz matches ESP32 I2S DACs (MAX98357A) with zero resampling.",
        tuningNote = "Low-tier checkpoints naturally add subtle digital artifacts."
    )
)

data class ImportedOnnxModel(
    val id: String,
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
    val inputNames: List<String>,
    val outputNames: List<String>,
    val validOnnx: Boolean,
    val statusNote: String,
    val importedAtMs: Long
)

@Serializable
data class ToolCallRecord(
    val id: String,
    val toolName: String,
    val argumentsJson: String = "{}",
    val resultJson: String = "{}",
    val summary: String = "",
    val success: Boolean = true,
    val durationMs: Long = 0L,
    val turnIndex: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
data class AgentMemoryEntry(
    val key: String,
    val value: String,
    val category: String = "general",
    val updatedAtMs: Long = System.currentTimeMillis(),
    val priority: Int = 5,
    val pinned: Boolean = false
)

@Serializable
data class AgentTask(
    val id: String,
    val title: String,
    val due: String = "",
    val done: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class PipelineTrace(
    val sttMs: Long = 0,
    val llmMs: Long = 0,
    val ttsMs: Long = 0,
    val dspMs: Long = 0,
    val wavBytes: Int = 0,
    val sampleRate: Int = 16000,
    val durationMs: Long = 0,
    val engineLabel: String = "Local DSP",
    val toolUsed: String? = null,
    val toolCallCount: Int = 0,
    val toolMode: String? = null,
    val spokenText: String? = null,
    val ttfaMs: Long = 0
) {
    val totalMs: Long get() = sttMs + llmMs + ttsMs + dspMs
}

@Serializable
data class ChatTurn(
    val id: String,
    val role: Role,
    val text: String,
    val emotion: RobotEmotion = RobotEmotion.HAPPY,
    val audioId: String? = null,
    val userAudioPath: String? = null,
    val source: String = "UI",
    val trace: PipelineTrace? = null,
    val toolCall: ToolCallRecord? = null,
    val toolCalls: List<ToolCallRecord> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis()
) {
    enum class Role { USER, ROBOT, SYSTEM, TOOL_CALL, TOOL_RESULT }
}

data class EspDisplayFrame(
    val lines: List<String> = listOf("READY", "WAITING FOR INPUT"),
    val rawText: String = "Ready. Send a message or start the API server.",
    val emotion: RobotEmotion = RobotEmotion.IDLE,
    val speaking: Boolean = false,
    val listening: Boolean = false,
    val waveform: List<Float> = List(24) { 0.08f },
    val source: String = "LOCAL",
    val sampleRate: Int = 16000,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class ConversationThreadMeta(
    val id: String,
    val title: String,
    val turnCount: Int = 0,
    val toolCallCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val rollingSummary: String = "",
    val summarizedUpToTurnCount: Int = 0
)

data class ActiveTimer(
    val id: String,
    val label: String,
    val totalSeconds: Int,
    val remainingSeconds: Int,
    val fireAtMs: Long,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class ApiLogEntry(
    val id: String,
    val method: String,
    val path: String,
    val statusCode: Int,
    val clientIp: String,
    val summary: String,
    val latencyMs: Long,
    val bytesOut: Int,
    val timestampMs: Long = System.currentTimeMillis()
)

data class ServerState(
    val isRunning: Boolean = false,
    val port: Int = 8765,
    val localIp: String = "127.0.0.1",
    val requestCount: Int = 0,
    val startedAtMs: Long = 0L,
    val lastError: String? = null,
    val nanoStatusLabel: String = "CHECKING",
    val activePresetLabel: String = BUILT_IN_PRESETS.first().name,
    val activeOnnxName: String? = null
)

data class BotSettings(
    val port: Int = 8765,
    val selectedPresetId: String = BUILT_IN_PRESETS.first().id,
    val dspParams: DspParams = BUILT_IN_PRESETS.first().dsp,
    val displayStyle: DisplayStyle = DisplayStyle.OLED_128X64,
    val autoSpeak: Boolean = true,
    val ttsDirectFallback: Boolean = true,
    val activeOnnxModelId: String? = null,
    val robotPersona: String = DEFAULT_SYSTEM_PROMPT,
    val customPresets: List<SavedVoicePreset> = emptyList(),
    val defaultCity: String = "Seattle",
    val preprocessTtsText: Boolean = true,
    val toolsEnabled: Boolean = true,
    val vadConfig: com.example.audio.VadConfig = com.example.audio.VadConfig(),
    val keepAwakeLock: Boolean = true,
    val autoStartServer: Boolean = false,
    val bleAutoReconnect: Boolean = true,
    val bleLastDeviceAddress: String = "",
    val bleLastDeviceName: String = "",
    val apiAuthToken: String = "",
    val bleStreamAudioDownlink: Boolean = false,
    val useAlarmClockForTimers: Boolean = false,
    val bargeInConfig: com.example.audio.BargeInConfig = com.example.audio.BargeInConfig(),
    val autoFollowUp: Boolean = true
) {
    val allPresets: List<SavedVoicePreset>
        get() = BUILT_IN_PRESETS + customPresets
}
