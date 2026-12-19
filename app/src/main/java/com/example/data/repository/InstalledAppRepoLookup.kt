package com.example.data.repository

import com.example.catalog.AppCatalog
import com.example.catalog.PackageNameSource
import com.example.data.api.FDroidLookupResult
import com.example.data.api.GitHubApiClient
import com.example.data.api.LatestReleaseFetchResult
import com.example.data.api.SearchReposResult
import com.example.data.preferences.PStoreDataStore
import com.example.model.GitHubRepoCandidate
import com.example.model.ReleaseInfo
import com.example.model.RepoLookupSource

data class RepoLookupOutcome(
    val candidates: List<GitHubRepoCandidate>,
    val fromCache: Boolean = false,
    val isOffline: Boolean = false,
    val isRateLimited: Boolean = false
)

/**
 * Resolves GitHub repository candidates for a single user-selected installed app.
 * Uses only the selected app's packageName and display label (never uploads the installed app list).
 *
 * Lookup order (stops at the first Verified hit):
 * 1. User's own cached repos ([AppCatalog.GITHUB_USERNAME]) using existing package resolution
 * 2. F-Droid metadata YAML on GitLab (`SourceCode:` / `Repo:` GitHub URL)
 * 3. GitHub repository search (`search/repositories?q=<app label>`, top 5, skipping archived repos)
 */
