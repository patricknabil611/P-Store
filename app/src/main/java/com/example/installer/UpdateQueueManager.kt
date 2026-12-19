package com.example.installer

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Handler
import android.os.Looper
import com.example.R
import com.example.catalog.AppCatalog
import com.example.catalog.CatalogApp
import com.example.catalog.PackageNameSource
import com.example.data.repository.InstalledPackageInfo
import com.example.data.repository.PStoreRepository
import com.example.model.AppInstallStatus
import com.example.model.NetworkPreference
import com.example.model.QueueItemStatus
import com.example.model.ReleaseInfo
import com.example.model.ReleaseStatus
import com.example.model.UpdateQueueItem
import com.example.model.UpdateQueueOrdering
import com.example.model.UpdateQueueSnapshot
import com.example.util.VersionComparator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class QueueEnqueueRequest(
    val app: CatalogApp,
    val release: ReleaseInfo? = null,
    val isSpecificRelease: Boolean = false,
    val isInstalled: Boolean = false
)

sealed interface QueueUiEvent {
    data class Snackbar(val message: String) : QueueUiEvent
    data class PackageLearned(val repoKey: String, val packageName: String) : QueueUiEvent
    data class ReleaseRefreshed(val repoKey: String, val release: ReleaseInfo) : QueueUiEvent
    data object CacheSizeChanged : QueueUiEvent
    data object InstalledStatusChanged : QueueUiEvent
}

/**
 * Single owner of all APK downloads and PackageInstaller installations in P Store.
 *
 * Guarantees strict serial execution (one app at a time: download -> verify -> install ->
 * await install result -> next app), deduplication, P Store self-update always last,
 * 30s download stall detection with 1 retry, no stuck loading states on resume/cancel,
 * and local queue persistence across app restarts.
 */
class UpdateQueueManager private constructor(private val appContext: Context) {

