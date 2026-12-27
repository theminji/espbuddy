# BotBridge Local HTTP API Documentation

BotBridge embeds a `NanoHTTPD` HTTP server inside an Android foreground service so an **ESP32** (or any device on the same Wi-Fi LAN) can send wake signals, audio buffers, and chat prompts—and receive **16 kHz mono 16-bit PCM WAV** robot audio plus pre-wrapped display text.

- **Base URL:** `http://<phone-lan-ip>:<port>` (default port: `8765`, configurable `1024`–`65535`)
- **Cleartext HTTP:** Enabled on local LAN (`android:usesCleartextTraffic="true"`).
- **CORS:** Enabled for all endpoints:
  - `Access-Control-Allow-Origin: *`
  - `Access-Control-Allow-Methods: GET, POST, OPTIONS`
  - `Access-Control-Allow-Headers: Content-Type, X-Transcript, X-Session-Id`
- **Audio Format:** `16000 Hz`, mono, signed 16-bit little-endian PCM (`audio/wav`).
- **Audio Cache:** Synthesized WAV clips are cached in memory by `audio_id` and retrievable at `GET /api/audio/{id}` until evicted or the service stops.

---

## Native BLE GATT Transport (ESP32-C3 — No Wi-Fi Required)

BotBridge also runs as a **BLE Central / GATT Client** inside the same foreground service (no Bluetooth Classic/SPP). Both BLE and local HTTP can operate independently or simultaneously.

| Field | Value |
| --- | --- |
| Device Name | `BotBridge-Robot` |
| Service UUID | `6E400001-B5A3-F393-E0A9-E50E24DCCA9E` |
| RX Characteristic (Phone → ESP32, Write) | `6E400002-B5A3-F393-E0A9-E50E24DCCA9E` |
| TX Characteristic (ESP32 → Phone, Notify) | `6E400003-B5A3-F393-E0A9-E50E24DCCA9E` |
| CCCD Descriptor | `00002902-0000-1000-8000-00805f9b34fb` |

**Test Handshake & Text Flow:**
1. Scan filtered strictly by `SERVICE_UUID` and connect over `TRANSPORT_LE`.
2. Discover services and write `ENABLE_NOTIFICATION_VALUE` to TX CCCD.
3. After `onDescriptorWrite(GATT_SUCCESS)`, write `START\n` as a single RX write.
4. Receive UTF-8 prompt from TX (newline-terminated or flushed after 280 ms idle).
5. Run shared `ChatPipeline.runChatText(...)` (exact same tool routing + Gemini Nano logic as `POST /api/chat`), skipping TTS/audio generation.
6. Sanitize `reply_text` to printable 7-bit OLED ASCII (newlines replaced with spaces).
7. Write sequentially in chunks of at most **20 bytes**, awaiting `onCharacteristicWrite` before each next chunk, followed by a single trailing `\n` byte.

> **Production Security:** Use the **Bond device** action in the BLE tab (or firmware-level LE Secure Connections bonding/passkey pairing) before deploying outside local testing.

---

