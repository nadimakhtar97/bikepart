package com.nadim.bikepart.ui.scanner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.BarcodeHistoryReader
import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.ScanTarget
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.copyCatalog
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.prefillTemplate
import com.nadim.bikepart.shop.resolveScan
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopTextField
import java.util.concurrent.atomic.AtomicBoolean

enum class ScanPurpose(val label: Int) { Sale(R.string.sale), Receiving(R.string.title_receive_stock), Catalog(R.string.create_product), ProductDetail(R.string.product_detail) }

internal fun ShopMembership.canScan(purpose: ScanPurpose): Boolean = when (purpose) {
    ScanPurpose.Sale -> allows(ShopPermission.Checkout)
    ScanPurpose.Receiving -> allows(ShopPermission.ReceiveStock)
    ScanPurpose.Catalog, ScanPurpose.ProductDetail -> true
}

/**
 * Accept one result from the current camera attempt so late frames cannot replace a
 * selection after manual search or a rescan. A sale still needs a quantity and explicit
 * add. Receiving opens the arrival form before any stock changes.
 */
@Composable
internal fun ContextualScanner(shop: ShopSnapshot, purpose: ScanPurpose, busy: Boolean, error: ShopError?,
    camera: ScanCameraContent, manual: () -> Unit, onChange: () -> Unit, add: (String, String) -> Unit,
    receive: (String) -> Unit, open: (String) -> Unit, copy: (CatalogDraft) -> Unit, cart: Cart? = null,
    barcodeHistory: BarcodeHistoryReader, link: (String, BarcodeTarget, Long?, () -> Unit) -> Unit,
    visible: () -> Boolean = { true }) {
    val membership = LocalShopMembership.current
    val canEdit = membership.allows(Screen.Edit)
    val generation by barcodeHistory.shopGeneration.collectAsStateWithLifecycle()
    var raw by rememberSaveable { mutableStateOf<String?>(null) }
    var transportError by rememberSaveable { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var quantity by rememberSaveable { mutableStateOf("") }
    var linking by rememberSaveable { mutableStateOf(false) }
    // Only the accepted result/error is restorable. A hidden scanner has no camera attempt.
    if (!visible()) return
    val running = raw == null && transportError == null
    val resolution = raw?.let { runCatching { shop.resolveScan(it) } }
    if (canEdit && linking && raw != null) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scrollableModifier = if (maxHeight != androidx.compose.ui.unit.Dp.Unspecified) Modifier.verticalScroll(rememberScrollState()) else Modifier
            Column(Modifier
                .fillMaxSize()
                .then(scrollableModifier)
                .padding(16.dp)) { BarcodeLinker(shop, requireNotNull(raw), busy, cancel = { linking = false; onChange() }, onChange = onChange,
                save = { target, revision -> link(requireNotNull(raw), target, revision) { linking = false } }) }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
    if (running) {
        key(attempt) {
            val accepting = remember { AtomicBoolean(true) }
            DisposableEffect(accepting) { onDispose { accepting.set(false) } }
            ScannerChrome(busy = busy, manual = {
                // Invalidate immediately, before navigation can leave the camera composed during a transition.
                accepting.set(false)
                attempt++
                manual()
            }) {
                camera({ value ->
                    if (visible() && accepting.compareAndSet(true, false)) {
                        raw = value; transportError = null; quantity = ""; onChange()
                    }
                }, { message ->
                    if (visible() && accepting.compareAndSet(true, false)) {
                        transportError = message; raw = null
                    }
                })
            }
        }
    } else {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scrollableModifier = if (maxHeight != androidx.compose.ui.unit.Dp.Unspecified) Modifier.verticalScroll(rememberScrollState()) else Modifier
            Column(Modifier
                .fillMaxSize()
                .then(scrollableModifier)
                .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ShopSecondaryButton(onClick = { attempt++; manual() }, enabled = !busy) { Text(stringResource(R.string.scanner_manual_search)) }
        Text(stringResource(R.string.scanner_recognition_paused), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        transportError?.let { ScannerErrorNotice(it) }
        resolution?.exceptionOrNull()?.let { failure ->
            val message = if (failure is com.nadim.bikepart.shop.ScanFailure) stringResource(failure.messageRes)
                else failure.message
            ScannerErrorNotice(message ?: stringResource(R.string.recognition_failed_use_manual_search_or))
        }
        raw?.takeIf { it.isNotEmpty() && !it.startsWith("bikepart:", ignoreCase = true) }?.let { code ->
            if (canEdit) ShopSecondaryButton(onClick = { linking = true; onChange() }, enabled = !busy,
                modifier = Modifier.heightIn(min = com.nadim.bikepart.ui.theme.ShopSpacing.touchTarget)) { Text(stringResource(R.string.scanner_link_barcode)) }
            if (generation != null && membership?.canScan(purpose) == true) {
                key(membership, generation, shop.datasetId, purpose, code) {
                    BarcodeAssignmentHistory(shop, code, purpose, barcodeHistory)
                }
            }
        }
        when (val target = resolution?.getOrNull()) {
            is ScanTarget.StockedProduct -> ShopSection(stringResource(R.string.scanner_scanned_product)) {
                Text(target.product.title, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Text(stringResource(R.string.on_hand_pieces, indianNumber(target.product.quantity)))
                when (purpose) {
                    ScanPurpose.Sale -> {
                        val line = cart?.lines?.find { it.productId == target.product.id }
                        Text(stringResource(R.string.unit_price, indianNumber(line?.quotedPriceRupees ?: target.product.priceRupees)))
                        ShopTextField(
                            quantity,
                            { quantity = it; onChange() },
                            stringResource(R.string.scanner_pieces_to_add),
                            enabled = !busy,
                            error = error?.takeIf { it.field == ProductField.CartQuantity }?.message,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        ShopPrimaryButton(stringResource(R.string.scanner_add_to_cart), enabled = !busy) { add(target.product.id, quantity) }
                    }
                    ScanPurpose.Receiving -> ShopPrimaryButton(stringResource(R.string.scanner_enter_qty_cost), enabled = !busy) { attempt++; receive(target.product.id) }
                    ScanPurpose.Catalog -> {
                        ShopPrimaryButton(stringResource(R.string.scanner_open_existing), enabled = !busy) { attempt++; open(target.product.id) }
                        if (canEdit) ShopSecondaryButton(modifier = Modifier.heightIn(min = com.nadim.bikepart.ui.theme.ShopSpacing.touchTarget), onClick = { attempt++; copy(shop.copyCatalog(target.product.id)) }, enabled = !busy) { Text(stringResource(R.string.scanner_copy_catalog)) }
                    }
                    ScanPurpose.ProductDetail -> {
                        //TODO
                    }
                }
            }
            is ScanTarget.Template -> if (!BuildConfig.PRODUCT_TEMPLATES_ENABLED) {
                ScannerErrorNotice(stringResource(R.string.product_templates_disabled_scan))
            } else if (purpose == ScanPurpose.Catalog) ShopSection(stringResource(R.string.scanner_scanned_template)) {
                Text(target.template.catalog.title)
                if (canEdit) ShopPrimaryButton(stringResource(R.string.scanner_use_template), enabled = !busy) { attempt++; copy(shop.prefillTemplate(target.template.id)) }
            } else ScannerErrorNotice(stringResource(R.string.scanner_template_only_note))
            null -> Unit
        }
        ShopSecondaryButton(modifier = Modifier.heightIn(min = com.nadim.bikepart.ui.theme.ShopSpacing.touchTarget), onClick = { attempt++; raw = null; transportError = null; quantity = ""; onChange() }, enabled = !busy) {
            Text(stringResource(R.string.scanner_resume))
        }
        }
        }
    }
    }
}

/** Keep scan failures readable until the user chooses to resume or search manually. */
@Composable
private fun ScannerErrorNotice(message: String) {
    Text(
        message,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** Decoration belongs to the screen, not the camera transport (including substituted cameras). */
@Composable
internal fun ScannerChrome(
    busy: Boolean,
    manual: () -> Unit,
    preview: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .background(MaterialTheme.colorScheme.scrim),
        ) {
            preview()
            ScannerGuide(Modifier.matchParentSize())
        }
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.scanner_position_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            ShopPrimaryButton(stringResource(R.string.scanner_manual_search), enabled = !busy, onClick = manual)
        }
    }
}

/** The frame guides alignment only. Recognition still uses the complete camera image. */
@Composable
private fun ScannerGuide(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.testTag("scanner-alignment-guide")) {
        val radius = size.minDimension * 0.30f
        val arm = radius * 0.30f
        for (x in listOf(-1f, 1f)) for (y in listOf(-1f, 1f)) {
            val corner = center + Offset(x * radius, y * radius)
            for (end in listOf(corner - Offset(x * arm, 0f), corner - Offset(0f, y * arm))) {
                drawLine(colors.primaryContainer, corner, end, 5.dp.toPx())
                drawLine(colors.onPrimaryContainer, corner, end, 3.dp.toPx())
            }
        }
    }
}
