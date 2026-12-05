package com.nadim.bikepart.ui.backups

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.material3.Scaffold
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.shop.LocalCapture
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun BackupsRoute(
    model: com.nadim.bikepart.ShopViewModel,
    shop: ShopSnapshot,
    localCapture: LocalCapture?,
    recoveryCapture: LocalCapture?,
    busy: Boolean,
    error: String?,
    saved: Boolean,
    recoveryExport: Boolean,
) {
    val restorePreview by model.localRestorePreview.collectAsStateWithLifecycle()
    val warningPending by model.localRestoreWarningPending.collectAsStateWithLifecycle()

    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_shop_backups), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            DriveBackupControls(model, shop.revision)
            LocalBackupControls(
                capture = localCapture,
                currentRevision = shop.revision,
                busy = busy,
                error = error.takeUnless { recoveryExport },
                saved = saved && !recoveryExport,
                onCapture = model::captureBackup,
                onSave = model::saveBackupCopy,
                recovery = false,
                onInspectBackup = model::inspectLocalBackup,
                restorePreview = restorePreview,
                warningPending = warningPending,
                onConfirmRestore = model::confirmLocalRestore,
                onCancelRestore = model::cancelLocalRestorePreview,
            )
            if (recoveryCapture != null) {
                LocalBackupControls(
                    capture = recoveryCapture,
                    currentRevision = shop.revision,
                    busy = busy,
                    error = error.takeIf { recoveryExport },
                    saved = saved && recoveryExport,
                    onCapture = model::captureBackup,
                    onSave = model::saveBackupCopy,
                    recovery = true,
                )
            }
        }
    }
}
