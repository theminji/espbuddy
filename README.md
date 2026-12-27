# BotBridge

**BotBridge** is an Android companion app that offloads speech processing and on-device AI for an **ESP32** hardware robot. The ESP32 stays lightweight—handling wake-word detection, microphone capture, speaker output, and screen rendering—while the phone runs **VAD, ASR, Gemini Nano (LLM), tool calls, text preprocessing, streaming robot-voice TTS + DSP**, and an embedded local Wi-Fi HTTP server.

- **Package / App ID:** `com.aistudio.botbridge.vxkprm`
- **Version:** `3.0` (`versionCode = 3`)
- **Platform:** Android 8.0+ (`minSdk = 26`, `targetSdk = 37`, Kotlin + Jetpack Compose + Material 3)
- **Default API Address:** `http://<phone-lan-ip>:8765`

> For full HTTP endpoint specs, JSON schemas, NDJSON streaming events, and ESP32 examples, see [API_DOCS.md](./API_DOCS.md).

---

## Architecture Overview

```text
ESP32 Board                                    Android Phone (BotBridge)
─────────────────────────────                  ─────────────────────────────────────────────
[Wake Word] ──POST /api/wake─────────────────► Opens VAD session & listening state
[I2S Mic]   ──POST /api/audio (PCM/WAV)──────► 16 kHz VAD (dBFS + adaptive floor + ZCR)
                                               Android SpeechRecognizer (phone-mic ASR)
[Text/Cmd]  ──POST /api/chat/stream──────────► Live System Prompt (date/time/city + tools)
                                               ├─ Direct / TOOL: router (Open-Meteo, math…)
                                               └─ Gemini Nano (ML Kit GenAI Prompt API)
                                               SentenceStreamChunker (clause-by-clause)
                                               TtsTextNormalizer (dates, times, units, $)
                                               Android TTS + RobotDspProcessor (16 kHz WAV)
[I2S DAC]   ◄─NDJSON audio chunks / WAV URL──  AudioTrack streaming playback + LRU cache
[OLED/TFT]  ◄─display_lines + emotion tag────  Embedded NanoHTTPD Foreground Service
```

---

## Features

### 1. Console
- **Flat ESP32 output preview:** Live monospace wrapped preview for `OLED 128×64` (20×4), `TFT 240×240` (24×5), and `Matrix` (18×3) displays with emotion tag (`idle`, `happy`, `excited`, `listening`, `thinking`, `speaking`, `curious`, `error`).
- **On-device Gemini Nano status:** Uses the official ML Kit GenAI Prompt API (`com.google.mlkit:genai-prompt`). Checks AICore availability, supports model download, streams tokens live, and falls back gracefully to direct TTS when AICore/Gemini Nano is unavailable.
- **Voice Activity Detection (VAD) strip:** Live 16 kHz phone-mic monitor displaying current state (`IDLE`, `ONSET`, `SPEECH`, `TRAILING_SILENCE`, `END_OF_SPEECH`), dBFS bar with adaptive threshold marker, noise floor, ZCR, and utterance counter.
- **Speech-to-Text (ASR):** Uses Android `SpeechRecognizer` (preferring on-device recognition on API 31+). Releases the VAD `AudioRecord` lock before starting `SpeechRecognizer` when hands-free auto-ASR is enabled.
- **New chat button:** Clears the current session, stops active streaming/playback, and resets the ESP32 preview.
- **Pipeline telemetry per turn:** Shows `ttfa` (time-to-first-audio), `stt`, `llm`, `tts`, `dsp`, WAV size, tool used, and normalized `tts:` text preview.

### 2. Streaming Text-to-Speech & Robot DSP
- **Clause-by-clause streaming:** `SentenceStreamChunker` emits natural speech clauses as soon as sentence boundaries (or an early first clause comma/colon/semicolon) arrive, while holding back partial `TOOL:` lines so tool commands are never spoken aloud.
- **Concurrent double-buffered pipeline:** Clause synthesis runs in parallel with live playback through a single open `AudioTrack` (`MODE_STREAM`) so speech starts before the LLM finishes generating.
- **Cheerful robot DSP (`RobotDspProcessor`):** Outputs **16 kHz, mono, 16-bit PCM WAV** suitable for ESP32 I2S DACs (e.g., MAX98357A) with:
  - Pitch shift (`0.75×` – `1.65×`)
  - Ring modulation (`Hz` + wet mix)
  - Metallic comb filter shimmer (delay + mix)
  - Bitcrusher (`4` – `16` bit)
  - Optional rising intro / falling outro robot chirps (applied once across streamed utterances with soft edge fades between chunks)
  - Speaking rate control
