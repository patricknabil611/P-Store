package com.example.installer

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class DownloadStallException(message: String) : IOException(message)

class DownloadCancelledException(message: String = "Download cancelled") : IOException(message)

class ApkDownloadManager(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {
    companion object {
        const val STALL_TIMEOUT_MS = 30_000L
        private const val PART_SUFFIX = ".part"
    }

    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val cancelledKeys = ConcurrentHashMap.newKeySet<String>()

    private val apksDir: File
        get() = File(context.cacheDir, "apks").apply {
            if (!exists()) mkdirs()
        }

    fun getApkFile(downloadKey: String): File {
        val safeName = "${downloadKey}.apk".replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(apksDir, safeName)
    }

    private fun getPartFile(downloadKey: String): File {
        val safeName = "${downloadKey}.apk$PART_SUFFIX".replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(apksDir, safeName)
    }

    fun cancelDownload(downloadKey: String) {
        cancelledKeys.add(downloadKey)
        activeCalls.remove(downloadKey)?.cancel()
    }

    /**
     * Deletes any leftover partial download files (`.part`) so interrupted downloads restart cleanly.
     */
    fun deletePartialDownloads() {
        try {
            apksDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(PART_SUFFIX)) {
                    file.delete()
                }
            }
        } catch (_: Exception) {
        }
    }

    fun deleteApkFilesForKey(downloadKey: String) {
        try {
            getPartFile(downloadKey).takeIf { it.exists() }?.delete()
            getApkFile(downloadKey).takeIf { it.exists() }?.delete()
        } catch (_: Exception) {
        }
    }

    /**
     * Downloads an APK into a temporary `.part` file with a strict 30-second stall watchdog
     * (cancels if no bytes arrive for 30s) and renames atomically to `.apk` only when complete.
     */
    suspend fun downloadApk(
        downloadKey: String,
        url: String,
        expectedSize: Long = 0L,
        token: String? = null,
        stallTimeoutMs: Long = STALL_TIMEOUT_MS,
        onProgress: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        cancelledKeys.remove(downloadKey)
        val destinationFile = getApkFile(downloadKey)
        val partFile = getPartFile(downloadKey)

        if (partFile.exists()) partFile.delete()
        if (destinationFile.exists()) destinationFile.delete()

        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "P-Store-Android-App")
        if (!token.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer ${token.trim()}")
        }

        val call = client.newCall(requestBuilder.build())
        activeCalls[downloadKey] = call

        val lastActivityMs = AtomicLong(System.currentTimeMillis())
        val stalled = AtomicBoolean(false)

        val watchdogJob = launch {
            while (isActive) {
                delay(1_000L)
                val idleMs = System.currentTimeMillis() - lastActivityMs.get()
                if (idleMs >= stallTimeoutMs) {
                    stalled.set(true)
                    call.cancel()
                    break
                }
            }
        }

        try {
            call.execute().use { response ->
                lastActivityMs.set(System.currentTimeMillis())

                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException("Download failed (HTTP ${response.code})"))
                }

                val body = response.body ?: return@withContext Result.failure(IOException("Empty response body"))
                val contentLength = body.contentLength()
                val totalBytes = contentLength.takeIf { it > 0L } ?: expectedSize
                var downloadedBytes = 0L
                var lastEmitTime = 0L

                val buffer = ByteArray(16 * 1024)
                var bytesRead: Int

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            if (stalled.get()) {
                                throw DownloadStallException("Download stalled (no data for 30s)")
                            }
                            if (!coroutineContext.isActive || cancelledKeys.contains(downloadKey)) {
                                throw DownloadCancelledException()
                            }
                            if (bytesRead > 0) {
                                lastActivityMs.set(System.currentTimeMillis())
                                output.write(buffer, 0, bytesRead)
                                downloadedBytes += bytesRead

                                val now = System.currentTimeMillis()
                                if (now - lastEmitTime >= 100L || (totalBytes > 0L && downloadedBytes >= totalBytes)) {
                                    lastEmitTime = now
                                    val progress = if (totalBytes > 0L) {
                                        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                    onProgress(progress, downloadedBytes, totalBytes)
                                }
                            }
                        }
                        output.flush()
                    }
                }

                // Verify completeness before promoting .part -> .apk
                if (downloadedBytes <= 0L) {
                    partFile.delete()
                    return@withContext Result.failure(IOException("Downloaded file is empty"))
                }
                if (contentLength > 0L && downloadedBytes != contentLength) {
                    partFile.delete()
                    return@withContext Result.failure(
                        IOException("Incomplete download ($downloadedBytes of $contentLength bytes)")
                    )
                }
                if (contentLength <= 0L && expectedSize > 0L && downloadedBytes < expectedSize) {
                    partFile.delete()
                    return@withContext Result.failure(
                        IOException("Incomplete download ($downloadedBytes of $expectedSize bytes)")
                    )
                }

                if (destinationFile.exists()) {
                    destinationFile.delete()
                }
                if (!partFile.renameTo(destinationFile)) {
                    partFile.copyTo(destinationFile, overwrite = true)
                    partFile.delete()
                }

                onProgress(1f, downloadedBytes, if (totalBytes > 0L) totalBytes else downloadedBytes)
                Result.success(destinationFile)
            }
        } catch (e: CancellationException) {
            partFile.delete()
            destinationFile.delete()
            Result.failure(DownloadCancelledException())
        } catch (e: Exception) {
            partFile.delete()
            destinationFile.delete()
            when {
                stalled.get() || e is DownloadStallException -> {
                    Result.failure(DownloadStallException("Download timed out (no data for 30s)"))
                }
                cancelledKeys.contains(downloadKey) || e is DownloadCancelledException -> {
                    Result.failure(DownloadCancelledException())
                }
                else -> Result.failure(e)
            }
        } finally {
            watchdogJob.cancel()
            activeCalls.remove(downloadKey)
            cancelledKeys.remove(downloadKey)
        }
    }

    fun clearCache(): Long {
        var bytesFreed = 0L
        try {
            apksDir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    bytesFreed += file.length()
                    file.delete()
                }
            }
        } catch (_: Exception) {
        }
        return bytesFreed
    }

    fun getCacheSizeBytes(): Long {
        var total = 0L
        try {
            apksDir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    total += file.length()
                }
            }
        } catch (_: Exception) {
        }
        return total
    }
}
