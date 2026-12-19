package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.example.R
import com.example.data.installed.InstalledDeviceApp
import com.example.model.GitHubRepoCandidate
import com.example.model.RepoLookupUiState
import com.example.ui.components.RepoLookupBottomSheet
import com.example.ui.theme.PStoreTheme

@Composable
fun InstalledAppsPickerScreen(
    installedApps: List<InstalledDeviceApp>,
    isLoading: Boolean,
    catalogPackageNames: Set<String>,
    lookupState: RepoLookupUiState,
    snackbarHostState: SnackbarHostState,
    onLoadApps: () -> Unit,
    onNavigateBack: () -> Unit,
    onSelectApp: (InstalledDeviceApp) -> Unit,
    onDismissLookup: () -> Unit,
    onAddCandidate: (InstalledDeviceApp, GitHubRepoCandidate) -> Unit,
    onPasteGitHubLinkInstead: (InstalledDeviceApp) -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler {
        if (lookupState !is RepoLookupUiState.Idle) {
            onDismissLookup()
        } else {
            onNavigateBack()
        }
    }

    LaunchedEffect(Unit) {
        onLoadApps()
    }

    val colors = PStoreTheme.colors
    val cardRadius = if (colors.isDark) 20.dp else 22.dp
    val cardBorder = if (colors.isDark) BorderStroke(1.dp, colors.cardBorder) else null
    val cardElevation = if (colors.isDark) 0.dp else 2.dp

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showAllApps by rememberSaveable { mutableStateOf(false) }

    val normalizedCatalogPkgs = remember(catalogPackageNames) {
        catalogPackageNames.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    }

    val filteredApps = remember(installedApps, showAllApps, searchQuery) {
        val q = searchQuery.trim().lowercase()
        installedApps.filter { app ->
            val matchesSource = showAllApps || app.isSideloaded
            val matchesQuery = q.isEmpty() ||
                app.label.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q)
            matchesSource && matchesQuery
        }
    }

    if (lookupState !is RepoLookupUiState.Idle) {
        RepoLookupBottomSheet(
            lookupState = lookupState,
            onAddCandidate = onAddCandidate,
            onPasteGitHubLinkInstead = onPasteGitHubLinkInstead,
            onDismiss = onDismissLookup
        )
    }

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
        ) {
            Spacer(modifier = Modifier.height(14.dp))

            // Top bar: Back button + Title
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    onClick = onNavigateBack,
                    shape = if (colors.isDark) RoundedCornerShape(14.dp) else CircleShape,
                    color = colors.card,
                    border = cardBorder,
                    shadowElevation = cardElevation,
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("installed_picker_back_button")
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

                Spacer(modifier = Modifier.width(12.dp))

                Text(
                    text = stringResource(R.string.installed_picker_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Search box
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = stringResource(R.string.installed_picker_search_hint),
                        color = colors.secondaryText
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = colors.secondaryText,
                        modifier = Modifier.size(20.dp)
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.cd_clear_search),
                                tint = colors.secondaryText,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("installed_apps_search_input")
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Filter bar: default Sideloaded + "Show all apps" toggle
            Surface(
                shape = RoundedCornerShape(16.dp),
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
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (showAllApps) {
                                stringResource(R.string.installed_picker_show_all)
                            } else {
                                stringResource(R.string.installed_picker_filter_sideloaded)
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primaryText
                        )
                        Text(
                            text = stringResource(R.string.installed_picker_show_all),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.secondaryText
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = showAllApps,
                        onCheckedChange = { showAllApps = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.onAccent,
                            checkedTrackColor = colors.accent
                        ),
                        modifier = Modifier.testTag("installed_apps_show_all_toggle")
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Content: Loading / Empty / List
            when {
                isLoading -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("installed_apps_loading")
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(
                                color = colors.accent,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.installed_picker_loading),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.secondaryText
                            )
                        }
                    }
                }

                filteredApps.isEmpty() -> {
                    Surface(
                        shape = RoundedCornerShape(cardRadius),
                        color = colors.card,
                        border = cardBorder,
                        shadowElevation = cardElevation,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("installed_apps_empty_state")
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Apps,
                                contentDescription = null,
                                tint = colors.secondaryText,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            val emptyText = when {
                                searchQuery.isNotBlank() -> stringResource(R.string.installed_picker_empty_search)
                                !showAllApps -> stringResource(R.string.installed_picker_empty_sideloaded)
                                else -> stringResource(R.string.installed_picker_empty_all)
                            }
                            Text(
                                text = emptyText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.secondaryText,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                else -> {
                    Surface(
                        shape = RoundedCornerShape(cardRadius),
                        color = colors.card,
                        border = cardBorder,
                        shadowElevation = cardElevation,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        LazyColumn(
                            contentPadding = PaddingValues(vertical = 4.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("installed_apps_list")
                        ) {
                            itemsIndexed(
                                items = filteredApps,
                                key = { _, app -> app.packageName }
                            ) { index, app ->
                                val alreadyInPStore = app.packageName.lowercase() in normalizedCatalogPkgs
                                InstalledDeviceAppRow(
                                    app = app,
                                    alreadyInPStore = alreadyInPStore,
                                    onClick = { onSelectApp(app) }
                                )
                                if (index < filteredApps.lastIndex) {
                                    HorizontalDivider(
                                        color = colors.divider,
                                        modifier = Modifier.padding(horizontal = 16.dp)
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun InstalledDeviceAppRow(
    app: InstalledDeviceApp,
    alreadyInPStore: Boolean,
    onClick: () -> Unit
) {
    val colors = PStoreTheme.colors
    val iconBitmap = remember(app.packageName) {
        try {
            app.icon?.toBitmap(width = 96, height = 96)?.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }

    val rowModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 64.dp)
        .let { if (!alreadyInPStore) it.clickable(onClick = onClick) else it }
        .alpha(if (alreadyInPStore) 0.58f else 1f)
        .padding(horizontal = 16.dp, vertical = 12.dp)
        .testTag("installed_app_row_${app.packageName}")

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = rowModifier
    ) {
        if (iconBitmap != null) {
            Image(
                bitmap = iconBitmap,
                contentDescription = stringResource(R.string.cd_app_icon, app.label),
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
            )
        } else {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.neutralPillBg,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Apps,
                        contentDescription = stringResource(R.string.cd_app_icon, app.label),
                        tint = colors.secondaryText,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (alreadyInPStore) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = colors.segmentedTrack,
                        border = BorderStroke(1.dp, colors.cardBorder),
                        modifier = Modifier.testTag("installed_app_already_in_pstore_${app.packageName}")
                    ) {
                        Text(
                            text = stringResource(R.string.installed_picker_already_in_pstore),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.secondaryText,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (app.versionName.isNotBlank()) {
                Text(
                    text = "v${app.versionName.removePrefix("v").removePrefix("V")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