    companion object {
        private const val MAX_DOWNLOAD_ATTEMPTS = 2
        private const val RESUME_INSTALL_GRACE_MS = 1_500L
        private const val SESSION_CALLBACK_GRACE_MS = 1_500L

        @Volatile
        private var instance: UpdateQueueManager? = null

        fun getInstance(context: Context): UpdateQueueManager {
            return instance ?: synchronized(this) {
                instance ?: UpdateQueueManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val repository = PStoreRepository(appContext)
    private val downloadManager = ApkDownloadManager(appContext)
    private val installerHelper = PackageInstallerHelper(appContext)

    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateMutex = Mutex()
    private val processSignal = Channel<Unit>(Channel.CONFLATED)
    private val restored = AtomicBoolean(false)

    private val _queueState = MutableStateFlow(UpdateQueueSnapshot())
    val queueState: StateFlow<UpdateQueueSnapshot> = _queueState.asStateFlow()

    private val _events = MutableSharedFlow<QueueUiEvent>(extraBufferCapacity = 64)
    val events = _events.asSharedFlow()

    @Volatile
    var isAppInForeground: Boolean = false
        private set

    // Active confirmation intents keyed by repoKey (in-memory only; recreated from cached APK after process death)
    private val pendingConfirmIntents = ConcurrentHashMap<String, Intent>()

    // Active install gate so worker loop strictly waits for the install result before starting the next download
    private val installGateLock = Any()
    private var activeInstallRepoKey: String? = null
    private var activeInstallSessionId: Int = -1
    private var activeInstallDeferred: CompletableDeferred<Unit>? = null

    private var resumeCheckJob: Job? = null

    private val sessionCallback = object : PackageInstaller.SessionCallback() {
        override fun onCreated(sessionId: Int) = Unit
        override fun onBadgingChanged(sessionId: Int) = Unit
        override fun onActiveChanged(sessionId: Int, active: Boolean) = Unit
        override fun onProgressChanged(sessionId: Int, progress: Float) = Unit

        override fun onFinished(sessionId: Int, success: Boolean) {
            managerScope.launch {
                val matchesActive = synchronized(installGateLock) {
                    activeInstallSessionId == sessionId && activeInstallDeferred?.isActive == true
                }
                if (!matchesActive) return@launch
                // Give InstallResultReceiver a short moment to deliver the detailed status broadcast first.
                delay(SESSION_CALLBACK_GRACE_MS)
                val stillActiveRepo = synchronized(installGateLock) {
                    if (activeInstallSessionId == sessionId && activeInstallDeferred?.isActive == true) {
                        activeInstallRepoKey
                    } else null
                } ?: return@launch

                val item = _queueState.value.items.firstOrNull { it.repoKey == stillActiveRepo } ?: return@launch
                if (hasInstallSucceededOnDevice(item)) {
                    completeInstallSuccess(item)
                } else if (!success) {
                    // Broadcast didn't arrive and session ended unsuccessfully; transition out of spinner.
                    markItemFailed(
                        repoKey = item.repoKey,
                        errorMessage = appContext.getString(R.string.error_generic_install),
                        isSignatureConflict = false
                    )
                    completeActiveInstallGate(item.repoKey)
                }
            }
        }
    }

    init {
        Handler(Looper.getMainLooper()).post {
            installerHelper.registerSessionCallback(sessionCallback)
        }
        startWorkerLoop()
    }

    fun setAppForeground(inForeground: Boolean) {
        isAppInForeground = inForeground
        if (inForeground) {
            onAppResumed()
        }
    }

    fun getCacheSizeBytes(): Long = downloadManager.getCacheSizeBytes()

    fun clearDownloadCache(): Long {
        val freed = downloadManager.clearCache()
        _events.tryEmit(QueueUiEvent.CacheSizeChanged)
        return freed
    }

    fun canRequestPackageInstalls(): Boolean = installerHelper.canRequestPackageInstalls()

    fun createManageUnknownAppSourcesIntent(): Intent =
        installerHelper.createManageUnknownAppSourcesIntent()

    fun createUninstallIntent(packageName: String): Intent =
        installerHelper.createUninstallIntent(packageName)

    /**
     * Restores persisted queue state on app startup, deletes any partial downloads (`.part`),
     * reconciles any installs that completed while the app was closed/killed, and resumes work.
     */
    fun restoreAndResumeIfNeeded() {
        if (!restored.compareAndSet(false, true)) return
        managerScope.launch {
            downloadManager.deletePartialDownloads()
            val saved = repository.dataStore.getUpdateQueueOnce()
            if (saved.isEmpty()) return@launch

            val hasActiveOrPending = saved.any { it.status.isActiveOrPending }
            if (!hasActiveOrPending) {
                repository.dataStore.saveUpdateQueue(emptyList())
                return@launch
            }

            val recovered = mutableListOf<UpdateQueueItem>()
            for (item in saved) {
                when (item.status) {
                    QueueItemStatus.DOWNLOADING,
                    QueueItemStatus.VERIFYING -> {
                        // Interrupted download: delete partial/leftover files and restart cleanly from scratch
                        downloadManager.deleteApkFilesForKey(downloadKeyFor(item))
                        recovered.add(
                            item.copy(
                                status = QueueItemStatus.QUEUED,
                                progress = 0f,
                                downloadedBytes = 0L,
                                apkFilePath = null,
                                sessionId = -1,
                                errorMessage = null,
                                isSignatureConflict = false
                            )
                        )
                    }

                    QueueItemStatus.INSTALLING,
                    QueueItemStatus.WAITING_CONFIRMATION -> {
                        if (hasInstallSucceededOnDevice(item)) {
                            recordInstallSuccessPersistence(item)
                            recovered.add(
                                item.copy(
                                    status = QueueItemStatus.DONE,
                                    progress = 1f,
                                    apkFilePath = null,
                                    sessionId = -1,
                                    errorMessage = null,
                                    isSignatureConflict = false
                                )
                            )
                        } else {
                            val apkFile = item.apkFilePath?.let { File(it) }
                            val apkValid = apkFile != null &&
                                installerHelper.verifyApkFile(apkFile, item.packageName) is ApkVerificationResult.Valid
                            if (apkValid) {
                                recovered.add(
                                    item.copy(
                                        status = QueueItemStatus.WAITING_CONFIRMATION,
                                        sessionId = -1
                                    )
                                )
                            } else {
                                downloadManager.deleteApkFilesForKey(downloadKeyFor(item))
                                recovered.add(
                                    item.copy(
                                        status = QueueItemStatus.QUEUED,
                                        progress = 0f,
                                        downloadedBytes = 0L,
                                        apkFilePath = null,
                                        sessionId = -1
                                    )
                                )
                            }
                        }
                    }

                    QueueItemStatus.QUEUED -> recovered.add(item)
                    QueueItemStatus.DONE,
                    QueueItemStatus.FAILED,
                    QueueItemStatus.CANCELLED -> {
                        // Keep terminal items from the same unfinished batch visible until batch ends
                        recovered.add(item)
                    }
                }
            }

            val ordered = UpdateQueueOrdering.normalizeOrder(recovered)
            val remainingCount = ordered.count { it.status.isActiveOrPending }
            stateMutex.withLock {
                _queueState.value = UpdateQueueSnapshot(
                    items = ordered,
                    batchTotal = remainingCount,
                    batchCurrentIndex = if (remainingCount > 0) 1 else 0
                )
                persistLocked()
            }

            _events.tryEmit(QueueUiEvent.InstalledStatusChanged)
            _events.tryEmit(QueueUiEvent.CacheSizeChanged)

            if (remainingCount > 0) {
                UpdateQueueService.start(appContext)
                processSignal.trySend(Unit)
            }
        }
    }

    /**
     * Enqueues a single app without ever duplicating an already active or queued app.
     * Returns true if added, false if it was already in the queue.
     */
    fun enqueue(request: QueueEnqueueRequest) {
        enqueueAll(listOf(request))
    }

    /**
     * Enqueues multiple apps atomically without duplicates, always ordering P Store last.
     */
    fun enqueueAll(requests: List<QueueEnqueueRequest>) {
        if (requests.isEmpty()) return
        managerScope.launch {
            var addedCount = 0
            var alreadyQueuedName: String? = null

            stateMutex.withLock {
                val wasIdle = !_queueState.value.hasWork
                // Clear stale terminal items from a previously completed batch when starting fresh
                var working = if (wasIdle) {
                    _queueState.value.items.filterNot { it.status == QueueItemStatus.DONE || it.status == QueueItemStatus.CANCELLED }
                } else {
                    _queueState.value.items
                }

                val nowBase = System.currentTimeMillis()
                requests.forEachIndexed { idx, req ->
                    val queueItem = UpdateQueueItem(
                        repoKey = req.app.repoKey,
                        displayName = req.app.displayName,
                        packageName = req.app.packageName,
                        githubOwner = req.app.githubOwner,
                        githubRepo = req.app.githubRepo,
                        isSelf = req.app.isSelf,
                        isUpdate = req.isInstalled,
                        release = req.release,
                        isSpecificRelease = req.isSpecificRelease,
                        status = QueueItemStatus.QUEUED,
                        totalBytes = req.release?.apkSize ?: 0L,
                        enqueuedAtMillis = nowBase + idx
                    )
                    val (updated, added) = UpdateQueueOrdering.enqueueWithoutDuplicate(working, queueItem)
                    working = updated
                    if (added) {
                        addedCount++
                    } else if (requests.size == 1) {
                        alreadyQueuedName = req.app.displayName
                    }
                }

                if (addedCount > 0) {
                    val prev = _queueState.value
                    val newBatchTotal = if (wasIdle) addedCount else prev.batchTotal + addedCount
                    val newBatchCurrent = if (wasIdle) 0 else prev.batchCurrentIndex
                    _queueState.value = UpdateQueueSnapshot(
                        items = working,
                        batchTotal = newBatchTotal,
                        batchCurrentIndex = newBatchCurrent
                    )
                    persistLocked()
                }
            }

            if (addedCount > 0) {
                UpdateQueueService.start(appContext)
                processSignal.trySend(Unit)
            } else if (alreadyQueuedName != null) {
                _events.tryEmit(
                    QueueUiEvent.Snackbar(
                        appContext.getString(R.string.queue_already_queued_snackbar, alreadyQueuedName)
                    )
                )
            }
        }
    }

    /**
     * Retries a failed or cancelled queue item by re-enqueuing it cleanly.
     */
    fun retry(repoKey: String) {
        val normalized = repoKey.trim().lowercase()
        managerScope.launch {
            val existing = _queueState.value.items.firstOrNull { it.repoKey == normalized } ?: return@launch
            if (existing.status.isActiveOrPending) return@launch
            val installedInfo = repository.getInstalledInfo(existing.packageName)
            enqueue(
                QueueEnqueueRequest(
                    app = toCatalogApp(existing),
                    release = existing.release,
                    isSpecificRelease = existing.isSpecificRelease,
                    isInstalled = installedInfo.isInstalled
                )
            )
        }
    }

    /**
     * Cancels a queued, downloading, or waiting-for-confirmation item and advances the queue.
     */
    fun cancel(repoKey: String) {
        val normalized = repoKey.trim().lowercase()
        managerScope.launch {
            var sessionToAbandon = -1
            var downloadKeyToCancel: String? = null
            var wasWaitingOrInstalling = false

            stateMutex.withLock {
                val existing = _queueState.value.items.firstOrNull { it.repoKey == normalized } ?: return@launch
                if (existing.status.isTerminal) return@launch

                downloadKeyToCancel = downloadKeyFor(existing)
                sessionToAbandon = existing.sessionId
                wasWaitingOrInstalling = existing.status == QueueItemStatus.WAITING_CONFIRMATION ||
                    existing.status == QueueItemStatus.INSTALLING

                pendingConfirmIntents.remove(normalized)

                val updated = _queueState.value.items.map {
                    if (it.repoKey == normalized) {
                        it.copy(
                            status = QueueItemStatus.CANCELLED,
                            progress = 0f,
                            errorMessage = null,
                            isSignatureConflict = false,
                            sessionId = -1,
                            apkFilePath = null
                        )
                    } else it
                }
                applyItemsLocked(updated)
            }

            downloadKeyToCancel?.let { key ->
                downloadManager.cancelDownload(key)
                downloadManager.deleteApkFilesForKey(key)
            }
            if (sessionToAbandon >= 0) {
                installerHelper.abandonSession(sessionToAbandon)
            }
            if (wasWaitingOrInstalling) {
                UpdateQueueService.cancelTapToInstallNotification(appContext)
                completeActiveInstallGate(normalized)
            }
            _events.tryEmit(QueueUiEvent.CacheSizeChanged)
            processSignal.trySend(Unit)
        }
    }

    /**
     * Launches the system install confirmation dialog for an item in [QueueItemStatus.WAITING_CONFIRMATION].
     * Re-commits the verified cached APK if the old PackageInstaller session expired.
     */
    fun triggerInstallConfirmation(repoKey: String) {
        val normalized = repoKey.trim().lowercase()
        managerScope.launch {
            val item = _queueState.value.items.firstOrNull { it.repoKey == normalized } ?: return@launch
            if (item.status != QueueItemStatus.WAITING_CONFIRMATION && item.status != QueueItemStatus.INSTALLING) {
                return@launch
            }

            UpdateQueueService.cancelTapToInstallNotification(appContext)

            // First check if it was already installed outside the callback
            if (hasInstallSucceededOnDevice(item)) {
                completeInstallSuccess(item)
                return@launch
            }

            val savedConfirmIntent = pendingConfirmIntents[normalized]
            val sessionStillAlive = item.sessionId >= 0 && installerHelper.getSessionInfo(item.sessionId) != null
            if (savedConfirmIntent != null && sessionStillAlive) {
                try {
                    savedConfirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    appContext.startActivity(savedConfirmIntent)
                    return@launch
                } catch (_: Exception) {
                    // Fall through to re-commit a fresh session if intent failed
                }
            }

            // Session expired or app was restarted while waiting -> re-commit from verified APK file
            val apkFile = item.apkFilePath?.let { File(it) }
            if (apkFile != null && apkFile.exists()) {
                val verify = installerHelper.verifyApkFile(apkFile, item.packageName)
                if (verify is ApkVerificationResult.Valid) {
                    val resolvedPkg = item.packageName.ifBlank { verify.details.packageName }
                    val targetTag = item.release?.tagName?.ifBlank { item.targetVersionDisplay } ?: ""
                    val installedBefore = repository.getInstalledInfo(resolvedPkg)

                    stateMutex.withLock {
                        updateItemLocked(normalized) {
                            it.copy(
                                status = QueueItemStatus.INSTALLING,
                                packageName = resolvedPkg,
                                preInstallVersionCode = installedBefore.versionCode ?: -1L,
                                preInstallLastUpdateTime = installedBefore.lastUpdateTime,
                                targetApkVersionCode = verify.details.versionCode
                            )
                        }
                    }

                    val commitRes = installerHelper.installApk(
                        apkFile = apkFile,
                        repoKey = normalized,
                        appName = item.displayName,
                        expectedPackageName = resolvedPkg,
                        targetVersion = targetTag,
                        isUpdate = installedBefore.isInstalled
                    )
                    commitRes.fold(
                        onSuccess = { newSessionId ->
                            synchronized(installGateLock) {
                                if (activeInstallRepoKey == normalized) {
                                    activeInstallSessionId = newSessionId
                                }
                            }
                            stateMutex.withLock {
                                updateItemLocked(normalized) { it.copy(sessionId = newSessionId) }
                            }
                        },
                        onFailure = { err ->
                            markItemFailed(
                                repoKey = normalized,
                                errorMessage = err.message ?: appContext.getString(R.string.error_generic_install),
                                isSignatureConflict = false
                            )
                            completeActiveInstallGate(normalized)
                        }
                    )
                    return@launch
                }
            }

            // Cached APK no longer available -> re-queue to download fresh
            downloadManager.deleteApkFilesForKey(downloadKeyFor(item))
            stateMutex.withLock {
                updateItemLocked(normalized) {
                    it.copy(
                        status = QueueItemStatus.QUEUED,
                        apkFilePath = null,
                        sessionId = -1,
                        progress = 0f,
                        downloadedBytes = 0L
                    )
                }
            }
            completeActiveInstallGate(normalized)
            processSignal.trySend(Unit)
        }
    }

    /**
     * Called when P Store returns to the foreground (MainActivity ON_RESUME).
     * Prevents stuck loading when the user cancels or dismisses the system install dialog:
     * checks the installed versionCode and PackageInstaller session status, then marks
     * either Done or WaitingForInstallConfirmation ("Tap to install").
     */
    fun onAppResumed() {
        resumeCheckJob?.cancel()
        resumeCheckJob = managerScope.launch {
            val active = _queueState.value.activeItem ?: return@launch
            if (active.status != QueueItemStatus.INSTALLING &&
                active.status != QueueItemStatus.WAITING_CONFIRMATION
            ) {
                return@launch
            }

            // Immediate check: did the install already complete?
            if (hasInstallSucceededOnDevice(active)) {
                completeInstallSuccess(active)
                return@launch
            }

            // Give Android a brief window to deliver STATUS_SUCCESS / STATUS_FAILURE_ABORTED after dialog dismissal
            delay(RESUME_INSTALL_GRACE_MS)

            val refreshed = _queueState.value.items.firstOrNull { it.repoKey == active.repoKey } ?: return@launch
            if (refreshed.status != QueueItemStatus.INSTALLING &&
                refreshed.status != QueueItemStatus.WAITING_CONFIRMATION
            ) {
                return@launch
            }

            if (hasInstallSucceededOnDevice(refreshed)) {
                completeInstallSuccess(refreshed)
                return@launch
            }

            val sessionInfo = installerHelper.getSessionInfo(refreshed.sessionId)
            val isActivelyInstalling = sessionInfo != null && sessionInfo.isActive && sessionInfo.progress > 0f
            if (!isActivelyInstalling && refreshed.status == QueueItemStatus.INSTALLING) {
                // User dismissed or left the install dialog without confirming -> never spin forever!
                stateMutex.withLock {
                    updateItemLocked(refreshed.repoKey) {
                        it.copy(status = QueueItemStatus.WAITING_CONFIRMATION)
                    }
                }
            }
        }
    }

    /**
     * Handles every PackageInstaller result delivered by [com.example.receiver.InstallResultReceiver].
     */
    fun onInstallResult(
        repoKey: String,
        sessionId: Int,
        packageName: String,
        appName: String,
        targetVersion: String,
        apkPath: String,
        status: Int,
        statusMessage: String,
        confirmIntent: Intent?,
        onComplete: () -> Unit = {}
    ) {
        managerScope.launch {
            try {
                val resolvedRepoKey = resolveRepoKey(repoKey, packageName, sessionId)
                when (status) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        if (resolvedRepoKey != null && confirmIntent != null) {
                            pendingConfirmIntents[resolvedRepoKey] = confirmIntent
                            stateMutex.withLock {
                                updateItemLocked(resolvedRepoKey) {
                                    it.copy(
                                        status = QueueItemStatus.WAITING_CONFIRMATION,
                                        sessionId = if (sessionId >= 0) sessionId else it.sessionId
                                    )
                                }
                            }
                            if (isAppInForeground) {
                                try {
                                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    appContext.startActivity(confirmIntent)
                                } catch (_: Exception) {
                                    UpdateQueueService.showTapToInstallNotification(
                                        appContext,
                                        resolvedRepoKey,
                                        appName.ifBlank { resolvedRepoKey }
                                    )
                                }
                            } else {
                                UpdateQueueService.showTapToInstallNotification(
                                    appContext,
                                    resolvedRepoKey,
                                    appName.ifBlank { resolvedRepoKey }
                                )
                            }
                        } else if (confirmIntent != null && isAppInForeground) {
                            try {
                                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                appContext.startActivity(confirmIntent)
                            } catch (_: Exception) {
                            }
                        }
                    }

                    PackageInstaller.STATUS_SUCCESS -> {
                        UpdateQueueService.cancelTapToInstallNotification(appContext)
                        deleteFileSafely(apkPath)
                        if (resolvedRepoKey != null) {
                            val item = _queueState.value.items.firstOrNull { it.repoKey == resolvedRepoKey }
                            if (item != null) {
                                completeInstallSuccess(item, overrideVersion = targetVersion, overridePackage = packageName)
                            } else {
                                if (packageName.isNotBlank() && targetVersion.isNotBlank()) {
                                    repository.saveInstalledTag(packageName, targetVersion)
                                }
                                _events.tryEmit(QueueUiEvent.InstalledStatusChanged)
                                _events.tryEmit(QueueUiEvent.CacheSizeChanged)
                                completeActiveInstallGate(resolvedRepoKey)
                            }
                        } else {
                            if (packageName.isNotBlank() && targetVersion.isNotBlank()) {
                                repository.saveInstalledTag(packageName, targetVersion)
                            }
                            _events.tryEmit(QueueUiEvent.InstalledStatusChanged)
                            _events.tryEmit(QueueUiEvent.CacheSizeChanged)
                        }
                    }

                    PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                        UpdateQueueService.cancelTapToInstallNotification(appContext)
                        val msg = appContext.getString(R.string.error_signature_mismatch)
                        if (resolvedRepoKey != null) {
                            pendingConfirmIntents.remove(resolvedRepoKey)
                            markItemFailed(resolvedRepoKey, msg, isSignatureConflict = true)
                            completeActiveInstallGate(resolvedRepoKey)
                        }
                        _events.tryEmit(QueueUiEvent.Snackbar(msg))
                    }

                    PackageInstaller.STATUS_FAILURE_ABORTED -> {
                        UpdateQueueService.cancelTapToInstallNotification(appContext)
                        if (resolvedRepoKey != null) {
                            pendingConfirmIntents.remove(resolvedRepoKey)
                            stateMutex.withLock {
                                updateItemLocked(resolvedRepoKey) {
                                    it.copy(
                                        status = QueueItemStatus.CANCELLED,
                                        sessionId = -1,
                                        errorMessage = null,
                                        isSignatureConflict = false
                                    )
                                }
                            }
                            completeActiveInstallGate(resolvedRepoKey)
                        }
                        _events.tryEmit(
                            QueueUiEvent.Snackbar("$appName: ${appContext.getString(R.string.error_install_cancelled)}")
                        )
                    }

                    else -> {
                        UpdateQueueService.cancelTapToInstallNotification(appContext)
                        val isSignatureMismatch =
                            statusMessage.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", ignoreCase = true) ||
                                statusMessage.contains("signature", ignoreCase = true) ||
                                statusMessage.contains("signatures do not match", ignoreCase = true)

                        val msg = if (isSignatureMismatch) {
                            appContext.getString(R.string.error_signature_mismatch)
                        } else if (statusMessage.isNotBlank()) {
                            statusMessage
                        } else {
                            appContext.getString(R.string.error_generic_install)
                        }

                        if (resolvedRepoKey != null) {
                            pendingConfirmIntents.remove(resolvedRepoKey)
                            markItemFailed(resolvedRepoKey, msg, isSignatureConflict = isSignatureMismatch)
                            completeActiveInstallGate(resolvedRepoKey)
                        }
                        _events.tryEmit(QueueUiEvent.Snackbar(if (isSignatureMismatch) msg else "$appName: $msg"))
                    }
                }
            } finally {
                onComplete()
            }
        }
    }

