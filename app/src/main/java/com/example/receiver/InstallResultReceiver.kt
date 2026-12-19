package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.example.installer.UpdateQueueManager

class InstallResultReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_INSTALL_STATUS = "com.example.pstore.ACTION_INSTALL_STATUS"
        const val EXTRA_REPO_KEY = "extra_repo_key"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
        const val EXTRA_APP_NAME = "extra_app_name"
        const val EXTRA_TARGET_VERSION = "extra_target_version"
        const val EXTRA_APK_PATH = "extra_apk_path"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val repoKey = intent.getStringExtra(EXTRA_REPO_KEY) ?: ""
        val sessionId = intent.getIntExtra(
            PackageInstaller.EXTRA_SESSION_ID,
            intent.getIntExtra(EXTRA_SESSION_ID, -1)
        )
        val packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: ""
        val appName = intent.getStringExtra(EXTRA_APP_NAME) ?: packageName
        val targetVersion = intent.getStringExtra(EXTRA_TARGET_VERSION) ?: ""
        val apkPath = intent.getStringExtra(EXTRA_APK_PATH) ?: ""

        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        val confirmIntent = if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
        } else {
            null
        }

        val pendingResult = goAsync()
        UpdateQueueManager.getInstance(context.applicationContext).onInstallResult(
            repoKey = repoKey,
            sessionId = sessionId,
            packageName = packageName,
            appName = appName,
            targetVersion = targetVersion,
            apkPath = apkPath,
            status = status,
            statusMessage = statusMessage,
            confirmIntent = confirmIntent,
            onComplete = { pendingResult.finish() }
        )
    }
}
