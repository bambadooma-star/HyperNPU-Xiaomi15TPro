package com.hypernpu.ai.core.models

import android.content.Context
import android.net.Uri
import com.hypernpu.ai.core.logging.HyperLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class DownloadProgress(
    val modelId: String,
    val bytesRead: Long,
    val totalBytes: Long,
    val isDownloading: Boolean,
    val error: String? = null
)

data class OrphanedFilesInfo(
    val count: Int = 0,
    val totalMb: Double = 0.0
)

/**
 * Hot-swappable model registry backed by external or bundled models_manifest.json.
 * Models are stored in getExternalFilesDir("models") and decoupled from the APK.
 */
class ModelRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val httpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .build()

    private val modelsDir: File by lazy {
        File(context.getExternalFilesDir(null) ?: context.filesDir, "models").apply { mkdirs() }
    }

    private val _statuses = MutableStateFlow<List<ModelInstallStatus>>(emptyList())
    val statuses: StateFlow<List<ModelInstallStatus>> = _statuses.asStateFlow()

    private val _downloadProgress = MutableStateFlow<DownloadProgress?>(null)
    val downloadProgress: StateFlow<DownloadProgress?> = _downloadProgress.asStateFlow()

    private val _selectedLlmId = MutableStateFlow<String?>(null)
    val selectedLlmId: StateFlow<String?> = _selectedLlmId.asStateFlow()

    private val _orphanedFiles = MutableStateFlow(OrphanedFilesInfo())
    val orphanedFiles: StateFlow<OrphanedFilesInfo> = _orphanedFiles.asStateFlow()

    fun selectLlmModel(id: String) {
        _selectedLlmId.value = id
        HyperLog.i("Models", "Selected active LLM: $id")
    }

    fun loadManifest(): ManifestConfig {
        val externalManifest = File(context.getExternalFilesDir(null) ?: context.filesDir, "models_manifest.json")
        val raw = if (externalManifest.exists()) {
            externalManifest.readText()
        } else {
            context.assets.open("models_manifest.json").bufferedReader().use { it.readText() }
        }
        return json.decodeFromString(ManifestConfig.serializer(), raw)
    }

    fun refreshStatuses(): List<ModelInstallStatus> {
        val manifest = loadManifest()
        val list = manifest.models.map { entry ->
            val file = File(modelsDir, entry.filename)
            val installed = file.exists() && file.length() > 1024L
            val actualMb = if (installed) file.length() / (1024.0 * 1024.0) else 0.0
            ModelInstallStatus(
                entry = entry,
                installed = installed,
                localPath = file.absolutePath,
                actualSizeMb = actualMb
            )
        }
        _statuses.value = list

        val validNames = manifest.models.map { it.filename }.toSet()
        val isDownloading = _downloadProgress.value?.isDownloading == true
        val orphans = (modelsDir.listFiles() ?: emptyArray()).filter { f ->
            f.isFile && f.name !in validNames && (!isDownloading || (!f.name.endsWith(".part") && !f.name.endsWith(".tmp")))
        }
        _orphanedFiles.value = OrphanedFilesInfo(
            count = orphans.size,
            totalMb = orphans.sumOf { it.length() } / (1024.0 * 1024.0)
        )
        return list
    }

    suspend fun deleteOrphanedModels(): Int = withContext(Dispatchers.IO) {
        val manifest = loadManifest()
        val validNames = manifest.models.map { it.filename }.toSet()
        val orphans = (modelsDir.listFiles() ?: emptyArray()).filter { f ->
            f.isFile && f.name !in validNames
        }
        var deleted = 0
        for (f in orphans) {
            if (f.delete()) {
                deleted++
                HyperLog.i("Models", "Cleaned old/orphaned model: ${f.name}")
            }
        }
        refreshStatuses()
        deleted
    }

    fun getInstalledModelFile(role: ModelRole): File? {
        val status = refreshStatuses().firstOrNull { it.entry.role == role && it.installed }
        return status?.let { File(it.localPath) }
    }

    fun getBestInstalledLlmModel(): ModelInstallStatus? {
        val installedLlms = refreshStatuses().filter { it.entry.role == ModelRole.LLM_LITERTLM && it.installed }
        val preferredId = _selectedLlmId.value
        if (preferredId != null) {
            installedLlms.firstOrNull { it.entry.id == preferredId }?.let { return it }
        }
        return installedLlms.firstOrNull { it.entry.accelerator == AcceleratorTarget.NPU }
            ?: installedLlms.firstOrNull()
    }

    suspend fun downloadAllMissing(): List<String> {
        val missing = refreshStatuses().filter { !it.installed && it.entry.downloadUrl.isNotBlank() }
        val results = mutableListOf<String>()
        for (item in missing) {
            val res = downloadModel(item.entry)
            results += if (res.isSuccess) "${item.entry.id}: OK" else "${item.entry.id}: ${res.exceptionOrNull()?.message}"
        }
        return results
    }

    fun getInstalledModelById(id: String): File? {
        val status = refreshStatuses().firstOrNull { it.entry.id == id && it.installed }
        return status?.let { File(it.localPath) }
    }

    suspend fun sideloadModel(entry: ModelEntry, sourceUri: Uri): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            HyperLog.i("Models", "Sideloading ${entry.filename} from $sourceUri")
            val dest = File(modelsDir, entry.filename)
            val tmp = File(modelsDir, "${entry.filename}.tmp")
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(tmp).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: error("Cannot open selected file")

            if (entry.sha256.isNotBlank()) {
                val digest = sha256(tmp)
                require(digest.equals(entry.sha256, ignoreCase = true)) {
                    "SHA-256 mismatch: expected ${entry.sha256}, got $digest"
                }
            }

            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            refreshStatuses()
            HyperLog.i("Models", "Sideloaded ${entry.filename} (${dest.length() / (1024 * 1024)} MB)")
            dest
        }.onFailure {
            HyperLog.e("Models", "Sideload failed for ${entry.filename}", it)
        }
    }

    suspend fun downloadModel(entry: ModelEntry): Result<File> = withContext(Dispatchers.IO) {
        if (entry.downloadUrl.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("No download URL configured; use Sideload instead."))
        }
        runCatching {
            HyperLog.i("Models", "Starting download: ${entry.id} -> ${entry.downloadUrl}")
            val dest = File(modelsDir, entry.filename)
            val tmp = File(modelsDir, "${entry.filename}.part")
            val request = Request.Builder()
                .url(entry.downloadUrl)
                .header("User-Agent", "HyperNPU-Android/0.1.1")
                .build()
            _downloadProgress.value = DownloadProgress(entry.id, 0L, 0L, isDownloading = true)

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("HTTP ${response.code} downloading ${entry.filename}")
                }
                val body = response.body ?: error("Empty response body")
                val total = body.contentLength()
                var readTotal = 0L
                var lastLoggedPct = -10
                val buf = ByteArray(64 * 1024)

                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output ->
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            output.write(buf, 0, read)
                            readTotal += read
                            _downloadProgress.value = DownloadProgress(entry.id, readTotal, total, isDownloading = true)
                            if (total > 0) {
                                val pct = ((readTotal * 100) / total).toInt()
                                if (pct >= lastLoggedPct + 25) {
                                    lastLoggedPct = pct
                                    HyperLog.i("Models", "Downloading ${entry.id}: $pct% (${readTotal / (1024 * 1024)} MB)")
                                }
                            }
                        }
                    }
                }
            }

            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            _downloadProgress.value = null
            refreshStatuses()
            HyperLog.i("Models", "Download complete: ${entry.filename} (${dest.length() / (1024 * 1024)} MB)")
            dest
        }.onFailure { err ->
            HyperLog.e("Models", "Download error for ${entry.filename}", err)
            _downloadProgress.value = DownloadProgress(entry.id, 0L, 0L, isDownloading = false, error = err.message)
        }
    }

    suspend fun deleteModel(entry: ModelEntry) = withContext(Dispatchers.IO) {
        val file = File(modelsDir, entry.filename)
        if (file.exists()) {
            file.delete()
            HyperLog.i("Models", "Deleted model ${entry.filename}")
        }
        refreshStatuses()
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
