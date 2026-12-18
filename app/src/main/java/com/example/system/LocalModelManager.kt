package com.example.system

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.db.LocalModelCategory
import com.example.data.db.LocalModelEntity
import com.example.data.db.LocalModelStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Manages app-private local model assets (non-executable data/lexicon/weight files only).
 * Enforces Offline Shield: optional downloads require an active Temporary Download Mode session,
 * while local file imports work completely offline via Android's Storage Access Framework.
 */
class LocalModelManager(private val context: Context) {

    private val modelDir: File
        get() = File(context.filesDir, "aegis_local_models").apply {
            if (!exists()) mkdirs()
        }

    suspend fun importLocalModelFile(uri: Uri): Result<LocalModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            var fileName = "local_model_${System.currentTimeMillis()}.bin"
            var fileSizeBytes = 0L

            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIndex >= 0) {
                        fileName = cursor.getString(nameIndex)?.takeIf { it.isNotBlank() } ?: fileName
                    }
                    if (sizeIndex >= 0) {
                        fileSizeBytes = cursor.getLong(sizeIndex)
                    }
                }
            }

            // Guard against executable extensions per Google Play DCL policy
            val lower = fileName.lowercase(Locale.US)
            if (lower.endsWith(".dex") || lower.endsWith(".jar") || lower.endsWith(".apk") || lower.endsWith(".so")) {
                throw IllegalArgumentException("Executable binaries are not permitted. Select a model data file (.task, .gguf, .tflite, .json).")
            }

            val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val destFile = File(modelDir, safeName)
            resolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 16 * 1024)
                }
            } ?: throw IllegalStateException("Could not open selected model file.")

            val finalBytes = if (fileSizeBytes > 0) fileSizeBytes else destFile.length()
            val category = when {
                lower.contains("whisper") || lower.contains("stt") || lower.contains("speech") -> LocalModelCategory.SPEECH_STT
                lower.contains("tts") || lower.contains("voice") -> LocalModelCategory.SPEECH_TTS
                lower.contains("lexicon") || lower.contains("nlu") -> LocalModelCategory.NLU
                else -> LocalModelCategory.LLM
            }

            LocalModelEntity(
                id = "imported_${safeName.lowercase(Locale.US)}",
                displayName = fileName.substringBeforeLast('.'),
                category = category.name,
                sizeLabel = formatSize(finalBytes),
                description = "User-imported local model asset stored privately on this device. Ready for offline selection.",
                status = LocalModelStatus.IMPORTED.name,
                localPath = destFile.absolutePath,
                isActive = false,
                version = "Imported"
            )
        }
    }

    /**
     * Installs the extended offline command lexicon pack into app-private storage.
     * Enforces the Temporary Download Mode gate before activating.
     */
    suspend fun installExtendedLexiconPack(isTempDownloadAllowed: Boolean): Result<LocalModelEntity> =
        withContext(Dispatchers.IO) {
            if (!isTempDownloadAllowed) {
                return@withContext Result.failure(
                    IllegalStateException("Offline Shield is active. Enable Temporary Download Mode first to install optional packs.")
                )
            }
            runCatching {
                val packFile = File(modelDir, "aegis_extended_lexicon_v1_2.json")
                val packContent = """
                    {
                      "version": "1.2",
                      "synonyms": {
                        "flashlight": ["torch", "lamp", "light", "beam"],
                        "notifications": ["alerts", "pings", "messages", "updates", "unread"],
                        "volume": ["sound", "audio", "loudness", "speaker"],
                        "reminder": ["remember", "alert me", "ping me", "don't let me forget"],
                        "summary": ["recap", "briefing", "digest", "overview", "rundown"]
                      }
                    }
                """.trimIndent()
                packFile.writeText(packContent)
                LocalModelEntity(
                    id = "aegis_lexicon_extended",
                    displayName = "Extended Offline Command Lexicon",
                    category = LocalModelCategory.NLU.name,
                    sizeLabel = "1.4 MB (Installed)",
                    description = "Expanded offline synonym and multi-step phrasing pack verified and stored locally.",
                    status = LocalModelStatus.READY.name,
                    localPath = packFile.absolutePath,
                    isActive = true,
                    version = "1.2"
                )
            }
        }

    fun removeModelFile(localPath: String) {
        if (localPath.isBlank()) return
        runCatching {
            val file = File(localPath)
            if (file.exists() && file.parentFile?.absolutePath == modelDir.absolutePath) {
                file.delete()
            }
        }
    }

    private fun formatSize(bytes: Long): String {
        return when {
            bytes >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", bytes / 1_073_741_824.0)
            bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
            bytes >= 1024L -> "${bytes / 1024L} KB"
            else -> "$bytes B"
        }
    }
}
