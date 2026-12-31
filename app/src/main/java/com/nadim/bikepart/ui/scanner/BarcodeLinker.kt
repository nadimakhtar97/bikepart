package com.nadim.bikepart.ui.scanner

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.stock.StockHealthIndicator
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun BarcodeLinker(shop: ShopSnapshot, code: String, busy: Boolean,
    cancel: () -> Unit, onChange: () -> Unit, save: (BarcodeTarget, Long?) -> Unit) {
    var query by rememberSaveable(code) { mutableStateOf("") }
    var selectedId by rememberSaveable(code) { mutableStateOf<String?>(null) }
    var selectedKind by rememberSaveable(code) { mutableStateOf(BarcodeTargetKind.Product.name) }
    var confirmedRevision by rememberSaveable(code) { mutableStateOf<Long?>(null) }
    var limit by rememberSaveable(code, query) { mutableIntStateOf(30) }
    val selected = selectedId?.let { BarcodeTarget(BarcodeTargetKind.valueOf(selectedKind), it) }
        ?.takeIf { BuildConfig.PRODUCT_TEMPLATES_ENABLED || it.kind != BarcodeTargetKind.Template }
    val owner = shop.barcodeAliases.find { it.namespace == "external" && it.code == code }
    val conflict = owner != null && selected != null && owner.target != selected
    ShopSection(stringResource(R.string.barcode_link_section)) {
        Text(stringResource(R.string.exact_barcode, code))
        Text(stringResource(R.string.barcode_link_note))
        owner?.let { Text(stringResource(R.string.current_target, shop.barcodeTargetLabel(it.target))) }
        ShopSearchField(
            query, { query = it; selectedId = null; onChange() },
            stringResource(R.string.barcode_find_target), enabled = !busy
        )
        val products = shop.products.filter { it.availableForSelection && (it.title.contains(query, true) || it.sku.contains(query, true)) }
        val templates = if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) shop.templates.filter { !it.retired && it.catalog.title.contains(query, true) } else emptyList()
        val targets = products.map { BarcodeTarget(BarcodeTargetKind.Product, it.id) to stringResource(R.string.product, it.title) } +
            templates.map { BarcodeTarget(BarcodeTargetKind.Template, it.id) to stringResource(R.string.template, it.catalog.title) }
        if (targets.isNotEmpty()) ShopListGroup {
            targets.take(limit).forEachIndexed { index, (target, label) ->
                val supporting: String
                val meta: String?
                val status: (@Composable () -> Unit)?
                val icon: Int
                if (target.kind == BarcodeTargetKind.Product) {
                    val product = products.single { it.id == target.id }
                    supporting = shop.categories.single { it.id == product.categoryId }.name
                    meta = stringResource(
                        R.string.pieces_3,
                        indianNumber(product.quantity),
                        indianNumber(product.priceRupees)
                    )
                    icon = R.drawable.ic_stock
                    status = { StockHealthIndicator(product) }
                } else {
                    val template = templates.single { it.id == target.id }
                    supporting = shop.categories.single { it.id == template.catalog.categoryId }.name
                    meta = null
                    icon = R.drawable.ic_template
                    status = null
                }
                ShopListRow(
                    title = label,
                    // Similar part names can differ only at the end; never hide
                    // the distinguishing text before a barcode is reassigned.
                    wrapText = true,
                    supporting = supporting,
                    meta = meta,
                    icon = icon,
                    status = status,
                    selected = target == selected,
                    role = androidx.compose.ui.semantics.Role.RadioButton,
                    actionLabel = "Select $label",
                    enabled = !busy,
                    onClick = {
                        selectedId = target.id; selectedKind = target.kind.name; confirmedRevision =
                        owner?.revision; onChange()
                    },
                    position = ShopListPosition(index, minOf(targets.size, limit)),
                )
            }
        }
        if (targets.size > limit) ShopSecondaryButton(onClick = { limit += 30 }, enabled = !busy) { Text(stringResource(R.string.barcode_show_more)) }
        if (targets.isEmpty()) Text(stringResource(if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) R.string.barcode_no_targets else R.string.barcode_no_product_targets))
        selected?.takeIf { target ->
            when (target.kind) {
                BarcodeTargetKind.Product -> products.any { it.id == target.id }
                BarcodeTargetKind.Template -> BuildConfig.PRODUCT_TEMPLATES_ENABLED && templates.any { it.id == target.id }
            }
        }?.let { target ->
            Text(stringResource(R.string.selected_target, shop.barcodeTargetLabel(target)))
            if (conflict) Text(stringResource(R.string.conflict_this_barcode_already_belongs_to, shop.barcodeTargetLabel(requireNotNull(owner).target), shop.barcodeTargetLabel(target)))
            ShopPrimaryButton(if (conflict) stringResource(R.string.barcode_confirm_reassignment) else stringResource(R.string.barcode_save_link), enabled = !busy) {
                if (BuildConfig.PRODUCT_TEMPLATES_ENABLED || target.kind == BarcodeTargetKind.Product) save(target, confirmedRevision)
            }
        }
        ShopSecondaryButton(onClick = cancel, enabled = !busy, modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.barcode_cancel_link)) }
    }
}

@Composable
internal fun ShopSnapshot.barcodeTargetLabel(target: BarcodeTarget): String = when (target.kind) {
    BarcodeTargetKind.Product -> products.find { it.id == target.id }?.title
        ?: stringResource(R.string.product_unavailable)
    BarcodeTargetKind.Template -> if (!BuildConfig.PRODUCT_TEMPLATES_ENABLED) stringResource(R.string.product_template_disabled_target)
        else templates.find { it.id == target.id }?.let {
        stringResource(R.string.template, it.catalog.title)
    } ?: stringResource(R.string.template_unavailable)
}
