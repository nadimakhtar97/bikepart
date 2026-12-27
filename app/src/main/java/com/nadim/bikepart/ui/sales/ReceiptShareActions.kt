package com.nadim.bikepart.ui.sales

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.R
import com.nadim.bikepart.receipt.AndroidReceiptShareLauncher
import com.nadim.bikepart.receipt.createReceiptImage
import com.nadim.bikepart.receipt.receiptShareDocument
import com.nadim.bikepart.receipt.receiptTextRequest
import com.nadim.bikepart.receipt.whatsappRecipient
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.theme.ShopSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Manual share is available only inside the authorized committed receipt route. No image or
 * text is launched during display, refresh, or receipt replay.
 */
@Composable
internal fun ReceiptShareActions(sale: Sale, launcher: AndroidReceiptShareLauncher? = null,
    canShareNow: () -> Boolean = { true }) {
    val context = LocalContext.current
    val activeLauncher = launcher ?: remember(context) { AndroidReceiptShareLauncher(context) }
    val scope = rememberCoroutineScope()
    val shareCurrent by rememberUpdatedState(canShareNow)
    val chooserTitle by rememberUpdatedState(stringResource(R.string.receipt_choose_app))
    var preparing by remember(sale.id) { mutableStateOf(false) }
    var notice by remember(sale.id) { mutableStateOf<Int?>(null) }
    var showAlternative by remember(sale.id) { mutableStateOf(false) }

    fun image(otherApp: Boolean) {
        if (preparing || !shareCurrent()) return
        preparing = true
        notice = null
        scope.launch {
            try {
                val attachment = withContext(Dispatchers.IO) {
                    receiptShareDocument(sale)?.let { createReceiptImage(context, it) }
                }
                if (attachment == null) {
                    notice = R.string.receipt_share_image_too_large
                    return@launch
                }
                if (!shareCurrent()) {
                    attachment.delete()
                    return@launch
                }
                val opened = if (otherApp) activeLauncher.openOtherImageChooser(
                    attachment.uri, chooserTitle
                ) else activeLauncher.openWhatsAppImage(attachment.uri)
                if (!opened) {
                    attachment.delete()
                    notice = R.string.receipt_share_image_missing
                    showAlternative = true
                } else {
                    showAlternative = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = R.string.receipt_share_image_too_large
            } finally {
                preparing = false
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        Text(stringResource(R.string.receipt_share_recipient_confirmation),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (whatsappRecipient(sale.customerPhone) != null) {
            ShopSecondaryButton(onClick = {
                if (!shareCurrent()) return@ShopSecondaryButton
                val request = runCatching { receiptTextRequest(sale) }.getOrNull()
                notice = when {
                    request == null -> R.string.receipt_share_text_too_large
                    !activeLauncher.openText(request) -> R.string.receipt_whatsapp_unavailable
                    else -> null
                }
            }, enabled = !preparing && canShareNow(), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.receipt_share_text))
            }
        }
        ShopSecondaryButton(onClick = { image(false) }, enabled = !preparing && canShareNow(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (preparing) R.string.receipt_share_image_preparing else R.string.receipt_share_image))
        }
        if (showAlternative) ShopSecondaryButton(onClick = { image(true) }, enabled = !preparing && canShareNow(),
            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.receipt_share_other_image)) }
        notice?.let { message ->
            Text(stringResource(message), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
