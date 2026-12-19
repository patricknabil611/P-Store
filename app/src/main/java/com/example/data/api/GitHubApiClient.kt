package com.example.data.api

import com.example.data.api.model.GitHubRepoDto
import com.example.data.api.model.PStoreManifestDto
import com.example.model.ReleaseInfo
import com.example.model.ReleaseStatus

/**
 * Service client for GitHub API (repo discovery, Releases, and optional p-store.json), backed by Retrofit/OkHttp.
 */
class GitHubApiClient(
    private val service: GitHubReleaseService = GitHubReleaseService()
) {

    suspend fun fetchUserRepos(
        username: String,
        token: String? = null,
        cachedPage1ETag: String? = null
    ): ReposFetchResult = service.fetchUserRepos(username, token, cachedPage1ETag)

    suspend fun fetchLatestReleaseWithETag(
        owner: String,
        repo: String,
        token: String? = null,
        cachedETag: String? = null,
        allowPrereleaseFallback: Boolean = false
    ): LatestReleaseFetchResult = service.fetchLatestReleaseWithETag(
        owner = owner,
        repo = repo,
        token = token,
        cachedETag = cachedETag,
        allowPrereleaseFallback = allowPrereleaseFallback
    )

    suspend fun fetchPStoreManifest(
        owner: String,
        repo: String,
        defaultBranch: String,
        token: String? = null
    ): PStoreManifestDto? = service.fetchPStoreManifest(owner, repo, defaultBranch, token)

    suspend fun fetchRepoDetails(
        owner: String,
        repo: String,
        token: String? = null
    ): GitHubRepoDto? = service.fetchRepoDetails(owner, repo, token)

    suspend fun fetchRepoDefaultBranch(
        owner: String,
        repo: String,
        token: String? = null
    ): String? = service.fetchRepoDefaultBranch(owner, repo, token)

    suspend fun fetchFDroidGitHubRepo(packageName: String): FDroidLookupResult =
        service.fetchFDroidGitHubRepo(packageName)

    suspend fun searchRepositories(
        query: String,
        perPage: Int = 5,
        token: String? = null
    ): SearchReposResult = service.searchRepositories(query, perPage, token)

    suspend fun detectApplicationIdFromGradle(
        owner: String,
        repo: String,
        defaultBranch: String,
        token: String? = null
    ): String? = service.detectApplicationIdFromGradle(owner, repo, defaultBranch, token)

    suspend fun getLatestRelease(owner: String, repo: String, token: String? = null): ReleaseStatus {
        return service.getLatestRelease(owner, repo, token)
    }

    suspend fun getAllReleases(
        owner: String,
        repo: String,
        token: String? = null,
        limit: Int = 30
    ): Result<List<ReleaseInfo>> {
        return service.getAllReleases(owner, repo, token, limit)
    }
}
