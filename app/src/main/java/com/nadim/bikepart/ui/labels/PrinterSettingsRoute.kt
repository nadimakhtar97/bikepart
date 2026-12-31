package com.nadim.bikepart.ui.labels

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.printing.*
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.theme.ShopSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Selection is local to this installation. A failed read or write never implies a usable printer. */
@Composable
internal fun PrinterSettingsRoute(shop: ShopSnapshot, model: ShopViewModel, busy: Boolean) {
    val context = LocalContext.current
    val session = remember(model, shop.datasetId) { model.printerSession(shop) }
    var selection by remember(session) { mutableStateOf<SelectionState?>(null) }
    var failed by remember(session) { mutableStateOf(false) }
    var attempt by remember(session) { mutableIntStateOf(0) }
    LaunchedEffect(session, attempt) {
        try {
            selection = withContext(Dispatchers.IO) {
                val active = checkNotNull(session)
                if (attempt > 0) active.select()
                active.read()
            }
            if (attempt > 0) Timber.d("step=printer_selection outcome=saved")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
            Timber.w("step=printer_selection outcome=blocked reason=storage_or_access")
        }
    }
    LabelPage(busy, title = R.string.printer_settings, action = {
        when {
            selection == SelectionState.Selected -> Text(stringResource(R.string.printer_selected),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            selection == SelectionState.Newer -> Text(stringResource(R.string.printer_newer))
            selection != null || failed -> ShopPrimaryButton(stringResource(R.string.printer_use), enabled = !busy) {
                failed = false
                selection = null
                attempt++
            }
            else -> CircularProgressIndicator()
        }
    }) {
        ShopGroup {
            PrinterHeading(R.drawable.ic_phone, R.string.printer_phone)
            val printer = PrintProfiles.te244
            for ((label, value) in listOf(
                R.string.printer_model to "TSC ${printer.model}",
                R.string.printer_connection to printer.transport,
                R.string.printer_resolution to stringResource(R.string.printer_dpi, printer.dpi),
                R.string.printer_language to printer.protocol,
            )) {
                LabelPair(stringResource(label), value)
                HorizontalDivider()
            }
            Text(stringResource(R.string.printer_fixed))
            if (failed || selection == SelectionState.Invalid) {
                Text(stringResource(if (failed) R.string.printer_failed else R.string.printer_invalid),
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        ShopGroup {
            PrinterHeading(R.drawable.ic_settings, R.string.printer_calibration)
            Text(stringResource(R.string.printer_calibrate))
        }
        ShopGroup {
            PrinterHeading(R.drawable.ic_inventory, R.string.printer_default)
            val saved = shop.labelPreferences
            Text(stringResource(R.string.copies, stringResource(saved.media.label), context.copyQuantity(saved.copies)))
            Text(stringResource(R.string.printer_change))
        }
        Text(stringResource(R.string.printer_local))
    }
}

@Composable
internal fun PrinterHeading(@androidx.annotation.DrawableRes icon: Int, @androidx.annotation.StringRes title: Int, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
        Icon(painterResource(icon), contentDescription = null, tint = color)
        Text(stringResource(title), Modifier.semantics { heading() }, color = color, style = MaterialTheme.typography.titleMedium)
    }
}
