package com.example.viewmodel

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.catalog.AppCatalog
import com.example.catalog.AppIconType
import com.example.catalog.BrandColorPreset
import com.example.catalog.CatalogApp
import com.example.catalog.PackageNameSource
import com.example.data.installed.InstalledDeviceApp
import com.example.data.repository.PStoreRepository
import com.example.installer.QueueEnqueueRequest
import com.example.installer.QueueUiEvent
import com.example.installer.UpdateQueueManager
import com.example.model.AppActionState
import com.example.model.AppInstallStatus
import com.example.model.AppItemUiState
import com.example.model.AutoUpdateMode
import com.example.model.CheckIntervalHours
import com.example.model.GitHubRepoCandidate
import com.example.model.NetworkPreference
import com.example.model.OlderReleasesState
import com.example.model.QueueItemStatus
import com.example.model.RecentUpdateRecord
import com.example.model.ReleaseInfo
import com.example.model.ReleaseStatus
import com.example.model.RepoLookupUiState
import com.example.model.SettingsUiState
import com.example.model.StoreFilter
import com.example.model.ThemeMode
import com.example.model.UpdateQueueSnapshot
import com.example.util.Formatters
import com.example.worker.UpdateCheckWorker
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface UiMessage {
    data class Snackbar(val message: String) : UiMessage
    data class UndoRemoveSnackbar(
        val message: String,
        val actionLabel: String,
        val removedApp: CatalogApp
    ) : UiMessage
    data class UndoHideSnackbar(
        val message: String,
        val actionLabel: String,
        val hiddenRepoKey: String
    ) : UiMessage
}