## Endpoint Summary

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/health` | Server health, IP/port, Gemini Nano status, active preset, VAD settings |
| `GET` | `/api/display` | Latest wrapped ESP32 display lines, emotion tag, and audio state |
| `GET` | `/api/tools` | List all 23 registered AI agent tools (`name`, `category`, `description`) |
| `GET` | `/api/audio/{id}` | Stream a cached 16 kHz mono WAV clip by `audio_id` |
| `POST` | `/api/wake` | Notify phone that ESP32 wake word fired; starts a tracked VAD session |
| `POST` | `/api/audio` | Upload raw 16 kHz PCM or WAV buffer for phone-side VAD analysis (optional `X-Transcript`) |
| `POST` | `/api/chat` | Run multi-turn agent; saves tool calls locally & returns **only** final spoken reply + WAV |
| `POST` | `/api/chat/stream` | Run multi-turn agent; streams NDJSON audio chunks for the **final** reply only |

Unknown paths return `404 Not Found` with:
```json
{
  "error": "Unknown endpoint",
  "endpoints": [
    "GET /health",
    "GET /api/display",
    "GET /api/tools",
    "GET /api/audio/{id}",
    "POST /api/wake",
    "POST /api/chat",
    "POST /api/chat/stream",
    "POST /api/audio"
  ]
}
```

---

## `GET /health`

Checks whether the bridge server is live and exposes the current runtime configuration.

### Response (`200 OK`, `application/json`)
```json
{
  "status": "ok",
  "service": "BotBridge",
  "ip": "192.168.1.42",
  "port": 8765,
  "uptime_sec": 124,
  "requests": 9,
  "nano_status": "AVAILABLE",
  "tts_ready": true,
  "preset": "pixie_bot",
  "sample_rate": 16000,
  "vad_margin_db": 8.0,
  "vad_end_silence_ms": 850
}
```

`nano_status` values: `CHECKING`, `AVAILABLE`, `DOWNLOADABLE`, `DOWNLOADING`, `UNAVAILABLE`, `ERROR`.

---

## `GET /api/display`

Returns the most recent frame prepared for the ESP32 screen.

### Response (`200 OK`, `application/json`)
```json
{
  "lines": [
    "In Seattle, it is",
    "48F and overcast.",
    "High 52F, low 43F."
  ],
  "raw_text": "In Seattle, it is 48°F and overcast. High 52°F, low 43°F.",
  "emotion": "happy",
  "speaking": false,
  "listening": false,
  "source": "WEATHER",
  "sample_rate": 16000,
  "updated_at_ms": 1766520000000
}
```

`emotion` tags: `idle`, `happy`, `excited`, `listening`, `thinking`, `speaking`, `curious`, `sleepy`, `error`.

---

## `GET /api/audio/{id}`

Streams the raw processed robot-voice WAV file for a previously synthesized `audio_id`.

### Response (`200 OK`, `audio/wav`)
Binary 16 kHz mono 16-bit PCM WAV stream.

### Errors
- `404 Not Found` (`application/json`): `{"error":"Audio clip expired or not found"}`

---

## `POST /api/wake`

Called by the ESP32 immediately after local wake-word detection. Allocates a phone-side VAD session (max 16 concurrent sessions) and switches the display frame to `listening`.

### Request
Empty body (no required JSON).

### Response (`200 OK`, `application/json`)
```json
{
  "status": "awake",
  "session_id": "a1b2c3d4",
  "pipeline": "esp32_wake -> phone_vad_asr_llm_tts",
  "sample_rate": 16000,
  "frame_ms": 30,
  "end_silence_ms": 850,
  "margin_db": 8.0
}
```

Pass the returned `session_id` in the `X-Session-Id` header on subsequent `POST /api/audio` calls.

---

## `POST /api/audio`

Uploads an ESP32 audio buffer (up to **4 MB**) as raw 16 kHz mono signed 16-bit little-endian PCM **or** a standard RIFF WAV file. Runs phone-side Voice Activity Detection (energy dBFS, adaptive noise floor, zero-crossing rate, onset/hangover state machine) and returns speech segments plus a `should_stop_streaming` recommendation.

### Optional Request Headers
- `X-Session-Id`: Session ID returned from `POST /api/wake` (automatically cleaned up when `should_stop_streaming` is `true`).
- `X-Transcript`: Optional pre-transcribed text; when provided, BotBridge synthesizes robot TTS audio and returns `audio_id` / `audio_url`.

### Response without `X-Transcript` (`200 OK`, `application/json`)
```json
{
  "received_bytes": 64000,
  "rms": 0.082,
  "clip_id": "7f3e21b0",
  "speech_detected": true,
  "vad_state": "END_OF_SPEECH",
  "should_stop_streaming": true,
  "peak_dbfs": -14.2,
  "noise_floor_dbfs": -53.8,
  "threshold_dbfs": -45.8,
  "total_duration_ms": 2000,
  "speech_duration_ms": 960,
  "trailing_silence_ms": 870,
  "segments": [
    {
      "start_ms": 180,
      "end_ms": 1130,
      "duration_ms": 950
    }
  ],
  "asr_status": "raw_pcm_requires_whisper_or_vosk_model",
  "note": "Phone VAD analyzed 2000ms (1 segment(s)). Android SpeechRecognizer reads the phone mic; send X-Transcript or plug in an offline Whisper/Vosk model for raw ESP32 I2S ASR."
}
```

`vad_state` values: `IDLE`, `ONSET`, `SPEECH`, `TRAILING_SILENCE`, `END_OF_SPEECH`.

### Response with `X-Transcript` (`200 OK`, `application/json`)
Includes all VAD metrics above (except `total_duration_ms`, `clip_id`, `asr_status`, `note`) plus:
```json
{
  "transcript": "Hello desk robot",
  "spoken_text": "Hello desk robot",
  "audio_id": "9d8c7b6a",
  "audio_url": "http://192.168.1.42:8765/api/audio/9d8c7b6a",
  "emotion": "happy"
}
```

---

## `POST /api/chat`

Processes a text prompt through tool routing → Gemini Nano (if `AVAILABLE` and `tts_only` is `false`) → TTS text preprocessing → robot DSP, returning the entire response in one JSON payload.

### Request Body (`application/json` or plain text)
```json
{
  "text": "What's the weather in Seattle?",
  "preset": "pixie_bot",
  "tts_only": false,
  "include_audio_base64": false
}
```

| Field | Type | Default | Description |
| --- | --- | --- | --- |
| `text` | string | *(required)* | Prompt or phrase to process/speak |
| `preset` | string? | active preset | Optional preset ID or name (built-in or custom) |
| `tts_only` | bool | `false` | Skip tool routing & LLM; synthesize `text` directly |
| `include_audio_base64` | bool | `true` | Include base64-encoded WAV in response (`false` recommended for ESP32 RAM savings; fetch `audio_url` instead) |

### Response (`200 OK`, `application/json`)
```json
{
  "transcript": "What's the weather in Seattle?",
  "reply_text": "In Seattle, it is 48°F and overcast. High 52°F, low 43°F.",
  "spoken_text": "In Seattle, it is forty eight degrees Fahrenheit and overcast. High fifty two degrees Fahrenheit, low forty three degrees Fahrenheit.",
  "tool_used": "weather",
  "display_lines": [
    "In Seattle, it is",
    "48°F and overcast.",
    "High 52°F, low 43°F."
  ],
  "emotion": "happy",
  "used_gemini_nano": false,
  "nano_status": "AVAILABLE",
  "audio_id": "c4e19a02",
  "audio_url": "http://192.168.1.42:8765/api/audio/c4e19a02",
  "sample_rate": 16000,
  "duration_ms": 3420,
  "wav_bytes": 109484,
  "latency_ms": 480,
  "llm_ms": 0,
  "tts_ms": 210,
  "dsp_ms": 24,
  "audio_base64": "UklGR..."
}
```

- `tool_used` is omitted when no tool was invoked.
- `tool_call_count` and `tool_mode` (`native_fc`, `structured_json`, `none`, `tts_only`) report agent execution metadata without speaking tool calls. All intermediate tool calls & results are persisted in the phone's conversation history.
- `audio_base64` is omitted when `include_audio_base64` is `false`.

### Errors
- `400 Bad Request`: `{"error":"Missing text field"}`
- `503 Service Unavailable`: Returned when Gemini Nano is unavailable/failed and `Direct TTS fallback` is turned off in app settings.

---

## `POST /api/chat/stream`

Low-latency streaming counterpart to `POST /api/chat`. Uses HTTP chunked transfer encoding with **NDJSON** (`application/x-ndjson`)—one JSON object per line—so the ESP32 receives and plays the first synthesized clause while Gemini Nano is still generating the rest of the reply.

### Request Body
Same schema as `POST /api/chat`.

### Streamed Response (`200 OK`, `application/x-ndjson`)

#### 1. `chunk` event (emitted once per ready sentence/clause)
```json
{"event":"chunk","index":0,"text":"Good afternoon!","spoken_text":"Good afternoon!","audio_id":"ab12cd34","audio_url":"http://192.168.1.42:8765/api/audio/ab12cd34","sample_rate":16000,"duration_ms":920,"wav_bytes":29484}
```
- When `include_audio_base64` is `true`, each `chunk` also includes `"audio_base64"`.
- Only chunk `index: 0` includes the robot intro chirp (when chirps are enabled).

#### 2. `done` event (final line)
```json
{"event":"done","reply_text":"Good afternoon! Ready to help with your ESP32 project.","display_lines":["Good afternoon!","Ready to help with","your ESP32 project."],"emotion":"happy","used_gemini_nano":true,"audio_id":"ef56gh78","audio_url":"http://192.168.1.42:8765/api/audio/ef56gh78","chunks":2,"ttfa_ms":340,"total_ms":1180}
```
- `audio_id` / `audio_url` in `done` point to the combined full WAV for replay.
- `tool_used` is included when a tool executed.

#### 3. `error` event (if generation fails or Nano is unavailable with fallback off)
```json
{"event":"error","error":"Gemini Nano is UNAVAILABLE"}
```

### Errors (before stream starts)
- `400 Bad Request` (`application/json`): `{"error":"Missing text field"}`

---

## Quick `curl` Tests

Replace `192.168.1.42` with the IP shown on the **ESP32 API** tab.

```bash
# 1. Health check
curl http://192.168.1.42:8765/health

