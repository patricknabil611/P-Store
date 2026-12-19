package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.HiddenAppInfo
import com.example.ui.components.AppBrandIcon
import com.example.ui.theme.PStoreTheme

@Composable
fun HiddenAppsScreen(
    hiddenApps: List<HiddenAppInfo>,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onUnhideApp: (String) -> Unit,
    onUnhideAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onNavigateBack() }

    val colors = PStoreTheme.colors
    val cardRadius = if (colors.isDark) 20.dp else 22.dp
    val cardBorder = if (colors.isDark) BorderStroke(1.dp, colors.cardBorder) else null
    val cardElevation = if (colors.isDark) 0.dp else 2.dp
    val buttonRadius = if (colors.isDark) 14.dp else 20.dp

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            item(key = "hidden_apps_header") {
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
                            .testTag("hidden_apps_back_button")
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
                        text = stringResource(R.string.settings_section_hidden_apps),
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    if (hiddenApps.isNotEmpty()) {
                        TextButton(
                            onClick = onUnhideAll,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .testTag("hidden_apps_unhide_all_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_unhide_all),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accent
                            )
                        }
                    }
                }
            }

            if (hiddenApps.isEmpty()) {
                item(key = "hidden_apps_empty") {
                    Surface(
                        shape = RoundedCornerShape(cardRadius),
                        color = colors.card,
                        border = cardBorder,
                        shadowElevation = cardElevation,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("hidden_apps_empty_state")
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VisibilityOff,
                                contentDescription = null,
                                tint = colors.secondaryText,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.settings_hidden_apps_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.secondaryText,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            } else {
                item(key = "hidden_apps_list") {
                    Surface(
                        shape = RoundedCornerShape(cardRadius),
                        color = colors.card,
                        border = cardBorder,
                        shadowElevation = cardElevation,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            hiddenApps.forEachIndexed { index, hiddenApp ->
                                HiddenAppRow(
                                    hiddenApp = hiddenApp,
                                    buttonRadius = buttonRadius,
                                    onUnhide = { onUnhideApp(hiddenApp.repoKey) }
                                )
                                if (index < hiddenApps.lastIndex) {
                                    HorizontalDivider(
                                        color = colors.divider,
                                        modifier = Modifier.padding(horizontal = 16.dp)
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
private fun HiddenAppRow(
    hiddenApp: HiddenAppInfo,
    buttonRadius: androidx.compose.ui.unit.Dp,
    onUnhide: () -> Unit
) {
    val colors = PStoreTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("hidden_app_row_${hiddenApp.repoKey}")
    ) {
        if (hiddenApp.catalogApp != null) {
            AppBrandIcon(
                app = hiddenApp.catalogApp,
                size = 44.dp,
                cornerRadius = 13.dp
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = hiddenApp.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = hiddenApp.fullRepoName,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Surface(
                shape = RoundedCornerShape(13.dp),
                color = colors.neutralPillBg,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.VisibilityOff,
                        contentDescription = null,
                        tint = colors.secondaryText,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = hiddenApp.fullRepoName,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        OutlinedButton(
            onClick = onUnhide,
            shape = RoundedCornerShape(buttonRadius),
            border = BorderStroke(1.dp, colors.cardBorder),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier
                .heightIn(min = 44.dp)
                .testTag("unhide_app_${hiddenApp.repoKey}")
        ) {
            Text(
                text = stringResource(R.string.action_unhide),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.accent
            )
        }
    }
}
