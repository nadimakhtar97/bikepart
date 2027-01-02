package com.nadim.bikepart.ui.stock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.CatalogSearch
import com.nadim.bikepart.shop.DecimalFilter
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ProductFilter
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.StockHealth
import com.nadim.bikepart.shop.exactDecimal
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.missingRequired
import com.nadim.bikepart.shop.stockHealth
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.ErrorSnackbar
import com.nadim.bikepart.ui.components.ErrorSnackbarHost
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ProductPhoto
import com.nadim.bikepart.ui.components.ShopChoiceChip
import com.nadim.bikepart.ui.components.SnapshotIdentity
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopRouteLazyColumn
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopMenuAction
import com.nadim.bikepart.ui.components.ShopOverflowMenu
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopTextField
import com.nadim.bikepart.ui.theme.ShopSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource

internal enum class StockOrder(val label: Int) {
    Catalog(R.string.stock_sort_catalog),
    Name(R.string.stock_sort_name),
    Quantity(R.string.stock_sort_quantity),
    Price(R.string.stock_sort_price);

    /** Sort the whole match set before paging. Ties retain the catalog order. */
    fun applyTo(matches: List<Product>): List<Product> = when (this) {
        Catalog -> matches
        Name -> matches.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        Quantity -> matches.sortedBy { it.quantity }
        Price -> matches.sortedBy { it.priceRupees }
    }
}

@Composable
private fun StockSort(order: StockOrder, onSelect: (StockOrder) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ShopSecondaryButton(onClick = { open = true }) {
            Text(stringResource(R.string.stock_sort, stringResource(order.label)))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            StockOrder.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.label)) },
                    leadingIcon = { RadioButton(selected = order == option, onClick = null) },
                    modifier = Modifier.semantics { selected = order == option },
                    onClick = {
                        open = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

private class PreparedCatalog(val snapshot: ShopSnapshot, val search: CatalogSearch)
private class CatalogResult(val snapshot: ShopSnapshot, val filter: ProductFilter, val order: StockOrder, val products: List<Product>)

@Composable
internal fun StockHealthIndicator(product: Product) {
    // The icon follows the state instead of repeating a neutral stock glyph.
    val icon = when (product.stockHealth) {
        StockHealth.LowStock -> R.drawable.ic_warning
        StockHealth.OutOfStock -> R.drawable.ic_no_stock
        StockHealth.InStock -> R.drawable.ic_stock
    }
    Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Icon(painterResource(icon), contentDescription = null)
        Text(stringResource(product.stockHealth.label), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Searchable manual choices remain bounded even with a large lookup catalog. */
@Composable
private fun SearchFilter(label: String, choices: List<Pair<String, String>>, selected: String?, onSelect: (String?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val selectedLabel = choices.find { it.first == selected }?.second ?: stringResource(R.string.any_2)
    ShopSecondaryButton(onClick = { open = true }, modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = ShopSpacing.touchTarget)) {
        Text(stringResource(R.string.formatted_text, label, selectedLabel))
    }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(label) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            ShopSearchField(query, { query = it }, stringResource(R.string.find, label))
            val matching = choices.filter { LookupNames.key(it.second).contains(LookupNames.key(query)) }
            LazyColumn(
                modifier = Modifier.heightIn(max = ShopSpacing.formWidth).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                item {
                    ShopListRow(
                        title = stringResource(R.string.any, label),
                        onClick = { onSelect(null); open = false; query = "" },
                        selected = selected == null,
                        position = ShopListPosition(0, matching.size + 1),
                        role = androidx.compose.ui.semantics.Role.RadioButton,
                    )
                }
                itemsIndexed(matching, key = { _, choice -> choice.first }) { index, (id, name) ->
                    ShopListRow(
                        title = name,
                        onClick = { onSelect(id); open = false; query = "" },
                        selected = id == selected,
                        role = androidx.compose.ui.semantics.Role.RadioButton,
                        position = ShopListPosition(index + 1, matching.size + 1),
                    )
                }
                if (matching.isEmpty()) item { Text(stringResource(R.string.no_matching_choices)) }
            }
        }
    }, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.shared_close)) } })
}