- **TTS text preprocessing (`TtsTextNormalizer`):** Expands ISO/slash dates, times, currency, temperatures (`°F`/`°C`), percentages, units (`kHz`, `MHz`, `Hz`, `ms`, `mph`, `km/h`, `GB`, `MB`, `KB`, `dB`), ordinals, comma-formatted integers, decimals, and hardware acronyms (`ESP32`, `API`, `TTS`, `STT`, `LLM`, `CPU`, `JSON`, `OLED`, `TFT`, `I2S`).

### 3. Voice Presets & Dynamic System Prompts
- **Built-in presets:** `Upbeat Bot`, `Metallic`, `8-Bit`, `Clean Synth`, and `Bypass`.
- **Custom presets:** Save, update, delete, and switch custom presets that bundle **both** DSP parameters and a custom system prompt (persisted locally via Jetpack DataStore).
- **Automatic date/time context:** `SystemPromptBuilder` automatically appends the current local date, time, timezone, and default city to every system prompt—including previously saved presets—before each LLM call.

### 4. Multi-Turn AI Agent & Tool Suite (`AgentOrchestrator` + `AgentToolRegistry`)
BotBridge runs a **multi-turn tool-calling agent** (up to 5 tool iterations per prompt) with **zero regex-only routing**:
- **Native ML Kit Function Calling** (`Feature.FUNCTION_CALLING` + `FunctionDeclaration` + `FunctionCallPart` / `FunctionResponsePart`) when supported by the device's AICore runtime.
- **Structured Multi-Turn JSON Tool Loop** (`{"tool":"...","args":{...}}`) when Gemini Nano is available without native function calling.
- **Full conversation persistence:** Every `TOOL_CALL` and `TOOL_RESULT` (arguments, JSON result, latency, success) is saved in `agent_conversation.json` and visible as collapsible rows in the Console.
- **Clean ESP32 output:** Only the final plain-text natural response is spoken/displayed on the ESP32 over HTTP or BLE.

| Category | Tools (23 total) |
| --- | --- |
| **Web** | `web_search`, `fetch_webpage` (SSRF-safe HTTPS), `wikipedia_summary` |
| **Info** | `get_weather` (Open-Meteo), `get_current_time` |
| **Device** | `get_device_status`, `get_esp_status` |
| **Utility** | `calculate`, `convert_units`, `flip_coin`, `roll_dice` |
| **Memory** | `save_memory`, `recall_memory`, `list_memories`, `delete_memory`, `search_conversation` |
| **Tasks** | `add_task`, `list_tasks`, `complete_task`, `delete_task` |
| **Action** | `set_timer`, `open_url`, `set_clipboard` |

### 5. Hugging Face `.onnx` Model Slot
- Import local `.onnx` files via Android Storage Access Framework (no broad storage permissions required) and validate input/output tensors with **ONNX Runtime** (`onnxruntime-android`).
- In-app recommendations for cheerful/compact robot voices:
  - `KittenML/kitten-tts-nano-0.8-int8` (~24 MB, 24 kHz)
  - `KittenML/kitten-tts-2-nano` (8.8–17.4 MB, 24 kHz)
  - `csukuangfj/vits-piper-en_US-glados` (~61 MB, 22.05 kHz)
  - `onnx-community/Kokoro-82M-v1.0-ONNX` (~90 MB, 24 kHz)
  - `rhasspy/piper-voices` (15–35 MB, native 16 kHz)

### 6. Native BLE GATT Transport (No Wi-Fi Needed)
- Acts as a **BLE Central / GATT Client** for `ESP32-C3` (`BotBridge-Robot`) using Nordic UART-style UUIDs (`6E400001-…`, RX `6E400002-…`, TX `6E400003-…`) with zero Classic/SPP dependency.
- Dedicated **BLE** tab for service-UUID scanning, device picker, bonding control, protocol step indicators, manual `START\n` / chunked ASCII test writes, and packet logs.
- Sequential callback-awaited GATT queue (`onDescriptorWrite` before `START\n`; `onCharacteristicWrite` between each `<=20`-byte OLED ASCII chunk + trailing `\n`), automatic reconnect when back in range, shared `ChatPipeline` text-only Gemini Nano replies (skipping audio), and extensible `BleTransport.sendBinaryFrame()` hooks for future PCM mic / audio streaming.

### 7. Background Execution & Permissions
- Embedded `NanoHTTPD` server and `BleGattManager` share `EspBridgeForegroundService` (`foregroundServiceType="dataSync|connectedDevice"`). Either transport can run independently—stopping HTTP does not drop BLE.
- Optional **CPU `PARTIAL_WAKE_LOCK`** (HTTP or BLE) and **low-latency `WifiLock`** (HTTP only) keep the service responsive with the screen off.
- Optional **Auto-start API on app open** toggle.
- Safe `onTimeout(startId, fgsType)` handler for Android 15+ background `dataSync` time limits.
- **Background execution** card in the **ESP32 API** tab displays live status for:
  - Battery optimization exemption (`PowerManager.isIgnoringBatteryOptimizations`) with zero-permission system settings shortcuts (`ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` and App Info)
  - `POST_NOTIFICATIONS` runtime permission (Android 13+)

