package com.example.audio

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vosk.Model
import org.vosk.Recognizer
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import kotlin.math.roundToInt

sealed interface VoskModelState {
    data object NotInstalled : VoskModelState
    data class Downloading(val progress: Float, val bytesDownloaded: Long, val totalBytes: Long) : VoskModelState
    data object Extracting : VoskModelState
    data object Loading : VoskModelState
    data class Ready(val modelName: String, val sizeBytes: Long) : VoskModelState
    data class Error(val message: String) : VoskModelState
}

/**
 * Offline speech-to-text engine backed by Vosk (`vosk-model-small-en-us-0.15`, ~40 MB data-only
 * acoustic model weights — zero runtime executable code). Supports downloading from the official
 * Alphacephei mirror OR importing a local `.zip` via Android's zero-permission SAF picker.
 */
class VoskAsrEngine(context: Context) {

    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    private val modelRootDir = File(appContext.filesDir, "vosk_model")
    private val mutex = Mutex()

    @Volatile
    private var model: Model? = null

    private val _state = MutableStateFlow<VoskModelState>(VoskModelState.NotInstalled)
    val state: StateFlow<VoskModelState> = _state.asStateFlow()

    companion object {
        const val MODEL_NAME = "vosk-model-small-en-us-0.15"
        const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        const val TARGET_SAMPLE_RATE = 16000
        private const val MAX_UNZIP_BYTES = 250L * 1024L * 1024L // 250 MB safety cap
    }

    init {
        refreshInstalledState()
    }

    private fun findModelDir(): File? {
        if (!modelRootDir.exists()) return null
        if (isValidVoskDir(modelRootDir)) return modelRootDir
        return modelRootDir.walkTopDown()
            .maxDepth(2)
            .firstOrNull { it.isDirectory && isValidVoskDir(it) }
    }

    private fun isValidVoskDir(dir: File): Boolean {
        return File(dir, "am").isDirectory &&
            (File(dir, "graph").isDirectory || File(dir, "conf").isDirectory)
    }

    private fun dirSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun isInstalled(): Boolean = findModelDir() != null

    fun refreshInstalledState() {
        val existingModel = model
        val dir = findModelDir()
        _state.value = when {
            existingModel != null && dir != null -> VoskModelState.Ready(dir.name, dirSizeBytes(dir))
            dir != null -> VoskModelState.Ready(dir.name, dirSizeBytes(dir))
            else -> VoskModelState.NotInstalled
        }
    }

