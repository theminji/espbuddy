package com.example.audio

import ai.onnxruntime.OrtEnvironment
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.ImportedOnnxModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Handles importing user-supplied Hugging Face .onnx TTS weights via SAF (no broad storage
 * permissions) and inspecting real tensor signatures with ONNX Runtime Android.
 */
class OnnxModelManager(private val context: Context) {

    private val modelDir: File by lazy {
        File(context.filesDir, "tts_models").apply { mkdirs() }
    }

    private val _models = MutableStateFlow<List<ImportedOnnxModel>>(emptyList())
    val models: StateFlow<List<ImportedOnnxModel>> = _models.asStateFlow()

    suspend fun refreshModels() = withContext(Dispatchers.IO) {
        val files = modelDir.listFiles { f -> f.isFile && f.extension.equals("onnx", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        _models.value = files.map { inspectModelFile(it) }
    }

    suspend fun importFromUri(uri: Uri): Result<ImportedOnnxModel> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = queryDisplayName(uri) ?: "model_${System.currentTimeMillis()}.onnx"
            val sanitized = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val finalName = if (sanitized.endsWith(".onnx", ignoreCase = true)) sanitized else "$sanitized.onnx"
            val dest = File(modelDir, finalName)

            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: error("Unable to open selected file.")

            val inspected = inspectModelFile(dest)
            refreshModels()
            inspected
        }
    }

    suspend fun deleteModel(model: ImportedOnnxModel) = withContext(Dispatchers.IO) {
        runCatching { File(model.filePath).delete() }
        refreshModels()
    }

    private fun inspectModelFile(file: File): ImportedOnnxModel {
        val id = UUID.nameUUIDFromBytes(file.absolutePath.toByteArray()).toString().take(10)
        return try {
            val env = OrtEnvironment.getEnvironment()
            env.createSession(file.absolutePath).use { session ->
                val inputs = session.inputNames.toList()
                val outputs = session.outputNames.toList()
                ImportedOnnxModel(
                    id = id,
                    fileName = file.name,
                    filePath = file.absolutePath,
                    sizeBytes = file.length(),
                    inputNames = inputs,
                    outputNames = outputs,
                    validOnnx = true,
                    statusNote = "ONNX Runtime validated (${inputs.size} in / ${outputs.size} out). Needs matching tokenizer config for direct inference.",
                    importedAtMs = file.lastModified()
                )
            }
        } catch (t: Throwable) {
            ImportedOnnxModel(
                id = id,
                fileName = file.name,
                filePath = file.absolutePath,
                sizeBytes = file.length(),
                inputNames = emptyList(),
                outputNames = emptyList(),
                validOnnx = false,
                statusNote = "Could not load ONNX graph: ${t.localizedMessage ?: "invalid format"}",
                importedAtMs = file.lastModified()
            )
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }
}
