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
    CONTROL(0x04);

    companion object {
        fun fromTag(tag: Byte): BlePacketKind? = entries.firstOrNull { it.tag == tag }
    }
}

object BleControlCmd {
    const val START_PCM: Byte = 0x01
    const val END_PCM: Byte = 0x02
    const val CANCEL_PCM: Byte = 0x03
    const val STOP_AUDIO: Byte = 0x04
    const val LISTEN_FOLLOWUP: Byte = 0x05
}

/**
 * Framed binary packet format coexisting safely with plain UTF-8 text prompts:
 * `[0xBB, kindByte, seqHi, seqLo, lenHi, lenLo, payload...]`
 */
data class BleBinaryFrame(
    val kind: BlePacketKind,
    val seq: Int,
    val payload: ByteArray
) {
    fun encode(): ByteArray {
        val len = payload.size.coerceAtMost(0xFFFF)
        val out = ByteArray(HEADER_BYTES + len)
        out[0] = MAGIC
        out[1] = kind.tag
        out[2] = ((seq ushr 8) and 0xFF).toByte()
        out[3] = (seq and 0xFF).toByte()
        out[4] = ((len ushr 8) and 0xFF).toByte()
        out[5] = (len and 0xFF).toByte()
        if (len > 0) System.arraycopy(payload, 0, out, HEADER_BYTES, len)
        return out
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BleBinaryFrame) return false
        return kind == other.kind && seq == other.seq && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * (31 * kind.hashCode() + seq) + payload.contentHashCode()

    companion object {
        const val MAGIC: Byte = 0xBB.toByte()
        const val HEADER_BYTES = 6

        fun isBinaryFrameStart(bytes: ByteArray): Boolean =
            bytes.size >= HEADER_BYTES && bytes[0] == MAGIC && BlePacketKind.fromTag(bytes[1]) != null

        fun decode(bytes: ByteArray): BleBinaryFrame? {
            if (!isBinaryFrameStart(bytes)) return null
            val kind = BlePacketKind.fromTag(bytes[1]) ?: return null
            val seq = ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
            val len = ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[5].toInt() and 0xFF)
            val available = (bytes.size - HEADER_BYTES).coerceAtLeast(0)
            val copyLen = minOf(len, available)
            val payload = if (copyLen > 0) bytes.copyOfRange(HEADER_BYTES, HEADER_BYTES + copyLen) else ByteArray(0)
            return BleBinaryFrame(kind, seq, payload)
        }
    }
}

/**
 * Transport abstraction so PCM audio streaming and playback reuse the BLE layer cleanly.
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
