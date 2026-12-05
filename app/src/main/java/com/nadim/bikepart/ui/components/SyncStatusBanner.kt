package com.nadim.bikepart.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R

sealed class SyncBannerState {
    data object Hidden : SyncBannerState()
    data object OfflineLocal : SyncBannerState()
    data class Syncing(val message: String? = null) : SyncBannerState()
    data class Pending(val count: Int) : SyncBannerState()
    data class Conflicts(val count: Int) : SyncBannerState()
    data class Revoked(val count: Int) : SyncBannerState()
    data class Synced(val lastSyncMillis: Long?) : SyncBannerState()
}

@Composable
fun SyncStatusBanner(
    state: SyncBannerState,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = state !is SyncBannerState.Hidden,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        val (containerColor, contentColor, icon, text) = when (state) {
            SyncBannerState.Hidden -> return@AnimatedVisibility
            SyncBannerState.OfflineLocal -> Quad(
                MaterialTheme.colorScheme.surfaceVariant,
                MaterialTheme.colorScheme.onSurfaceVariant,
                Icons.Default.CloudOff,
                stringResource(R.string.sync_banner_offline_local),
            )
            is SyncBannerState.Syncing -> Quad(
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer,
                Icons.Default.Sync,
                state.message ?: stringResource(R.string.sync_banner_connecting),
            )
            is SyncBannerState.Pending -> Quad(
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.colorScheme.onSecondaryContainer,
                Icons.Default.Sync,
                stringResource(R.string.sync_banner_pending, state.count),
            )
            is SyncBannerState.Conflicts -> Quad(
                MaterialTheme.colorScheme.errorContainer,
                MaterialTheme.colorScheme.onErrorContainer,
                Icons.Default.Warning,
                stringResource(R.string.sync_banner_conflicts, state.count),
            )
            is SyncBannerState.Revoked -> Quad(
                MaterialTheme.colorScheme.errorContainer,
                MaterialTheme.colorScheme.onErrorContainer,
                Icons.Default.Warning,
                stringResource(R.string.sync_banner_revoked, state.count),
            )
            is SyncBannerState.Synced -> Quad(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                MaterialTheme.colorScheme.onSurfaceVariant,
                Icons.Default.CheckCircle,
                stringResource(R.string.sync_banner_synced),
            )
        }

        Surface(
            color = containerColor,
            contentColor = contentColor,
            modifier = modifier
                .fillMaxWidth()
                .testTag("sync_status_banner")
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
            tonalElevation = 1.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state is SyncBannerState.Syncing) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(16.dp)
                            .testTag("sync_indicator"),
                        strokeWidth = 2.dp,
                        color = contentColor,
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = text,
                        modifier = Modifier.size(18.dp),
                        tint = contentColor,
                    )
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
