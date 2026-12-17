package com.nadim.bikepart.ui.backups

import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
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
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_shop_backups), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (BuildConfig.BUILD_TYPE != "staging") DriveBackupControls(model, shop.revision)
            LocalBackupControls(
                localCapture, shop.revision, busy,
                error.takeUnless { recoveryExport }, saved && !recoveryExport,
                model::captureBackup, model::saveBackupCopy,
            )
            if (recoveryCapture != null) {
                LocalBackupControls(
                    recoveryCapture, shop.revision, busy,
                    error.takeIf { recoveryExport }, saved && recoveryExport,
                    model::captureBackup, model::saveBackupCopy,
                    recovery = true,
                )
            }
        }
    }
}