    private fun startWorkerLoop() {
        managerScope.launch {
            while (true) {
                val waitingItem = _queueState.value.items.firstOrNull {
                    it.status == QueueItemStatus.WAITING_CONFIRMATION
                }
                if (waitingItem != null) {
                    awaitExistingWaitingItem(waitingItem)
                    continue
                }

                val nextQueued = _queueState.value.queuedItems.firstOrNull()
                if (nextQueued == null) {
                    // Nothing left to process; reset batch counters and wait for new signal
                    stateMutex.withLock {
                        if (!_queueState.value.hasWork && _queueState.value.batchTotal > 0) {
                            _queueState.value = _queueState.value.copy(
                                batchTotal = 0,
                                batchCurrentIndex = 0
                            )
                            persistLocked()
                        }
                    }
                    processSignal.receive()
                    continue
                }

                // Advance batch index for the new active item
                stateMutex.withLock {
                    val current = _queueState.value
                    val nextIndex = (current.batchCurrentIndex + 1).coerceAtMost(maxOf(current.batchTotal, 1))
                    _queueState.value = current.copy(batchCurrentIndex = nextIndex)
                }

                processSingleItem(nextQueued)
            }
        }
    }

    private suspend fun awaitExistingWaitingItem(item: UpdateQueueItem) {
        val deferred = CompletableDeferred<Unit>()
        synchronized(installGateLock) {
            activeInstallRepoKey = item.repoKey
            activeInstallSessionId = item.sessionId
            activeInstallDeferred = deferred
        }
        if (!isAppInForeground) {
            UpdateQueueService.showTapToInstallNotification(appContext, item.repoKey, item.displayName)
        }
        deferred.await()
    }