/**
 * Keep filters with the screen while the ViewModel supplies fresh shop snapshots.
 * Indexing and matching run in the background, so only show results for the current
 * snapshot and filter. An older match could show a stale balance.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StockSearch(shop: ShopSnapshot, initialHealth: String?, loadPhoto: PhotoLoader, onOpen: (String) -> Unit,
    busy: Boolean = false, onScan: () -> Unit = {}, onProductAction: (Product, String) -> Unit = { _, _ -> }, initialQuery: String = "",
    scroll: LazyListState, contentPadding: PaddingValues, bottomSpacing: Dp,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var make by rememberSaveable { mutableStateOf<String?>(null) }
    var model by rememberSaveable { mutableStateOf<String?>(null) }
    var location by rememberSaveable { mutableStateOf<String?>(null) }
    var health by rememberSaveable(initialHealth) { mutableStateOf(initialHealth?.let { StockHealth.valueOf(it) }) }
    var definition by rememberSaveable { mutableStateOf<String?>(null) }
    var decimal by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(StockOrder.Catalog) }
    var limit by rememberSaveable { mutableIntStateOf(40) }
    val decimalError = definition != null && decimal.isNotBlank() && runCatching { exactDecimal(decimal) }.isFailure
    val filter = ProductFilter(query, category, make?.takeUnless { it == "unknown" }, model, location?.takeUnless { it == "none" }, health,
        make == "unknown", location == "none", if (definition != null && decimal.isNotBlank() && !decimalError) DecimalFilter(requireNotNull(definition), decimal) else null)
    LaunchedEffect(filter, order) { limit = 40 }
    // A sync refresh can publish an equal but distinct snapshot. Compose's
    // structural keys must not leave a referentially checked result stale.
    val snapshotKey = SnapshotIdentity(shop)
    val prepared by produceState<PreparedCatalog?>(null, snapshotKey) {
        value = null
        value = withContext(Dispatchers.Default) { PreparedCatalog(shop, CatalogSearch(shop)) }
    }
    val search = prepared?.takeIf { it.snapshot === shop }?.search
    val results by produceState<CatalogResult?>(null, snapshotKey, search, filter, decimalError, order) {
        value = null
        val current = search
        if (current != null) value = withContext(Dispatchers.Default) {
            val matches = if (decimalError) emptyList() else current.find(filter)
            CatalogResult(shop, filter, order, order.applyTo(matches))
        }
    }
    val found = results?.takeIf { it.snapshot === shop && it.filter == filter && it.order == order }?.products
    val page = found?.take(limit).orEmpty()
    val access = LocalShopMembership.current
    ShopRouteLazyColumn(scroll, contentPadding, bottomSpacing) {
        item(key = "stock-header", contentType = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
                ShopSearchField(query, { query = it }, stringResource(R.string.search_products),
                    enabled = !busy, placeholder = stringResource(R.string.stock_search_hint),
                    scanLabel = stringResource(R.string.search_scan_stock), onScan = onScan,
                    clearOnExit = false)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    ShopChoiceChip(
                        label = stringResource(R.string.search_all_stock),
                        selected = health == null,
                        onClick = { health = null },
                    )
                    StockHealth.entries.forEach { state ->
                        ShopChoiceChip(
                            label = stringResource(state.label),
                            selected = health == state,
                            onClick = { health = if (health == state) null else state },
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    ShopSecondaryButton(onClick = { expanded = true }, modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) {
                        Icon(painterResource(R.drawable.ic_filter), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(ShopSpacing.small))
                        Text(stringResource(R.string.search_filters))
                    }
                    StockSort(order) { order = it }
                    if (query.isNotEmpty() || category != null || make != null || model != null || location != null || health != null || definition != null) TextButton(onClick = { query = ""; category = null; make = null; model = null; location = null; health = null; definition = null; decimal = "" },
                        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.search_clear_and_filters)) }
                }
                val active = listOfNotNull(
                    shop.categories.find { it.id == category }?.let { stringResource(R.string.formatted_text, stringResource(R.string.category_2), it.name) },
                    make?.let { id -> stringResource(R.string.make_2, shop.makes.find { it.id == id }?.name ?: stringResource(R.string.finding_unknown_fitment)) },
                    model?.let { id -> stringResource(R.string.model_2, shop.models.find { it.id == id }?.name.toString()) },
                    location?.let { id -> stringResource(R.string.location, shop.locations.find { it.id == id }?.name ?: stringResource(R.string.no_location_assigned)) },
                    definition?.let { id -> stringResource(R.string.formatted_text, shop.attributes.find { it.id == id }?.name ?: stringResource(R.string.decimal_field), decimal) })
                if (active.isNotEmpty()) Text(active.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (decimalError && !expanded) ErrorSnackbar(stringResource(R.string.search_decimal_error))
                if (found == null) {
                    Text(stringResource(R.string.search_searching), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                } else {
                    Text(pluralStringResource(R.plurals.matching_products, found.size, found.size), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (found.isEmpty()) {
                        ShopEmptyState(stringResource(R.string.manual_no_matching_title), stringResource(R.string.search_no_matching_desc), R.drawable.ic_stock)
                    }
                }
            }
        }
        // Keep the same segmented row positions within the admitted page. Only
        // visible and prefetched items compose and request their local photos.
        itemsIndexed(page, key = { _, product -> "product:${product.id}" }, contentType = { _, _ -> "product" }) { index, product ->
            val actions = buildList {
                if (access.allows(Screen.Edit)) add("edit")
                if (access.allows(Screen.Arrival)) add("receive")
                if (access.allows(Screen.Create)) add("copy")
                if (access.allows(Screen.Labels)) add("labels")
            }
            val menu: (@Composable () -> Unit)? = if (actions.isEmpty()) null else ({
                val items = actions.map { action ->
                    val (label, icon) = when (action) {
                        "edit" -> R.string.product_edit_details to R.drawable.ic_edit
                        "receive" -> R.string.product_receive_stock to R.drawable.ic_inventory
                        "copy" -> R.string.scanner_copy_catalog to R.drawable.ic_content_copy
                        else -> R.string.product_preview_labels to R.drawable.ic_qr_code_scanner
                    }
                    ShopMenuAction(stringResource(label), icon) { onProductAction(product, action) }
                }
                ShopOverflowMenu(stringResource(R.string.actions_for_2, product.title), items, enabled = !busy)
            })
            Box(Modifier.padding(
                top = if (index == 0) ShopSpacing.content else ListItemDefaults.SegmentedGap,
            )) {
                StockProductRow(shop, product, loadPhoto, enabled = !busy, menu = menu, compact = true,
                    position = ShopListPosition(index, page.size)) { onOpen(product.id) }
            }
        }
        if (found != null && found.size > limit) {
            item(key = "stock-more", contentType = "footer") {
                ShopSecondaryButton(
                    onClick = {
                        // If the footer alone is visible, anchoring by its key
                        // would jump past the newly admitted rows.
                        if (scroll.firstVisibleItemIndex == page.size + 1) {
                            scroll.requestScrollToItem(page.size)
                        }
                        limit += 40
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = ShopSpacing.content)
                        .heightIn(min = ShopSpacing.touchTarget),
                ) { Text(stringResource(R.string.search_show_more)) }
            }
        }
    }
    if (expanded) ModalBottomSheet(onDismissRequest = { expanded = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Box(Modifier.fillMaxWidth()) {
            ErrorSnackbarHost {
                Column(Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(ShopSpacing.content),
                    verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                  ShopSectionHeader(stringResource(R.string.search_catalog_filters))
                  TextButton(onClick = { category = null; make = null; model = null; location = null; health = null; definition = null; decimal = "" },
                      modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.search_clear_filters)) }
                  SearchFilter(stringResource(R.string.category_2), shop.categories.map { it.id to it.name }, category) { category = it; definition = null; decimal = "" }
                  SearchFilter(stringResource(R.string.make), listOf("unknown" to stringResource(R.string.finding_unknown_fitment)) + shop.makes.map { it.id to (if (it.retired) stringResource(R.string.retired_suffix_2, it.name) else it.name) }, make) { make = it; model = null }
                  if (make != "unknown") SearchFilter(stringResource(R.string.model), shop.models.filter { make == null || it.makeId == make }.map { item -> item.id to (shop.makes.single { it.id == item.makeId }.name + " · " + item.name + if (item.retired) stringResource(R.string.retired_suffix) else "") }, model) { model = it }
                  SearchFilter(stringResource(R.string.location_2), listOf("none" to stringResource(R.string.no_location_assigned)) + shop.locations.map { it.id to (if (it.retired) stringResource(R.string.retired_suffix_2, it.name) else it.name) }, location) { location = it }
                  SearchFilter(stringResource(R.string.decimal_field), shop.attributes.filter { it.type == AttributeType.Decimal && (category == null || it.categoryId == category) }.map { it.id to (it.name + " · " + it.unit + " · " + (it.productId?.let { id -> shop.products.find { it.id == id }?.title } ?: shop.categories.single { c -> c.id == it.categoryId }.name)) }, definition) { definition = it; decimal = "" }
                  if (definition != null) {
                      ErrorSnackbar(if (decimalError) stringResource(R.string.search_decimal_error) else null)
                      ShopTextField(
                          decimal, { decimal = it }, stringResource(R.string.search_exact_decimal),
                          error = if (decimalError) stringResource(R.string.search_decimal_error) else null,
                          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                      )
                  }
                  ShopPrimaryButton(stringResource(R.string.search_show_results), onClick = { expanded = false }, enabled = !decimalError)
                }
            }
        }
    }
}

@Composable
internal fun StockProductRow(shop: ShopSnapshot, product: Product, loadPhoto: PhotoLoader, enabled: Boolean = true, menu: (@Composable () -> Unit)? = null,
    position: ShopListPosition = ShopListPosition.Single, compact: Boolean = false, onOpen: () -> Unit) {
    val category = shop.categories.single { it.id == product.categoryId }.name
    val retiredSuffix = stringResource(R.string.retired_suffix)
    val locations = shop.locations.asSequence()
        .filter { it.id in product.locationIds }
        .sortedWith(compareBy({ it.retired }, { LookupNames.key(it.name) }))
        .map { it.name + if (it.retired) retiredSuffix else "" }
        .toList()
    val fitments = shop.models.asSequence()
        .filter { it.id in product.modelIds }
        .mapNotNull { model ->
            val make = shop.makes.find { it.id == model.makeId } ?: return@mapNotNull null
            val name = "${make.name} ${model.name}"
            val retired = make.retired || model.retired
            retired to name
        }
        .sortedWith(compareBy({ it.first }, { LookupNames.key(it.second) }))
        .map { (retired, name) -> name + if (retired) retiredSuffix else "" }
        .toList()
    val stackPhoto = LocalDensity.current.fontScale >= 1.5f
    val photo: @Composable () -> Unit = {
        ProductPhoto(product.photo, loadPhoto, Modifier.size(if (compact) 48.dp else 40.dp).clearAndSetSemantics {}, decodeSize = 160)
    }
    ShopListRow(
        title = product.title,
        position = position,
        counterRow = true,
        emphasizeMeta = compact,
        meta = if (compact) stringResource(R.string.rupee_amount, indianNumber(product.priceRupees)) else null,
        leading = if (stackPhoto) null else photo,
        status = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    pluralStringResource(
                        if (compact) R.plurals.stock_result_pieces else R.plurals.stock_row_quantity_price,
                        product.quantity.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        indianNumber(product.quantity),
                        stringResource(R.string.editor_price, indianNumber(product.priceRupees)),
                    ),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (stackPhoto) photo()
                StockFindingText(category)
                if (!compact || locations.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
                        Icon(
                            painterResource(R.drawable.ic_inventory),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        StockFindingText(
                            if (locations.isEmpty()) stringResource(R.string.no_location_assigned)
                            else stringResource(R.string.stock_result_locations, stockFindingPreview(locations)),
                        )
                    }
                }
                if (!compact || fitments.isNotEmpty()) StockFindingText(
                    label = if (fitments.isEmpty()) stringResource(R.string.finding_unknown_fitment)
                    else stringResource(R.string.stock_result_fitment, stockFindingPreview(fitments)),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (product.deleted) ShopStatusChip(stringResource(R.string.product_lifecycle_deleted))
                    else if (product.archived) ShopStatusChip(stringResource(R.string.shared_archived))
                    else if (product.stockHealth != StockHealth.InStock) {
                        ShopStatusChip(
                            stringResource(product.stockHealth.label), when (product.stockHealth) {
                                StockHealth.LowStock -> ShopStatusTone.Warning
                                StockHealth.OutOfStock -> ShopStatusTone.Danger
                                StockHealth.InStock -> ShopStatusTone.Neutral
                            }
                        )
                    }
                    if (shop.missingRequired(product.id).isNotEmpty()) {
                        ShopStatusChip(
                            stringResource(R.string.shared_catalog_incomplete),
                            ShopStatusTone.Accent
                        )
                    }
                }
            }
        },
        trailing = menu,
        onClick = onOpen,
        enabled = enabled,
        actionLabel = stringResource(R.string.stock_open_product, product.title),
        minHeight = 72.dp,
    )
}

@Composable
private fun StockFindingText(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun stockFindingPreview(names: List<String>): String {
    val visible = names.take(2).joinToString(" · ")
    val remaining = names.size - 2
    return if (remaining > 0) stringResource(R.string.stock_result_more_findings, visible, remaining) else visible
}
