package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.botBridgeDataStore by preferencesDataStore(name = "botbridge_settings")

class SettingsStore(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val PORT = intPreferencesKey("api_port")
        val PRESET_ID = stringPreferencesKey("voice_preset_id")
        val PITCH_SHIFT = floatPreferencesKey("dsp_pitch")
        val RING_MOD_HZ = floatPreferencesKey("dsp_ring_hz")
        val RING_MOD_MIX = floatPreferencesKey("dsp_ring_mix")
        val BITCRUSH_BITS = intPreferencesKey("dsp_bitcrush")
        val COMB_MIX = floatPreferencesKey("dsp_comb_mix")
        val COMB_DELAY_MS = floatPreferencesKey("dsp_comb_delay_ms")
        val CHIRP_ENABLED = booleanPreferencesKey("dsp_chirp")
        val SPEAKING_RATE = floatPreferencesKey("dsp_rate")
        val DISPLAY_STYLE = stringPreferencesKey("esp_display_style")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak")
        val TTS_DIRECT_FALLBACK = booleanPreferencesKey("tts_direct_fallback")
        val ACTIVE_ONNX_ID = stringPreferencesKey("active_onnx_id")
        val ROBOT_PERSONA = stringPreferencesKey("robot_persona")
        val CUSTOM_PRESETS_JSON = stringPreferencesKey("custom_presets_json")
        val DEFAULT_CITY = stringPreferencesKey("default_city")
        val PREPROCESS_TTS = booleanPreferencesKey("preprocess_tts_text")
        val TOOLS_ENABLED = booleanPreferencesKey("tools_enabled")
        val VAD_MARGIN_DB = floatPreferencesKey("vad_margin_db")
        val VAD_MIN_DBFS = floatPreferencesKey("vad_min_dbfs")
        val VAD_ONSET_MS = intPreferencesKey("vad_onset_ms")
        val VAD_END_SILENCE_MS = intPreferencesKey("vad_end_silence_ms")
        val VAD_AUTO_ASR = booleanPreferencesKey("vad_auto_asr")
        val KEEP_AWAKE_LOCK = booleanPreferencesKey("keep_awake_lock")
        val AUTO_START_SERVER = booleanPreferencesKey("auto_start_server")
        val BLE_AUTO_RECONNECT = booleanPreferencesKey("ble_auto_reconnect")
        val BLE_LAST_ADDRESS = stringPreferencesKey("ble_last_address")
        val BLE_LAST_NAME = stringPreferencesKey("ble_last_name")
        val API_AUTH_TOKEN = stringPreferencesKey("api_auth_token")
        val BLE_AUDIO_DOWNLINK = booleanPreferencesKey("ble_audio_downlink")
        val USE_ALARM_CLOCK = booleanPreferencesKey("use_alarm_clock_for_timers")
        val BARGE_IN_ENABLED = booleanPreferencesKey("barge_in_enabled")
        val BARGE_IN_AEC_NS = booleanPreferencesKey("barge_in_aec_ns")
        val BARGE_IN_DUCK_VOLUME = floatPreferencesKey("barge_in_duck_volume")
        val BARGE_IN_MARGIN_DB = floatPreferencesKey("barge_in_margin_db")
        val BARGE_IN_ONSET_MS = intPreferencesKey("barge_in_onset_ms")
        val BARGE_IN_CONFIRM_MS = intPreferencesKey("barge_in_confirm_ms")
        val BARGE_IN_REQUIRE_KEYWORD = booleanPreferencesKey("barge_in_require_keyword")
        val BARGE_IN_KEYWORDS = stringPreferencesKey("barge_in_keywords")
        val BARGE_IN_WAKE_PHRASE = stringPreferencesKey("barge_in_wake_phrase")
        val BARGE_IN_ALLOW_NO_VOSK = booleanPreferencesKey("barge_in_allow_no_vosk")
        val BARGE_IN_AUTO_RESUME = booleanPreferencesKey("barge_in_auto_resume")
        val AUTO_FOLLOW_UP = booleanPreferencesKey("auto_follow_up")
    }

    val settingsFlow: Flow<BotSettings> = context.botBridgeDataStore.data.map { prefs ->
        val defaultPreset = BUILT_IN_PRESETS.first()
        val customPresets = prefs[Keys.CUSTOM_PRESETS_JSON]
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { json.decodeFromString<List<SavedVoicePreset>>(raw) }.getOrNull() }
            .orEmpty()

        val presetId = prefs[Keys.PRESET_ID] ?: defaultPreset.id
        val matched = (BUILT_IN_PRESETS + customPresets).firstOrNull { it.id == presetId } ?: defaultPreset
        val styleName = prefs[Keys.DISPLAY_STYLE] ?: DisplayStyle.OLED_128X64.name
        val style = DisplayStyle.entries.firstOrNull { it.name == styleName } ?: DisplayStyle.OLED_128X64

        BotSettings(
            port = prefs[Keys.PORT] ?: 8765,
            selectedPresetId = presetId,
            dspParams = DspParams(
                pitchShift = prefs[Keys.PITCH_SHIFT] ?: matched.dsp.pitchShift,
                ringModHz = prefs[Keys.RING_MOD_HZ] ?: matched.dsp.ringModHz,
                ringModMix = prefs[Keys.RING_MOD_MIX] ?: matched.dsp.ringModMix,
                bitcrushBits = prefs[Keys.BITCRUSH_BITS] ?: matched.dsp.bitcrushBits,
                combMix = prefs[Keys.COMB_MIX] ?: matched.dsp.combMix,
                combDelayMs = prefs[Keys.COMB_DELAY_MS] ?: matched.dsp.combDelayMs,
                robotChirpEnabled = prefs[Keys.CHIRP_ENABLED] ?: matched.dsp.robotChirpEnabled,
                speakingRate = prefs[Keys.SPEAKING_RATE] ?: matched.dsp.speakingRate
            ),
            displayStyle = style,
            autoSpeak = prefs[Keys.AUTO_SPEAK] ?: true,
            ttsDirectFallback = prefs[Keys.TTS_DIRECT_FALLBACK] ?: true,
            activeOnnxModelId = prefs[Keys.ACTIVE_ONNX_ID]?.takeIf { it.isNotBlank() },
            robotPersona = prefs[Keys.ROBOT_PERSONA] ?: matched.systemPrompt,
            customPresets = customPresets,
            defaultCity = prefs[Keys.DEFAULT_CITY] ?: "Seattle",
            preprocessTtsText = prefs[Keys.PREPROCESS_TTS] ?: true,
            toolsEnabled = prefs[Keys.TOOLS_ENABLED] ?: true,
            vadConfig = com.example.audio.VadConfig(
                marginDb = prefs[Keys.VAD_MARGIN_DB] ?: 8.0f,
                minEnergyDbfs = prefs[Keys.VAD_MIN_DBFS] ?: -46.0f,
                onsetMs = prefs[Keys.VAD_ONSET_MS] ?: 120,
                endSilenceMs = prefs[Keys.VAD_END_SILENCE_MS] ?: 850,
                autoTriggerAsr = prefs[Keys.VAD_AUTO_ASR] ?: false
            ),
            keepAwakeLock = prefs[Keys.KEEP_AWAKE_LOCK] ?: true,
            autoStartServer = prefs[Keys.AUTO_START_SERVER] ?: false,
            bleAutoReconnect = prefs[Keys.BLE_AUTO_RECONNECT] ?: true,
            bleLastDeviceAddress = prefs[Keys.BLE_LAST_ADDRESS].orEmpty(),
            bleLastDeviceName = prefs[Keys.BLE_LAST_NAME].orEmpty(),
            apiAuthToken = prefs[Keys.API_AUTH_TOKEN].orEmpty(),
            bleStreamAudioDownlink = prefs[Keys.BLE_AUDIO_DOWNLINK] ?: false,
            useAlarmClockForTimers = prefs[Keys.USE_ALARM_CLOCK] ?: false,
            bargeInConfig = com.example.audio.BargeInConfig(
                enabled = prefs[Keys.BARGE_IN_ENABLED] ?: false,
                useAecAndNs = prefs[Keys.BARGE_IN_AEC_NS] ?: true,
                duckVolume = prefs[Keys.BARGE_IN_DUCK_VOLUME] ?: 0.20f,
                marginDb = prefs[Keys.BARGE_IN_MARGIN_DB] ?: 11.0f,
                onsetMs = prefs[Keys.BARGE_IN_ONSET_MS] ?: 280,
                confirmTimeoutMs = (prefs[Keys.BARGE_IN_CONFIRM_MS] ?: 1600).toLong(),
                requireKeyword = prefs[Keys.BARGE_IN_REQUIRE_KEYWORD] ?: true,
                stopKeywords = prefs[Keys.BARGE_IN_KEYWORDS] ?: com.example.audio.BargeInConfig.DEFAULT_STOP_KEYWORDS,
                wakePhrase = prefs[Keys.BARGE_IN_WAKE_PHRASE].orEmpty(),
                allowVoiceCancelWithoutVosk = prefs[Keys.BARGE_IN_ALLOW_NO_VOSK] ?: false,
                autoResumeListeningAfterInterrupt = prefs[Keys.BARGE_IN_AUTO_RESUME] ?: true
            ),
            autoFollowUp = prefs[Keys.AUTO_FOLLOW_UP] ?: true
        )
    }

    suspend fun applyPreset(preset: SavedVoicePreset) {
        context.botBridgeDataStore.edit { prefs ->
            prefs[Keys.PRESET_ID] = preset.id
            prefs[Keys.PITCH_SHIFT] = preset.dsp.pitchShift
            prefs[Keys.RING_MOD_HZ] = preset.dsp.ringModHz
            prefs[Keys.RING_MOD_MIX] = preset.dsp.ringModMix
            prefs[Keys.BITCRUSH_BITS] = preset.dsp.bitcrushBits
            prefs[Keys.COMB_MIX] = preset.dsp.combMix
            prefs[Keys.COMB_DELAY_MS] = preset.dsp.combDelayMs
            prefs[Keys.CHIRP_ENABLED] = preset.dsp.robotChirpEnabled
            prefs[Keys.SPEAKING_RATE] = preset.dsp.speakingRate
            prefs[Keys.ROBOT_PERSONA] = preset.systemPrompt
        }
    }

    suspend fun saveCustomPreset(preset: SavedVoicePreset) {
        context.botBridgeDataStore.edit { prefs ->
            val current = prefs[Keys.CUSTOM_PRESETS_JSON]
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { json.decodeFromString<List<SavedVoicePreset>>(raw) }.getOrNull() }
                .orEmpty()

            val updated = if (current.any { it.id == preset.id }) {
                current.map { if (it.id == preset.id) preset else it }
            } else {
                current + preset
            }
            prefs[Keys.CUSTOM_PRESETS_JSON] = json.encodeToString(updated)
            prefs[Keys.PRESET_ID] = preset.id
            prefs[Keys.PITCH_SHIFT] = preset.dsp.pitchShift
            prefs[Keys.RING_MOD_HZ] = preset.dsp.ringModHz
            prefs[Keys.RING_MOD_MIX] = preset.dsp.ringModMix
            prefs[Keys.BITCRUSH_BITS] = preset.dsp.bitcrushBits
            prefs[Keys.COMB_MIX] = preset.dsp.combMix
            prefs[Keys.COMB_DELAY_MS] = preset.dsp.combDelayMs
            prefs[Keys.CHIRP_ENABLED] = preset.dsp.robotChirpEnabled
            prefs[Keys.SPEAKING_RATE] = preset.dsp.speakingRate
            prefs[Keys.ROBOT_PERSONA] = preset.systemPrompt
        }
    }

    suspend fun deleteCustomPreset(presetId: String) {
        context.botBridgeDataStore.edit { prefs ->
            val current = prefs[Keys.CUSTOM_PRESETS_JSON]
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { json.decodeFromString<List<SavedVoicePreset>>(raw) }.getOrNull() }
                .orEmpty()
            val updated = current.filterNot { it.id == presetId }
            prefs[Keys.CUSTOM_PRESETS_JSON] = json.encodeToString(updated)
            if (prefs[Keys.PRESET_ID] == presetId) {
                val fallback = BUILT_IN_PRESETS.first()
                prefs[Keys.PRESET_ID] = fallback.id
                prefs[Keys.ROBOT_PERSONA] = fallback.systemPrompt
            }
        }
    }

    suspend fun updateDsp(params: DspParams, presetId: String = "custom") {
        context.botBridgeDataStore.edit { prefs ->
            prefs[Keys.PRESET_ID] = presetId
            prefs[Keys.PITCH_SHIFT] = params.pitchShift
            prefs[Keys.RING_MOD_HZ] = params.ringModHz
            prefs[Keys.RING_MOD_MIX] = params.ringModMix
            prefs[Keys.BITCRUSH_BITS] = params.bitcrushBits
            prefs[Keys.COMB_MIX] = params.combMix
            prefs[Keys.COMB_DELAY_MS] = params.combDelayMs
            prefs[Keys.CHIRP_ENABLED] = params.robotChirpEnabled
            prefs[Keys.SPEAKING_RATE] = params.speakingRate
        }
    }

    suspend fun updateDisplayStyle(style: DisplayStyle) {
        context.botBridgeDataStore.edit { it[Keys.DISPLAY_STYLE] = style.name }
    }

    suspend fun updatePort(port: Int) {
        context.botBridgeDataStore.edit { it[Keys.PORT] = port.coerceIn(1024, 65535) }
    }

    suspend fun updateAutoSpeak(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.AUTO_SPEAK] = enabled }
    }

    suspend fun updateTtsDirectFallback(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.TTS_DIRECT_FALLBACK] = enabled }
    }

    suspend fun updateActiveOnnxId(modelId: String?) {
        context.botBridgeDataStore.edit { it[Keys.ACTIVE_ONNX_ID] = modelId.orEmpty() }
    }

    suspend fun updatePersona(persona: String) {
        context.botBridgeDataStore.edit { it[Keys.ROBOT_PERSONA] = persona }
    }

    suspend fun updateDefaultCity(city: String) {
        context.botBridgeDataStore.edit { it[Keys.DEFAULT_CITY] = city.trim() }
    }

    suspend fun updatePreprocessTts(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.PREPROCESS_TTS] = enabled }
    }

    suspend fun updateToolsEnabled(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.TOOLS_ENABLED] = enabled }
    }

    suspend fun updateVadConfig(config: com.example.audio.VadConfig) {
        context.botBridgeDataStore.edit { prefs ->
            prefs[Keys.VAD_MARGIN_DB] = config.marginDb.coerceIn(3f, 20f)
            prefs[Keys.VAD_MIN_DBFS] = config.minEnergyDbfs.coerceIn(-65f, -20f)
            prefs[Keys.VAD_ONSET_MS] = config.onsetMs.coerceIn(60, 420)
            prefs[Keys.VAD_END_SILENCE_MS] = config.endSilenceMs.coerceIn(300, 2400)
            prefs[Keys.VAD_AUTO_ASR] = config.autoTriggerAsr
        }
    }

    suspend fun updateKeepAwakeLock(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.KEEP_AWAKE_LOCK] = enabled }
    }

    suspend fun updateAutoStartServer(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.AUTO_START_SERVER] = enabled }
    }

    suspend fun updateBleAutoReconnect(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.BLE_AUTO_RECONNECT] = enabled }
    }

    suspend fun updateBleLastDevice(address: String, name: String) {
        context.botBridgeDataStore.edit { prefs ->
            prefs[Keys.BLE_LAST_ADDRESS] = address
            prefs[Keys.BLE_LAST_NAME] = name
        }
    }

    suspend fun updateApiAuthToken(token: String) {
        context.botBridgeDataStore.edit { it[Keys.API_AUTH_TOKEN] = token.trim() }
    }

    suspend fun updateBleStreamAudioDownlink(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.BLE_AUDIO_DOWNLINK] = enabled }
    }

    suspend fun updateUseAlarmClockForTimers(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.USE_ALARM_CLOCK] = enabled }
    }

    suspend fun updateBargeInConfig(config: com.example.audio.BargeInConfig) {
        context.botBridgeDataStore.edit { prefs ->
            prefs[Keys.BARGE_IN_ENABLED] = config.enabled
            prefs[Keys.BARGE_IN_AEC_NS] = config.useAecAndNs
            prefs[Keys.BARGE_IN_DUCK_VOLUME] = config.duckVolume.coerceIn(0.05f, 0.5f)
            prefs[Keys.BARGE_IN_MARGIN_DB] = config.marginDb.coerceIn(6f, 22f)
            prefs[Keys.BARGE_IN_ONSET_MS] = config.onsetMs.coerceIn(150, 600)
            prefs[Keys.BARGE_IN_CONFIRM_MS] = config.confirmTimeoutMs.toInt().coerceIn(800, 3500)
            prefs[Keys.BARGE_IN_REQUIRE_KEYWORD] = config.requireKeyword
            prefs[Keys.BARGE_IN_KEYWORDS] = config.stopKeywords
            prefs[Keys.BARGE_IN_WAKE_PHRASE] = config.wakePhrase
            prefs[Keys.BARGE_IN_ALLOW_NO_VOSK] = config.allowVoiceCancelWithoutVosk
            prefs[Keys.BARGE_IN_AUTO_RESUME] = config.autoResumeListeningAfterInterrupt
        }
    }

    suspend fun updateAutoFollowUp(enabled: Boolean) {
        context.botBridgeDataStore.edit { it[Keys.AUTO_FOLLOW_UP] = enabled }
    }
}