    private suspend fun processSingleItem(initialItem: UpdateQueueItem) {
        val repoKey = initialItem.repoKey

        // Verify item wasn't cancelled while sitting in queue
        if (isCancelledOrMissing(repoKey)) return

        // Step 1: Resolve release (live check unless specific rollback release)
        val catalogApp = toCatalogApp(initialItem)
        val resolvedRelease: ReleaseInfo = if (initialItem.isSpecificRelease && initialItem.release != null) {
            initialItem.release
        } else {
            val status = repository.fetchLatestRelease(catalogApp, useETag = true)
            when (status) {
                is ReleaseStatus.Success -> {
                    repository.setLastCheckTime(System.currentTimeMillis())
                    _events.tryEmit(QueueUiEvent.ReleaseRefreshed(repoKey, status.release))
                    status.release
                }
                else -> {
                    val fallback = initialItem.release
                    if (fallback != null && status is ReleaseStatus.RateLimit) {
                        fallback
                    } else {
                        val errMsg = extractReleaseError(status)
                            ?: appContext.getString(R.string.error_no_release)
                        markItemFailed(repoKey, errMsg, isSignatureConflict = false)
                        _events.tryEmit(QueueUiEvent.Snackbar("${initialItem.displayName}: $errMsg"))
                        return
                    }
                }
            }
        }

        if (isCancelledOrMissing(repoKey)) return

        // Update release info on item
        stateMutex.withLock {
            updateItemLocked(repoKey) {
                it.copy(release = resolvedRelease, totalBytes = resolvedRelease.apkSize)
            }
        }

        // Check if already up to date (unless specific rollback)
        if (!initialItem.isSpecificRelease) {
            val installedInfo = repository.getInstalledInfoWithTag(initialItem.packageName)
            val installStatus = repository.computeInstallStatus(installedInfo, resolvedRelease)
            if (installedInfo.isInstalled && installStatus != AppInstallStatus.UPDATE_AVAILABLE) {
                stateMutex.withLock {
                    updateItemLocked(repoKey) {
                        it.copy(status = QueueItemStatus.DONE, progress = 1f)
                    }
                }
                val ver = resolvedRelease.displayVersion
                val msg = if (ver.isNotBlank()) {
                    appContext.getString(R.string.status_already_up_to_date_ver, ver)
                } else {
                    appContext.getString(R.string.status_already_up_to_date)
                }
                _events.tryEmit(QueueUiEvent.Snackbar("${initialItem.displayName}: $msg"))
                _events.tryEmit(QueueUiEvent.InstalledStatusChanged)
                return
            }
        }

        // Check Wi-Fi preference before starting download
        val networkPref = repository.downloadOver.first()
        if (networkPref == NetworkPreference.WIFI_ONLY && !repository.isOnUnmeteredWifi()) {
            val msg = appContext.getString(R.string.error_wifi_required)
            markItemFailed(repoKey, msg, isSignatureConflict = false)
            _events.tryEmit(QueueUiEvent.Snackbar("${initialItem.displayName}: $msg"))
            return
        }

        if (isCancelledOrMissing(repoKey)) return

        // Step 2: Download with 30-second stall watchdog + 1 automatic retry
        val downloadKey = downloadKeyFor(initialItem)
        val token = repository.dataStore.getGitHubTokenOnce()
        var downloadedFile: File? = null
        var lastError: Throwable? = null

        for (attempt in 1..MAX_DOWNLOAD_ATTEMPTS) {
            if (isCancelledOrMissing(repoKey)) return

            stateMutex.withLock {
                updateItemLocked(repoKey) {
                    it.copy(
                        status = QueueItemStatus.DOWNLOADING,
                        progress = 0f,
                        downloadedBytes = 0L,
                        totalBytes = resolvedRelease.apkSize,
                        errorMessage = null
                    )
                }
            }

            val result = downloadManager.downloadApk(
                downloadKey = downloadKey,
                url = resolvedRelease.apkDownloadUrl,
                expectedSize = resolvedRelease.apkSize,
                token = token,
                stallTimeoutMs = ApkDownloadManager.STALL_TIMEOUT_MS
            ) { progress, downloadedBytes, totalBytes ->
                updateDownloadProgress(repoKey, progress, downloadedBytes, totalBytes)
            }

            _events.tryEmit(QueueUiEvent.CacheSizeChanged)

            if (result.isSuccess) {
                downloadedFile = result.getOrNull()
                break
            }

            val err = result.exceptionOrNull()
            lastError = err

            if (err is DownloadCancelledException || isCancelledOrMissing(repoKey)) {
                return
            }

            // Retry once on stall or transient network failure
            if (attempt < MAX_DOWNLOAD_ATTEMPTS) {
                downloadManager.deleteApkFilesForKey(downloadKey)
                delay(1_000L)
            }
        }

        val apkFile = downloadedFile
        if (apkFile == null) {
            val reason = lastError?.message?.takeIf { it.isNotBlank() }
                ?: appContext.getString(R.string.error_no_internet)
            markItemFailed(repoKey, reason, isSignatureConflict = false)
            _events.tryEmit(QueueUiEvent.Snackbar("${initialItem.displayName}: $reason"))
            return
        }

        if (isCancelledOrMissing(repoKey)) {
            apkFile.delete()
            return
        }

        // Step 3: Verify downloaded APK (completeness, valid archive, expected package name)
        stateMutex.withLock {
            updateItemLocked(repoKey) {
                it.copy(status = QueueItemStatus.VERIFYING, progress = 1f)
            }
        }

        val currentItem = _queueState.value.items.firstOrNull { it.repoKey == repoKey } ?: initialItem
        val verification = installerHelper.verifyApkFile(
            apkFile = apkFile,
            expectedPackageName = currentItem.packageName
        )

        val apkDetails = when (verification) {
            is ApkVerificationResult.Valid -> verification.details
            is ApkVerificationResult.Invalid -> {
                apkFile.delete()
                _events.tryEmit(QueueUiEvent.CacheSizeChanged)
                val msg = appContext.getString(R.string.error_invalid_apk)
                markItemFailed(repoKey, msg, isSignatureConflict = false)
                _events.tryEmit(QueueUiEvent.Snackbar("${initialItem.displayName}: $msg"))
                return
            }
            is ApkVerificationResult.PackageMismatch -> {
                apkFile.delete()
                _events.tryEmit(QueueUiEvent.CacheSizeChanged)
                val msg = appContext.getString(R.string.error_package_mismatch)
                markItemFailed(repoKey, msg, isSignatureConflict = false)
                _events.tryEmit(QueueUiEvent.Snackbar("${initialItem.displayName}: $msg"))
                return
            }
        }

        val resolvedPackageName = if (currentItem.packageName.isBlank()) {
            repository.learnPackageName(catalogApp, apkDetails.packageName, PackageNameSource.APK)
            _events.tryEmit(QueueUiEvent.PackageLearned(repoKey, apkDetails.packageName))
            apkDetails.packageName
        } else {
            currentItem.packageName
        }

        if (isCancelledOrMissing(repoKey)) {
            apkFile.delete()
            return
        }

        // Step 4: Capture pre-install state & commit PackageInstaller session, then await result strictly
        val preInstallInfo = repository.getInstalledInfo(resolvedPackageName)
        val releaseTagToTrack = resolvedRelease.tagName.ifBlank { resolvedRelease.displayVersion }

        val installDeferred = CompletableDeferred<Unit>()
        synchronized(installGateLock) {
            activeInstallRepoKey = repoKey
            activeInstallSessionId = -1
            activeInstallDeferred = installDeferred
        }

        stateMutex.withLock {
            updateItemLocked(repoKey) {
                it.copy(
                    status = QueueItemStatus.INSTALLING,
                    packageName = resolvedPackageName,
                    isUpdate = preInstallInfo.isInstalled,
                    apkFilePath = apkFile.absolutePath,
                    targetApkVersionCode = apkDetails.versionCode,
                    preInstallVersionCode = preInstallInfo.versionCode ?: -1L,
                    preInstallLastUpdateTime = preInstallInfo.lastUpdateTime
                )
            }
        }

        val commitResult = installerHelper.installApk(
            apkFile = apkFile,
            repoKey = repoKey,
            appName = initialItem.displayName,
            expectedPackageName = resolvedPackageName,
            targetVersion = releaseTagToTrack,
            isUpdate = preInstallInfo.isInstalled
        )

        val sessionId = commitResult.getOrElse { err ->
            val msg = err.message ?: appContext.getString(R.string.error_generic_install)
            markItemFailed(repoKey, msg, isSignatureConflict = false)
            completeActiveInstallGate(repoKey)
            _events.tryEmit(QueueUiEvent.Snackbar("${initialItem.displayName}: $msg"))
            return
        }

        synchronized(installGateLock) {
            if (activeInstallRepoKey == repoKey) {
                activeInstallSessionId = sessionId
            }
        }
        stateMutex.withLock {
            updateItemLocked(repoKey) { it.copy(sessionId = sessionId) }
        }

        // Strictly wait for the install result (success, failure, or cancel) before starting the next download
        installDeferred.await()
    }

