package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.installed.InstalledDeviceApp
import com.example.model.GitHubRepoCandidate
import com.example.model.RepoLookupUiState
import com.example.ui.theme.PStoreTheme
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepoLookupBottomSheet(
    lookupState: RepoLookupUiState,
    onAddCandidate: (InstalledDeviceApp, GitHubRepoCandidate) -> Unit,
    onPasteGitHubLinkInstead: (InstalledDeviceApp) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = PStoreTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pendingUnverifiedCandidate by remember { mutableStateOf<Pair<InstalledDeviceApp, GitHubRepoCandidate>?>(null) }

    pendingUnverifiedCandidate?.let { (app, candidate) ->
        AlertDialog(
            onDismissRequest = { pendingUnverifiedCandidate = null },
            containerColor = colors.card,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = colors.error,
                    modifier = Modifier.size(28.dp)
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.repo_lookup_unverified_confirm_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.primaryText
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.repo_lookup_unverified_confirm_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.secondaryText
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingUnverifiedCandidate = null
                        onAddCandidate(app, candidate)
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent
                    ),
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .testTag("confirm_unverified_add_button")
                ) {
                    Text(
                        text = stringResource(R.string.repo_lookup_add_anyway),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingUnverifiedCandidate = null },
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .testTag("cancel_unverified_add_button")
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.secondaryText)
                }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.primaryText
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
        ) {
            when (lookupState) {
                is RepoLookupUiState.Searching -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp)
                            .testTag("repo_lookup_searching")
                    ) {
                        CircularProgressIndicator(
                            color = colors.accent,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(34.dp)
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = stringResource(R.string.repo_lookup_searching),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.primaryText
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${lookupState.app.label} · ${lookupState.app.packageName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                is RepoLookupUiState.Result -> {
                    val app = lookupState.app
                    val buttonRadius = if (colors.isDark) 14.dp else 20.dp

                    Column {
                        Text(
                            text = app.label,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = colors.primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = app.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (!lookupState.noticeMessage.isNullOrBlank()) {
                        RateLimitNoticeBanner(message = lookupState.noticeMessage)
                    }

                    if (lookupState.candidates.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = colors.background,
                            border = BorderStroke(1.dp, colors.cardBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("repo_lookup_empty")
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 22.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.repo_lookup_none_found),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.primaryText
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.repo_lookup_none_found_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.secondaryText
                                )
                            }
                        }
                    } else {
                        // Signing key warning shown once on the result sheet
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = colors.bannerBackground,
                            border = BorderStroke(1.dp, colors.cardBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("repo_lookup_signing_warning")
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Info,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(16.dp)
                                )
                                Text(
                                    text = stringResource(R.string.repo_lookup_signing_warning),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.bannerText
                                )
                            }
                        }

                        lookupState.candidates.forEach { candidate ->
                            RepoCandidateCard(
                                candidate = candidate,
                                buttonRadius = buttonRadius,
                                onAddClicked = {
                                    if (candidate.isVerified) {
                                        onAddCandidate(app, candidate)
                                    } else {
                                        pendingUnverifiedCandidate = app to candidate
                                    }
                                }
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = { onPasteGitHubLinkInstead(app) },
                        shape = RoundedCornerShape(buttonRadius),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("paste_github_link_instead_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Link,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.repo_lookup_paste_link_instead),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primaryText
                        )
                    }
                }

                RepoLookupUiState.Idle -> Unit
            }
        }
    }
}

@Composable
private fun RepoCandidateCard(
    candidate: GitHubRepoCandidate,
    buttonRadius: androidx.compose.ui.unit.Dp,
    onAddClicked: () -> Unit
) {
    val colors = PStoreTheme.colors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.background,
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("repo_candidate_card_${candidate.repoKey}")
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = candidate.fullRepoName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                VerificationBadge(verified = candidate.isVerified)
            }

            if (candidate.description.isNotBlank()) {
                Text(
                    text = candidate.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Metadata row: stars · latest tag · APK Yes/No
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = formatStarCount(candidate.stars),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondaryText
                    )
                }

                Text(
                    text = candidate.latestReleaseTag?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.repo_lookup_no_release),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )

                Text(
                    text = if (candidate.hasApkAsset) {
                        stringResource(R.string.repo_lookup_apk_yes)
                    } else {
                        stringResource(R.string.repo_lookup_apk_no)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (candidate.hasApkAsset) colors.success else colors.secondaryText
                )
            }

            Button(
                onClick = onAddClicked,
                shape = RoundedCornerShape(buttonRadius),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .testTag("add_candidate_button_${candidate.repoKey}")
            ) {
                Text(
                    text = stringResource(R.string.repo_lookup_add_to_pstore),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun VerificationBadge(verified: Boolean) {
    val colors = PStoreTheme.colors
    val badgeColor = if (verified) colors.success else colors.secondaryText
    val bgColor = if (verified) {
        colors.success.copy(alpha = if (colors.isDark) 0.18f else 0.12f)
    } else {
        colors.segmentedTrack
    }
    val borderColor = if (verified) colors.success.copy(alpha = 0.4f) else colors.cardBorder
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        ) {
            if (verified) {
                Icon(
                    imageVector = Icons.Rounded.Verified,
                    contentDescription = null,
                    tint = badgeColor,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = if (verified) {
                    stringResource(R.string.repo_lookup_verified)
                } else {
                    stringResource(R.string.repo_lookup_unverified)
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = badgeColor,
                maxLines = 1
            )
        }
    }
}

private fun formatStarCount(stars: Int): String = when {
    stars >= 1_000_000 -> String.format(Locale.US, "%.1fM", stars / 1_000_000.0)
    stars >= 1_000 -> String.format(Locale.US, "%.1fk", stars / 1_000.0)
    else -> stars.toString()
}