    suspend fun ensureLoaded(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (model != null) return@withLock true
            val dir = findModelDir()
            if (dir == null) {
                _state.value = VoskModelState.NotInstalled
                return@withLock false
            }
            _state.value = VoskModelState.Loading
            return@withLock try {
                val loaded = Model(dir.absolutePath)
                model = loaded
                _state.value = VoskModelState.Ready(dir.name, dirSizeBytes(dir))
                true
            } catch (t: Throwable) {
                _state.value = VoskModelState.Error(t.localizedMessage ?: "Failed to load Vosk model")
                false
            }
        }
    }

    suspend fun downloadDefaultModel(): Result<Unit> = withContext(Dispatchers.IO) {
        val tempZip = File(appContext.cacheDir, "$MODEL_NAME.zip")
        try {
            _state.value = VoskModelState.Downloading(0f, 0L, -1L)
            val conn = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BotBridge-Android/4.0")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                error("Download failed (HTTP $code)")
            }
            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tempZip).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var read: Int
                    var lastEmitMs = 0L
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 120L) {
                            lastEmitMs = now
                            val frac = if (totalBytes > 0) (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
                            _state.value = VoskModelState.Downloading(frac, downloaded, totalBytes)
                        }
                    }
                }
            }
            conn.disconnect()

            _state.value = VoskModelState.Extracting
            tempZip.inputStream().use { input ->
                installFromZipStream(input)
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            _state.value = VoskModelState.Error(t.localizedMessage ?: "Model download failed")
            Result.failure(t)
        } finally {
            runCatching { tempZip.delete() }
        }
    }

    suspend fun importFromZipUri(uri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            _state.value = VoskModelState.Extracting
            val stream = appContext.contentResolver.openInputStream(uri)
                ?: error("Could not open selected archive")
            stream.use { installFromZipStream(it) }
            Result.success(Unit)
        } catch (t: Throwable) {
            _state.value = VoskModelState.Error(t.localizedMessage ?: "Model import failed")
            Result.failure(t)
        }
    }

    private suspend fun installFromZipStream(inputStream: InputStream) {
        mutex.withLock {
            runCatching { model?.close() }
            model = null

            val stagingDir = File(appContext.filesDir, "vosk_model_staging")
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()

            val canonicalRoot = stagingDir.canonicalPath + File.separator
            var totalUnzipped = 0L

            ZipInputStream(BufferedInputStream(inputStream)).use { zis ->
                var entry = zis.nextEntry
                val buf = ByteArray(16 * 1024)
                while (entry != null) {
                    val outFile = File(stagingDir, entry.name)
                    // Zip Slip path traversal protection
                    if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                        throw SecurityException("Blocked unsafe zip entry: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            var read: Int
                            while (zis.read(buf).also { read = it } != -1) {
                                totalUnzipped += read
                                if (totalUnzipped > MAX_UNZIP_BYTES) {
                                    throw IllegalStateException("Model archive exceeds 250 MB limit")
                                }
                                fos.write(buf, 0, read)
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            if (modelRootDir.exists()) modelRootDir.deleteRecursively()
            if (!stagingDir.renameTo(modelRootDir)) {
                stagingDir.copyRecursively(modelRootDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            val dir = findModelDir() ?: run {
                modelRootDir.deleteRecursively()
                error("Archive does not look like a Vosk model (missing am/ and graph/ or conf/)")
            }

            _state.value = VoskModelState.Loading
            model = Model(dir.absolutePath)
            _state.value = VoskModelState.Ready(dir.name, dirSizeBytes(dir))
        }
    }

    suspend fun deleteModel() = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching { model?.close() }
            model = null
            runCatching { modelRootDir.deleteRecursively() }
            _state.value = VoskModelState.NotInstalled
        }
    }

    /**
     * Transcribes raw 16-bit LE mono PCM or a standard WAV file using the offline Vosk model.
     * Automatically resamples non-16kHz input to 16 kHz. Returns `Result.success("")` if silence.
     */
    suspend fun transcribePcmOrWav(
        bytes: ByteArray,
        defaultSampleRate: Int = TARGET_SAMPLE_RATE
    ): Result<String> = withContext(Dispatchers.Default) {
        if (bytes.isEmpty()) return@withContext Result.success("")
        val ready = ensureLoaded()
        if (!ready) {
            return@withContext Result.failure(IllegalStateException("Offline Vosk model is not installed"))
        }
        val activeModel = model ?: return@withContext Result.failure(
            IllegalStateException("Offline Vosk model unavailable")
        )

        try {
            val (samples, sr) = VoiceActivityDetector.decodePcmOrWav(bytes, defaultSampleRate)
            if (samples.isEmpty()) return@withContext Result.success("")
            val resampled = if (sr != TARGET_SAMPLE_RATE) {
                resampleLinear(samples, sr, TARGET_SAMPLE_RATE)
            } else samples

            val pcm16 = shortsToLittleEndianBytes(resampled)
            val text = Recognizer(activeModel, TARGET_SAMPLE_RATE.toFloat()).use { recognizer ->
                var offset = 0
                val chunk = 4096
                while (offset < pcm16.size) {
                    val len = minOf(chunk, pcm16.size - offset)
                    recognizer.acceptWaveForm(pcm16.copyOfRange(offset, offset + len), len)
                    offset += len
                }
                val finalJson = recognizer.finalResult
                parseVoskText(finalJson)
            }
            Result.success(text)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Opens a streaming constrained-grammar Vosk [Recognizer] strictly restricted to the provided
     * barge-in phrases plus `"[unk]"`, so unrelated room conversation words are ignored.
     * Caller is responsible for closing the returned recognizer.
     */
    suspend fun openGrammarRecognizer(phrases: List<String>): Recognizer? = withContext(Dispatchers.IO) {
        if (phrases.isEmpty()) return@withContext null
        val ready = ensureLoaded()
        if (!ready) return@withContext null
        val activeModel = model ?: return@withContext null
        val normalized = (phrases.map { it.trim().lowercase() }.filter { it.isNotEmpty() } + "[unk]").distinct()
        val grammarJson = JsonArray(normalized.map { JsonPrimitive(it) }).toString()
        runCatching {
            Recognizer(activeModel, TARGET_SAMPLE_RATE.toFloat(), grammarJson)
        }.getOrNull()
    }

    private fun parseVoskText(rawJson: String): String {
        return runCatching {
            json.parseToJsonElement(rawJson).jsonObject["text"]?.jsonPrimitive?.contentOrNull
                ?.trim().orEmpty()
        }.getOrDefault("")
    }

    private fun resampleLinear(input: ShortArray, fromRate: Int, toRate: Int): ShortArray {
        if (input.isEmpty() || fromRate == toRate || fromRate <= 0 || toRate <= 0) return input
        val ratio = fromRate.toDouble() / toRate.toDouble()
        val outLen = (input.size / ratio).roundToInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, input.lastIndex)
            val idx1 = (idx0 + 1).coerceAtMost(input.lastIndex)
            val frac = srcPos - idx0
            val interpolated = input[idx0] * (1.0 - frac) + input[idx1] * frac
            out[i] = interpolated.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun shortsToLittleEndianBytes(samples: ShortArray): ByteArray {
        val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) bb.putShort(s)
        return bb.array()
    }

    fun shutdown() {
        runCatching { model?.close() }
        model = null
    }
}