    private suspend fun completeInstallSuccess(
        item: UpdateQueueItem,
        overrideVersion: String? = null,
        overridePackage: String? = null
    ) {
        val resolvedPkg = overridePackage?.takeIf { it.isNotBlank() } ?: item.packageName
        val versionTag = overrideVersion?.takeIf { it.isNotBlank() }
            ?: item.release?.tagName?.takeIf { it.isNotBlank() }
            ?: item.targetVersionDisplay

        pendingConfirmIntents.remove(item.repoKey)
        UpdateQueueService.cancelTapToInstallNotification(appContext)
        item.apkFilePath?.let { deleteFileSafely(it) }
        downloadManager.deleteApkFilesForKey(downloadKeyFor(item))

        recordInstallSuccessPersistence(item.copy(packageName = resolvedPkg), versionTag)

        stateMutex.withLock {
            updateItemLocked(item.repoKey) {
                it.copy(
                    status = QueueItemStatus.DONE,
                    progress = 1f,
                    packageName = resolvedPkg,
                    apkFilePath = null,
                    sessionId = -1,
                    errorMessage = null,
                    isSignatureConflict = false
                )
            }
        }

        _events.tryEmit(QueueUiEvent.CacheSizeChanged)
        _events.tryEmit(QueueUiEvent.InstalledStatusChanged)
        _events.tryEmit(
            QueueUiEvent.Snackbar("${item.displayName}: ${appContext.getString(R.string.status_installed_success)}")
        )

        completeActiveInstallGate(item.repoKey)
    }

