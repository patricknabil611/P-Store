package com.example.data.installed

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import com.example.catalog.AppCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Represents a user-installed launchable app on this device (kept strictly local on-device).
 */
data class InstalledDeviceApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val isSideloaded: Boolean,
    val installerPackageName: String?,
    val icon: Drawable? = null
)

object InstalledAppsScanner {

    val KNOWN_STORE_INSTALLERS: Set<String> = setOf(
        "com.android.vending",
        "com.sec.android.app.samsungapps",
        "com.amazon.venezia",
        "com.huawei.appmarket",
        "com.xiaomi.mipicks"
    )

    fun isSideloadedInstaller(installerPackageName: String?): Boolean {
        val normalized = installerPackageName?.trim()?.lowercase()
        return normalized.isNullOrEmpty() || normalized !in KNOWN_STORE_INSTALLERS
    }

    /**
     * Lists user-installed apps that have a launcher icon using the manifest `<queries>` LAUNCHER intent.
     * Excludes system apps (FLAG_SYSTEM) and P Store itself. Sorted A-Z by label.
     */
    suspend fun loadInstalledApps(context: Context): List<InstalledDeviceApp> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val resolveInfos = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }

        val selfPackages = setOf(context.packageName, AppCatalog.SELF_PACKAGE_NAME)
        val seenPackages = HashSet<String>()
        val results = mutableListOf<InstalledDeviceApp>()

        for (resolveInfo in resolveInfos) {
            val activityInfo = resolveInfo.activityInfo ?: continue
            val pkg = activityInfo.packageName?.takeIf { it.isNotBlank() } ?: continue
            if (pkg in selfPackages || !seenPackages.add(pkg)) continue

            val appInfo = activityInfo.applicationInfo ?: continue
            if ((appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0) continue

            val versionName = try {
                val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                pkgInfo.versionName?.trim().orEmpty()
            } catch (_: Exception) {
                ""
            }

            val installer = readInstallerPackage(pm, pkg)
            val label = try {
                resolveInfo.loadLabel(pm)?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: pkg
            } catch (_: Exception) {
                pkg
            }
            val icon = try {
                resolveInfo.loadIcon(pm)
            } catch (_: Exception) {
                null
            }

            results.add(
                InstalledDeviceApp(
                    packageName = pkg,
                    label = label,
                    versionName = versionName,
                    isSideloaded = isSideloadedInstaller(installer),
                    installerPackageName = installer,
                    icon = icon
                )
            )
        }

        results.sortBy { it.label.lowercase() }
        results
    }

    private fun readInstallerPackage(pm: PackageManager, packageName: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(packageName)
            }
        } catch (_: Exception) {
            null
        }
    }
}
