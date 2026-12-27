package com.nadim.bikepart.ui.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.nadim.bikepart.ui.components.ShopSectionHeader
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.R
import com.nadim.bikepart.diagnostics.SystemBugReportOutcome
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import androidx.compose.foundation.layout.fillMaxWidth
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun DeveloperOptionRoute(
    busy: Boolean,
    onFill: (onAdded: () -> Unit) -> Unit,
    allowTestTools: Boolean = com.nadim.bikepart.BuildConfig.BUILD_TYPE in listOf("debug", "staging") && !com.nadim.bikepart.BuildConfig.CONNECTED_STAGING,
    onExport: (() -> Unit)? = null,
    onCaptureSystemBugReport: (() -> Unit)? = null,
    systemBugReportOutcome: SystemBugReportOutcome? = null,
    onShareCaptured: (() -> Unit)? = null,
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    var added by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.developer_option)
    val action = stringResource(R.string.developer_add_dummy_data)

    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title, showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (onExport != null) {
                ShopSectionHeader(
                    stringResource(R.string.diagnostics_title),
                    supporting = stringResource(R.string.diagnostics_scope),
                )
                ShopPrimaryButton(
                    label = stringResource(R.string.diagnostics_export),
                    enabled = !busy,
                    onClick = onExport,
                )
            }
            if (onCaptureSystemBugReport != null) {
                ShopSectionHeader(
                    stringResource(R.string.system_bug_report_title),
                    supporting = stringResource(R.string.system_bug_report_steps),
                )
                Text(
                    stringResource(R.string.system_bug_report_privacy),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ShopSecondaryButton(
                    enabled = !busy,
                    onClick = onCaptureSystemBugReport,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.system_bug_report_capture)) }
                val status = when (systemBugReportOutcome) {
                    SystemBugReportOutcome.SettingsOpened -> R.string.system_bug_report_captured
                    SystemBugReportOutcome.SettingsUnavailable -> R.string.system_bug_report_settings_unavailable
                    SystemBugReportOutcome.CaptureFailed -> R.string.system_bug_report_capture_failed
                    SystemBugReportOutcome.SnapshotUnavailable -> R.string.system_bug_report_snapshot_unavailable
                    else -> null
                }
                if (status != null) Text(
                    stringResource(status),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (onShareCaptured != null) ShopPrimaryButton(
                    label = stringResource(R.string.system_bug_report_share_captured),
                    enabled = !busy,
                    onClick = onShareCaptured,
                )
            }
            if (allowTestTools) {
                ShopSectionHeader(
                    stringResource(R.string.developer_restricted),
                    supporting = stringResource(R.string.developer_scope),
                )
                ShopPrimaryButton(
                    label = stringResource(R.string.developer_fill_dummy_data),
                    enabled = !busy,
                    onClick = { confirm = true },
                )
                if (added) {
                    Text(
                        stringResource(R.string.developer_dummy_data_added),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                PrTestBuilds(busy)
            }
        }
    }
    if (confirm && allowTestTools) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(action) },
            text = { Text(stringResource(R.string.developer_dummy_data_details)) },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        confirm = false
                        added = false
                        onFill { added = true }
                    },
                ) { Text(action) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
