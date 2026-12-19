package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.catalog.PackageNameSource
import com.example.model.AppActionState
import com.example.model.AppInstallStatus
import com.example.model.AppItemUiState
import com.example.model.AutoUpdateMode
import com.example.model.ReleaseInfo
import com.example.ui.components.AppBrandIcon
import com.example.ui.components.EditPackageNameDialog
import com.example.ui.components.ErrorActionBox
import com.example.ui.components.ManualAppBadge
import com.example.ui.components.NewAppBadge
import com.example.ui.components.OlderVersionsDialog
import com.example.ui.dark.extractReleaseError
import com.example.ui.theme.PStoreTheme
import com.example.util.Formatters
import com.example.util.VersionComparator

@Composable
fun AppDetailScreen(
    item: AppItemUiState,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onInstallOrUpdate: (ReleaseInfo?) -> Unit,
    onCancelDownload: () -> Unit,
    onOpenApp: () -> Unit,
    onUninstallApp: () -> Unit,
    onRetryRelease: () -> Unit,
    onOpenGitHub: () -> Unit,
    onCycleAutoUpdate: () -> Unit,
    onLoadOlderReleases: () -> Unit,
    onCopyAppInfo: () -> Unit,
    onHideApp: () -> Unit,
    onRemoveApp: () -> Unit,
    onUpdatePackageName: (String) -> String?,
    modifier: Modifier = Modifier
) {
    BackHandler { onNavigateBack() }

    val colors = PStoreTheme.colors
    var showOlderVersions by remember { mutableStateOf(false) }
    var showEditPackageDialog by remember { mutableStateOf(false) }

    if (showOlderVersions) {
        OlderVersionsDialog(
            item = item,
            onInstallRelease = { release -> onInstallOrUpdate(release) },
            onRetry = onLoadOlderReleases,
            onDismiss = { showOlderVersions = false }
        )
    }

    if (showEditPackageDialog && !item.catalogApp.isSelf) {
        EditPackageNameDialog(
            currentPackageName = item.packageName,
            onSave = onUpdatePackageName,
            onDismiss = { showEditPackageDialog = false }
        )
    }

    val cardRadius = if (colors.isDark) 20.dp else 22.dp
    val cardBorder = if (colors.isDark) BorderStroke(1.dp, colors.cardBorder) else null
    val cardElevation = if (colors.isDark) 0.dp else 2.dp
    val buttonRadius = if (colors.isDark) 16.dp else 20.dp

    val displayName = if (item.catalogApp.isSelf) {
        stringResource(R.string.pstore_this_app)
    } else {
        item.catalogApp.displayName
    }
    val installedVer = VersionComparator.cleanVersion(item.effectiveInstalledVersion)
    val latestVer = item.latestRelease?.displayVersion.orEmpty()
    val sizeStr = item.latestRelease?.let { Formatters.formatFileSize(it.apkSize) }.orEmpty()

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top bar: Back button (44dp)
            item(key = "detail_back") {
                Row(
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        onClick = onNavigateBack,
                        shape = if (colors.isDark) RoundedCornerShape(14.dp) else CircleShape,
                        color = colors.card,
                        border = if (colors.isDark) BorderStroke(1.dp, colors.cardBorder) else null,
                        shadowElevation = if (colors.isDark) 0.dp else 2.dp,
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("detail_back_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.cd_back),
                                tint = colors.primaryText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            // Hero header: 84dp icon + 26sp app name + optional NEW badge + description + version summary
            item(key = "detail_hero") {
                val isNew = remember(item.catalogApp.firstDiscoveredAtMillis) { item.isNewlyDiscovered() }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                ) {
                    AppBrandIcon(
                        app = item.catalogApp,
                        size = 84.dp,
                        cornerRadius = 24.dp
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = displayName,
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.primaryText
                        )
                        if (item.catalogApp.isManual && !item.catalogApp.isSelf) {
                            ManualAppBadge()
                        }
                        if (isNew) {
                            NewAppBadge()
                        }
                    }
                    if (item.catalogApp.description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = item.catalogApp.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.secondaryText,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    val versionSummary = when {
                        item.isInstalled && latestVer.isNotBlank() -> {
                            stringResource(R.string.status_installed_latest, installedVer, latestVer)
                        }
                        item.isInstalled && installedVer.isNotBlank() -> {
                            "Installed v$installedVer"
                        }
                        latestVer.isNotBlank() -> {
                            stringResource(R.string.status_not_installed_latest, latestVer)
                        }
                        else -> stringResource(R.string.status_not_installed)
                    }
                    Text(
                        text = versionSummary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondaryText
                    )
                }
            }

            // Primary action row OR active download progress / error
            item(key = "detail_actions") {
                when (val action = item.actionState) {
                    is AppActionState.Queued -> {
                        Surface(
                            shape = RoundedCornerShape(cardRadius),
                            color = colors.card,
                            border = cardBorder,
                            shadowElevation = cardElevation,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.queue_state_queued, action.position),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.accent,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                OutlinedButton(
                                    onClick = onCancelDownload,
                                    shape = RoundedCornerShape(buttonRadius),
                                    border = BorderStroke(1.dp, colors.cardBorder),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("detail_cancel_queued")
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_cancel),
                                        color = colors.primaryText
                                    )
                                }
                            }
                        }
                    }

                    is AppActionState.Downloading -> {
                        val pct = (action.progress * 100).toInt().coerceIn(0, 100)
                        Surface(
                            shape = RoundedCornerShape(cardRadius),
                            color = colors.card,
                            border = cardBorder,
                            shadowElevation = cardElevation,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.status_downloading_detail,
                                            Formatters.formatFileSizeAlwaysMb(action.downloadedBytes),
                                            Formatters.formatFileSizeAlwaysMb(action.totalBytes)
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.primaryText
                                    )
                                    Surface(
                                        onClick = onCancelDownload,
                                        shape = CircleShape,
                                        color = colors.neutralPillBg,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("detail_cancel_download")
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = stringResource(R.string.cd_cancel_download),
                                                tint = colors.primaryText,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                LinearProgressIndicator(
                                    progress = { action.progress },
                                    color = colors.accent,
                                    trackColor = colors.segmentedTrack,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "$pct%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.accent
                                )
                            }
                        }
                    }

                    is AppActionState.WaitingForInstallConfirmation -> {
                        Surface(
                            shape = RoundedCornerShape(cardRadius),
                            color = colors.card,
                            border = cardBorder,
                            shadowElevation = cardElevation,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(16.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.queue_state_waiting_confirmation),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.accent
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Button(
                                        onClick = { onInstallOrUpdate(null) },
                                        shape = RoundedCornerShape(buttonRadius),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = colors.accent,
                                            contentColor = colors.onAccent
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("detail_tap_to_install")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.action_tap_to_install),
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = onCancelDownload,
                                        shape = RoundedCornerShape(buttonRadius),
                                        border = BorderStroke(1.dp, colors.cardBorder),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("detail_cancel_confirm")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.action_cancel),
                                            color = colors.primaryText
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is AppActionState.Verifying,
                    is AppActionState.Installing -> {
                        Surface(
                            shape = RoundedCornerShape(cardRadius),
                            color = colors.card,
                            border = cardBorder,
                            shadowElevation = cardElevation,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                LinearProgressIndicator(
                                    color = colors.accent,
                                    trackColor = colors.segmentedTrack,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = if (action is AppActionState.Verifying) {
                                        stringResource(R.string.status_verifying)
                                    } else {
                                        stringResource(R.string.status_installing)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.accent
                                )
                            }
                        }
                    }

                    else -> {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val isChecking = action is AppActionState.CheckingUpdate
                                val primaryLabel = when {
                                    isChecking -> stringResource(R.string.status_checking_update)
                                    item.installStatus == AppInstallStatus.UPDATE_AVAILABLE -> {
                                        if (sizeStr.isNotBlank()) {
                                            stringResource(R.string.action_update_size, sizeStr)
                                        } else {
                                            stringResource(R.string.action_update)
                                        }
                                    }
                                    item.installStatus == AppInstallStatus.NOT_INSTALLED -> {
                                        if (sizeStr.isNotBlank()) {
                                            stringResource(R.string.action_install_size, sizeStr)
                                        } else {
                                            stringResource(R.string.action_install)
                                        }
                                    }
                                    item.catalogApp.isSelf -> stringResource(R.string.action_check_updates)
                                    else -> stringResource(R.string.status_up_to_date)
                                }
                                val primaryEnabled = !isChecking && when (item.installStatus) {
                                    AppInstallStatus.UPDATE_AVAILABLE -> item.latestRelease != null
                                    AppInstallStatus.NOT_INSTALLED -> item.latestRelease != null
                                    AppInstallStatus.UP_TO_DATE -> item.catalogApp.isSelf
                                }

                                Button(
                                    onClick = { onInstallOrUpdate(null) },
                                    enabled = primaryEnabled,
                                    shape = RoundedCornerShape(buttonRadius),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accent,
                                        contentColor = colors.onAccent,
                                        disabledContainerColor = colors.neutralPillBg,
                                        disabledContentColor = colors.secondaryText
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 50.dp)
                                        .testTag("detail_primary_action_button")
                                ) {
                                    if (isChecking) {
                                        CircularProgressIndicator(
                                            color = colors.accent,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                    }
                                    Text(
                                        text = primaryLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }

                                if (item.isInstalled && item.packageName.isNotBlank() && !item.catalogApp.isSelf) {
                                    OutlinedButton(
                                        onClick = onOpenApp,
                                        shape = RoundedCornerShape(buttonRadius),
                                        border = BorderStroke(1.dp, colors.cardBorder),
                                        modifier = Modifier
                                            .heightIn(min = 50.dp)
                                            .testTag("detail_open_button")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.action_open),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.primaryText
                                        )
                                    }
                                }
                            }

                            if (action is AppActionState.SignatureMismatch) {
                                ErrorActionBox(
                                    message = action.message,
                                    isSignatureMismatch = true,
                                    onRetry = { onInstallOrUpdate(null) },
                                    onUninstall = onUninstallApp
                                )
                            } else if (action is AppActionState.Error) {
                                ErrorActionBox(
                                    message = action.message,
                                    isSignatureMismatch = false,
                                    onRetry = { onInstallOrUpdate(null) }
                                )
                            } else if (action is AppActionState.InstalledSuccess) {
                                Text(
                                    text = stringResource(R.string.queue_state_done),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.success,
                                    modifier = Modifier.testTag("detail_status_done")
                                )
                            } else if (action is AppActionState.Cancelled) {
                                Text(
                                    text = stringResource(R.string.queue_state_cancelled),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.secondaryText,
                                    modifier = Modifier.testTag("detail_status_cancelled")
                                )
                            } else {
                                val releaseErr = extractReleaseError(item.releaseStatus)
                                if (releaseErr != null && item.latestRelease == null) {
                                    ErrorActionBox(
                                        message = releaseErr,
                                        isSignatureMismatch = false,
                                        onRetry = onRetryRelease
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // "What's new in vX" card
            item(key = "detail_whats_new") {
                val release = item.latestRelease
                val bullets = remember(release?.body) {
                    Formatters.parseReleaseBullets(release?.body.orEmpty())
                }
                Surface(
                    shape = RoundedCornerShape(cardRadius),
                    color = colors.card,
                    border = cardBorder,
                    shadowElevation = cardElevation,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (latestVer.isNotBlank()) {
                                    stringResource(R.string.section_whats_new_in, latestVer)
                                } else {
                                    stringResource(R.string.section_whats_new)
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.primaryText,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.from_github_release),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.secondaryText
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        if (bullets.isEmpty()) {
                            Text(
                                text = stringResource(R.string.no_release_notes),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.secondaryText
                            )
                        } else {
                            bullets.forEach { bullet ->
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    modifier = Modifier.padding(vertical = 3.dp)
                                ) {
                                    Text(
                                        text = "•",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.accent,
                                        modifier = Modifier.padding(end = 8.dp)
                                    )
                                    Text(
                                        text = bullet,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.secondaryText,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Info card with divider-separated rows + "Copy app info" button
            item(key = "detail_info_card") {
                Surface(
                    shape = RoundedCornerShape(cardRadius),
                    color = colors.card,
                    border = cardBorder,
                    shadowElevation = cardElevation,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        PackageNameInfoRow(
                            packageName = item.packageName,
                            source = item.catalogApp.packageNameSource,
                            isEditable = !item.catalogApp.isSelf,
                            onClick = if (item.catalogApp.isSelf) null else {
                                { showEditPackageDialog = true }
                            }
                        )
                        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(horizontal = 18.dp))
                        DetailInfoRow(
                            label = stringResource(R.string.info_source),
                            value = item.catalogApp.fullRepoName,
                            valueAccent = true,
                            onClick = onOpenGitHub
                        )
                        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(horizontal = 18.dp))
                        val autoUpdateText = when (item.autoUpdateMode) {
                            AutoUpdateMode.WIFI_ONLY -> stringResource(R.string.auto_update_wifi)
                            AutoUpdateMode.ALWAYS -> stringResource(R.string.auto_update_always)
                            AutoUpdateMode.OFF -> stringResource(R.string.auto_update_off)
                        }
                        DetailInfoRow(
                            label = stringResource(R.string.info_auto_update),
                            value = autoUpdateText,
                            valueAccent = true,
                            onClick = onCycleAutoUpdate,
                            testTag = "detail_auto_update_row"
                        )
                        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(horizontal = 18.dp))
                        DetailInfoRow(
                            label = stringResource(R.string.info_older_versions),
                            value = stringResource(R.string.action_see_all),
                            valueAccent = true,
                            showChevron = true,
                            onClick = {
                                onLoadOlderReleases()
                                showOlderVersions = true
                            },
                            testTag = "detail_older_versions_row"
                        )
                        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(horizontal = 18.dp))

                        // Copy app info & Remove from P Store buttons inside info card
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            OutlinedButton(
                                onClick = onCopyAppInfo,
                                shape = RoundedCornerShape(buttonRadius),
                                border = BorderStroke(1.dp, colors.cardBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 46.dp)
                                    .testTag("detail_copy_app_info_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = stringResource(R.string.cd_copy),
                                    tint = colors.primaryText,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.action_copy_app_info),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.primaryText
                                )
                            }

                            if (!item.catalogApp.isManual && !item.catalogApp.isSelf) {
                                OutlinedButton(
                                    onClick = onHideApp,
                                    shape = RoundedCornerShape(buttonRadius),
                                    border = BorderStroke(1.dp, colors.cardBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("detail_hide_app_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.VisibilityOff,
                                        contentDescription = stringResource(R.string.cd_hide_app),
                                        tint = colors.secondaryText,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.action_hide),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.primaryText
                                    )
                                }
                            }

                            if (item.catalogApp.isManual && !item.catalogApp.isSelf) {
                                OutlinedButton(
                                    onClick = onRemoveApp,
                                    shape = RoundedCornerShape(buttonRadius),
                                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.55f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("detail_remove_app_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = stringResource(R.string.action_remove_from_pstore),
                                        tint = colors.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.action_remove_from_pstore),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailInfoRow(
    label: String,
    value: String,
    valueAccent: Boolean = false,
    showChevron: Boolean = false,
    onClick: (() -> Unit)?,
    testTag: String? = null
) {
    val colors = PStoreTheme.colors
    val rowModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 52.dp)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .let { if (testTag != null) it.testTag(testTag) else it }
        .padding(horizontal = 18.dp, vertical = 14.dp)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = rowModifier
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.secondaryText
        )
        Spacer(modifier = Modifier.width(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (valueAccent) colors.accent else colors.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (showChevron) {
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun PackageNameInfoRow(
    packageName: String,
    source: PackageNameSource?,
    isEditable: Boolean,
    onClick: (() -> Unit)?
) {
    val colors = PStoreTheme.colors
    val displayValue = packageName.ifBlank { stringResource(R.string.info_package_pending) }
    val sourceLabel = if (packageName.isNotBlank() && isEditable) {
        when (source ?: PackageNameSource.LEARNED) {
            PackageNameSource.LEARNED -> stringResource(R.string.package_source_learned)
            PackageNameSource.P_STORE_JSON -> stringResource(R.string.package_source_manifest)
            PackageNameSource.GRADLE -> stringResource(R.string.package_source_gradle)
            PackageNameSource.APK -> stringResource(R.string.package_source_apk)
        }
    } else {
        null
    }

    val rowModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 52.dp)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .testTag("detail_package_name_row")
        .padding(horizontal = 18.dp, vertical = 14.dp)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = rowModifier
    ) {
        Text(
            text = stringResource(R.string.info_package_name),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.secondaryText
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.weight(1f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    text = displayValue,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (packageName.isBlank()) colors.secondaryText else colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isEditable) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = stringResource(R.string.cd_edit_package_name),
                        tint = colors.accent,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            if (sourceLabel != null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = colors.segmentedTrack,
                    border = BorderStroke(1.dp, colors.cardBorder),
                    modifier = Modifier.testTag("detail_package_source_badge")
                ) {
                    Text(
                        text = sourceLabel,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.secondaryText,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}
