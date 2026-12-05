package com.nadim.bikepart.ui.backups

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.nadim.bikepart.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.shop.LocalCapture
import com.nadim.bikepart.shop.RestorePreviewSummary
import com.nadim.bikepart.ui.components.ErrorSnackbar
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
internal fun LocalBackupControls(
    capture: LocalCapture?,
    currentRevision: Long,
    busy: Boolean,
    error: String?,
    saved: Boolean,
    onCapture: () -> Unit,
    onSave: (android.net.Uri, LocalCapture) -> Unit,
    recovery: Boolean = false,
    onInspectBackup: ((android.net.Uri) -> Unit)? = null,
    restorePreview: RestorePreviewSummary? = null,
    warningPending: Int = 0,
    onConfirmRestore: (() -> Unit)? = null,
    onCancelRestore: (() -> Unit)? = null,
) {
    var selectedPath by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf("") }
    var selectedRevision by rememberSaveable { mutableLongStateOf(0) }
    var selectedTime by rememberSaveable { mutableLongStateOf(0) }
    var showConfirmDialog by remember { mutableStateOf(false) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val path = selectedPath
        if (uri != null && path != null) onSave(uri, LocalCapture(File(path), selectedId, selectedRevision, selectedTime))
        selectedPath = null
    }

    val openZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && onInspectBackup != null) onInspectBackup(uri)
    }

    ShopSection(if (recovery) stringResource(R.string.local_backup_recovery_title) else stringResource(R.string.local_backup_title)) {
        Text(if (recovery) stringResource(R.string.local_backup_recovery_desc) else stringResource(R.string.local_backup_desc), style = MaterialTheme.typography.bodyMedium)
        Text(if (busy && !recovery) stringResource(R.string.local_backup_preparing) else capture?.let {
            stringResource(R.string.revision, if (recovery) stringResource(R.string.recovery_capture) else stringResource(R.string.local_capture_complete), it.revision, DateFormat.getDateTimeInstance().format(Date(it.capturedAt)))
        } ?: stringResource(R.string.local_backup_no_capture), style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (!recovery && capture != null && currentRevision > capture.revision) Text(stringResource(R.string.local_backup_newer_changes), style = MaterialTheme.typography.bodyMedium)
        if (error != null) ErrorSnackbar(error)
        if (saved) Text(if (recovery) stringResource(R.string.local_recovery_copy_saved) else stringResource(R.string.local_backup_copy_saved), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })

        if (!recovery) {
            ShopPrimaryButton(stringResource(R.string.local_backup_capture_btn), enabled = !busy, onClick = onCapture)
        }
        if (capture != null) {
            ShopSecondaryButton(enabled = !busy && selectedPath == null, onClick = {
                selectedPath = capture.file.path; selectedId = capture.id; selectedRevision = capture.revision; selectedTime = capture.capturedAt
                save.launch("shop-backup-${capture.id}.zip")
            }) { Text(if (recovery) stringResource(R.string.local_save_recovery_copy) else stringResource(R.string.local_save_copy)) }
        }

        if (!recovery && onInspectBackup != null) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(stringResource(R.string.offline_import_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ShopSecondaryButton(
                enabled = !busy,
                onClick = { openZip.launch(arrayOf("application/zip", "application/octet-stream")) },
                modifier = Modifier.fillMaxWidth().testTag("import_offline_backup_button"),
            ) {
                Text(stringResource(R.string.offline_import_backup_button))
            }
        }

        if (restorePreview != null && !recovery) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("restore_preview_card"),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.restore_preview_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        stringResource(
                            R.string.restore_preview_summary,
                            restorePreview.sourceRevision,
                            restorePreview.productCount,
                            restorePreview.supplierCount,
                            restorePreview.cartCount,
                            restorePreview.arrivalCount + restorePreview.correctionCount,
                            restorePreview.arrivalCount,
                            restorePreview.correctionCount,
                            restorePreview.photoCount,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    if (warningPending > 0) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(R.string.restore_preview_pending_warning, warningPending),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.restore_preview_shared_shop_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ShopPrimaryButton(
                            stringResource(R.string.restore_confirm_action),
                            enabled = !busy,
                            modifier = Modifier.weight(1f).testTag("restore_confirm_btn"),
                            onClick = { showConfirmDialog = true },
                        )
                        ShopSecondaryButton(
                            enabled = !busy,
                            modifier = Modifier.weight(1f).testTag("restore_cancel_btn"),
                            onClick = { onCancelRestore?.invoke() },
                        ) {
                            Text(stringResource(R.string.restore_preview_cancel))
                        }
                    }
                }
            }
        }
    }

    if (showConfirmDialog && restorePreview != null && onConfirmRestore != null) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            title = { Text(stringResource(R.string.restore_confirm_dialog_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.restore_confirm_dialog_body,
                        restorePreview.sourceRevision,
                        restorePreview.productCount,
                        restorePreview.arrivalCount + restorePreview.correctionCount,
                        restorePreview.cartCount,
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmDialog = false
                        onConfirmRestore()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.restore_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDialog = false }) {
                    Text(stringResource(R.string.restore_preview_cancel))
                }
            },
        )
    }
}
