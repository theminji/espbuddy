package com.example.ble

import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Shared BLE GATT protocol constants and framing helpers for BotBridge-Robot (ESP32-C3).
 *
 * Uses Nordic UART-style UUIDs over Bluetooth Low Energy exclusively (no Classic/SPP).
 */
object BleProtocol {
    const val DEVICE_NAME = "BotBridge-Robot"
    val SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    val RX_CHAR_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E") // Phone -> ESP32 (Write)
    val TX_CHAR_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E") // ESP32 -> Phone (Notify)
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val START_COMMAND = "START\n"
    const val MAX_CHUNK_BYTES = 20
    const val PROMPT_IDLE_FLUSH_MS = 280L
    const val MAX_PENDING_RX_BYTES = 4096

    /**
     * Converts arbitrary UTF-8 model text into printable OLED-compatible 7-bit ASCII,
     * replacing embedded newlines with spaces so single-stream displays render cleanly.
     */
    fun toOledAscii(raw: String): String {
        val normalized = raw
            .replace("\r\n", " ")
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace('\t', ' ')
            .replace('’', '\'')
            .replace('‘', '\'')
            .replace('“', '"')
            .replace('”', '"')
            .replace('—', '-')
            .replace('–', '-')
            .replace("…", "...")
            .replace("°", " deg ")
            .replace("×", "x")
            .replace("•", "-")

        val sb = StringBuilder(normalized.length)
        for (ch in normalized) {
            if (ch.code in 0x20..0x7E) {
                sb.append(ch)
            } else {
                sb.append(' ')
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Encodes OLED-compatible ASCII text into sequential writes of at most [maxChunkBytes] bytes
     * and appends a single newline (`\n`) byte chunk to terminate the response.
     */
    fun chunkAsciiWithNewline(
        ascii: String,
        maxChunkBytes: Int = MAX_CHUNK_BYTES
    ): List<ByteArray> {
        val safeMax = maxChunkBytes.coerceIn(1, 512)
        val payload = ascii.toByteArray(StandardCharsets.US_ASCII)
        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < payload.size) {
            val end = (offset + safeMax).coerceAtMost(payload.size)
            chunks.add(payload.copyOfRange(offset, end))
            offset = end
        }
        chunks.add(byteArrayOf('\n'.code.toByte()))
        return chunks
    }
}

/**
 * Future packet classification tags for extending the BLE transport beyond UTF-8 text
 * to support ESP32-C3 microphone PCM streaming and synthesized robot audio playback.
 */
enum class BlePacketKind(val tag: Byte) {
    TEXT(0x01),
    PCM_UPLINK(0x02),
    AUDIO_DOWNLINK(0x03),
    CONTROL(0x04)
}

/**
 * Transport abstraction so future PCM audio streaming and playback can reuse the BLE layer.
 */
interface BleTransport {
    fun startScan()
    fun stopScan()
    fun connect(address: String, deviceName: String? = null)
    fun disconnect()
    fun setAutoReconnect(enabled: Boolean)
    fun requestBond(address: String): Boolean
    suspend fun sendRawCommand(command: String): Boolean
    suspend fun sendResponseText(replyText: String): Int
    suspend fun sendBinaryFrame(payload: ByteArray, maxChunkBytes: Int = BleProtocol.MAX_CHUNK_BYTES): Int
}