data class PendingInstallRequest(
    val appId: String,
    val verifiedRelease: ReleaseInfo? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val CATALOG_REFRESH_STALE_MS = 15L * 60L * 1000L
    }

    private val context: Context get() = getApplication()
    private val repository = PStoreRepository(context)
    private val queueManager = UpdateQueueManager.getInstance(context)

    private val _apps = MutableStateFlow<List<AppItemUiState>>(emptyList())
    val apps: StateFlow<List<AppItemUiState>> = _apps.asStateFlow()

    private val _rateLimitNotice = MutableStateFlow<String?>(null)
    val rateLimitNotice: StateFlow<String?> = _rateLimitNotice.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _storeFilter = MutableStateFlow(StoreFilter.ALL)
    val storeFilter: StateFlow<StoreFilter> = _storeFilter.asStateFlow()

    private val _isUpdatingAll = MutableStateFlow(false)
    val isUpdatingAll: StateFlow<Boolean> = _isUpdatingAll.asStateFlow()

    private val _updatingAllCurrentIndex = MutableStateFlow(0)
    val updatingAllCurrentIndex: StateFlow<Int> = _updatingAllCurrentIndex.asStateFlow()

    private val _updatingAllTotal = MutableStateFlow(0)
    val updatingAllTotal: StateFlow<Int> = _updatingAllTotal.asStateFlow()

    private val _showUnknownAppsPermissionDialog = MutableStateFlow(false)
    val showUnknownAppsPermissionDialog: StateFlow<Boolean> = _showUnknownAppsPermissionDialog.asStateFlow()

    private val _installedDeviceApps = MutableStateFlow<List<InstalledDeviceApp>>(emptyList())
    val installedDeviceApps: StateFlow<List<InstalledDeviceApp>> = _installedDeviceApps.asStateFlow()

    private val _isLoadingInstalledApps = MutableStateFlow(false)
    val isLoadingInstalledApps: StateFlow<Boolean> = _isLoadingInstalledApps.asStateFlow()

    private val _repoLookupState = MutableStateFlow<RepoLookupUiState>(RepoLookupUiState.Idle)
    val repoLookupState: StateFlow<RepoLookupUiState> = _repoLookupState.asStateFlow()

    private var activeRepoLookupJob: Job? = null

    private val _cacheSizeFormatted = MutableStateFlow(
        Formatters.formatFileSizeAlwaysMb(queueManager.getCacheSizeBytes())
    )

    private val _uiMessages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 32)
    val uiMessages = _uiMessages.asSharedFlow()

    val recentUpdates: StateFlow<List<RecentUpdateRecord>> = repository.recentUpdates
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val settings: StateFlow<SettingsUiState> = combine(
        combine(
            repository.themeMode,
            repository.autoCheckEnabled,
            repository.checkInterval,
            repository.downloadOver
        ) { theme, autoCheck, interval, downloadOver ->
            Quad(theme, autoCheck, interval, downloadOver)
        },
        combine(
            repository.notificationsEnabled,
            repository.hasGitHubToken,
            repository.lastCheckedAtMillis,
            _cacheSizeFormatted
        ) { notifications, hasToken, lastChecked, cacheStr ->
            Quad(notifications, hasToken, lastChecked, cacheStr)
        },
        repository.hiddenApps
    ) { first, second, hiddenApps ->
        SettingsUiState(
            themeMode = first.a,
            autoCheckEnabled = first.b,
            checkInterval = first.c,
            downloadOver = first.d,
            notificationsEnabled = second.a,
            hasGitHubToken = second.b,
            lastCheckedAtMillis = second.c,
            cacheSizeFormatted = second.d,
            hiddenApps = hiddenApps
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    private var pendingInstallRequests: List<PendingInstallRequest> = emptyList()

    init {
        observeQueueState()
        observeQueueEvents()
        viewModelScope.launch {
            loadLocalState()
            val lastRefresh = repository.dataStore.getLastCatalogRefreshTimeOnce()
            val hasCachedLauncherApps = _apps.value.any { it.catalogApp.showInLauncher }
            val isStale = lastRefresh == 0L || (System.currentTimeMillis() - lastRefresh) > CATALOG_REFRESH_STALE_MS
            if (isStale || !hasCachedLauncherApps) {
                refreshReleases(isInitial = true)
            }
        }
    }

    private fun observeQueueState() {
        viewModelScope.launch {
            queueManager.queueState.collect { snapshot ->
                _isUpdatingAll.value = snapshot.hasWork
                val total = maxOf(snapshot.batchTotal, snapshot.activeOrPendingCount)
                _updatingAllTotal.value = total
                _updatingAllCurrentIndex.value = if (total > 0) {
                    snapshot.batchCurrentIndex.coerceIn(1, total)
                } else {
                    0
                }
                _apps.update { current -> applyQueueSnapshotToApps(current, snapshot) }
            }
        }
    }

    private fun observeQueueEvents() {
        viewModelScope.launch {
            queueManager.events.collect { event ->
                when (event) {
                    is QueueUiEvent.Snackbar -> {
                        _uiMessages.tryEmit(UiMessage.Snackbar(event.message))
                    }
                    is QueueUiEvent.PackageLearned -> {
                        val installedInfo = repository.getInstalledInfoWithTag(event.packageName)
                        _apps.update { list ->
                            list.map { existing ->
                                if (existing.id != event.repoKey) return@map existing
                                existing.copy(
                                    catalogApp = existing.catalogApp.copy(
                                        packageName = event.packageName,
                                        packageNameSource = PackageNameSource.APK
                                    ),
                                    installedVersionName = installedInfo.versionName,
                                    installedVersionCode = installedInfo.versionCode,
                                    installedReleaseTag = installedInfo.installedReleaseTag,
                                    isInstalled = installedInfo.isInstalled,
                                    installStatus = repository.computeInstallStatus(installedInfo, existing.latestRelease)
                                )
                            }
                        }
                    }
                    is QueueUiEvent.ReleaseRefreshed -> {
                        _apps.update { list ->
                            list.map { existing ->
                                if (existing.id != event.repoKey) return@map existing
                                val installedInfo = repository.getInstalledInfoWithTag(existing.packageName)
                                existing.copy(
                                    installedVersionName = installedInfo.versionName,
                                    installedVersionCode = installedInfo.versionCode,
                                    installedReleaseTag = installedInfo.installedReleaseTag,
                                    isInstalled = installedInfo.isInstalled,
                                    installStatus = repository.computeInstallStatus(installedInfo, event.release),
                                    latestRelease = event.release,
                                    releaseStatus = ReleaseStatus.Success(event.release)
                                )
                            }
                        }
                    }
                    is QueueUiEvent.CacheSizeChanged -> {
                        updateCacheSizeState()
                    }
                    is QueueUiEvent.InstalledStatusChanged -> {
                        refreshInstalledStatusNow()
                    }
                }
            }
        }
    }

    private fun applyQueueSnapshotToApps(
        apps: List<AppItemUiState>,
        snapshot: UpdateQueueSnapshot
    ): List<AppItemUiState> {
        if (apps.isEmpty()) return apps
        val byKey = snapshot.items.associateBy { it.repoKey }
        val positions = snapshot.queuePositions
        return apps.map { app ->
            val qItem = byKey[app.id]
            val mappedAction = if (qItem == null) {
                AppActionState.Idle
            } else {
                when (qItem.status) {
                    QueueItemStatus.QUEUED -> AppActionState.Queued(
                        position = positions[qItem.repoKey] ?: 1,
                        targetVersion = qItem.targetVersionDisplay
                    )
                    QueueItemStatus.DOWNLOADING -> AppActionState.Downloading(
                        progress = qItem.progress,
                        downloadedBytes = qItem.downloadedBytes,
                        totalBytes = qItem.totalBytes,
                        targetVersion = qItem.targetVersionDisplay
                    )
                    QueueItemStatus.VERIFYING -> AppActionState.Verifying
                    QueueItemStatus.WAITING_CONFIRMATION -> AppActionState.WaitingForInstallConfirmation(
                        targetVersion = qItem.targetVersionDisplay
                    )
                    QueueItemStatus.INSTALLING -> AppActionState.Installing(
                        targetVersion = qItem.targetVersionDisplay
                    )
                    QueueItemStatus.DONE -> AppActionState.InstalledSuccess(
                        installedVersion = qItem.targetVersionDisplay
                    )
                    QueueItemStatus.FAILED -> {
                        val msg = qItem.errorMessage ?: context.getString(R.string.error_generic_install)
                        if (qItem.isSignatureConflict) {
                            AppActionState.SignatureMismatch(msg)
                        } else {
                            AppActionState.Error(msg)
                        }
                    }
                    QueueItemStatus.CANCELLED -> AppActionState.Cancelled
                }
            }
            if (app.actionState == mappedAction) app else app.copy(actionState = mappedAction)
        }
    }

    private suspend fun loadLocalState() {
        val previousById = _apps.value.associateBy { it.id }
        val catalogApps = repository.getCatalogApps()
        val loaded = catalogApps.map { app ->
            val existing = previousById[app.repoKey]
            val installedInfo = repository.getInstalledInfoWithTag(app.packageName)
            val cachedRelease = repository.getCachedRelease(app) ?: existing?.latestRelease
            val autoUpdateMode = existing?.autoUpdateMode ?: repository.getAutoUpdateMode(app.repoKey)
            val installStatus = repository.computeInstallStatus(installedInfo, cachedRelease)

            AppItemUiState(
                catalogApp = app,
                installedVersionName = installedInfo.versionName,
                installedVersionCode = installedInfo.versionCode,
                installedReleaseTag = installedInfo.installedReleaseTag,
                isInstalled = installedInfo.isInstalled,
                installStatus = installStatus,
                latestRelease = cachedRelease,
                releaseStatus = when {
                    cachedRelease != null -> ReleaseStatus.Success(cachedRelease)
                    existing != null -> existing.releaseStatus
                    else -> ReleaseStatus.Loading
                },
                actionState = existing?.actionState ?: AppActionState.Idle,
                autoUpdateMode = autoUpdateMode,
                olderReleasesState = existing?.olderReleasesState ?: OlderReleasesState.Idle
            )
        }
        _apps.value = applyQueueSnapshotToApps(loaded, queueManager.queueState.value)
    }

    fun refreshInstalledStatus() {
        viewModelScope.launch {
            refreshInstalledStatusNow()
        }
    }

    private suspend fun refreshInstalledStatusNow() {
        val currentList = _apps.value
        val updated = currentList.map { item ->
            val installedInfo = repository.getInstalledInfoWithTag(item.packageName)
            val installStatus = repository.computeInstallStatus(installedInfo, item.latestRelease)
            item.copy(
                installedVersionName = installedInfo.versionName,
                installedVersionCode = installedInfo.versionCode,
                installedReleaseTag = installedInfo.installedReleaseTag,
                isInstalled = installedInfo.isInstalled,
                installStatus = installStatus
            )
        }
        _apps.value = updated
    }

    fun refreshReleases(isInitial: Boolean = false) {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                val previousById = _apps.value.associateBy { it.id }
                val discovery = repository.discoverAppsFromGitHub()

                val updatedItems = discovery.visibleApps.map { app ->
                    val existing = previousById[app.repoKey]
                    val installedInfo = repository.getInstalledInfoWithTag(app.packageName)
                    val release = discovery.releasesByRepoKey[app.repoKey]
                        ?: existing?.latestRelease
                        ?: repository.getCachedRelease(app)
                    val autoUpdateMode = existing?.autoUpdateMode
                        ?: repository.getAutoUpdateMode(app.repoKey)
                    val installStatus = repository.computeInstallStatus(installedInfo, release)
                    val releaseStatus = when {
                        release != null -> ReleaseStatus.Success(release)
                        discovery.releaseErrorsByRepoKey[app.repoKey] != null -> discovery.releaseErrorsByRepoKey.getValue(app.repoKey)
                        discovery.isOffline -> ReleaseStatus.NoInternet(context.getString(R.string.error_no_internet))
                        discovery.rateLimitResetEpochSeconds != null -> ReleaseStatus.RateLimit(
                            message = formatRateLimitMessage(discovery.rateLimitResetEpochSeconds),
                            resetEpochSeconds = discovery.rateLimitResetEpochSeconds
                        )
                        else -> ReleaseStatus.NoRelease(context.getString(R.string.error_no_release))
                    }

                    AppItemUiState(
                        catalogApp = app,
                        installedVersionName = installedInfo.versionName,
                        installedVersionCode = installedInfo.versionCode,
                        installedReleaseTag = installedInfo.installedReleaseTag,
                        isInstalled = installedInfo.isInstalled,
                        installStatus = installStatus,
                        latestRelease = release,
                        releaseStatus = releaseStatus,
                        actionState = existing?.actionState ?: AppActionState.Idle,
                        autoUpdateMode = autoUpdateMode,
                        olderReleasesState = existing?.olderReleasesState ?: OlderReleasesState.Idle
                    )
                }

                _apps.value = applyQueueSnapshotToApps(updatedItems, queueManager.queueState.value)

                if (discovery.rateLimitResetEpochSeconds != null) {
                    val notice = formatRateLimitMessage(discovery.rateLimitResetEpochSeconds)
                    _rateLimitNotice.value = notice
                    if (!isInitial) {
                        _uiMessages.tryEmit(UiMessage.Snackbar(notice))
                    }
                } else if (discovery.anySuccess) {
                    _rateLimitNotice.value = null
                } else if (discovery.isOffline && !isInitial) {
                    _uiMessages.tryEmit(UiMessage.Snackbar(context.getString(R.string.error_no_internet)))
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    private fun formatRateLimitMessage(resetEpochSeconds: Long?): String {
        val resetTime = resetEpochSeconds?.let { Formatters.formatResetTime(it) }.orEmpty()
        return if (resetTime.isNotBlank()) {
            context.getString(R.string.error_rate_limit_reset, resetTime)
        } else {
            context.getString(R.string.error_rate_limit_cached)
        }
    }

    fun refreshSingleApp(appId: String) {
        val target = _apps.value.firstOrNull { it.id == appId || it.packageName == appId } ?: return
        viewModelScope.launch {
            _apps.update { list ->
                list.map {
                    if (it.id == target.id) {
                        it.copy(
                            releaseStatus = ReleaseStatus.Loading,
                            actionState = if (it.actionState is AppActionState.Error || it.actionState is AppActionState.SignatureMismatch) {
                                AppActionState.Idle
                            } else {
                                it.actionState
                            }
                        )
                    } else it
                }
            }

            val status = repository.fetchLatestRelease(target.catalogApp, useETag = true)
            val currentPackageName = _apps.value.firstOrNull { it.id == target.id }?.packageName ?: target.packageName
            val installedInfo = repository.getInstalledInfoWithTag(currentPackageName)

            if (status is ReleaseStatus.Success) {
                repository.setLastCheckTime(System.currentTimeMillis())
                _rateLimitNotice.value = null
            } else if (status is ReleaseStatus.RateLimit) {
                _rateLimitNotice.value = formatRateLimitMessage(status.resetEpochSeconds)
            }

            _apps.update { list ->
                list.map { item ->
                    if (item.id != target.id) return@map item
                    when (status) {
                        is ReleaseStatus.Success -> {
                            item.copy(
                                installedVersionName = installedInfo.versionName,
                                installedVersionCode = installedInfo.versionCode,
                                installedReleaseTag = installedInfo.installedReleaseTag,
                                isInstalled = installedInfo.isInstalled,
                                installStatus = repository.computeInstallStatus(installedInfo, status.release),
                                latestRelease = status.release,
                                releaseStatus = status
                            )
                        }
                        else -> item.copy(
                            installedVersionName = installedInfo.versionName,
                            installedVersionCode = installedInfo.versionCode,
                            installedReleaseTag = installedInfo.installedReleaseTag,
                            isInstalled = installedInfo.isInstalled,
                            releaseStatus = status
                        )
                    }
                }
            }
        }
    }

    fun checkForPStoreUpdate() {
        val selfApp = _apps.value.firstOrNull { it.catalogApp.isSelf }?.catalogApp ?: AppCatalog.selfApp
        viewModelScope.launch {
            val status = repository.fetchLatestRelease(selfApp, useETag = true)
            val installedInfo = repository.getInstalledInfoWithTag(selfApp.packageName)
            when (status) {
                is ReleaseStatus.Success -> {
                    repository.setLastCheckTime(System.currentTimeMillis())
                    _rateLimitNotice.value = null
                    val installStatus = repository.computeInstallStatus(installedInfo, status.release)
                    _apps.update { list ->
                        list.map { item ->
                            if (item.id == selfApp.repoKey) {
                                item.copy(
                                    installedVersionName = installedInfo.versionName,
                                    installedVersionCode = installedInfo.versionCode,
                                    installedReleaseTag = installedInfo.installedReleaseTag,
                                    isInstalled = installedInfo.isInstalled,
                                    installStatus = installStatus,
                                    latestRelease = status.release,
                                    releaseStatus = status
                                )
                            } else item
                        }
                    }
                    val message = if (installStatus == AppInstallStatus.UPDATE_AVAILABLE) {
                        context.getString(R.string.settings_pstore_update_ready, status.release.displayVersion)
                    } else {
                        context.getString(R.string.settings_pstore_up_to_date)
                    }
                    _uiMessages.tryEmit(UiMessage.Snackbar(message))
                }
                is ReleaseStatus.RateLimit -> {
                    val notice = formatRateLimitMessage(status.resetEpochSeconds)
                    _rateLimitNotice.value = notice
                    _uiMessages.tryEmit(UiMessage.Snackbar(notice))
                }
                else -> {
                    extractReleaseErrorMessage(status)?.let { msg ->
                        _uiMessages.tryEmit(UiMessage.Snackbar(msg))
                    }
                }
            }
        }
    }

    fun setStoreFilter(filter: StoreFilter) {
        _storeFilter.value = filter
    }

    /**
     * Adds an app to the single serial [UpdateQueueManager].
     * Never starts downloads or installs directly outside the queue.
     */
    fun onInstallOrUpdateClicked(item: AppItemUiState, specificRelease: ReleaseInfo? = null) {
        if (item.catalogApp.isSelf &&
            item.installStatus == AppInstallStatus.UP_TO_DATE &&
            specificRelease == null &&
            item.actionState !is AppActionState.WaitingForInstallConfirmation
        ) {
            checkForPStoreUpdate()
            return
        }

        val currentState = _apps.value.firstOrNull { it.id == item.id }?.actionState
        if (currentState is AppActionState.WaitingForInstallConfirmation) {
            confirmPendingInstall(item)
            return
        }

        if (!queueManager.canRequestPackageInstalls()) {
            pendingInstallRequests = listOf(PendingInstallRequest(item.id, specificRelease))
            _showUnknownAppsPermissionDialog.value = true
            return
        }

        queueManager.enqueue(
            QueueEnqueueRequest(
                app = item.catalogApp,
                release = specificRelease ?: item.latestRelease,
                isSpecificRelease = specificRelease != null,
                isInstalled = item.isInstalled
            )
        )
    }

    fun confirmPendingInstall(item: AppItemUiState) {
        queueManager.triggerInstallConfirmation(item.id)
    }

    fun confirmPendingInstallByRepoKey(repoKey: String) {
        if (repoKey.isNotBlank()) {
            queueManager.triggerInstallConfirmation(repoKey)
        }
    }

    fun dismissPermissionDialog() {
        _showUnknownAppsPermissionDialog.value = false
        pendingInstallRequests = emptyList()
    }

    fun openUnknownAppsSettings() {
        _showUnknownAppsPermissionDialog.value = false
        val intent = queueManager.createManageUnknownAppSourcesIntent()
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            _uiMessages.tryEmit(UiMessage.Snackbar(context.getString(R.string.error_generic_install)))
        }
    }

    fun resumeAfterPermissionCheck() {
        if (queueManager.canRequestPackageInstalls()) {
            _showUnknownAppsPermissionDialog.value = false
            val pending = pendingInstallRequests
            if (pending.isEmpty()) return
            pendingInstallRequests = emptyList()

            val requests = pending.mapNotNull { req ->
                val item = _apps.value.firstOrNull { it.id == req.appId } ?: return@mapNotNull null
                QueueEnqueueRequest(
                    app = item.catalogApp,
                    release = req.verifiedRelease ?: item.latestRelease,
                    isSpecificRelease = req.verifiedRelease != null,
                    isInstalled = item.isInstalled
                )
            }
            if (requests.isNotEmpty()) {
                queueManager.enqueueAll(requests)
            }
        }
    }

    fun onAppResumed() {
        resumeAfterPermissionCheck()
        queueManager.onAppResumed()
        refreshInstalledStatus()
    }

    fun cancelDownload(item: AppItemUiState) {
        queueManager.cancel(item.id)
    }

    fun updateAllApps() {
        val updatable = _apps.value.filter { it.updateAvailable && it.latestRelease != null }

        if (updatable.isEmpty()) {
            _uiMessages.tryEmit(UiMessage.Snackbar(context.getString(R.string.empty_no_updates_title)))
            return
        }

        if (!queueManager.canRequestPackageInstalls()) {
            pendingInstallRequests = updatable.map { PendingInstallRequest(it.id, null) }
            _showUnknownAppsPermissionDialog.value = true
            return
        }

        queueManager.enqueueAll(
            updatable.map { item ->
                QueueEnqueueRequest(
                    app = item.catalogApp,
                    release = item.latestRelease,
                    isSpecificRelease = false,
                    isInstalled = item.isInstalled
                )
            }
        )
    }

    fun openApp(item: AppItemUiState) {
        if (item.packageName.isBlank()) {
            _uiMessages.tryEmit(UiMessage.Snackbar(context.getString(R.string.error_cannot_open)))
            return
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(item.packageName)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
        } else {
            _uiMessages.tryEmit(UiMessage.Snackbar(context.getString(R.string.error_cannot_open)))
        }
    }

    fun uninstallApp(item: AppItemUiState) {
        if (item.packageName.isBlank()) return
        val intent = queueManager.createUninstallIntent(item.packageName)
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            _uiMessages.tryEmit(UiMessage.Snackbar(context.getString(R.string.error_generic_install)))
        }
    }

    fun openGitHubReleases(item: AppItemUiState) {
        val url = "https://github.com/${item.catalogApp.fullRepoName}/releases"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            _uiMessages.tryEmit(UiMessage.Snackbar(context.getString(R.string.error_cannot_open)))
        }
    }

    fun loadOlderReleases(item: AppItemUiState) {
        updateOlderReleasesState(item.id, OlderReleasesState.Loading)
        viewModelScope.launch {
            val result = repository.fetchAllReleases(item.catalogApp)
            result.fold(
                onSuccess = { releases ->
                    updateOlderReleasesState(item.id, OlderReleasesState.Success(releases))
                },
                onFailure = { error ->
                    updateOlderReleasesState(
                        item.id,
                        OlderReleasesState.Error(error.message ?: context.getString(R.string.error_no_internet))
                    )
                }
            )
        }
    }

    fun copyAppInfo(app: CatalogApp) {
        val text = AppCatalog.formatAppInfo(app)
        copyToClipboard(
            text = text,
            confirmation = context.getString(R.string.copied_single_app, app.displayName)
        )
    }

    fun copyAllAppsInfo() {
        val allApps = _apps.value.map { it.catalogApp }.ifEmpty { listOf(AppCatalog.selfApp) }
        val text = AppCatalog.formatAllAppsInfo(allApps)
        copyToClipboard(
            text = text,
            confirmation = context.getString(R.string.copied_all_apps, allApps.size)
        )
    }

    /**
     * Validates and adds a custom GitHub Releases app to P Store's catalog, auto-detecting its
     * package name when left blank, then immediately checks its latest release.
     * Returns an error message string if validation fails, or null on success.
     */
    fun addApp(
        displayNameInput: String,
        packageNameInput: String,
        repoInput: String,
        colorPreset: BrandColorPreset,
        iconType: AppIconType,
        preFetchedRelease: ReleaseInfo? = null
    ): String? {
        val displayName = displayNameInput.trim()
        if (displayName.isEmpty()) {
            return context.getString(R.string.error_add_app_name_empty)
        }

        val packageName = packageNameInput.trim()
        if (packageName.isNotBlank() && !AppCatalog.isValidPackageName(packageName)) {
            return context.getString(R.string.error_add_app_package_invalid)
        }

        val parsedRepo = AppCatalog.parseGitHubRepo(repoInput)
            ?: return context.getString(R.string.error_add_app_repo_invalid)

        val candidateKey = "${parsedRepo.first}/${parsedRepo.second}".lowercase()
        if (_apps.value.any {
                it.id == candidateKey ||
                    (packageName.isNotBlank() &&
                        it.packageName.isNotBlank() &&
                        it.packageName.equals(packageName, ignoreCase = true))
            }
        ) {
            return context.getString(R.string.error_add_app_duplicate)
        }

        val newApp = CatalogApp(
            displayName = displayName,
            packageName = packageName,
            githubOwner = parsedRepo.first,
            githubRepo = parsedRepo.second,
            brandColorDark = colorPreset.darkColor,
            brandColorLight = colorPreset.lightColor,
            darkTileTint = colorPreset.darkTileTint,
            icon = iconType,
            showInLauncher = true,
            isSelf = false,
            isManual = true,
            packageNameSource = if (packageName.isNotBlank()) PackageNameSource.LEARNED else null
        )

        viewModelScope.launch {
            if (preFetchedRelease != null) {
                repository.cacheRelease(newApp.githubOwner, newApp.githubRepo, preFetchedRelease)
            }

            if (repository.isRepoHidden(candidateKey)) {
                repository.unhideRepo(candidateKey)
                loadLocalState()
                val restored = _apps.value.firstOrNull { it.id == candidateKey }
                if (restored != null) {
                    if (packageName.isNotBlank() && restored.packageName.isBlank()) {
                        repository.learnPackageName(restored.catalogApp, packageName, PackageNameSource.LEARNED)
                        loadLocalState()
                    }
                    _uiMessages.tryEmit(
                        UiMessage.Snackbar(
                            context.getString(R.string.app_unhidden_snackbar, restored.catalogApp.displayName)
                        )
                    )
                    detectPackageNameIfMissing(restored.catalogApp)
                    refreshSingleApp(restored.id)
                } else {
                    repository.addAppToCatalog(newApp)
                    loadLocalState()
                    _uiMessages.tryEmit(
                        UiMessage.Snackbar(context.getString(R.string.app_unhidden_snackbar, newApp.displayName))
                    )
                    detectPackageNameIfMissing(newApp)
                    refreshSingleApp(newApp.repoKey)
                }
                return@launch
            }

            repository.addAppToCatalog(newApp)
            val installedInfo = repository.getInstalledInfoWithTag(newApp.packageName)
            val cachedRelease = preFetchedRelease ?: repository.getCachedRelease(newApp)
            val autoUpdateMode = repository.getAutoUpdateMode(newApp.repoKey)
            val installStatus = repository.computeInstallStatus(installedInfo, cachedRelease)

            val newItem = AppItemUiState(
                catalogApp = newApp,
                installedVersionName = installedInfo.versionName,
                installedVersionCode = installedInfo.versionCode,
                installedReleaseTag = installedInfo.installedReleaseTag,
                isInstalled = installedInfo.isInstalled,
                installStatus = installStatus,
                latestRelease = cachedRelease,
                releaseStatus = if (cachedRelease != null) ReleaseStatus.Success(cachedRelease) else ReleaseStatus.Loading,
                autoUpdateMode = autoUpdateMode
            )

            _apps.update { current ->
                val withoutSelf = current.filterNot { it.catalogApp.isSelf }
                val selfApps = current.filter { it.catalogApp.isSelf }
                withoutSelf + newItem + selfApps
            }

            _uiMessages.tryEmit(
                UiMessage.Snackbar(context.getString(R.string.app_added_snackbar, newApp.displayName))
            )
            detectPackageNameIfMissing(newApp)
            refreshSingleApp(newApp.repoKey)
        }
        return null
    }

    /**
     * Loads user-installed launchable apps on a background thread (kept strictly local on-device).
     */
    fun loadInstalledDeviceApps() {
        viewModelScope.launch {
            _isLoadingInstalledApps.value = true
            try {
                _installedDeviceApps.value = repository.loadInstalledDeviceApps()
            } finally {
                _isLoadingInstalledApps.value = false
            }
        }
    }

    /**
     * Looks up GitHub repo candidates for a single selected installed app (with 24-hour caching).
     */
    fun lookupGitHubReposForInstalledApp(app: InstalledDeviceApp) {
        activeRepoLookupJob?.cancel()
        _repoLookupState.value = RepoLookupUiState.Searching(app)
        activeRepoLookupJob = viewModelScope.launch {
            val outcome = repository.findGitHubReposForInstalledApp(
                packageName = app.packageName,
                appLabel = app.label
            )
            val notice = when {
                outcome.isOffline && outcome.candidates.isEmpty() ->
                    context.getString(R.string.repo_lookup_offline_notice)
                outcome.isRateLimited && outcome.candidates.isEmpty() ->
                    context.getString(R.string.repo_lookup_rate_limit_notice)
                else -> null
            }
            _repoLookupState.value = RepoLookupUiState.Result(
                app = app,
                candidates = outcome.candidates,
                noticeMessage = notice,
                fromCache = outcome.fromCache
            )
        }
    }

    fun dismissRepoLookup() {
        activeRepoLookupJob?.cancel()
        activeRepoLookupJob = null
        _repoLookupState.value = RepoLookupUiState.Idle
    }

    /**
     * Adds an installed app matched to a GitHub repo candidate using the existing [addApp] flow.
     */
    fun addAppFromInstalledCandidate(
        app: InstalledDeviceApp,
        candidate: GitHubRepoCandidate
    ): String? {
        val colorPreset = AppCatalog.colorPresetForName(app.label)
        val err = addApp(
            displayNameInput = app.label,
            packageNameInput = app.packageName,
            repoInput = candidate.fullRepoName,
            colorPreset = colorPreset,
            iconType = AppIconType.INITIALS,
            preFetchedRelease = candidate.latestRelease
        )
        if (err == null) {
            dismissRepoLookup()
        } else {
            _uiMessages.tryEmit(UiMessage.Snackbar(err))
        }
        return err
    }

    /**
     * Runs the automatic package name detection chain (Learned -> PreSeeded -> p-store.json -> Gradle)
     * for apps that do not yet have a package name, updating installed/update status immediately on hit.
     */
    private suspend fun detectPackageNameIfMissing(app: CatalogApp) {
        if (app.packageName.isNotBlank() || app.isSelf) return
        val detected = repository.detectAndCachePackageName(app) ?: return
        val installedInfo = repository.getInstalledInfoWithTag(detected.packageName)
        _apps.update { list ->
            list.map { existing ->
                if (existing.id != app.repoKey) return@map existing
                existing.copy(
                    catalogApp = existing.catalogApp.copy(
                        packageName = detected.packageName,
                        packageNameSource = detected.source
                    ),
                    installedVersionName = installedInfo.versionName,
                    installedVersionCode = installedInfo.versionCode,
                    installedReleaseTag = installedInfo.installedReleaseTag,
                    isInstalled = installedInfo.isInstalled,
                    installStatus = repository.computeInstallStatus(installedInfo, existing.latestRelease)
                )
            }
        }
    }

    /**
     * Allows editing and overriding an app's package name from the detail screen.
     * Saves as Learned and immediately re-evaluates installed / update-available status.
     */
    fun updateAppPackageName(item: AppItemUiState, newPackageNameInput: String): String? {
        if (item.catalogApp.isSelf) return null
        val trimmed = newPackageNameInput.trim()
        if (!AppCatalog.isValidPackageName(trimmed)) {
            return context.getString(R.string.error_add_app_package_invalid)
        }
        viewModelScope.launch {
            repository.learnPackageName(item.catalogApp, trimmed, PackageNameSource.LEARNED)
            val installedInfo = repository.getInstalledInfoWithTag(trimmed)
            _apps.update { list ->
                list.map { existing ->
                    if (existing.id != item.id) return@map existing
                    existing.copy(
                        catalogApp = existing.catalogApp.copy(
                            packageName = trimmed,
                            packageNameSource = PackageNameSource.LEARNED
                        ),
                        installedVersionName = installedInfo.versionName,
                        installedVersionCode = installedInfo.versionCode,
                        installedReleaseTag = installedInfo.installedReleaseTag,
                        isInstalled = installedInfo.isInstalled,
                        installStatus = repository.computeInstallStatus(installedInfo, existing.latestRelease)
                    )
                }
            }
            _uiMessages.tryEmit(
                UiMessage.Snackbar(context.getString(R.string.package_name_updated_snackbar))
            )
        }
        return null
    }

    /**
     * Removes a manually-added app from P Store's custom apps list and refreshes the catalog.
     * Never touches the installed app unless [alsoUninstall] is checked.
     */
    fun removeManualApp(item: AppItemUiState, alsoUninstall: Boolean) {
        val app = item.catalogApp
        if (!app.isManual || app.isSelf) return
        cancelDownload(item)
        viewModelScope.launch {
            repository.removeCustomApp(app.repoKey)
            loadLocalState()
            if (alsoUninstall && item.isInstalled && item.packageName.isNotBlank()) {
                uninstallApp(item)
            }
            _uiMessages.tryEmit(
                UiMessage.UndoRemoveSnackbar(
                    message = context.getString(R.string.app_removed_short_snackbar, app.displayName),
                    actionLabel = context.getString(R.string.action_undo),
                    removedApp = app
                )
            )
        }
    }

    /**
     * Restores a recently removed manual app via addOrUpdateCustomApp and refreshes its state.
     */
    fun undoRemoveManualApp(removedApp: CatalogApp) {
        if (removedApp.isSelf) return
        val restored = removedApp.copy(isManual = true)
        viewModelScope.launch {
            repository.addAppToCatalog(restored)
            loadLocalState()
            refreshSingleApp(restored.repoKey)
        }
    }

    /**
     * Hides a GitHub-discovered app from P Store (never manual apps, never P Store itself).
     * Never uninstalls the app from the phone.
     */
    fun hideApp(item: AppItemUiState) {
        val app = item.catalogApp
        if (app.isManual || app.isSelf) return
        cancelDownload(item)
        viewModelScope.launch {
            repository.hideRepo(app.repoKey)
            loadLocalState()
            _uiMessages.tryEmit(
                UiMessage.UndoHideSnackbar(
                    message = context.getString(R.string.app_hidden_short_snackbar, app.displayName),
                    actionLabel = context.getString(R.string.action_undo),
                    hiddenRepoKey = app.repoKey
                )
            )
        }
    }

    /**
     * Unhides a hidden repo, brings it back immediately, and re-checks its latest release.
     */
    fun unhideApp(repoKey: String, showSnackbar: Boolean = true) {
        val normalized = repoKey.trim().lowercase()
        if (normalized.isEmpty()) return
        viewModelScope.launch {
            repository.unhideRepo(normalized)
            loadLocalState()
            val restored = _apps.value.firstOrNull { it.id == normalized }
            if (restored != null) {
                if (showSnackbar) {
                    _uiMessages.tryEmit(
                        UiMessage.Snackbar(
                            context.getString(R.string.app_unhidden_snackbar, restored.catalogApp.displayName)
                        )
                    )
                }
                refreshSingleApp(restored.id)
            } else {
                if (showSnackbar) {
                    _uiMessages.tryEmit(
                        UiMessage.Snackbar(context.getString(R.string.app_unhidden_snackbar, normalized))
                    )
                }
                refreshReleases()
            }
        }
    }

    /**
     * Unhides all hidden repos, restores them immediately, and re-checks their releases.
     */
    fun unhideAllApps() {
        viewModelScope.launch {
            val previouslyHidden = repository.dataStore.getHiddenReposOnce()
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
            if (previouslyHidden.isEmpty()) return@launch
            repository.unhideAllRepos()
            loadLocalState()
            val currentIds = _apps.value.map { it.id }.toSet()
            var anyMissing = false
            for (key in previouslyHidden) {
                if (key in currentIds) {
                    refreshSingleApp(key)
                } else {
                    anyMissing = true
                }
            }
            if (anyMissing) {
                refreshReleases()
            }
            _uiMessages.tryEmit(
                UiMessage.Snackbar(context.getString(R.string.apps_unhidden_all_snackbar))
            )
        }
    }

    private fun copyToClipboard(text: String, confirmation: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(context.getString(R.string.clipboard_label), text)
        clipboard.setPrimaryClip(clip)
        // Android 13 (API 33)+ shows its own native clipboard toast
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            _uiMessages.tryEmit(UiMessage.Snackbar(confirmation))
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { repository.setThemeMode(mode) }
    }

    fun setAutoCheckEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setAutoCheckEnabled(enabled)
            rescheduleWorker()
        }
    }

    fun setCheckInterval(interval: CheckIntervalHours) {
        viewModelScope.launch {
            repository.setCheckInterval(interval)
            rescheduleWorker()
        }
    }

    fun setDownloadOver(pref: NetworkPreference) {
        viewModelScope.launch {
            repository.setDownloadOver(pref)
            rescheduleWorker()
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setNotificationsEnabled(enabled) }
    }

    fun cyclePerAppAutoUpdate(item: AppItemUiState) {
        val next = when (item.autoUpdateMode) {
            AutoUpdateMode.WIFI_ONLY -> AutoUpdateMode.ALWAYS
            AutoUpdateMode.ALWAYS -> AutoUpdateMode.OFF
            AutoUpdateMode.OFF -> AutoUpdateMode.WIFI_ONLY
        }
        setPerAppAutoUpdate(item.id, next)
    }

    fun setPerAppAutoUpdate(appId: String, mode: AutoUpdateMode) {
        viewModelScope.launch {
            repository.setAutoUpdateMode(appId, mode)
            _apps.update { list ->
                list.map { if (it.id == appId) it.copy(autoUpdateMode = mode) else it }
            }
        }
    }

    fun saveGitHubToken(token: String) {
        viewModelScope.launch {
            val saved = repository.saveGitHubToken(token)
            val msg = if (saved) {
                context.getString(R.string.settings_github_token_saved)
            } else {
                context.getString(R.string.error_generic_install)
            }
            _uiMessages.tryEmit(UiMessage.Snackbar(msg))
        }
    }

    fun clearGitHubToken() {
        viewModelScope.launch {
            repository.clearGitHubToken()
            _uiMessages.tryEmit(UiMessage.Snackbar(context.getString(R.string.settings_github_token_cleared)))
        }
    }

    fun clearDownloadCache() {
        val freed = queueManager.clearDownloadCache()
        updateCacheSizeState()
        val freedStr = Formatters.formatFileSizeAlwaysMb(freed)
        _uiMessages.tryEmit(UiMessage.Snackbar(context.getString(R.string.settings_cache_cleared, freedStr)))
    }

    private suspend fun rescheduleWorker() {
        val enabled = repository.autoCheckEnabled.first()
        val interval = repository.checkInterval.first()
        val network = repository.downloadOver.first()
        if (enabled) {
            UpdateCheckWorker.schedule(
                context = context,
                interval = interval,
                networkPreference = network,
                replaceExisting = true
            )
        } else {
            UpdateCheckWorker.cancel(context)
        }
    }

    private fun extractReleaseErrorMessage(status: ReleaseStatus): String? = when (status) {
        is ReleaseStatus.NoInternet -> status.message
        is ReleaseStatus.RateLimit -> formatRateLimitMessage(status.resetEpochSeconds)
        is ReleaseStatus.NoApkAsset -> status.message
        is ReleaseStatus.NoRelease -> status.message
        is ReleaseStatus.RepoNotFound -> status.message
        is ReleaseStatus.Error -> status.message
        else -> null
    }

    private fun updateOlderReleasesState(appId: String, state: OlderReleasesState) {
        _apps.update { list ->
            list.map { if (it.id == appId) it.copy(olderReleasesState = state) else it }
        }
    }

    private fun updateCacheSizeState() {
        _cacheSizeFormatted.value = Formatters.formatFileSizeAlwaysMb(queueManager.getCacheSizeBytes())
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
}
