package com.example.installer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.QueueItemStatus
import com.example.model.UpdateQueueItem
import com.example.model.UpdateQueueSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service hosting P Store's single serial update queue so downloads and installs
 * continue reliably in the background with an ongoing progress notification.
 */
class UpdateQueueService : Service() {

    companion object {
        const val PROGRESS_CHANNEL_ID = "p_store_queue_progress_channel"
        const val CONFIRM_CHANNEL_ID = "p_store_install_confirm_channel"
        const val PROGRESS_NOTIFICATION_ID = 3001
        const val CONFIRM_NOTIFICATION_ID = 3002

        const val ACTION_START = "com.example.pstore.action.START_QUEUE_SERVICE"
        const val ACTION_CANCEL_ITEM = "com.example.pstore.action.CANCEL_QUEUE_ITEM"
        const val EXTRA_REPO_KEY = "extra_queue_repo_key"
        const val EXTRA_CONFIRM_INSTALL_REPO_KEY = "extra_confirm_install_repo_key"

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return

                val progressChannel = NotificationChannel(
                    PROGRESS_CHANNEL_ID,
                    context.getString(R.string.notification_queue_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.notification_queue_channel_desc)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(progressChannel)

                val confirmChannel = NotificationChannel(
                    CONFIRM_CHANNEL_ID,
                    context.getString(R.string.notification_confirm_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.notification_confirm_channel_desc)
                }
                manager.createNotificationChannel(confirmChannel)
            }
        }

        fun start(context: Context) {
            ensureChannels(context)
            val intent = Intent(context, UpdateQueueService::class.java).apply {
                action = ACTION_START
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                // On Android 12+, background FGS start may be restricted; the queue manager still runs in-process.
            }
        }

        fun showTapToInstallNotification(
            context: Context,
            repoKey: String,
            appName: String
        ) {
            ensureChannels(context)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_CONFIRM_INSTALL_REPO_KEY, repoKey)
            }

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }

            val pendingIntent = PendingIntent.getActivity(
                context,
                CONFIRM_NOTIFICATION_ID,
                openIntent,
                flags
            )

            val notification = NotificationCompat.Builder(context, CONFIRM_CHANNEL_ID)
                .setSmallIcon(R.drawable.p_store_icon)
                .setContentTitle(context.getString(R.string.notification_tap_to_install_title))
                .setContentText(context.getString(R.string.notification_tap_to_install_text, appName))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()

            try {
                manager.notify(CONFIRM_NOTIFICATION_ID, notification)
            } catch (_: SecurityException) {
                // POST_NOTIFICATIONS not granted
            }
        }

        fun cancelTapToInstallNotification(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            manager.cancel(CONFIRM_NOTIFICATION_ID)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var isForegroundStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val queueManager = UpdateQueueManager.getInstance(this)

        if (intent?.action == ACTION_CANCEL_ITEM) {
            val repoKey = intent.getStringExtra(EXTRA_REPO_KEY)
            if (!repoKey.isNullOrBlank()) {
                queueManager.cancel(repoKey)
            }
        }

        val currentSnapshot = queueManager.queueState.value
        startOrUpdateForeground(currentSnapshot)

        if (!isForegroundStarted) {
            observeQueue(queueManager)
        }

        if (!currentSnapshot.hasWork) {
            stopServiceCleanly()
            return START_NOT_STICKY
        }

        return START_NOT_STICKY
    }

    private fun observeQueue(queueManager: UpdateQueueManager) {
        isForegroundStarted = true
        serviceScope.launch {
            queueManager.queueState.collectLatest { snapshot ->
                if (!snapshot.hasWork) {
                    stopServiceCleanly()
                } else {
                    startOrUpdateForeground(snapshot)
                }
            }
        }
    }

    private fun startOrUpdateForeground(snapshot: UpdateQueueSnapshot) {
        val notification = buildProgressNotification(snapshot)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    PROGRESS_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(PROGRESS_NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            try {
                manager?.notify(PROGRESS_NOTIFICATION_ID, notification)
            } catch (_: SecurityException) {
            }
        }
    }

    private fun buildProgressNotification(snapshot: UpdateQueueSnapshot): Notification {
        val active: UpdateQueueItem? = snapshot.activeItem ?: snapshot.queuedItems.firstOrNull()
        val total = maxOf(snapshot.batchTotal, snapshot.activeOrPendingCount, 1)
        val currentIdx = snapshot.batchCurrentIndex.coerceIn(1, total)

        val title = if (active != null) {
            getString(R.string.notification_updating_progress, currentIdx, total, active.displayName)
        } else {
            getString(R.string.app_name)
        }

        val contentText = when (active?.status) {
            QueueItemStatus.DOWNLOADING -> {
                val pct = (active.progress * 100).toInt().coerceIn(0, 100)
                getString(R.string.queue_state_downloading_pct, pct)
            }
            QueueItemStatus.VERIFYING -> getString(R.string.status_verifying)
            QueueItemStatus.WAITING_CONFIRMATION -> getString(R.string.queue_state_waiting_confirmation)
            QueueItemStatus.INSTALLING -> getString(R.string.status_installing)
            QueueItemStatus.QUEUED -> getString(R.string.queue_state_preparing)
            else -> getString(R.string.queue_state_preparing)
        }

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (active?.status == QueueItemStatus.WAITING_CONFIRMATION) {
                putExtra(EXTRA_CONFIRM_INSTALL_REPO_KEY, active.repoKey)
            }
        }

        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

        val contentPendingIntent = PendingIntent.getActivity(this, 0, openAppIntent, piFlags)

        val builder = NotificationCompat.Builder(this, PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.drawable.p_store_icon)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent)

        when (active?.status) {
            QueueItemStatus.DOWNLOADING -> {
                val pct = (active.progress * 100).toInt().coerceIn(0, 100)
                builder.setProgress(100, pct, active.totalBytes <= 0L)
            }
            QueueItemStatus.VERIFYING,
            QueueItemStatus.INSTALLING -> {
                builder.setProgress(0, 0, true)
            }
            else -> {
                builder.setProgress(0, 0, false)
            }
        }

        if (active != null && (active.status == QueueItemStatus.DOWNLOADING ||
                active.status == QueueItemStatus.QUEUED ||
                active.status == QueueItemStatus.WAITING_CONFIRMATION)
        ) {
            val cancelIntent = Intent(this, UpdateQueueService::class.java).apply {
                action = ACTION_CANCEL_ITEM
                putExtra(EXTRA_REPO_KEY, active.repoKey)
            }
            val cancelPi = PendingIntent.getService(
                this,
                active.repoKey.hashCode(),
                cancelIntent,
                piFlags
            )
            builder.addAction(0, getString(R.string.action_cancel), cancelPi)
        }

        return builder.build()
    }

    private fun stopServiceCleanly() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    override fun onTimeout(startId: Int) {
        super.onTimeout(startId)
        stopServiceCleanly()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
