package com.nadim.bikepart.ui.scanner

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ProductTemplate
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.SnapshotIdentity
import com.nadim.bikepart.ui.stock.StockHealthIndicator
import com.nadim.bikepart.ui.theme.ShopSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class BarcodeMatches(val snapshot: ShopSnapshot, val query: String,
    val products: List<Product>, val templates: List<ProductTemplate>)

@Composable
private fun rememberBarcodeMatches(shop: ShopSnapshot, query: String): BarcodeMatches? {
    val result by produceState<BarcodeMatches?>(null, SnapshotIdentity(shop), query) {
        value = null
        value = withContext(Dispatchers.Default) {
            // Keep the existing exact substring/SKU semantics and order.
            val products = shop.products.filter { it.availableForSelection && (it.title.contains(query, true) || it.sku.contains(query, true)) }
            val templates = if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) shop.templates.filter { !it.retired && it.catalog.title.contains(query, true) } else emptyList()
            BarcodeMatches(shop, query, products, templates)
        }
    }
    return result?.takeIf { it.snapshot === shop && it.query == query }
}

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
        val matches = rememberBarcodeMatches(shop, query)
        if (matches == null) Text(stringResource(R.string.search_searching))
        else {
            val products = matches.products
            val templates = matches.templates
            val total = products.size + templates.size
            val shown = minOf(total, limit)
            fun select(target: BarcodeTarget) {
                selectedId = target.id; selectedKind = target.kind.name
                confirmedRevision = owner?.revision; onChange()
            }
            // Format strings and create semantics only for the displayed page,
            // rather than all 50,000 targets on the main thread.
            if (total > 0) ShopListGroup {
                products.take(limit).forEachIndexed { index, product ->
                    val target = BarcodeTarget(BarcodeTargetKind.Product, product.id)
                    BarcodeTargetRow(target, selected, stringResource(R.string.product, product.title),
                        shop.categories.single { it.id == product.categoryId }.name,
                        stringResource(R.string.pieces_3, indianNumber(product.quantity), indianNumber(product.priceRupees)),
                        R.drawable.ic_stock, { StockHealthIndicator(product) }, busy, ShopListPosition(index, shown)) { select(target) }
                }
                templates.take((limit - products.size).coerceAtLeast(0)).forEachIndexed { index, template ->
                    val target = BarcodeTarget(BarcodeTargetKind.Template, template.id)
                    BarcodeTargetRow(target, selected, stringResource(R.string.template, template.catalog.title),
                        shop.categories.single { it.id == template.catalog.categoryId }.name,
                        null, R.drawable.ic_template, null, busy, ShopListPosition(products.size + index, shown)) { select(target) }
                }
            }
            if (total > limit) ShopSecondaryButton(onClick = { limit += 30 }, enabled = !busy) { Text(stringResource(R.string.barcode_show_more)) }
            if (total == 0) Text(stringResource(if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) R.string.barcode_no_targets else R.string.barcode_no_product_targets))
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
        }
        ShopSecondaryButton(onClick = cancel, enabled = !busy, modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.barcode_cancel_link)) }
    }
}

@Composable
private fun BarcodeTargetRow(target: BarcodeTarget, selected: BarcodeTarget?, label: String,
    supporting: String, meta: String?, icon: Int, status: (@Composable () -> Unit)?, busy: Boolean,
    position: ShopListPosition, onClick: () -> Unit) {
    ShopListRow(title = label,
        // Similar part names may differ only at the end; preserve complete identity.
        wrapText = true, supporting = supporting, meta = meta, icon = icon, status = status,
        selected = target == selected, role = androidx.compose.ui.semantics.Role.RadioButton,
        actionLabel = "Select $label", enabled = !busy, onClick = onClick, position = position)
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