---

## Permissions Used

| Permission | Type | Purpose |
| --- | --- | --- |
| `INTERNET` | Normal | Local HTTP server & Open-Meteo weather lookup |
| `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` | Normal | Local LAN IP detection & `WifiLock` |
| `WAKE_LOCK` | Normal | Keeps HTTP server / BLE CPU responsive when screen is off |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` / `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Normal | Runs background HTTP API and BLE GATT client |
| `BLUETOOTH_SCAN` (`neverForLocation`) / `BLUETOOTH_CONNECT` | Runtime (API 31+) | BLE scanning, GATT connection, and bonding without location |
| `ACCESS_FINE_LOCATION` | Runtime (API ≤30 only) | Legacy BLE scanning on Android 11 and lower |
| `RECORD_AUDIO` | Runtime | Phone-mic VAD monitor & `SpeechRecognizer` |
| `POST_NOTIFICATIONS` | Runtime (API 33+) | Ongoing notification showing HTTP/BLE status |

---

## Key Project Structure

```text
app/src/main/java/com/example/
├── MainActivity.kt                  # Edge-to-edge M3 scaffold, adaptive NavBar / NavRail
├── ai/
│   ├── GeminiNanoEngine.kt          # ML Kit GenAI Prompt API wrapper (status, download, stream)
│   ├── SystemPromptBuilder.kt       # Appends live date/time/city & compact TOOL: spec
│   └── RobotTools.kt                # Open-Meteo weather, time, battery, math, timer, dice, coin
├── audio/
│   ├── VoiceActivityDetector.kt     # 16 kHz energy dBFS + adaptive floor + ZCR VAD engine
│   ├── VadMicMonitor.kt             # AudioRecord streaming mic monitor feeding VAD
│   ├── SpeechRecognizerEngine.kt    # Android on-device-preferred STT wrapper
│   ├── SentenceStreamChunker.kt     # Incremental LLM clause splitter with TOOL: guard
│   ├── TtsTextNormalizer.kt         # Number/date/time/currency/unit/acronym normalizer
│   ├── RobotDspProcessor.kt         # 16 kHz WAV DSP (pitch, ring-mod, comb, bitcrush, chirps)
│   ├── RobotTtsEngine.kt            # Mutex-guarded TTS + open AudioTrack streaming playback
│   └── OnnxModelManager.kt          # SAF .onnx importer & ONNX Runtime tensor validator
├── data/
│   ├── Models.kt                    # Presets, DSP/VAD config, trace, server/display models
│   └── SettingsStore.kt             # Jetpack DataStore persistence
├── service/
│   ├── BridgeStateHolder.kt         # Shared server state, display frame, logs, WAV LRU cache
│   ├── EspLocalHttpServer.kt        # NanoHTTPD REST + chunked NDJSON streaming server
│   └── EspBridgeForegroundService.kt# Foreground service with WakeLock/WifiLock & onTimeout
└── ui/
    ├── BotBridgeViewModel.kt        # Concurrent streaming TTS pipeline & state orchestration
    ├── components/VirtualEspDisplay.kt
    └── screens/
        ├── ConsoleScreen.kt         # Preview, Nano bar, VAD strip, presets, chat, composer
        ├── VoiceLabScreen.kt        # Presets, system prompt, DSP, tools, VAD tuning, ONNX slot
        └── EspApiScreen.kt          # Server control, background card, loopback test, snippet
```

---

## Known Limitations

- **Gemini Nano availability:** Requires an AICore-supported device with Gemini Nano provisioned. On unsupported devices/emulators, the app reports `UNAVAILABLE` and falls back to direct TTS (direct tool intents like weather, time, battery, math, and timers still work).
- **Raw ESP32 I2S PCM → Text ASR:** Android's built-in `SpeechRecognizer` reads only the phone's microphone. `POST /api/audio` runs full phone-side VAD on uploaded ESP32 PCM/WAV audio, and accepts an optional `X-Transcript` header for TTS/reply testing until an offline ASR model (e.g., Whisper/Vosk/sherpa-onnx) is wired in.
- **ONNX TTS synthesis:** Importing an `.onnx` model validates its file and tensor metadata with ONNX Runtime; phoneme/tokenizer inference still uses Android `TextToSpeech` + `RobotDspProcessor` until model-specific frontends are connected.
- **Android 15+ background runtime:** `dataSync` foreground services are limited by the OS to 6 hours per 24 hours while backgrounded; BotBridge handles `onTimeout` cleanly instead of crashing.
- **Phone-mic VAD:** Stays foreground-only; the ESP32 handles always-on wake-word detection.