    private suspend fun recordInstallSuccessPersistence(
        item: UpdateQueueItem,
        overrideTag: String? = null
    ) {
        val versionTag = overrideTag?.takeIf { it.isNotBlank() }
            ?: item.release?.tagName?.takeIf { it.isNotBlank() }
            ?: item.targetVersionDisplay
        try {
            if (item.packageName.isNotBlank() && versionTag.isNotBlank()) {
                repository.saveInstalledTag(item.packageName, versionTag)
            }
            if (versionTag.isNotBlank()) {
                repository.recordSuccessfulUpdate(toCatalogApp(item), versionTag)
            }
        } catch (_: Exception) {
        }
    }

    private fun hasInstallSucceededOnDevice(item: UpdateQueueItem): Boolean {
        if (item.packageName.isBlank()) return false
        val info: InstalledPackageInfo = repository.getInstalledInfo(item.packageName)
        if (!info.isInstalled) return false

        val wasInstalled = item.preInstallVersionCode >= 0L
        if (!wasInstalled) {
            return true
        }
        val currentVersionCode = info.versionCode ?: -1L
        if (item.targetApkVersionCode > 0L &&
            currentVersionCode >= item.targetApkVersionCode &&
            currentVersionCode > item.preInstallVersionCode
        ) {
            return true
        }
        if (item.preInstallLastUpdateTime > 0L && info.lastUpdateTime > item.preInstallLastUpdateTime) {
            return true
        }
        if (item.isSelf && !item.release?.tagName.isNullOrBlank()) {
            return VersionComparator.areTagsEqual(info.versionName, item.release?.tagName)
        }
        return false
    }

