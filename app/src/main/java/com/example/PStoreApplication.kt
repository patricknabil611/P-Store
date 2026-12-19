package com.example

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import com.example.data.preferences.PStoreDataStore
import com.example.installer.UpdateQueueManager
import com.example.installer.UpdateQueueService
import com.example.worker.UpdateCheckWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class PStoreApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var startedActivityCount = 0

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        registerForegroundTracker()

        // Restore any persisted update queue and delete leftover partial downloads
        UpdateQueueManager.getInstance(this).restoreAndResumeIfNeeded()

        appScope.launch {
            val dataStore = PStoreDataStore(this@PStoreApplication)
            val enabled = dataStore.autoCheckEnabled.first()
            val interval = dataStore.checkInterval.first()
            val network = dataStore.downloadOver.first()
            if (enabled) {
                UpdateCheckWorker.schedule(
                    context = this@PStoreApplication,
                    interval = interval,
                    networkPreference = network,
                    replaceExisting = false
                )
            } else {
                UpdateCheckWorker.cancel(this@PStoreApplication)
            }
        }
    }

    private fun registerForegroundTracker() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) {
                startedActivityCount++
                if (startedActivityCount == 1) {
                    UpdateQueueManager.getInstance(this@PStoreApplication).setAppForeground(true)
                }
            }

            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                if (startedActivityCount == 0) {
                    UpdateQueueManager.getInstance(this@PStoreApplication).setAppForeground(false)
                }
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                UpdateCheckWorker.CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
        UpdateQueueService.ensureChannels(this)
    }
}