class InstalledAppRepoLookup(
    private val dataStore: PStoreDataStore,
    private val apiClient: GitHubApiClient
) {

    suspend fun findGitHubRepos(
        packageName: String,
        appLabel: String
    ): RepoLookupOutcome {
        val pkg = packageName.trim()
        val label = appLabel.trim()
        if (pkg.isEmpty()) {
            return RepoLookupOutcome(candidates = emptyList())
        }

        // 0. Check 24-hour lookup cache
        val cached = dataStore.getCachedRepoLookupOnce(pkg)
        if (cached != null) {
            return RepoLookupOutcome(candidates = cached.candidates, fromCache = true)
        }

        val token = dataStore.getGitHubTokenOnce()
        val learnedPackages = dataStore.getLearnedPackageNamesOnce()
        val cachedUserRepos = dataStore.getCachedUserReposOnce()
        val discoveredByKey = dataStore.getDiscoveredCatalogOnce().associateBy { it.repoKey }

        val candidates = mutableListOf<GitHubRepoCandidate>()
        val seenKeys = mutableSetOf<String>()
        var sawRateLimit = false
        var sawOffline = false

        // 1. Check user's own cached repos (GITHUB_USERNAME) by package name
        val ownRepos = cachedUserRepos.filter { repo ->
            repo.name.isNotBlank() &&
                !repo.fork &&
                !repo.archived &&
                !AppCatalog.isSelfRepoName(repo.name)
        }

        val unresolvedOwnRepos = mutableListOf<Triple<String, String, com.example.data.api.model.GitHubRepoDto>>()

        // 1a. Fast local check against learned / pre-seeded / cached discovered package names
        for (repo in ownRepos) {
            val owner = repo.owner?.login?.takeIf { it.isNotBlank() } ?: AppCatalog.GITHUB_USERNAME
            val repoName = repo.name.trim()
            val repoKey = "$owner/$repoName".lowercase()

            val knownPkg = learnedPackages[repoKey]?.trim()?.takeIf { AppCatalog.isValidPackageName(it) }
                ?: AppCatalog.preSeededPackageForRepo(repoName)?.takeIf { AppCatalog.isValidPackageName(it) }
                ?: discoveredByKey[repoKey]?.packageName?.trim()?.takeIf { AppCatalog.isValidPackageName(it) }

            if (knownPkg == null) {
                unresolvedOwnRepos.add(Triple(owner, repoName, repo))
                continue
            }

            if (knownPkg.equals(pkg, ignoreCase = true) && seenKeys.add(repoKey)) {
                val branch = repo.defaultBranch.ifBlank { "main" }
                val gradlePkg = apiClient.detectApplicationIdFromGradle(owner, repoName, branch, token)
                val isVerified = gradlePkg != null && gradlePkg.equals(pkg, ignoreCase = true)
                val releaseInfo = fetchReleaseSummary(owner, repoName, token)
                if (releaseInfo.rateLimited) sawRateLimit = true
                if (releaseInfo.offline) sawOffline = true

                candidates.add(
                    GitHubRepoCandidate(
                        owner = owner,
                        repo = repoName,
                        description = repo.description?.trim().orEmpty(),
                        stars = repo.stargazersCount,
                        defaultBranch = branch,
                        isVerified = isVerified,
                        latestReleaseTag = releaseInfo.latestTag,
                        hasApkAsset = releaseInfo.hasApk,
                        latestRelease = releaseInfo.release,
                        lookupSource = RepoLookupSource.OWN_REPOS
                    )
                )
                if (isVerified) {
                    val sorted = sortCandidates(candidates)
                    dataStore.saveCachedRepoLookup(pkg, sorted)
                    return RepoLookupOutcome(candidates = sorted)
                }
            }
        }

        // 1b. Check remaining own repos without a known package via p-store.json / Gradle applicationId
        for ((owner, repoName, repo) in unresolvedOwnRepos) {
            val repoKey = "$owner/$repoName".lowercase()
            val branch = repo.defaultBranch.ifBlank { "main" }

            val manifestPkg = apiClient.fetchPStoreManifest(owner, repoName, branch, token)
                ?.packageName?.trim()?.takeIf { AppCatalog.isValidPackageName(it) }
            if (manifestPkg != null) {
                dataStore.saveLearnedPackageName(repoKey, manifestPkg, PackageNameSource.P_STORE_JSON)
            }

            var gradlePkg: String? = null
            val resolvedPkg = if (manifestPkg != null) {
                manifestPkg
            } else {
                gradlePkg = apiClient.detectApplicationIdFromGradle(owner, repoName, branch, token)
                if (gradlePkg != null) {
                    dataStore.saveLearnedPackageName(repoKey, gradlePkg, PackageNameSource.GRADLE)
                }
                gradlePkg
            }

            if (resolvedPkg != null && resolvedPkg.equals(pkg, ignoreCase = true) && seenKeys.add(repoKey)) {
                val verifiedGradle = gradlePkg
                    ?: apiClient.detectApplicationIdFromGradle(owner, repoName, branch, token)
                val isVerified = verifiedGradle != null && verifiedGradle.equals(pkg, ignoreCase = true)
                val releaseInfo = fetchReleaseSummary(owner, repoName, token)
                if (releaseInfo.rateLimited) sawRateLimit = true
                if (releaseInfo.offline) sawOffline = true

                candidates.add(
                    GitHubRepoCandidate(
                        owner = owner,
                        repo = repoName,
                        description = repo.description?.trim().orEmpty(),
                        stars = repo.stargazersCount,
                        defaultBranch = branch,
                        isVerified = isVerified,
                        latestReleaseTag = releaseInfo.latestTag,
                        hasApkAsset = releaseInfo.hasApk,
                        latestRelease = releaseInfo.release,
                        lookupSource = RepoLookupSource.OWN_REPOS
                    )
                )
                if (isVerified) {
                    val sorted = sortCandidates(candidates)
                    dataStore.saveCachedRepoLookup(pkg, sorted)
                    return RepoLookupOutcome(candidates = sorted)
                }
            }
        }

        // 2. F-Droid metadata lookup
        when (val fdroid = apiClient.fetchFDroidGitHubRepo(pkg)) {
            is FDroidLookupResult.Found -> {
                val repoKey = "${fdroid.owner}/${fdroid.repo}".lowercase()
                if (seenKeys.add(repoKey)) {
                    val details = apiClient.fetchRepoDetails(fdroid.owner, fdroid.repo, token)
                    if (details?.archived != true) {
                        val knownBranch = details?.defaultBranch?.trim()?.takeIf { it.isNotEmpty() }
                        val gradlePkg = detectGradleAcrossBranches(
                            owner = fdroid.owner,
                            repo = fdroid.repo,
                            preferredBranch = knownBranch,
                            token = token
                        )
                        val isVerified = gradlePkg != null && gradlePkg.equals(pkg, ignoreCase = true)
                        val releaseInfo = fetchReleaseSummary(fdroid.owner, fdroid.repo, token)
                        if (releaseInfo.rateLimited) sawRateLimit = true
                        if (releaseInfo.offline) sawOffline = true

                        candidates.add(
                            GitHubRepoCandidate(
                                owner = fdroid.owner,
                                repo = fdroid.repo,
                                description = details?.description?.trim().orEmpty(),
                                stars = details?.stargazersCount ?: 0,
                                defaultBranch = knownBranch ?: "main",
                                isVerified = isVerified,
                                latestReleaseTag = releaseInfo.latestTag,
                                hasApkAsset = releaseInfo.hasApk,
                                latestRelease = releaseInfo.release,
                                lookupSource = RepoLookupSource.FDROID
                            )
                        )
                        if (isVerified) {
                            val sorted = sortCandidates(candidates)
                            dataStore.saveCachedRepoLookup(pkg, sorted)
                            return RepoLookupOutcome(candidates = sorted)
                        }
                    }
                }
            }
            is FDroidLookupResult.NotFound -> Unit
            is FDroidLookupResult.NetworkError -> Unit
        }

        // 3. GitHub search (top 5, skipping archived repos)
        val query = label.ifBlank { pkg }
        when (val searchResult = apiClient.searchRepositories(query = query, perPage = 5, token = token)) {
            is SearchReposResult.Success -> {
                for (repo in searchResult.repos.take(5)) {
                    if (repo.archived) continue
                    val owner = repo.owner?.login?.trim()?.takeIf { it.isNotEmpty() }
                        ?: repo.fullName.substringBefore('/', "").trim()
                    val repoName = repo.name.trim()
                    if (owner.isEmpty() || repoName.isEmpty()) continue

                    val repoKey = "$owner/$repoName".lowercase()
                    if (!seenKeys.add(repoKey)) continue

                    val branch = repo.defaultBranch.ifBlank { "main" }
                    val gradlePkg = apiClient.detectApplicationIdFromGradle(owner, repoName, branch, token)
                    val isVerified = gradlePkg != null && gradlePkg.equals(pkg, ignoreCase = true)

                    val releaseInfo = if (!sawRateLimit && !sawOffline) {
                        val res = fetchReleaseSummary(owner, repoName, token)
                        if (res.rateLimited) sawRateLimit = true
                        if (res.offline) sawOffline = true
                        res
                    } else {
                        ReleaseSummary()
                    }

                    candidates.add(
                        GitHubRepoCandidate(
                            owner = owner,
                            repo = repoName,
                            description = repo.description?.trim().orEmpty(),
                            stars = repo.stargazersCount,
                            defaultBranch = branch,
                            isVerified = isVerified,
                            latestReleaseTag = releaseInfo.latestTag,
                            hasApkAsset = releaseInfo.hasApk,
                            latestRelease = releaseInfo.release,
                            lookupSource = RepoLookupSource.GITHUB_SEARCH
                        )
                    )
                    if (isVerified) {
                        val sorted = sortCandidates(candidates)
                        dataStore.saveCachedRepoLookup(pkg, sorted)
                        return RepoLookupOutcome(candidates = sorted)
                    }
                }
            }
            is SearchReposResult.RateLimited -> sawRateLimit = true
            is SearchReposResult.NoInternet -> sawOffline = true
            is SearchReposResult.Error -> Unit
        }

        val sorted = sortCandidates(candidates)
        // Cache confirmed lookup results (found or confirmed not found) for 24 hours;
        // do not cache pure offline/rate-limit empty failures so users can retry once recovered.
        if (sorted.isNotEmpty() || (!sawOffline && !sawRateLimit)) {
            dataStore.saveCachedRepoLookup(pkg, sorted)
        }

        return RepoLookupOutcome(
            candidates = sorted,
            fromCache = false,
            isOffline = sawOffline,
            isRateLimited = sawRateLimit
        )
    }

    private suspend fun detectGradleAcrossBranches(
        owner: String,
        repo: String,
        preferredBranch: String?,
        token: String?
    ): String? {
        val branches = if (!preferredBranch.isNullOrBlank()) {
            listOf(preferredBranch)
        } else {
            listOf("main", "master")
        }
        for (branch in branches) {
            val found = apiClient.detectApplicationIdFromGradle(owner, repo, branch, token)
            if (found != null) return found
        }
        return null
    }

    private data class ReleaseSummary(
        val latestTag: String? = null,
        val hasApk: Boolean = false,
        val release: ReleaseInfo? = null,
        val rateLimited: Boolean = false,
        val offline: Boolean = false
    )

    private suspend fun fetchReleaseSummary(
        owner: String,
        repo: String,
        token: String?
    ): ReleaseSummary {
        return when (
            val res = apiClient.fetchLatestReleaseWithETag(
                owner = owner,
                repo = repo,
                token = token,
                cachedETag = null,
                allowPrereleaseFallback = true
            )
        ) {
            is LatestReleaseFetchResult.Success -> ReleaseSummary(
                latestTag = res.release.tagName,
                hasApk = true,
                release = res.release
            )
            is LatestReleaseFetchResult.NoApkAsset -> ReleaseSummary(
                latestTag = res.tagName,
                hasApk = false
            )
            is LatestReleaseFetchResult.RateLimited -> ReleaseSummary(rateLimited = true)
            is LatestReleaseFetchResult.NoInternet -> ReleaseSummary(offline = true)
            else -> ReleaseSummary()
        }
    }

    companion object {
        fun sortCandidates(candidates: List<GitHubRepoCandidate>): List<GitHubRepoCandidate> =
            candidates.sortedWith(
                compareByDescending<GitHubRepoCandidate> { it.isVerified }
                    .thenByDescending { it.hasApkAsset }
                    .thenByDescending { it.stars }
            )
    }
}