    private suspend fun markItemFailed(
        repoKey: String,
        errorMessage: String,
        isSignatureConflict: Boolean
    ) {
        stateMutex.withLock {
            updateItemLocked(repoKey) {
                it.copy(
                    status = QueueItemStatus.FAILED,
                    errorMessage = errorMessage,
                    isSignatureConflict = isSignatureConflict,
                    sessionId = -1
                )
            }
        }
    }

    private fun updateDownloadProgress(
        repoKey: String,
        progress: Float,
        downloadedBytes: Long,
        totalBytes: Long
    ) {
        val current = _queueState.value
        val updated = current.items.map {
            if (it.repoKey == repoKey && it.status == QueueItemStatus.DOWNLOADING) {
                it.copy(
                    progress = progress,
                    downloadedBytes = downloadedBytes,
                    totalBytes = totalBytes
                )
            } else it
        }
        _queueState.value = current.copy(items = updated)
    }

    private fun isCancelledOrMissing(repoKey: String): Boolean {
        val item = _queueState.value.items.firstOrNull { it.repoKey == repoKey }
        return item == null || item.status == QueueItemStatus.CANCELLED
    }

    private fun resolveRepoKey(repoKey: String, packageName: String, sessionId: Int): String? {
        val normalized = repoKey.trim().lowercase()
        val items = _queueState.value.items
        if (normalized.isNotEmpty() && items.any { it.repoKey == normalized }) {
            return normalized
        }
        if (sessionId >= 0) {
            items.firstOrNull { it.sessionId == sessionId }?.let { return it.repoKey }
        }
        if (packageName.isNotBlank()) {
            items.firstOrNull { it.packageName.equals(packageName, ignoreCase = true) }?.let { return it.repoKey }
        }
        return synchronized(installGateLock) {
            if (sessionId >= 0 && activeInstallSessionId == sessionId) activeInstallRepoKey else null
        }
    }

