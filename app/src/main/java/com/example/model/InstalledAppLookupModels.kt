package com.example.model

import com.example.data.installed.InstalledDeviceApp

enum class RepoLookupSource {
    OWN_REPOS,
    FDROID,
    GITHUB_SEARCH
}

data class GitHubRepoCandidate(
    val owner: String,
    val repo: String,
    val description: String = "",
    val stars: Int = 0,
    val defaultBranch: String = "main",
    val isVerified: Boolean = false,
    val latestReleaseTag: String? = null,
    val hasApkAsset: Boolean = false,
    val latestRelease: ReleaseInfo? = null,
    val lookupSource: RepoLookupSource = RepoLookupSource.GITHUB_SEARCH
) {
    val fullRepoName: String get() = "$owner/$repo"
    val repoKey: String get() = fullRepoName.lowercase()
}

data class CachedRepoLookupRecord(
    val packageName: String,
    val cachedAtMillis: Long,
    val candidates: List<GitHubRepoCandidate>
)

sealed interface RepoLookupUiState {
    data object Idle : RepoLookupUiState
    data class Searching(val app: InstalledDeviceApp) : RepoLookupUiState
    data class Result(
        val app: InstalledDeviceApp,
        val candidates: List<GitHubRepoCandidate>,
        val noticeMessage: String? = null,
        val fromCache: Boolean = false
    ) : RepoLookupUiState
}
