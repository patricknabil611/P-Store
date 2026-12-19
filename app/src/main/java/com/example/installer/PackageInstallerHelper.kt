package com.example.installer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import com.example.receiver.InstallResultReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipFile

data class ApkArchiveDetails(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long
)

sealed interface ApkVerificationResult {
    data class Valid(val details: ApkArchiveDetails) : ApkVerificationResult
    data class Invalid(val reason: String) : ApkVerificationResult
    data class PackageMismatch(val expected: String, val actual: String) : ApkVerificationResult
}

class PackageInstallerHelper(private val context: Context) {

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createManageUnknownAppSourcesIntent(): Intent {
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun createUninstallIntent(packageName: String): Intent {
        return Intent(Intent.ACTION_DELETE).apply {
            data = Uri.parse("package:$packageName")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun readApkDetails(apkFile: File): ApkArchiveDetails? {
        if (!apkFile.exists() || apkFile.length() == 0L) return null
        return try {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val archiveInfo = context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
                ?: context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)

            archiveInfo?.let {
                ApkArchiveDetails(
                    packageName = it.packageName,
                    versionName = it.versionName,
                    versionCode = PackageInfoCompat.getLongVersionCode(it)
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Checks that the downloaded APK file exists, is complete (matches [expectedSize] when > 0),
     * is a valid readable APK archive containing AndroidManifest.xml, and matches [expectedPackageName]
     * if one is already known.
     */
    fun verifyApkFile(
        apkFile: File,
        expectedPackageName: String,
        expectedSize: Long = 0L
    ): ApkVerificationResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return ApkVerificationResult.Invalid("APK file is missing or empty")
        }
        if (expectedSize > 0L && apkFile.length() != expectedSize) {
            return ApkVerificationResult.Invalid("Downloaded APK is incomplete")
        }
        val hasManifest = try {
            ZipFile(apkFile).use { zip ->
                zip.getEntry("AndroidManifest.xml") != null
            }
        } catch (_: Exception) {
            false
        }
        if (!hasManifest) {
            return ApkVerificationResult.Invalid("Downloaded APK is invalid or corrupt")
        }

        val details = readApkDetails(apkFile)
        if (details == null || details.packageName.isBlank()) {
            return ApkVerificationResult.Invalid("Downloaded APK is invalid or corrupt")
        }
        if (expectedPackageName.isNotBlank() && details.packageName != expectedPackageName) {
            return ApkVerificationResult.PackageMismatch(
                expected = expectedPackageName,
                actual = details.packageName
            )
        }
        return ApkVerificationResult.Valid(details)
    }

    fun getSessionInfo(sessionId: Int): PackageInstaller.SessionInfo? {
        if (sessionId < 0) return null
        return try {
            context.packageManager.packageInstaller.getSessionInfo(sessionId)
        } catch (_: Exception) {
            null
        }
    }

    fun abandonSession(sessionId: Int) {
        if (sessionId < 0) return
        try {
            context.packageManager.packageInstaller.abandonSession(sessionId)
        } catch (_: Exception) {
        }
    }

    fun registerSessionCallback(callback: PackageInstaller.SessionCallback) {
        try {
            context.packageManager.packageInstaller.registerSessionCallback(callback)
        } catch (_: Exception) {
        }
    }

    fun unregisterSessionCallback(callback: PackageInstaller.SessionCallback) {
        try {
            context.packageManager.packageInstaller.unregisterSessionCallback(callback)
        } catch (_: Exception) {
        }
    }

    /**
     * Creates and commits a [PackageInstaller] session, returning its `sessionId`.
     * On Android 12+ (API 31+), requests user-action-not-required for updates so Android can
     * install silently where permitted, and falls back to [PackageInstaller.STATUS_PENDING_USER_ACTION]
     * whenever the system requires user confirmation.
     */
    suspend fun installApk(
        apkFile: File,
        repoKey: String,
        appName: String,
        expectedPackageName: String,
        targetVersion: String,
        isUpdate: Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (!apkFile.exists()) {
            return@withContext Result.failure(IllegalStateException("APK file not found"))
        }

        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(expectedPackageName)
            setSize(apkFile.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setInstallReason(PackageManager.INSTALL_REASON_USER)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val actionPolicy = if (isUpdate) {
                    PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                } else {
                    PackageInstaller.SessionParams.USER_ACTION_UNSPECIFIED
                }
                setRequireUserAction(actionPolicy)
            }
        }

        var sessionId = -1
        try {
            sessionId = packageInstaller.createSession(params)
            val session = packageInstaller.openSession(sessionId)

            apkFile.inputStream().use { inputStream: InputStream ->
                val outputStream: OutputStream = session.openWrite("package", 0L, apkFile.length())
                outputStream.use { out ->
                    inputStream.copyTo(out)
                    session.fsync(out)
                }
            }

            val intent = Intent(context, InstallResultReceiver::class.java).apply {
                action = InstallResultReceiver.ACTION_INSTALL_STATUS
                putExtra(InstallResultReceiver.EXTRA_REPO_KEY, repoKey)
                putExtra(InstallResultReceiver.EXTRA_SESSION_ID, sessionId)
                putExtra(InstallResultReceiver.EXTRA_PACKAGE_NAME, expectedPackageName)
                putExtra(InstallResultReceiver.EXTRA_APP_NAME, appName)
                putExtra(InstallResultReceiver.EXTRA_TARGET_VERSION, targetVersion)
                putExtra(InstallResultReceiver.EXTRA_APK_PATH, apkFile.absolutePath)
            }

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }

            val pendingIntent = PendingIntent.getBroadcast(
                context,
                sessionId,
                intent,
                flags
            )

            session.commit(pendingIntent.intentSender)
            session.close()
            Result.success(sessionId)
        } catch (e: Exception) {
            if (sessionId != -1) {
                abandonSession(sessionId)
            }
            Result.failure(e)
        }
    }
}