    private fun completeActiveInstallGate(repoKey: String) {
        synchronized(installGateLock) {
            if (activeInstallRepoKey == repoKey) {
                activeInstallDeferred?.complete(Unit)
                activeInstallDeferred = null
                activeInstallRepoKey = null
                activeInstallSessionId = -1
            }
        }
    }

    private suspend fun updateItemLocked(
        repoKey: String,
        transform: (UpdateQueueItem) -> UpdateQueueItem
    ) {
        val updated = _queueState.value.items.map { item ->
            if (item.repoKey == repoKey) transform(item) else item
        }
        applyItemsLocked(updated)
    }

    private suspend fun applyItemsLocked(items: List<UpdateQueueItem>) {
        val ordered = UpdateQueueOrdering.normalizeOrder(items)
        val hasWork = ordered.any { it.status.isActiveOrPending }
        val prev = _queueState.value
        _queueState.value = prev.copy(
            items = ordered,
            batchTotal = if (hasWork) maxOf(prev.batchTotal, ordered.count { it.status.isActiveOrPending }) else 0,
            batchCurrentIndex = if (hasWork) prev.batchCurrentIndex else 0
        )
        persistLocked()
    }

    private suspend fun persistLocked() {
        repository.dataStore.saveUpdateQueue(_queueState.value.items)
    }

    private fun downloadKeyFor(item: UpdateQueueItem): String =
        item.packageName.ifBlank { item.repoKey }

    private fun toCatalogApp(item: UpdateQueueItem): CatalogApp {
        if (item.isSelf) {
            return AppCatalog.selfApp.copy(
                githubOwner = item.githubOwner,
                githubRepo = item.githubRepo
            )
        }
        val preset = AppCatalog.colorPresetForName(item.displayName)
        return CatalogApp(
            displayName = item.displayName,
            packageName = item.packageName,
            githubOwner = item.githubOwner,
            githubRepo = item.githubRepo,
            brandColorDark = preset.darkColor,
            brandColorLight = preset.lightColor,
            darkTileTint = preset.darkTileTint,
            isSelf = item.isSelf
        )
    }

    private fun extractReleaseError(status: ReleaseStatus): String? = when (status) {
        is ReleaseStatus.NoInternet -> status.message
        is ReleaseStatus.RateLimit -> status.message
        is ReleaseStatus.NoApkAsset -> status.message
        is ReleaseStatus.NoRelease -> status.message
        is ReleaseStatus.RepoNotFound -> status.message
        is ReleaseStatus.Error -> status.message
        else -> null
    }

    private fun deleteFileSafely(path: String) {
        if (path.isBlank()) return
        try {
            val file = File(path)
            if (file.exists()) file.delete()
        } catch (_: Exception) {
        }
    }
}
