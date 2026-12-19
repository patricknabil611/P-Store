package com.example.data.repository

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.pm.PackageInfoCompat
import com.example.catalog.AppCatalog
import com.example.catalog.AppIconType
import com.example.catalog.CatalogApp
import com.example.catalog.PackageNameSource
import com.example.data.api.GitHubApiClient
import com.example.data.api.LatestReleaseFetchResult
import com.example.data.api.ReposFetchResult
import com.example.data.api.model.GitHubRepoDto
import com.example.data.preferences.CachedCatalogAppRecord
import com.example.data.preferences.PStoreDataStore
import com.example.model.AppInstallStatus
import com.example.model.AutoUpdateMode
import com.example.model.CheckIntervalHours
import com.example.model.HiddenAppInfo
import com.example.model.NetworkPreference
import com.example.model.RecentUpdateRecord
import com.example.model.ReleaseInfo
import com.example.model.ReleaseStatus
import com.example.model.ThemeMode
import com.example.util.VersionComparator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

data class InstalledPackageInfo(
    val isInstalled: Boolean,
    val versionName: String?,
    val versionCode: Long?,
    val lastUpdateTime: Long = 0L,
    val installedReleaseTag: String? = null
) {
    val effectiveVersion: String?
        get() = installedReleaseTag?.takeIf { it.isNotBlank() } ?: versionName
}

data class DiscoveryResult(
    val visibleApps: List<CatalogApp>,
    val releasesByRepoKey: Map<String, ReleaseInfo>,
    val newlyDiscoveredApps: List<CatalogApp>,
    val releaseErrorsByRepoKey: Map<String, ReleaseStatus> = emptyMap(),
    val rateLimitResetEpochSeconds: Long? = null,
    val isOffline: Boolean = false,
    val anySuccess: Boolean = false
)

data class DetectedPackageResult(
    val packageName: String,
    val source: PackageNameSource
)

