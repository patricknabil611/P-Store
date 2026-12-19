package com.example

import com.example.catalog.AppCatalog
import com.example.catalog.AppIconType
import com.example.catalog.CatalogApp
import com.example.data.api.model.GitHubReleaseDto
import com.example.data.api.model.GitHubRepoDto
import com.example.data.api.model.PStoreManifestDto
import com.example.model.AppInstallStatus
import com.example.model.AppItemUiState
import com.example.model.categorizeMainScreenApps
import com.example.util.Formatters
import com.example.util.VersionComparator
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun testPreSeededPackageNamesAndSelfApp() {
        assertEquals(5, AppCatalog.preSeededPackageNames.size)
        assertEquals("com.aistudio.moneymap.zqpjfl", AppCatalog.preSeededPackageForRepo("Money-Map"))
        assertEquals("com.aistudio.todolist.zkvmrq", AppCatalog.preSeededPackageForRepo("P-Task"))
        assertEquals("com.aistudio.phabits.qvxrzt", AppCatalog.preSeededPackageForRepo("P-Habits"))
        assertEquals("com.aistudio.pink.spenzx", AppCatalog.preSeededPackageForRepo("P-Ink"))
        assertEquals("com.aistudio.ludoform.qwrtxz", AppCatalog.preSeededPackageForRepo("Ludo-for-M"))

        val store = AppCatalog.selfApp
        assertEquals("P Store", store.displayName)
        assertEquals("com.patricknabil.pstore", store.packageName)
        assertEquals("patricknabil611/P-Store", store.fullRepoName)
        assertEquals(AppIconType.P_STORE, store.icon)
        assertFalse(store.showInLauncher)
        assertTrue(store.isSelf)
    }

    @Test
    fun testDiscoveryFallbacksForDisplayNameInitialsAndColors() {
        assertEquals("Money Map", AppCatalog.formatRepoDisplayName("Money-Map"))
        assertEquals("My Cool App", AppCatalog.formatRepoDisplayName("My_Cool-App"))
        assertEquals("MM", AppCatalog.extractInitials("Money Map"))
        assertEquals("PI", AppCatalog.extractInitials("P Ink"))
        assertEquals("LU", AppCatalog.extractInitials("Ludo"))

        val colorA = AppCatalog.colorPresetForName("Money Map")
        val colorB = AppCatalog.colorPresetForName("money map")
        assertEquals(colorA, colorB)

        val custom = AppCatalog.parseHexAccentColor("#2FBF85")
        assertNotNull(custom)
        assertEquals(0xFF2FBF85L, custom?.darkColor)
        assertEquals(null, AppCatalog.parseHexAccentColor("not-a-hex"))
    }

    @Test
    fun testNewBadgeSevenDayWindow() {
        val now = 1_700_000_000_000L
        val twoDaysAgo = now - (2L * 24L * 60L * 60L * 1000L)
        val eightDaysAgo = now - (8L * 24L * 60L * 60L * 1000L)

        val base = CatalogApp(
            displayName = "Demo App",
            packageName = "",
            githubOwner = "patricknabil611",
            githubRepo = "Demo-App",
            brandColorDark = 0xFF4C8DFF,
            brandColorLight = 0xFF2F6BFF,
            darkTileTint = 0xFF142240
        )

        assertFalse(AppItemUiState(base.copy(firstDiscoveredAtMillis = 0L)).isNewlyDiscovered(now))
        assertTrue(AppItemUiState(base.copy(firstDiscoveredAtMillis = twoDaysAgo)).isNewlyDiscovered(now))
        assertFalse(AppItemUiState(base.copy(firstDiscoveredAtMillis = eightDaysAgo)).isNewlyDiscovered(now))
        assertFalse(AppItemUiState(AppCatalog.selfApp.copy(firstDiscoveredAtMillis = twoDaysAgo)).isNewlyDiscovered(now))
    }

    @Test
    fun testClipboardFormattingMatchesSpecification() {
        val habits = CatalogApp(
            displayName = "P Habits",
            packageName = "com.aistudio.phabits.qvxrzt",
            githubOwner = "patricknabil611",
            githubRepo = "P-Habits",
            brandColorDark = 0xFFFF9A3D,
            brandColorLight = 0xFFE8741C,
            darkTileTint = 0xFF33220F
        )
        val expectedSingle = """
            Display name: P Habits
            Package name: com.aistudio.phabits.qvxrzt
            GitHub repo: patricknabil611/P-Habits
        """.trimIndent()
        assertEquals(expectedSingle, AppCatalog.formatAppInfo(habits))

        val allFormatted = AppCatalog.formatAllAppsInfo(listOf(habits, AppCatalog.selfApp))
        val blocks = allFormatted.split("\n\n")
        assertEquals(2, blocks.size)
        assertTrue(allFormatted.contains("Display name: P Store\nPackage name: com.patricknabil.pstore\nGitHub repo: patricknabil611/P-Store"))
    }

    @Test
    fun testSemanticAndTagVersionComparison() {
        val cmp = VersionComparator.compareSemantic("1.10.0", "1.9.0")
        assertTrue(cmp != null && cmp > 0)

        assertEquals("1.6.0", VersionComparator.cleanVersion("v1.6.0"))
        assertEquals("1.6.0", VersionComparator.cleanVersion("V1.6.0"))

        assertTrue(VersionComparator.areTagsEqual("26.06.26.1", "v26.06.26.1"))
        assertTrue(VersionComparator.areTagsEqual("1.2", "v1.2.0"))
        assertFalse(
            VersionComparator.isTagUpdateAvailable(
                installedVersion = "26.06.26.1",
                githubTagName = "v26.06.26.1"
            )
        )

        assertTrue(
            VersionComparator.isTagUpdateAvailable(
                installedVersion = "1.9.0",
                githubTagName = "v1.10.0"
            )
        )

        assertTrue(
            VersionComparator.isTagUpdateAvailable(
                installedVersion = "2.0.0",
                githubTagName = "v1.9.0"
            )
        )
        assertTrue(
            VersionComparator.isTagUpdateAvailable(
                installedVersion = "release-alpha",
                githubTagName = "release-beta"
            )
        )
        assertFalse(
            VersionComparator.isTagUpdateAvailable(
                installedVersion = "release-beta",
                githubTagName = "release-beta"
            )
        )
    }

    @Test
    fun testTrackedInstalledTagOverridesMismatchedApkVersionName() {
        val tracked = com.example.data.repository.InstalledPackageInfo(
            isInstalled = true,
            versionName = "1.0",
            versionCode = 1L,
            lastUpdateTime = 123456L,
            installedReleaseTag = "v26.06.26.2"
        )
        assertEquals("v26.06.26.2", tracked.effectiveVersion)
        assertFalse(
            VersionComparator.isTagUpdateAvailable(
                installedVersion = tracked.effectiveVersion,
                githubTagName = "26.06.26.2"
            )
        )
        assertTrue(
            VersionComparator.isTagUpdateAvailable(
                installedVersion = tracked.effectiveVersion,
                githubTagName = "26.06.26.3"
            )
        )

        val untracked = com.example.data.repository.InstalledPackageInfo(
            isInstalled = true,
            versionName = "1.0",
            versionCode = 1L,
            lastUpdateTime = 123456L,
            installedReleaseTag = null
        )
        assertEquals("1.0", untracked.effectiveVersion)
    }

    @Test
    fun testReleaseMarkdownBulletParser() {
        val raw = """
            ## What's Changed
            - Added **Midnight Dock** dark mode
            * Added `Clean Shelf` light mode
            1. Improved download speed
        """.trimIndent()

        val bullets = Formatters.parseReleaseBullets(raw)
        assertEquals(4, bullets.size)
        assertEquals("What's Changed", bullets[0])
        assertEquals("Added Midnight Dock dark mode", bullets[1])
        assertEquals("Added Clean Shelf light mode", bullets[2])
        assertEquals("Improved download speed", bullets[3])
    }

    @Test
    fun testGitHubDtosAndManifestDeserialization() {
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

        val releaseJson = """
            {
              "tag_name": "v1.6.0",
              "name": "Release 1.6.0",
              "body": "Fixed bugs and added features",
              "published_at": "2026-11-03T12:00:00Z",
              "assets": [
                {
                  "name": "release.zip",
                  "size": 5000,
                  "browser_download_url": "https://github.com/test/download.zip"
                },
                {
                  "name": "app-release.apk",
                  "size": 15000000,
                  "browser_download_url": "https://github.com/test/app.apk"
                }
              ]
            }
        """.trimIndent()
        val releaseDto = moshi.adapter(GitHubReleaseDto::class.java).fromJson(releaseJson)
        assertNotNull(releaseDto)
        assertEquals("v1.6.0", releaseDto?.tagName)
        assertEquals("app-release.apk", releaseDto?.assets?.firstOrNull { it.name.endsWith(".apk") }?.name)

        val repoJson = """
            {
              "name": "Money-Map",
              "description": "Personal expense tracker",
              "fork": false,
              "archived": false,
              "default_branch": "main",
              "owner": { "login": "patricknabil611" }
            }
        """.trimIndent()
        val repoDto = moshi.adapter(GitHubRepoDto::class.java).fromJson(repoJson)
        assertNotNull(repoDto)
        assertEquals("Money-Map", repoDto?.name)
        assertEquals("patricknabil611", repoDto?.owner?.login)
        assertFalse(repoDto?.fork == true)
        assertFalse(repoDto?.archived == true)

        val manifestJson = """
            {
              "name": "P Money",
              "packageName": "com.aistudio.moneymap.zqpjfl",
              "description": "Track budgets and spending",
              "icon": "assets/icon.png",
              "accentColor": "#2FBF85"
            }
        """.trimIndent()
        val manifestDto = moshi.adapter(PStoreManifestDto::class.java).fromJson(manifestJson)
        assertNotNull(manifestDto)
        assertEquals("P Money", manifestDto?.name)
        assertEquals("com.aistudio.moneymap.zqpjfl", manifestDto?.packageName)
        assertEquals("assets/icon.png", manifestDto?.icon)
        assertEquals("#2FBF85", manifestDto?.accentColor)
    }

    @Test
    fun testCustomAppValidationAndParsing() {
        assertTrue(AppCatalog.isValidPackageName("com.example.myapp"))
        assertTrue(AppCatalog.isValidPackageName("com.aistudio.pink.spenzx"))
        assertFalse(AppCatalog.isValidPackageName("invalidpackage"))
        assertFalse(AppCatalog.isValidPackageName("com..broken"))
        assertFalse(AppCatalog.isValidPackageName(""))

        assertEquals("patricknabil611" to "P-Ink", AppCatalog.parseGitHubRepo("patricknabil611/P-Ink"))
        assertEquals(
            "patricknabil611" to "P-Ink",
            AppCatalog.parseGitHubRepo("https://github.com/patricknabil611/P-Ink")
        )
        assertEquals(
            "patricknabil611" to "P-Ink",
            AppCatalog.parseGitHubRepo("https://github.com/patricknabil611/P-Ink/releases")
        )
        assertEquals(
            "patricknabil611" to "P-Ink",
            AppCatalog.parseGitHubRepo("github.com/patricknabil611/P-Ink.git")
        )
        assertEquals(null, AppCatalog.parseGitHubRepo("onlyowner"))
        assertEquals(null, AppCatalog.parseGitHubRepo(""))
    }

    @Test
    fun testCategorizeMainScreenAppsOrderAndSelfHandling() {
        fun makeApp(repo: String, status: AppInstallStatus): AppItemUiState = AppItemUiState(
            catalogApp = CatalogApp(
                displayName = repo,
                packageName = "com.example.${repo.lowercase()}",
                githubOwner = "patricknabil611",
                githubRepo = repo,
                brandColorDark = 0xFF4C8DFF,
                brandColorLight = 0xFF2F6BFF,
                darkTileTint = 0xFF142240
            ),
            isInstalled = status != AppInstallStatus.NOT_INSTALLED,
            installStatus = status
        )

        val notInstalledApp = makeApp("Alpha", AppInstallStatus.NOT_INSTALLED)
        val updateApp = makeApp("Beta", AppInstallStatus.UPDATE_AVAILABLE)
        val installedApp = makeApp("Gamma", AppInstallStatus.UP_TO_DATE)
        val selfUpToDate = AppItemUiState(
            catalogApp = AppCatalog.selfApp,
            isInstalled = true,
            installStatus = AppInstallStatus.UP_TO_DATE
        )
        val selfWithUpdate = AppItemUiState(
            catalogApp = AppCatalog.selfApp,
            isInstalled = true,
            installStatus = AppInstallStatus.UPDATE_AVAILABLE
        )

        val whenSelfUpToDate = categorizeMainScreenApps(
            listOf(notInstalledApp, updateApp, installedApp, selfUpToDate)
        )
        assertEquals(listOf("Beta"), whenSelfUpToDate.updateAvailable.map { it.catalogApp.displayName })
        assertEquals(listOf("Gamma", "P Store"), whenSelfUpToDate.installed.map { it.catalogApp.displayName })
        assertEquals(listOf("Alpha"), whenSelfUpToDate.notInstalled.map { it.catalogApp.displayName })
        assertEquals(
            listOf("Beta", "Gamma"),
            whenSelfUpToDate.launcherInstalled.map { it.catalogApp.displayName }
        )

        val whenSelfHasUpdate = categorizeMainScreenApps(
            listOf(notInstalledApp, updateApp, installedApp, selfWithUpdate)
        )
        assertEquals(listOf("Beta", "P Store"), whenSelfHasUpdate.updateAvailable.map { it.catalogApp.displayName })
        assertEquals(listOf("Gamma"), whenSelfHasUpdate.installed.map { it.catalogApp.displayName })
        assertEquals(listOf("Alpha"), whenSelfHasUpdate.notInstalled.map { it.catalogApp.displayName })
        assertEquals(
            listOf("Beta", "Gamma"),
            whenSelfHasUpdate.launcherInstalled.map { it.catalogApp.displayName }
        )

        assertTrue(AppCatalog.isSelfRepoName("P-Store"))
        assertTrue(AppCatalog.isSelfRepoName("p-store"))
        assertTrue(AppCatalog.isSelfRepoName("P_Store"))
        assertTrue(AppCatalog.isSelfRepoName("PStore"))
        assertFalse(AppCatalog.isSelfRepoName("P-Task"))
    }

    @Test
    fun testManualAppFlagOnCachedRecordsAndSelfApp() {
        val record = com.example.data.preferences.CachedCatalogAppRecord(
            displayName = "Custom Tool",
            packageName = "com.example.customtool",
            githubOwner = "someone",
            githubRepo = "Custom-Tool",
            description = "Manually added app",
            iconUrl = null,
            brandColorDark = 0xFF4C8DFF,
            brandColorLight = 0xFF2F6BFF,
            darkTileTint = 0xFF142240,
            firstDiscoveredAtMillis = 1234L
        )
        val discovered = record.toCatalogApp()
        assertFalse(discovered.isManual)
        assertFalse(discovered.isSelf)

        val manual = record.toCatalogApp(isManual = true)
        assertTrue(manual.isManual)
        assertFalse(manual.isSelf)
        assertEquals("someone/custom-tool", manual.repoKey)

        assertFalse(AppCatalog.selfApp.isManual)
        assertTrue(AppCatalog.selfApp.isSelf)
    }

    @Test
    fun testHiddenRepoFilteringAndBuildHiddenApps() {
        val moneyMap = com.example.data.preferences.CachedCatalogAppRecord(
            displayName = "Money Map",
            packageName = "com.aistudio.moneymap.zqpjfl",
            githubOwner = "patricknabil611",
            githubRepo = "Money-Map",
            brandColorDark = 0xFF2FBF85,
            brandColorLight = 0xFF1F9D6B,
            darkTileTint = 0xFF102A22
        )
        val pTask = com.example.data.preferences.CachedCatalogAppRecord(
            displayName = "P Task",
            packageName = "com.aistudio.todolist.zkvmrq",
            githubOwner = "patricknabil611",
            githubRepo = "P-Task",
            brandColorDark = 0xFF4C8DFF,
            brandColorLight = 0xFF2F6BFF,
            darkTileTint = 0xFF142240
        )

        val hiddenKeys = setOf(
            "patricknabil611/money-map",
            "patricknabil611/unknown-repo",
            AppCatalog.selfApp.repoKey
        )

        val merged = com.example.data.repository.PStoreRepository.mergeCatalogApps(
            discoveredRecords = listOf(moneyMap, pTask),
            customRecords = emptyList(),
            learnedPackages = emptyMap(),
            hiddenRepoKeys = hiddenKeys
        )
        assertEquals(listOf("P Task", "P Store"), merged.map { it.displayName })
        assertTrue(merged.any { it.isSelf })

        val hiddenList = com.example.data.repository.PStoreRepository.buildHiddenApps(
            hiddenKeys = hiddenKeys,
            discoveredRecords = listOf(moneyMap, pTask)
        )
        assertEquals(2, hiddenList.size)
        val cachedHidden = hiddenList.first { it.repoKey == "patricknabil611/money-map" }
        assertEquals("Money Map", cachedHidden.displayName)
        assertEquals("patricknabil611/Money-Map", cachedHidden.fullRepoName)
        assertNotNull(cachedHidden.catalogApp)

        val uncachedHidden = hiddenList.first { it.repoKey == "patricknabil611/unknown-repo" }
        assertEquals("patricknabil611/unknown-repo", uncachedHidden.fullRepoName)
        assertEquals(null, uncachedHidden.catalogApp)
    }

    @Test
    fun testGradleApplicationIdExtractionAndPathOrder() {
        assertEquals(
            listOf(
                "app/build.gradle.kts",
                "app/build.gradle",
                "android/app/build.gradle.kts",
                "android/app/build.gradle"
            ),
            com.example.data.api.GitHubReleaseService.GRADLE_FILE_PATHS
        )

        val kotlinDsl = """
            android {
                namespace = "com.example"
                defaultConfig {
                    // applicationId = "com.fake.commented"
                    /* applicationId = "com.fake.block" */
                    testApplicationId = "com.fake.test"
                    applicationIdSuffix = ".debug"
                    applicationId = "com.aistudio.myapp.abcdef"
                }
            }
        """.trimIndent()
        assertEquals(
            "com.aistudio.myapp.abcdef",
            com.example.data.api.GitHubReleaseService.extractApplicationIdFromGradle(kotlinDsl)
        )

        val groovyDslDoubleQuotes = """
            android {
                namespace 'com.example.ns'
                defaultConfig {
                    applicationId "com.example.groovyapp"
                }
            }
        """.trimIndent()
        assertEquals(
            "com.example.groovyapp",
            com.example.data.api.GitHubReleaseService.extractApplicationIdFromGradle(groovyDslDoubleQuotes)
        )

        val groovyDslSingleQuotes = """
            defaultConfig {
                applicationId 'com.example.singlequote'
            }
        """.trimIndent()
        assertEquals(
            "com.example.singlequote",
            com.example.data.api.GitHubReleaseService.extractApplicationIdFromGradle(groovyDslSingleQuotes)
        )

        val namespaceOnly = """
            android {
                namespace = "com.example.onlynamespace"
            }
        """.trimIndent()
        assertEquals(
            null,
            com.example.data.api.GitHubReleaseService.extractApplicationIdFromGradle(namespaceOnly)
        )

        val dynamicVariable = """
            defaultConfig {
                applicationId = "${'$'}dynamicId"
            }
        """.trimIndent()
        assertEquals(
            null,
            com.example.data.api.GitHubReleaseService.extractApplicationIdFromGradle(dynamicVariable)
        )
    }

    @Test
    fun testMergeCatalogAppsPreservesLearnedOverrideAndPackageNameSource() {
        val gradleDiscovered = com.example.data.preferences.CachedCatalogAppRecord(
            displayName = "Auto App",
            packageName = "com.example.fromgradle",
            githubOwner = "patricknabil611",
            githubRepo = "Auto-App",
            brandColorDark = 0xFF4C8DFF,
            brandColorLight = 0xFF2F6BFF,
            darkTileTint = 0xFF142240,
            packageNameSource = com.example.catalog.PackageNameSource.GRADLE.name
        )
        val manualApp = com.example.data.preferences.CachedCatalogAppRecord(
            displayName = "Manual App",
            packageName = "",
            githubOwner = "someone",
            githubRepo = "Manual-App",
            brandColorDark = 0xFF2FBF85,
            brandColorLight = 0xFF1F9D6B,
            darkTileTint = 0xFF102A22
        )

        val merged = com.example.data.repository.PStoreRepository.mergeCatalogApps(
            discoveredRecords = listOf(gradleDiscovered),
            customRecords = listOf(manualApp),
            learnedPackages = mapOf(
                "patricknabil611/auto-app" to "com.example.overridden",
                "someone/manual-app" to "com.example.frommanifest"
            ),
            packageSources = mapOf(
                "patricknabil611/auto-app" to com.example.catalog.PackageNameSource.LEARNED,
                "someone/manual-app" to com.example.catalog.PackageNameSource.P_STORE_JSON
            )
        )

        val auto = merged.first { it.repoKey == "patricknabil611/auto-app" }
        assertEquals("com.example.overridden", auto.packageName)
        assertEquals(com.example.catalog.PackageNameSource.LEARNED, auto.packageNameSource)

        val manual = merged.first { it.repoKey == "someone/manual-app" }
        assertEquals("com.example.frommanifest", manual.packageName)
        assertEquals(com.example.catalog.PackageNameSource.P_STORE_JSON, manual.packageNameSource)
    }

    @Test
    fun testSideloadedInstallerFilter() {
        assertFalse(com.example.data.installed.InstalledAppsScanner.isSideloadedInstaller("com.android.vending"))
        assertFalse(com.example.data.installed.InstalledAppsScanner.isSideloadedInstaller("com.sec.android.app.samsungapps"))
        assertFalse(com.example.data.installed.InstalledAppsScanner.isSideloadedInstaller("com.amazon.venezia"))
        assertFalse(com.example.data.installed.InstalledAppsScanner.isSideloadedInstaller("com.huawei.appmarket"))
        assertFalse(com.example.data.installed.InstalledAppsScanner.isSideloadedInstaller("com.xiaomi.mipicks"))

        assertTrue(com.example.data.installed.InstalledAppsScanner.isSideloadedInstaller(null))
        assertTrue(com.example.data.installed.InstalledAppsScanner.isSideloadedInstaller(""))
        assertTrue(com.example.data.installed.InstalledAppsScanner.isSideloadedInstaller("com.google.android.packageinstaller"))
        assertTrue(com.example.data.installed.InstalledAppsScanner.isSideloadedInstaller("com.patricknabil.pstore"))
    }

    @Test
    fun testFDroidYamlGitHubRepoParsing() {
        val withSourceCode = """
            Categories:
              - Multimedia
            SourceCode: https://github.com/TeamNewPipe/NewPipe
            Repo: https://github.com/TeamNewPipe/NewPipe.git
        """.trimIndent()
        assertEquals(
            "TeamNewPipe" to "NewPipe",
            com.example.data.api.GitHubReleaseService.parseGitHubRepoFromFDroidYaml(withSourceCode)
        )

        val fallbackToRepo = """
            SourceCode: https://example.org/project
            Repo: https://github.com/foo-org/bar-app.git
        """.trimIndent()
        assertEquals(
            "foo-org" to "bar-app",
            com.example.data.api.GitHubReleaseService.parseGitHubRepoFromFDroidYaml(fallbackToRepo)
        )

        val nonGitHubOnly = """
            SourceCode: https://gitlab.com/auroraoss/AuroraStore
            Repo: https://gitlab.com/auroraoss/AuroraStore.git
        """.trimIndent()
        assertEquals(
            null,
            com.example.data.api.GitHubReleaseService.parseGitHubRepoFromFDroidYaml(nonGitHubOnly)
        )
    }

    @Test
    fun testCandidateSortingAndSearchResponseDeserialization() {
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        val searchJson = """
            {
              "items": [
                {
                  "name": "CoolApp",
                  "full_name": "dev/CoolApp",
                  "description": "An awesome app",
                  "archived": false,
                  "default_branch": "main",
                  "stargazers_count": 1250,
                  "owner": { "login": "dev" }
                }
              ]
            }
        """.trimIndent()
        val parsed = moshi.adapter(com.example.data.api.model.GitHubSearchReposResponseDto::class.java)
            .fromJson(searchJson)
        assertNotNull(parsed)
        assertEquals(1, parsed?.items?.size)
        assertEquals(1250, parsed?.items?.first()?.stargazersCount)

        val unverifiedPopular = com.example.model.GitHubRepoCandidate(
            owner = "popular",
            repo = "Repo",
            stars = 5000,
            isVerified = false,
            hasApkAsset = true
        )
        val verifiedSmaller = com.example.model.GitHubRepoCandidate(
            owner = "real",
            repo = "App",
            stars = 12,
            isVerified = true,
            hasApkAsset = true
        )
        val unverifiedNoApk = com.example.model.GitHubRepoCandidate(
            owner = "other",
            repo = "NoApk",
            stars = 9000,
            isVerified = false,
            hasApkAsset = false
        )
        val sorted = com.example.data.repository.InstalledAppRepoLookup.sortCandidates(
            listOf(unverifiedNoApk, unverifiedPopular, verifiedSmaller)
        )
        assertEquals(listOf("real/App", "popular/Repo", "other/NoApk"), sorted.map { it.fullRepoName })
    }

    @Test
    fun testUpdateQueueOrderingSelfLastAndDeduplication() {
        val selfItem = com.example.model.UpdateQueueItem(
            repoKey = "patricknabil611/P-Store",
            displayName = "P Store",
            packageName = "com.patricknabil.pstore",
            githubOwner = "patricknabil611",
            githubRepo = "P-Store",
            isSelf = true,
            enqueuedAtMillis = 100L
        )
        val appA = com.example.model.UpdateQueueItem(
            repoKey = "patricknabil611/P-Task",
            displayName = "P Task",
            packageName = "com.aistudio.todolist.zkvmrq",
            githubOwner = "patricknabil611",
            githubRepo = "P-Task",
            isSelf = false,
            enqueuedAtMillis = 200L
        )
        val appB = com.example.model.UpdateQueueItem(
            repoKey = "patricknabil611/Money-Map",
            displayName = "Money Map",
            packageName = "com.aistudio.moneymap.zqpjfl",
            githubOwner = "patricknabil611",
            githubRepo = "Money-Map",
            isSelf = false,
            enqueuedAtMillis = 300L
        )

        // Enqueue P Store first, then appA, then appB — P Store must always move to the very end
        val (list1, added1) = com.example.model.UpdateQueueOrdering.enqueueWithoutDuplicate(emptyList(), selfItem)
        assertTrue(added1)
        val (list2, added2) = com.example.model.UpdateQueueOrdering.enqueueWithoutDuplicate(list1, appA)
        assertTrue(added2)
        val (list3, added3) = com.example.model.UpdateQueueOrdering.enqueueWithoutDuplicate(list2, appB)
        assertTrue(added3)

        assertEquals(
            listOf("patricknabil611/p-task", "patricknabil611/money-map", "patricknabil611/p-store"),
            list3.map { it.repoKey }
        )

        // Re-adding an already queued app is a no-op
        val (list4, addedDup) = com.example.model.UpdateQueueOrdering.enqueueWithoutDuplicate(list3, appA)
        assertFalse(addedDup)
        assertEquals(3, list4.size)

        // 1-based positions match self-last order
        val positions = com.example.model.UpdateQueueOrdering.computeQueuedPositions(list4)
        assertEquals(1, positions["patricknabil611/p-task"])
        assertEquals(2, positions["patricknabil611/money-map"])
        assertEquals(3, positions["patricknabil611/p-store"])

        // Failed item can be re-enqueued and replaces the old terminal record
        val withFailed = list4.map {
            if (it.repoKey == "patricknabil611/p-task") {
                it.copy(status = com.example.model.QueueItemStatus.FAILED, errorMessage = "Network error")
            } else it
        }
        val (retried, addedRetry) = com.example.model.UpdateQueueOrdering.enqueueWithoutDuplicate(
            withFailed,
            appA.copy(enqueuedAtMillis = 400L)
        )
        assertTrue(addedRetry)
        assertEquals(3, retried.size)
        // Even with a newer timestamp, P Task goes before P Store (self is still last)
        assertEquals(
            listOf("patricknabil611/money-map", "patricknabil611/p-task", "patricknabil611/p-store"),
            retried.map { it.repoKey }
        )
    }

    @Test
    fun testUpdateQueueMoshiRoundTrip() {
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        val listType = com.squareup.moshi.Types.newParameterizedType(
            List::class.java,
            com.example.model.UpdateQueueItem::class.java
        )
        val adapter = moshi.adapter<List<com.example.model.UpdateQueueItem>>(listType)
        val items = listOf(
            com.example.model.UpdateQueueItem(
                repoKey = "patricknabil611/p-task",
                displayName = "P Task",
                packageName = "com.aistudio.todolist.zkvmrq",
                githubOwner = "patricknabil611",
                githubRepo = "P-Task",
                isSelf = false,
                isUpdate = true,
                release = com.example.model.ReleaseInfo(
                    tagName = "v2.0.0",
                    version = "2.0.0",
                    apkDownloadUrl = "https://example.com/app.apk",
                    apkSize = 1024L,
                    body = "Notes",
                    publishedAt = "Dec 17, 2026",
                    rawPublishedAt = "2026-12-17T00:00:00Z"
                ),
                status = com.example.model.QueueItemStatus.QUEUED,
                enqueuedAtMillis = 999L
            )
        )
        val json = adapter.toJson(items)
        val parsed = adapter.fromJson(json)
        assertNotNull(parsed)
        assertEquals(1, parsed?.size)
        assertEquals("patricknabil611/p-task", parsed?.first()?.repoKey)
        assertEquals("v2.0.0", parsed?.first()?.release?.tagName)
        assertEquals(com.example.model.QueueItemStatus.QUEUED, parsed?.first()?.status)
    }
}
