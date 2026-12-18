package com.example.system

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.example.ai.DeviceCapabilityProfiler
import com.example.ai.LocalModelSpec
import com.example.ai.ModelCatalog
import com.example.data.db.LocalModelCategory
import com.example.data.db.LocalModelEntity
import com.example.data.db.LocalModelStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

sealed class ModelDownloadState {
    data object Idle : ModelDownloadState()
    data class Downloading(
        val modelId: String,
        val bytesDownloaded: Long,
        val totalBytes: Long
    ) : ModelDownloadState()
    data class Verifying(val modelId: String) : ModelDownloadState()
    data class Ready(val modelId: String, val filePath: String) : ModelDownloadState()
    data class Error(val modelId: String, val message: String) : ModelDownloadState()
}

/**
 * Manages app-private local AI model weights (.litertlm) — resumable downloads,
 * storage checks, atomic verification, and local SAF imports.
 */
class LocalModelManager(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
) {

    val modelDir: File
        get() = File(context.filesDir, "aegis_local_models").apply {
            if (!exists()) mkdirs()
        }

    fun getModelFile(spec: LocalModelSpec): File = File(modelDir, spec.fileName)

    fun getPartialFile(spec: LocalModelSpec): File = File(modelDir, "${spec.fileName}.part")

    fun getInstalledModelFile(spec: LocalModelSpec): File? {
        val file = getModelFile(spec)
        return file.takeIf { it.exists() && it.isFile && it.length() > 10_000_000L }
    }

    fun isModelInstalled(spec: LocalModelSpec): Boolean = getInstalledModelFile(spec) != null

    fun getInstalledModels(catalog: List<LocalModelSpec> = ModelCatalog.specs): List<LocalModelSpec> {
        return catalog.filter { isModelInstalled(it) }
    }

    fun deleteModel(spec: LocalModelSpec): Boolean {
        val deletedMain = runCatching { getModelFile(spec).delete() }.getOrDefault(false)
        val deletedPart = runCatching { getPartialFile(spec).delete() }.getOrDefault(false)
        return deletedMain || deletedPart
    }

    fun deletePartialDownload(spec: LocalModelSpec) {
        runCatching { getPartialFile(spec).delete() }
    }

    suspend fun downloadModel(
        spec: LocalModelSpec,
        onProgress: (bytesDownloaded: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val finalFile = getModelFile(spec)
        if (finalFile.exists() && finalFile.length() >= (spec.sizeBytes * 0.9).toLong()) {
            return@withContext Result.success(finalFile)
        }

        val partFile = getPartialFile(spec)
        val existingBytes = if (partFile.exists() && partFile.length() < spec.sizeBytes) {
            partFile.length()
        } else {
            runCatching { partFile.delete() }
            0L
        }

        val freeBytes = runCatching { StatFs(modelDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
        val neededRemaining = (DeviceCapabilityProfiler.requiredFreeBytesFor(spec) - existingBytes).coerceAtLeast(0L)
        if (freeBytes < neededRemaining) {
            return@withContext Result.failure(
                IllegalStateException(
                    "Not enough free storage. Please free at least ${ModelCatalog.formatSize(neededRemaining)} and try again."
                )
            )
        }

        try {
            val requestBuilder = Request.Builder()
                .url(spec.downloadUrl)
                .header("User-Agent", "AegisVoice-Android/2.0")
            if (existingBytes > 0L) {
                requestBuilder.header("Range", "bytes=$existingBytes-")
            }

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (response.code == 416) {
                    // Range invalid — restart clean
                    runCatching { partFile.delete() }
                    return@withContext Result.failure(IllegalStateException("Download state expired. Tap Download to restart."))
                }
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Download failed (HTTP ${response.code}). Check your connection and try again.")
                    )
                }

                val isResuming = response.code == 206 && existingBytes > 0L
                val body = response.body
                    ?: return@withContext Result.failure(IllegalStateException("Empty download response."))

                val contentLength = body.contentLength()
                val totalBytes = when {
                    isResuming && contentLength > 0L -> existingBytes + contentLength
                    contentLength > 0L -> contentLength
                    else -> spec.sizeBytes
                }

                var downloaded = if (isResuming) existingBytes else 0L
                onProgress(downloaded, totalBytes)

                val buffer = ByteArray(64 * 1024)
                var lastReportedAt = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile, isResuming).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportedAt >= 120L || downloaded >= totalBytes) {
                                lastReportedAt = now
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        output.flush()
                    }
                }

                val actualSize = partFile.length()
                val minAcceptable = (spec.sizeBytes * 0.9).toLong()
                if (actualSize < minAcceptable || (contentLength > 0L && actualSize != totalBytes)) {
                    runCatching { partFile.delete() }
                    return@withContext Result.failure(
                        IllegalStateException("Downloaded model file was incomplete. Please try downloading again.")
                    )
                }

                if (finalFile.exists()) {
                    finalFile.delete()
                }
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                Result.success(finalFile)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(
                IllegalStateException(
                    t.message ?: "Could not download the assistant model. Check your internet connection.",
                    t
                )
            )
        }
    }

    suspend fun importLocalModelFile(uri: Uri): Result<LocalModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            var fileName = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.takeIf { it.isNotBlank() }
                ?: "local_model_${System.currentTimeMillis()}.litertlm"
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

            val lower = fileName.lowercase(Locale.US)
            if (lower.endsWith(".dex") || lower.endsWith(".jar") || lower.endsWith(".apk") || lower.endsWith(".so")) {
                throw IllegalArgumentException("Executable binaries are not permitted. Select a .litertlm model file.")
            }
            if (!lower.endsWith(".litertlm")) {
                throw IllegalArgumentException("Unsupported model format. Please select a .litertlm model file.")
            }

            val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val destFile = File(modelDir, safeName)
            resolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                }
            } ?: throw IllegalStateException("Could not open selected model file.")

            val finalBytes = if (fileSizeBytes > 0) fileSizeBytes else destFile.length()
            LocalModelEntity(
                id = "imported_${safeName.lowercase(Locale.US)}",
                displayName = fileName.substringBeforeLast('.'),
                category = LocalModelCategory.LLM.name,
                sizeLabel = ModelCatalog.formatSize(finalBytes),
                description = "Imported local LiteRT-LM model stored privately on this device.",
                status = LocalModelStatus.IMPORTED.name,
                localPath = destFile.absolutePath,
                isActive = false,
                version = "Local"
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
}