class PStoreRepository(
    private val context: Context,
    private val apiClient: GitHubApiClient = GitHubApiClient(),
    val dataStore: PStoreDataStore = PStoreDataStore(context)
) {

    val themeMode: Flow<ThemeMode> = dataStore.themeMode
    val autoCheckEnabled: Flow<Boolean> = dataStore.autoCheckEnabled
    val checkInterval: Flow<CheckIntervalHours> = dataStore.checkInterval
    val downloadOver: Flow<NetworkPreference> = dataStore.downloadOver
    val notificationsEnabled: Flow<Boolean> = dataStore.notificationsEnabled
    val hasGitHubToken: Flow<Boolean> = dataStore.hasGitHubToken
    val lastCheckedAtMillis: Flow<Long> = dataStore.lastCheckedAtMillis
    val recentUpdates: Flow<List<RecentUpdateRecord>> = dataStore.recentUpdates
    val hiddenRepoKeys: Flow<Set<String>> = dataStore.hiddenRepoKeys
    val hiddenApps: Flow<List<HiddenAppInfo>> = combine(
        dataStore.hiddenRepoKeys,
        dataStore.discoveredCatalog
    ) { hiddenKeys, discoveredRecords ->
        buildHiddenApps(hiddenKeys, discoveredRecords)
    }

    /**
     * Returns the cached catalog combining visible discovered GitHub apps, manually added apps,
     * and P Store itself (isSelf = true), excluding any hidden repos.
     */
    suspend fun getCatalogApps(): List<CatalogApp> {
        val learnedPackages = dataStore.getLearnedPackageNamesOnce()
        val packageSources = dataStore.getPackageSourcesOnce()
        val discoveredRecords = dataStore.getDiscoveredCatalogOnce()
        val customRecords = dataStore.getCustomAppsOnce()
        val hiddenKeys = dataStore.getHiddenReposOnce()
        val selfApp = resolveSelfApp(dataStore.getCachedUserReposOnce())

        return mergeCatalogApps(
            discoveredRecords = discoveredRecords,
            customRecords = customRecords,
            learnedPackages = learnedPackages,
            packageSources = packageSources,
            hiddenRepoKeys = hiddenKeys,
            selfApp = selfApp
        )
    }

    /**
     * Automatically discovers public repos from [AppCatalog.GITHUB_USERNAME] whose latest
     * release contains an `.apk` asset, applies optional `p-store.json` metadata with silent
     * fallbacks, uses ETag / If-None-Match to conserve API quota, and preserves cached data
     * if rate-limited or offline.
     */
    suspend fun discoverAppsFromGitHub(): DiscoveryResult {
        val token = dataStore.getGitHubTokenOnce()
        val learnedPackages = dataStore.getLearnedPackageNamesOnce()
        val packageSources = dataStore.getPackageSourcesOnce()
        val previousDiscovered = dataStore.getDiscoveredCatalogOnce()
        val customRecords = dataStore.getCustomAppsOnce()
        val hiddenKeys = dataStore.getHiddenReposOnce()
            .map { it.trim().lowercase() }
            .toSet()
        val hasCompletedInitialDiscovery = dataStore.hasCompletedInitialDiscoveryOnce()
        val cachedUserRepos = dataStore.getCachedUserReposOnce()
        val cachedReposETag = if (cachedUserRepos.isNotEmpty()) dataStore.getUserReposETagOnce() else null

        val reposResult = apiClient.fetchUserRepos(
            username = AppCatalog.GITHUB_USERNAME,
            token = token,
            cachedPage1ETag = cachedReposETag
        )

        val candidateRepos = when (reposResult) {
            is ReposFetchResult.Success -> {
                dataStore.saveCachedUserRepos(reposResult.repos, reposResult.etag)
                reposResult.repos
            }
            is ReposFetchResult.NotModified -> {
                cachedUserRepos
            }
            is ReposFetchResult.RateLimited -> {
                val selfApp = resolveSelfApp(cachedUserRepos)
                val cachedApps = mergeCatalogApps(previousDiscovered, customRecords, learnedPackages, packageSources, hiddenKeys, selfApp)
                val cachedReleases = loadCachedReleasesFor(cachedApps)
                return DiscoveryResult(
                    visibleApps = cachedApps,
                    releasesByRepoKey = cachedReleases,
                    newlyDiscoveredApps = emptyList(),
                    rateLimitResetEpochSeconds = reposResult.resetEpochSeconds,
                    isOffline = false,
                    anySuccess = false
                )
            }
            is ReposFetchResult.NoInternet -> {
                val selfApp = resolveSelfApp(cachedUserRepos)
                val cachedApps = mergeCatalogApps(previousDiscovered, customRecords, learnedPackages, packageSources, hiddenKeys, selfApp)
                val cachedReleases = loadCachedReleasesFor(cachedApps)
                return DiscoveryResult(
                    visibleApps = cachedApps,
                    releasesByRepoKey = cachedReleases,
                    newlyDiscoveredApps = emptyList(),
                    rateLimitResetEpochSeconds = null,
                    isOffline = true,
                    anySuccess = false
                )
            }
            is ReposFetchResult.Error -> {
                val selfApp = resolveSelfApp(cachedUserRepos)
                val cachedApps = mergeCatalogApps(previousDiscovered, customRecords, learnedPackages, packageSources, hiddenKeys, selfApp)
                val cachedReleases = loadCachedReleasesFor(cachedApps)
                return DiscoveryResult(
                    visibleApps = cachedApps,
                    releasesByRepoKey = cachedReleases,
                    newlyDiscoveredApps = emptyList(),
                    rateLimitResetEpochSeconds = null,
                    isOffline = false,
                    anySuccess = false
                )
            }
        }

        val selfApp = resolveSelfApp(candidateRepos)

        val filteredRepos = candidateRepos.filter { repo ->
            repo.name.isNotBlank() &&
                !repo.fork &&
                !repo.archived &&
                !AppCatalog.isSelfRepoName(repo.name)
        }

        val previousByKey = previousDiscovered.associateBy { it.repoKey }
        val discoveredRecords = mutableListOf<CachedCatalogAppRecord>()
        val releasesByKey = mutableMapOf<String, ReleaseInfo>()
        val releaseErrorsByKey = mutableMapOf<String, ReleaseStatus>()
        val newlyDiscovered = mutableListOf<CatalogApp>()

        val now = System.currentTimeMillis()
        var anySuccess = reposResult is ReposFetchResult.Success || reposResult is ReposFetchResult.NotModified
        var rateLimitReset: Long? = null
        var hitRateLimit = false
        var sawOffline = false

        for (repo in filteredRepos) {
            val owner = repo.owner?.login?.takeIf { it.isNotBlank() } ?: AppCatalog.GITHUB_USERNAME
            val repoName = repo.name.trim()
            val repoKey = "$owner/$repoName".lowercase()
            val previousRecord = previousByKey[repoKey]

            // Skip update checks for hidden repos while preserving their cached metadata for Settings -> Hidden apps
            if (repoKey in hiddenKeys) {
                if (previousRecord != null) {
                    discoveredRecords.add(previousRecord)
                }
                continue
            }

            val cachedRelease = dataStore.getCachedReleaseOnce(owner, repoName)

            if (hitRateLimit) {
                if (previousRecord != null) {
                    discoveredRecords.add(previousRecord)
                    if (cachedRelease != null) {
                        releasesByKey[repoKey] = cachedRelease
                    }
                }
                continue
            }

            val cachedETag = if (cachedRelease != null) {
                dataStore.getReleaseETagOnce(owner, repoName)
            } else {
                null
            }

            val releaseResult = apiClient.fetchLatestReleaseWithETag(
                owner = owner,
                repo = repoName,
                token = token,
                cachedETag = cachedETag,
                allowPrereleaseFallback = false
            )

            when (releaseResult) {
                is LatestReleaseFetchResult.Success -> {
                    anySuccess = true
                    dataStore.saveCachedRelease(owner, repoName, releaseResult.release, releaseResult.etag)
                    releasesByKey[repoKey] = releaseResult.release

                    val built = buildDiscoveredRecord(
                        owner = owner,
                        repoName = repoName,
                        defaultBranch = repo.defaultBranch ?: "main",
                        repoDescription = repo.description,
                        previousRecord = previousRecord,
                        learnedPackages = learnedPackages,
                        packageSources = packageSources,
                        token = token,
                        hasCompletedInitialDiscovery = hasCompletedInitialDiscovery,
                        nowMillis = now
                    )
                    discoveredRecords.add(built.first)
                    if (built.second) {
                        newlyDiscovered.add(built.first.toCatalogApp())
                    }
                }

                is LatestReleaseFetchResult.NotModified -> {
                    anySuccess = true
                    if (cachedRelease != null) {
                        releasesByKey[repoKey] = cachedRelease
                        val built = buildDiscoveredRecord(
                            owner = owner,
                            repoName = repoName,
                            defaultBranch = repo.defaultBranch ?: "main",
                            repoDescription = repo.description,
                            previousRecord = previousRecord,
                            learnedPackages = learnedPackages,
                            packageSources = packageSources,
                            token = token,
                            hasCompletedInitialDiscovery = hasCompletedInitialDiscovery,
                            nowMillis = now
                        )
                        discoveredRecords.add(built.first)
                        if (built.second) {
                            newlyDiscovered.add(built.first.toCatalogApp())
                        }
                    } else if (previousRecord != null) {
                        discoveredRecords.add(previousRecord)
                    }
                }

                is LatestReleaseFetchResult.RateLimited -> {
                    hitRateLimit = true
                    rateLimitReset = releaseResult.resetEpochSeconds ?: rateLimitReset
                    if (previousRecord != null) {
                        discoveredRecords.add(previousRecord)
                        if (cachedRelease != null) {
                            releasesByKey[repoKey] = cachedRelease
                        }
                    }
                }

                is LatestReleaseFetchResult.NoInternet -> {
                    sawOffline = true
                    if (previousRecord != null) {
                        discoveredRecords.add(previousRecord)
                        if (cachedRelease != null) {
                            releasesByKey[repoKey] = cachedRelease
                        }
                    }
                }

                is LatestReleaseFetchResult.NoRelease,
                is LatestReleaseFetchResult.NoApkAsset,
                is LatestReleaseFetchResult.RepoNotFound -> {
                    // Repo does not have a latest release with an APK asset; skip it.
                }

                is LatestReleaseFetchResult.Error -> {
                    if (previousRecord != null) {
                        discoveredRecords.add(previousRecord)
                        if (cachedRelease != null) {
                            releasesByKey[repoKey] = cachedRelease
                        }
                    }
                }
            }
        }

        // Persist updated discovered catalog (never wipe existing cache on pure network/rate-limit failure)
        val finalDiscovered = if (discoveredRecords.isEmpty() && (hitRateLimit || sawOffline) && previousDiscovered.isNotEmpty()) {
            previousDiscovered
        } else {
            discoveredRecords
        }
        dataStore.saveDiscoveredCatalog(finalDiscovered)

        if (!hasCompletedInitialDiscovery && anySuccess && !hitRateLimit && !sawOffline) {
            dataStore.markInitialDiscoveryCompleted()
        }

        // Refresh custom apps (if any aren't already in discovered) and P Store self-update
        val discoveredKeys = finalDiscovered.map { it.repoKey }.toSet()
        val extraAppsToCheck = customRecords
            .filter { it.repoKey !in discoveredKeys && it.repoKey !in hiddenKeys }
            .map { applyLearnedPackage(it, learnedPackages, packageSources).toCatalogApp(isManual = true) } + selfApp

        for (extraApp in extraAppsToCheck) {
            // Auto-detect packageName for manual apps that don't have one yet (never re-fetches once known)
            if (extraApp.isManual && extraApp.packageName.isBlank() && !sawOffline) {
                detectAndCachePackageName(extraApp)
            }

            val storageOwner = extraApp.githubOwner
            val storageRepo = extraApp.githubRepo
            val storageKey = extraApp.repoKey

            val cachedRel = dataStore.getCachedReleaseOnce(storageOwner, storageRepo)
            if (hitRateLimit) {
                if (cachedRel != null) {
                    releasesByKey[storageKey] = cachedRel
                }
                continue
            }

            val cachedETag = if (cachedRel != null) {
                dataStore.getReleaseETagOnce(storageOwner, storageRepo)
            } else {
                null
            }

            val relRes = apiClient.fetchLatestReleaseWithETag(
                owner = extraApp.githubOwner,
                repo = extraApp.githubRepo,
                token = token,
                cachedETag = cachedETag,
                allowPrereleaseFallback = extraApp.isSelf
            )
            when (relRes) {
                is LatestReleaseFetchResult.Success -> {
                    anySuccess = true
                    dataStore.saveCachedRelease(storageOwner, storageRepo, relRes.release, relRes.etag)
                    releasesByKey[storageKey] = relRes.release
                }
                is LatestReleaseFetchResult.NotModified -> {
                    anySuccess = true
                    if (cachedRel != null) {
                        releasesByKey[storageKey] = cachedRel
                    }
                }
                is LatestReleaseFetchResult.RateLimited -> {
                    hitRateLimit = true
                    rateLimitReset = relRes.resetEpochSeconds ?: rateLimitReset
                    if (cachedRel != null) {
                        releasesByKey[storageKey] = cachedRel
                    }
                }
                is LatestReleaseFetchResult.NoRelease -> {
                    if (cachedRel != null) releasesByKey[storageKey] = cachedRel
                    else releaseErrorsByKey[storageKey] = ReleaseStatus.NoRelease(relRes.message)
                }
                is LatestReleaseFetchResult.NoApkAsset -> {
                    if (cachedRel != null) releasesByKey[storageKey] = cachedRel
                    else releaseErrorsByKey[storageKey] = ReleaseStatus.NoApkAsset(relRes.message)
                }
                is LatestReleaseFetchResult.RepoNotFound -> {
                    if (cachedRel != null) releasesByKey[storageKey] = cachedRel
                    else releaseErrorsByKey[storageKey] = ReleaseStatus.RepoNotFound(relRes.message)
                }
                is LatestReleaseFetchResult.NoInternet -> {
                    sawOffline = true
                    if (cachedRel != null) releasesByKey[storageKey] = cachedRel
                    else releaseErrorsByKey[storageKey] = ReleaseStatus.NoInternet(relRes.message)
                }
                is LatestReleaseFetchResult.Error -> {
                    if (cachedRel != null) releasesByKey[storageKey] = cachedRel
                    else releaseErrorsByKey[storageKey] = ReleaseStatus.Error(relRes.message)
                }
            }
        }

        if (anySuccess) {
            dataStore.setLastCatalogRefreshTime(now)
            dataStore.setLastCheckTime(now)
        }

        val latestLearnedPackages = dataStore.getLearnedPackageNamesOnce()
        val latestPackageSources = dataStore.getPackageSourcesOnce()
        val latestCustomRecords = dataStore.getCustomAppsOnce()
        val visibleApps = mergeCatalogApps(
            discoveredRecords = finalDiscovered,
            customRecords = latestCustomRecords,
            learnedPackages = latestLearnedPackages,
            packageSources = latestPackageSources,
            hiddenRepoKeys = hiddenKeys,
            selfApp = selfApp
        )
        return DiscoveryResult(
            visibleApps = visibleApps,
            releasesByRepoKey = releasesByKey,
            newlyDiscoveredApps = newlyDiscovered,
            releaseErrorsByRepoKey = releaseErrorsByKey,
            rateLimitResetEpochSeconds = rateLimitReset,
            isOffline = sawOffline && !anySuccess,
            anySuccess = anySuccess
        )
    }

    /**
     * Builds a [CachedCatalogAppRecord] by checking optional `p-store.json` and falling back silently.
     * Returns a pair of (record, isNewlyDiscoveredAfterInitialRun).
     */
    private suspend fun buildDiscoveredRecord(
        owner: String,
        repoName: String,
        defaultBranch: String,
        repoDescription: String?,
        previousRecord: CachedCatalogAppRecord?,
        learnedPackages: Map<String, String>,
        packageSources: Map<String, PackageNameSource>,
        token: String?,
        hasCompletedInitialDiscovery: Boolean,
        nowMillis: Long
    ): Pair<CachedCatalogAppRecord, Boolean> {
        val repoKey = "$owner/$repoName".lowercase()
        val manifest = apiClient.fetchPStoreManifest(owner, repoName, defaultBranch, token)

        val displayName = manifest?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: AppCatalog.formatRepoDisplayName(repoName)

        val description = manifest?.description?.trim()?.takeIf { it.isNotEmpty() }
            ?: repoDescription?.trim().orEmpty()

        // Resolution order: 1. Learned -> 2. PreSeeded -> 3. p-store.json -> (cached record) -> 4. Gradle
        val learnedPkg = learnedPackages[repoKey]?.trim()?.takeIf { AppCatalog.isValidPackageName(it) }
        val preSeededPkg = AppCatalog.preSeededPackageForRepo(repoName)?.takeIf { AppCatalog.isValidPackageName(it) }
        val manifestPkg = manifest?.packageName?.trim()?.takeIf { AppCatalog.isValidPackageName(it) }
        val previousPkg = previousRecord?.packageName?.trim()?.takeIf { AppCatalog.isValidPackageName(it) }

        val (resolvedPackageName, resolvedSource) = when {
            learnedPkg != null -> {
                val src = packageSources[repoKey]
                    ?: PackageNameSource.fromNameOrNull(previousRecord?.packageNameSource)
                    ?: PackageNameSource.LEARNED
                learnedPkg to src
            }
            preSeededPkg != null -> {
                dataStore.saveLearnedPackageName(repoKey, preSeededPkg, PackageNameSource.LEARNED)
                preSeededPkg to PackageNameSource.LEARNED
            }
            manifestPkg != null -> {
                dataStore.saveLearnedPackageName(repoKey, manifestPkg, PackageNameSource.P_STORE_JSON)
                manifestPkg to PackageNameSource.P_STORE_JSON
            }
            previousPkg != null -> {
                val src = PackageNameSource.fromNameOrNull(previousRecord?.packageNameSource)
                    ?: PackageNameSource.LEARNED
                dataStore.saveLearnedPackageName(repoKey, previousPkg, src)
                previousPkg to src
            }
            else -> {
                val gradlePkg = apiClient.detectApplicationIdFromGradle(owner, repoName, defaultBranch, token)
                if (gradlePkg != null) {
                    dataStore.saveLearnedPackageName(repoKey, gradlePkg, PackageNameSource.GRADLE)
                    gradlePkg to PackageNameSource.GRADLE
                } else {
                    "" to null
                }
            }
        }

        val resolvedIconUrl = resolveManifestIconUrl(owner, repoName, defaultBranch, manifest?.icon)
        val colorPreset = AppCatalog.parseHexAccentColor(manifest?.accentColor)
            ?: AppCatalog.colorPresetForName(displayName)

        val isNewAfterInitial = previousRecord == null && hasCompletedInitialDiscovery
        val firstDiscoveredAt = when {
            previousRecord != null -> previousRecord.firstDiscoveredAtMillis
            hasCompletedInitialDiscovery -> nowMillis
            else -> 0L
        }

        val record = CachedCatalogAppRecord(
            displayName = displayName,
            packageName = resolvedPackageName,
            githubOwner = owner,
            githubRepo = repoName,
            brandColorDark = colorPreset.darkColor,
            brandColorLight = colorPreset.lightColor,
            darkTileTint = colorPreset.darkTileTint,
            iconName = AppIconType.INITIALS.name,
            description = description,
            iconUrl = resolvedIconUrl,
            firstDiscoveredAtMillis = firstDiscoveredAt,
            packageNameSource = resolvedSource?.name
        )
        return record to isNewAfterInitial
    }

    private fun resolveManifestIconUrl(
        owner: String,
        repoName: String,
        defaultBranch: String,
        iconField: String?
    ): String? {
        val trimmed = iconField?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return trimmed
        }
        val branch = defaultBranch.ifBlank { "main" }
        val cleanPath = trimmed.trimStart('/')
        return "https://raw.githubusercontent.com/$owner/$repoName/$branch/$cleanPath"
    }

    private fun resolveSelfApp(cachedRepos: List<GitHubRepoDto>): CatalogApp {
        val matched = cachedRepos.firstOrNull { repo ->
            repo.name.isNotBlank() &&
                !repo.fork &&
                !repo.archived &&
                AppCatalog.isSelfRepoName(repo.name)
        }
        return if (matched != null) {
            AppCatalog.selfApp.copy(
                githubOwner = matched.owner?.login?.takeIf { it.isNotBlank() } ?: AppCatalog.selfApp.githubOwner,
                githubRepo = matched.name.trim(),
                description = matched.description?.trim().orEmpty().ifBlank { AppCatalog.selfApp.description }
            )
        } else {
            AppCatalog.selfApp
        }
    }

    companion object {
        fun mergeCatalogApps(
            discoveredRecords: List<CachedCatalogAppRecord>,
            customRecords: List<CachedCatalogAppRecord>,
            learnedPackages: Map<String, String>,
            packageSources: Map<String, PackageNameSource> = emptyMap(),
            hiddenRepoKeys: Set<String> = emptySet(),
            selfApp: CatalogApp = AppCatalog.selfApp
        ): List<CatalogApp> {
            val normalizedHidden = hiddenRepoKeys.map { it.trim().lowercase() }.toSet()
            val discoveredByKey = discoveredRecords.associateBy { it.repoKey }

            val visibleDiscovered = discoveredRecords
                .filterNot {
                    it.repoKey == selfApp.repoKey ||
                        AppCatalog.isSelfRepoName(it.githubRepo) ||
                        it.repoKey in normalizedHidden
                }
                .map { record -> applyLearnedPackage(record, learnedPackages, packageSources).toCatalogApp(isManual = false) }
                .sortedBy { it.displayName.lowercase() }

            val visibleCustom = customRecords
                .filterNot {
                    it.repoKey == selfApp.repoKey ||
                        AppCatalog.isSelfRepoName(it.githubRepo) ||
                        it.repoKey in discoveredByKey ||
                        it.repoKey in normalizedHidden
                }
                .map { record -> applyLearnedPackage(record, learnedPackages, packageSources).toCatalogApp(isManual = true) }
                .sortedBy { it.displayName.lowercase() }

            return visibleDiscovered + visibleCustom + selfApp
        }

        fun buildHiddenApps(
            hiddenKeys: Set<String>,
            discoveredRecords: List<CachedCatalogAppRecord>
        ): List<HiddenAppInfo> {
            val discoveredByKey = discoveredRecords.associateBy { it.repoKey }
            return hiddenKeys
                .map { it.trim().lowercase() }
                .filter { key ->
                    val repoPart = key.substringAfter('/', key)
                    key.isNotEmpty() &&
                        key != AppCatalog.selfApp.repoKey &&
                        !AppCatalog.isSelfRepoName(repoPart)
                }
                .distinct()
                .map { key ->
                    val record = discoveredByKey[key]
                    if (record != null) {
                        val app = record.toCatalogApp(isManual = false)
                        HiddenAppInfo(
                            repoKey = key,
                            displayName = app.displayName,
                            fullRepoName = app.fullRepoName,
                            catalogApp = app
                        )
                    } else {
                        HiddenAppInfo(
                            repoKey = key,
                            displayName = key,
                            fullRepoName = key,
                            catalogApp = null
                        )
                    }
                }
                .sortedBy { it.displayName.lowercase() }
        }

        private fun applyLearnedPackage(
            record: CachedCatalogAppRecord,
            learnedPackages: Map<String, String>,
            packageSources: Map<String, PackageNameSource> = emptyMap()
        ): CachedCatalogAppRecord {
            val learned = learnedPackages[record.repoKey]?.trim()?.takeIf { it.isNotBlank() }
            if (learned != null) {
                val src = packageSources[record.repoKey]
                    ?: PackageNameSource.fromNameOrNull(record.packageNameSource)
                    ?: PackageNameSource.LEARNED
                return record.copy(packageName = learned, packageNameSource = src.name)
            }
            if (record.packageName.isNotBlank()) {
                val src = packageSources[record.repoKey]
                    ?: PackageNameSource.fromNameOrNull(record.packageNameSource)
                    ?: PackageNameSource.LEARNED
                return record.copy(packageNameSource = src.name)
            }
            val preSeeded = AppCatalog.preSeededPackageForRepo(record.githubRepo)
            return if (!preSeeded.isNullOrBlank()) {
                record.copy(packageName = preSeeded, packageNameSource = PackageNameSource.LEARNED.name)
            } else {
                record
            }
        }
    }

    private suspend fun loadCachedReleasesFor(apps: List<CatalogApp>): Map<String, ReleaseInfo> {
        val map = mutableMapOf<String, ReleaseInfo>()
        for (app in apps) {
            val cached = dataStore.getCachedReleaseOnce(app.githubOwner, app.githubRepo)
            if (cached != null) {
                map[app.repoKey] = cached
            }
        }
        return map
    }

    /**
     * Resolves an app's packageName in order:
     * 1. Learned package (already saved)
     * 2. AppCatalog.preSeededPackageNames
     * 3. p-store.json in repo root
     * 4. Gradle file applicationId on default branch (app/build.gradle.kts, app/build.gradle,
     *    android/app/build.gradle.kts, android/app/build.gradle)
     * Stops at the first hit, caches via [learnPackageName], and never fetches Gradle files
     * if the app already has a package name.
     */
    suspend fun detectAndCachePackageName(
        app: CatalogApp,
        defaultBranchHint: String? = null
    ): DetectedPackageResult? {
        if (app.isSelf) {
            return DetectedPackageResult(AppCatalog.SELF_PACKAGE_NAME, PackageNameSource.LEARNED)
        }
        if (app.packageName.isNotBlank() && AppCatalog.isValidPackageName(app.packageName)) {
            return DetectedPackageResult(
                packageName = app.packageName,
                source = app.packageNameSource ?: PackageNameSource.LEARNED
            )
        }

        // 1. Learned package (already saved)
        val learnedPackages = dataStore.getLearnedPackageNamesOnce()
        val packageSources = dataStore.getPackageSourcesOnce()
        val learned = learnedPackages[app.repoKey]?.trim()?.takeIf { AppCatalog.isValidPackageName(it) }
        if (learned != null) {
            val src = packageSources[app.repoKey] ?: PackageNameSource.LEARNED
            learnPackageName(app, learned, src)
            return DetectedPackageResult(learned, src)
        }

        // 2. AppCatalog.preSeededPackageNames
        val preSeeded = AppCatalog.preSeededPackageForRepo(app.githubRepo)
            ?.takeIf { AppCatalog.isValidPackageName(it) }
        if (preSeeded != null) {
            learnPackageName(app, preSeeded, PackageNameSource.LEARNED)
            return DetectedPackageResult(preSeeded, PackageNameSource.LEARNED)
        }

        val token = dataStore.getGitHubTokenOnce()
        val knownBranch = defaultBranchHint?.trim()?.takeIf { it.isNotEmpty() }
            ?: dataStore.getCachedUserReposOnce()
                .firstOrNull { repo ->
                    val repoOwner = repo.owner?.login?.takeIf { it.isNotBlank() } ?: AppCatalog.GITHUB_USERNAME
                    "$repoOwner/${repo.name}".equals(app.repoKey, ignoreCase = true)
                }
                ?.defaultBranch?.trim()?.takeIf { it.isNotEmpty() }
            ?: apiClient.fetchRepoDefaultBranch(app.githubOwner, app.githubRepo, token)

        val branchesToTry = if (!knownBranch.isNullOrBlank()) {
            listOf(knownBranch)
        } else {
            listOf("main", "master")
        }

        // 3. p-store.json in repo root
        for (branch in branchesToTry) {
            val manifest = apiClient.fetchPStoreManifest(app.githubOwner, app.githubRepo, branch, token)
            val manifestPkg = manifest?.packageName?.trim()?.takeIf { AppCatalog.isValidPackageName(it) }
            if (manifestPkg != null) {
                learnPackageName(app, manifestPkg, PackageNameSource.P_STORE_JSON)
                return DetectedPackageResult(manifestPkg, PackageNameSource.P_STORE_JSON)
            }
        }

        // 4. Gradle file applicationId on default branch
        for (branch in branchesToTry) {
            val gradlePkg = apiClient.detectApplicationIdFromGradle(app.githubOwner, app.githubRepo, branch, token)
            if (gradlePkg != null) {
                learnPackageName(app, gradlePkg, PackageNameSource.GRADLE)
                return DetectedPackageResult(gradlePkg, PackageNameSource.GRADLE)
            }
        }

        return null
    }

    /**
     * Permanently records the Android packageName (and its detection source) for a repo.
     */
    suspend fun learnPackageName(
        app: CatalogApp,
        learnedPackageName: String,
        source: PackageNameSource = PackageNameSource.LEARNED
    ) {
        val pkg = learnedPackageName.trim()
        if (pkg.isBlank()) return
        dataStore.saveLearnedPackageName(app.repoKey, pkg, source)

        val discovered = dataStore.getDiscoveredCatalogOnce()
        if (discovered.any { it.repoKey == app.repoKey }) {
            val updated = discovered.map { rec ->
                if (rec.repoKey == app.repoKey) {
                    rec.copy(packageName = pkg, packageNameSource = source.name)
                } else rec
            }
            dataStore.saveDiscoveredCatalog(updated)
        }

        val custom = dataStore.getCustomAppsOnce()
        val matchingCustom = custom.firstOrNull { it.repoKey == app.repoKey }
        if (matchingCustom != null && (matchingCustom.packageName != pkg || matchingCustom.packageNameSource != source.name)) {
            dataStore.addOrUpdateCustomApp(matchingCustom.copy(packageName = pkg, packageNameSource = source.name))
        }
    }

    suspend fun addAppToCatalog(app: CatalogApp) {
        if (app.packageName.isNotBlank()) {
            dataStore.saveLearnedPackageName(
                repoKey = app.repoKey,
                packageName = app.packageName,
                source = app.packageNameSource ?: PackageNameSource.LEARNED
            )
        }
        dataStore.addOrUpdateCustomApp(CachedCatalogAppRecord.fromCatalogApp(app))
    }

    suspend fun removeCustomApp(repoKey: String) {
        val normalized = repoKey.trim().lowercase()
        val repoPart = normalized.substringAfter('/', normalized)
        if (normalized.isEmpty() || normalized == AppCatalog.selfApp.repoKey || AppCatalog.isSelfRepoName(repoPart)) {
            return
        }
        dataStore.removeCustomApp(normalized)
    }

    suspend fun hideRepo(repoKey: String) {
        val normalized = repoKey.trim().lowercase()
        val repoPart = normalized.substringAfter('/', normalized)
        if (normalized.isEmpty() || normalized == AppCatalog.selfApp.repoKey || AppCatalog.isSelfRepoName(repoPart)) {
            return
        }
        dataStore.hideRepo(normalized)
    }

    suspend fun unhideRepo(repoKey: String) {
        val normalized = repoKey.trim().lowercase()
        if (normalized.isEmpty()) return
        dataStore.unhideRepo(normalized)
    }

    suspend fun unhideAllRepos() {
        dataStore.unhideAllRepos()
    }

    suspend fun isRepoHidden(repoKey: String): Boolean {
        val normalized = repoKey.trim().lowercase()
        if (normalized.isEmpty()) return false
        return dataStore.getHiddenReposOnce().any { it.trim().lowercase() == normalized }
    }

    fun getInstalledInfo(packageName: String): InstalledPackageInfo {
        if (packageName.isBlank()) {
            return InstalledPackageInfo(
                isInstalled = false,
                versionName = null,
                versionCode = null,
                lastUpdateTime = 0L
            )
        }
        return try {
            val info = context.packageManager.getPackageInfo(packageName, 0)
            InstalledPackageInfo(
                isInstalled = true,
                versionName = info.versionName,
                versionCode = PackageInfoCompat.getLongVersionCode(info),
                lastUpdateTime = info.lastUpdateTime
            )
        } catch (_: PackageManager.NameNotFoundException) {
            InstalledPackageInfo(
                isInstalled = false,
                versionName = null,
                versionCode = null,
                lastUpdateTime = 0L
            )
        } catch (_: Exception) {
            InstalledPackageInfo(
                isInstalled = false,
                versionName = null,
                versionCode = null,
                lastUpdateTime = 0L
            )
        }
    }

    /**
     * Reads installed package info and resolves the last GitHub release tag installed via P Store.
     * Clears stored tag if the app was uninstalled or externally replaced outside P Store.
     */
    suspend fun getInstalledInfoWithTag(packageName: String): InstalledPackageInfo {
        val raw = getInstalledInfo(packageName)
        if (packageName.isBlank()) return raw
        if (!raw.isInstalled) {
            if (dataStore.getInstalledTagOnce(packageName) != null) {
                dataStore.clearInstalledTag(packageName)
            }
            return raw
        }

        val saved = dataStore.getInstalledTagOnce(packageName) ?: return raw
        val timestampMatches = saved.packageLastUpdateTime == 0L ||
            saved.packageLastUpdateTime == raw.lastUpdateTime
        return if (timestampMatches) {
            raw.copy(installedReleaseTag = saved.tagName)
        } else {
            dataStore.clearInstalledTag(packageName)
            raw
        }
    }

    suspend fun saveInstalledTag(packageName: String, tagName: String) {
        if (packageName.isBlank()) return
        val raw = getInstalledInfo(packageName)
        if (!raw.isInstalled) return
        dataStore.saveInstalledTag(
            packageName = packageName,
            tagName = tagName,
            packageLastUpdateTime = raw.lastUpdateTime
        )
    }

    fun computeInstallStatus(
        installedInfo: InstalledPackageInfo,
        release: ReleaseInfo?
    ): AppInstallStatus {
        if (!installedInfo.isInstalled) return AppInstallStatus.NOT_INSTALLED
        if (release == null) return AppInstallStatus.UP_TO_DATE
        val effectiveInstalled = installedInfo.effectiveVersion
        if (effectiveInstalled.isNullOrBlank()) return AppInstallStatus.UP_TO_DATE

        val hasUpdate = VersionComparator.isTagUpdateAvailable(
            installedVersion = effectiveInstalled,
            githubTagName = release.tagName
        )
        return if (hasUpdate) AppInstallStatus.UPDATE_AVAILABLE else AppInstallStatus.UP_TO_DATE
    }

    fun isOnUnmeteredWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    suspend fun getCachedRelease(app: CatalogApp): ReleaseInfo? =
        dataStore.getCachedReleaseOnce(app.githubOwner, app.githubRepo)

    /**
     * Fetches the latest release for a single app using ETag validation when [useETag] is true.
     * Falls back to cached release transparently on HTTP 304 Not Modified.
     */
    suspend fun fetchLatestRelease(app: CatalogApp, useETag: Boolean = true): ReleaseStatus {
        val token = dataStore.getGitHubTokenOnce()
        val cached = dataStore.getCachedReleaseOnce(app.githubOwner, app.githubRepo)
        val cachedETag = if (useETag && cached != null) {
            dataStore.getReleaseETagOnce(app.githubOwner, app.githubRepo)
        } else {
            null
        }

        val result = apiClient.fetchLatestReleaseWithETag(
            owner = app.githubOwner,
            repo = app.githubRepo,
            token = token,
            cachedETag = cachedETag,
            allowPrereleaseFallback = true
        )

        return when (result) {
            is LatestReleaseFetchResult.Success -> {
                dataStore.saveCachedRelease(app.githubOwner, app.githubRepo, result.release, result.etag)
                ReleaseStatus.Success(result.release)
            }
            is LatestReleaseFetchResult.NotModified -> {
                if (cached != null) {
                    ReleaseStatus.Success(cached)
                } else {
                    apiClient.getLatestRelease(app.githubOwner, app.githubRepo, token)
                }
            }
            is LatestReleaseFetchResult.NoRelease -> ReleaseStatus.NoRelease(result.message)
            is LatestReleaseFetchResult.NoApkAsset -> ReleaseStatus.NoApkAsset(result.message)
            is LatestReleaseFetchResult.RepoNotFound -> ReleaseStatus.RepoNotFound(result.message)
            is LatestReleaseFetchResult.RateLimited -> ReleaseStatus.RateLimit(result.message, result.resetEpochSeconds)
            is LatestReleaseFetchResult.NoInternet -> ReleaseStatus.NoInternet(result.message)
            is LatestReleaseFetchResult.Error -> ReleaseStatus.Error(result.message)
        }
    }

    suspend fun fetchAllReleases(app: CatalogApp): Result<List<ReleaseInfo>> {
        val token = dataStore.getGitHubTokenOnce()
        return apiClient.getAllReleases(app.githubOwner, app.githubRepo, token)
    }

    suspend fun recordSuccessfulUpdate(app: CatalogApp, version: String) {
        dataStore.recordRecentUpdate(
            RecentUpdateRecord(
                packageName = app.packageName,
                displayName = app.displayName,
                version = VersionComparator.cleanVersion(version),
                updatedAtMillis = System.currentTimeMillis(),
                repoKey = app.repoKey
            )
        )
    }

    suspend fun getAutoUpdateMode(identifier: String): AutoUpdateMode =
        dataStore.getAutoUpdateModeOnce(identifier)

    suspend fun setAutoUpdateMode(identifier: String, mode: AutoUpdateMode) =
        dataStore.setAutoUpdateMode(identifier, mode)

    suspend fun setLastCheckTime(timeMs: Long) = dataStore.setLastCheckTime(timeMs)
    suspend fun setThemeMode(mode: ThemeMode) = dataStore.setThemeMode(mode)
    suspend fun setAutoCheckEnabled(enabled: Boolean) = dataStore.setAutoCheckEnabled(enabled)
    suspend fun setCheckInterval(interval: CheckIntervalHours) = dataStore.setCheckInterval(interval)
    suspend fun setDownloadOver(pref: NetworkPreference) = dataStore.setDownloadOver(pref)
    suspend fun setNotificationsEnabled(enabled: Boolean) = dataStore.setNotificationsEnabled(enabled)
    suspend fun saveGitHubToken(token: String): Boolean = dataStore.saveGitHubToken(token)
    suspend fun clearGitHubToken() = dataStore.clearGitHubToken()

    suspend fun loadInstalledDeviceApps(): List<com.example.data.installed.InstalledDeviceApp> =
        com.example.data.installed.InstalledAppsScanner.loadInstalledApps(context)

    suspend fun findGitHubReposForInstalledApp(
        packageName: String,
        appLabel: String
    ): RepoLookupOutcome = InstalledAppRepoLookup(dataStore, apiClient)
        .findGitHubRepos(packageName = packageName, appLabel = appLabel)

    suspend fun cacheRelease(owner: String, repo: String, release: ReleaseInfo) {
        dataStore.saveCachedRelease(owner, repo, release)
    }
}