# 2. Wake notification
curl -X POST http://192.168.1.42:8765/api/wake

# 3. Upload a 16 kHz mono WAV for VAD analysis
curl -X POST http://192.168.1.42:8765/api/audio \
  -H "X-Session-Id: a1b2c3d4" \
  --data-binary @sample_16k.wav

# 4. Standard chat (skip base64, use audio_url)
curl -X POST http://192.168.1.42:8765/api/chat \
  -H "Content-Type: application/json" \
  -d '{"text":"What time is it?","include_audio_base64":false}'

# 5. Streaming NDJSON chat (see chunks arrive immediately)
curl -N -X POST http://192.168.1.42:8765/api/chat/stream \
  -H "Content-Type: application/json" \
  -d '{"text":"Tell me a two-sentence fun fact about robots.","include_audio_base64":false}'

# 6. Download generated 16 kHz WAV
curl -o reply.wav http://192.168.1.42:8765/api/audio/c4e19a02
```

---

## ESP32 Arduino Starter Example (Streaming NDJSON)

```cpp
#include <WiFi.h>
#include <HTTPClient.h>

const char* PHONE_HOST = "http://192.168.1.42:8765";

void sendChatStream(const String& prompt) {
  HTTPClient http;
  http.begin(String(PHONE_HOST) + "/api/chat/stream");
  http.addHeader("Content-Type", "application/json");

  String body = "{\"text\":\"" + prompt + "\",\"include_audio_base64\":false}";
  int code = http.POST(body);
  if (code == 200) {
    WiFiClient* stream = http.getStreamPtr();
    while (http.connected() || stream->available()) {
      if (stream->available()) {
        String line = stream->readStringUntil('\n');
        line.trim();
        if (line.length() > 0) {
          // Each line is either {"event":"chunk",...} or {"event":"done",...}
          // Parse audio_url to stream 16 kHz mono WAV to your I2S DAC (e.g. MAX98357A)
          Serial.println(line);
        }
      }
      delay(5);
    }
  } else {
    Serial.printf("HTTP error: %d\n", code);
  }
  http.end();
}
```

> **Tip for ESP32 memory:** Always pass `"include_audio_base64": false` and stream the WAV bytes directly from `audio_url` into your I2S DAC buffer instead of loading base64 strings into RAM.
