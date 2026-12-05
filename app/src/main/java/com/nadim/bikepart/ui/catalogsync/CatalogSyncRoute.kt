package com.nadim.bikepart.ui.catalogsync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.nadim.bikepart.CatalogSyncOverview
import com.nadim.bikepart.R
import com.nadim.bikepart.StockSyncOverview
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.sync.CATALOG_PERMISSION_REVOKED
import com.nadim.bikepart.sync.CatalogConflictReview
import com.nadim.bikepart.sync.CatalogDecision
import com.nadim.bikepart.sync.canResumeAfterStockGrant
import com.nadim.bikepart.sync.toCatalogMap
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPanel
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopTextField
import com.nadim.bikepart.ui.theme.ShopSpacing
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
internal fun CatalogSyncRoute(
    shop: ShopSnapshot,
    sync: CatalogSyncOverview,
    stockSync: StockSyncOverview,
    busy: Boolean,
    deviceDesignationId: String,
    onAssignOfflineCheckout: (String, Map<String, Long>, Boolean, () -> Unit, () -> Unit) -> Unit,
    onRetryStockChange: (com.nadim.bikepart.shop.StockSyncOutboxRow) -> Unit,
    onReconcileOfflineSale: (String, () -> Unit, () -> Unit) -> Unit,
    onRetireOfflineCheckout: (Boolean, () -> Unit, () -> Unit) -> Unit,
    onDecision: (CatalogConflictReview, CatalogDecision) -> Unit,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(stringResource(R.string.catalog_sync), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            val activeProducts = shop.products.filterNot { it.archived }.sortedBy { it.title.lowercase() }
            val context = LocalContext.current
            val existingDesignation = stockSync.activeOfflineDesignationId
                ?: shop.offlineStockAllocations.values.firstOrNull { it.designationId.isNotBlank() }?.designationId.orEmpty()
            var targetDesignation by rememberSaveable(shop.datasetId, existingDesignation) { mutableStateOf(existingDesignation) }
            val quantities = remember(shop.revision) {
                mutableStateMapOf<String, String>().apply {
                    activeProducts.forEach { product ->
                        put(product.id, (shop.offlineStockAllocations[product.id]?.remaining ?: 0L).toString())
                    }
                }
            }
            var confirmReplacement by rememberSaveable { mutableStateOf(false) }
            var confirmRetirement by rememberSaveable { mutableStateOf(false) }
            val conflicts = sync.reviews?.let { it.size + sync.permissionConflicts.size } ?: sync.localConflicts
            val lastSync = sync.lastSuccessfulSync?.let { DateFormat.getDateTimeInstance().format(Date(it)) }
            ShopGroup(spacing = ShopSpacing.small) {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    Text(pluralStringResource(R.plurals.catalog_pending_changes, sync.pending, sync.pending))
                    Text(pluralStringResource(R.plurals.catalog_conflict_count, conflicts, conflicts))
                    Text(stringResource(R.string.catalog_last_sync, lastSync ?: stringResource(R.string.catalog_never_synced)))
                    if (sync.localOnlyProducts > 0) Text(pluralStringResource(
                        R.plurals.catalog_local_products, sync.localOnlyProducts, sync.localOnlyProducts,
                    ))
                }
            }
            ShopGroup(spacing = ShopSpacing.small) {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    ShopSectionHeader(stringResource(R.string.stock_sync_title))
                    Text(pluralStringResource(R.plurals.stock_sync_pending, stockSync.pending, stockSync.pending))
                    Text(pluralStringResource(R.plurals.stock_sync_offline_sales_pending,
                        stockSync.pendingOfflineSales, stockSync.pendingOfflineSales))
                    Text(pluralStringResource(R.plurals.stock_sync_conflicts, stockSync.conflicts.size, stockSync.conflicts.size))
                    if (stockSync.conflicts.isEmpty()) {
                        Text(stringResource(R.string.stock_sync_no_conflicts))
                    } else {
                        val member = LocalShopMembership.current
                        ShopListGroup {
                            stockSync.conflicts.forEachIndexed { index, row ->
                                ShopListPanel(ShopListPosition(index, stockSync.conflicts.size)) {
                                    val title = shop.products.firstOrNull { it.id == row.productId }?.title
                                        ?: if (row.kind == "sale") stringResource(R.string.stock_sync_sale)
                                        else stringResource(R.string.product_unavailable)
                                    Text(stringResource(R.string.stock_sync_conflict_item, title,
                                        row.conflict.orEmpty(), row.remoteBalance?.takeIf { it >= 0 }?.let(::indianNumber)
                                            ?: stringResource(R.string.stock_sync_balance_unknown)))
                                    if (row.canResumeAfterStockGrant(member)) ShopSecondaryButton(
                                        onClick = { onRetryStockChange(row) }, enabled = !busy,
                                    ) {
                                        Text(stringResource(R.string.stock_sync_retry_after_access))
                                    }
                                }
                            }
                        }
                        Text(stringResource(R.string.stock_sync_conflict_help), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (stockSync.offlineSaleReviews.isNotEmpty()) ShopGroup(spacing = ShopSpacing.small) {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    ShopSectionHeader(stringResource(R.string.stock_sync_offline_review_title))
                    ShopListGroup {
                        stockSync.offlineSaleReviews.forEachIndexed { index, review ->
                            ShopListPanel(ShopListPosition(index, stockSync.offlineSaleReviews.size)) {
                                val payload = remember(review.saleId, review.payloadJson) {
                                    runCatching { JSONObject(review.payloadJson) }.getOrNull()
                                }
                                Text(stringResource(R.string.stock_sync_offline_review_receipt, review.saleId),
                                    style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.stock_sync_offline_review_actor, review.actorUid))
                                payload?.optJSONArray("lines")?.let { lines ->
                                    for (index in 0 until lines.length()) {
                                        val line = lines.optJSONObject(index) ?: continue
                                        val productId = line.optString("productId")
                                        val title =
                                            shop.products.firstOrNull { it.id == productId }?.title
                                                ?: stringResource(R.string.product_unavailable)
                                        Text(stringResource(R.string.stock_sync_offline_review_line,
                                            title, indianNumber(line.optLong("quantity"))))
                                    }
                                    Text(stringResource(R.string.stock_sync_offline_review_total,
                                        indianNumber(payload.optLong("totalRupees"))))
                                }
                                ShopPrimaryButton(stringResource(R.string.stock_sync_offline_review_confirm), enabled = !busy) {
                                    onReconcileOfflineSale(review.saleId, {}, {})
                                }
                            }
                        }
                    }
                }
            }
            ShopGroup(spacing = ShopSpacing.small) {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    ShopSectionHeader(stringResource(R.string.offline_stock_allocation_title))
                    Text(stringResource(R.string.offline_stock_allocation_help))
                    if (shop.products.size > 450) Text(stringResource(R.string.offline_stock_product_limit))
                    when (val active = stockSync.activeOfflineDesignationId) {
                        null -> Text(stringResource(R.string.offline_stock_active_loading))
                        "" -> Text(stringResource(R.string.offline_stock_active_none))
                        else -> {
                            Text(stringResource(R.string.offline_stock_active_phone, active))
                            ShopSecondaryButton(onClick = { confirmRetirement = true },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !busy && stockSync.offlineSaleReviews.isEmpty()) {
                                Text(stringResource(R.string.offline_stock_retire_phone))
                            }
                            if (stockSync.offlineSaleReviews.isNotEmpty()) {
                                Text(stringResource(R.string.offline_stock_review_before_retire))
                            }
                        }
                    }
                    Text(stringResource(R.string.offline_stock_this_phone, deviceDesignationId))
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("phone code", deviceDesignationId))
                    }, enabled = !busy) {
                        Text(stringResource(R.string.offline_stock_copy_phone_code))
                    }
                    TextButton(onClick = { targetDesignation = deviceDesignationId }, enabled = !busy) {
                        Text(stringResource(R.string.offline_stock_use_this_phone))
                    }
                    ShopTextField(
                        value = targetDesignation,
                        onValueChange = { targetDesignation = it.trim() },
                        label = stringResource(R.string.offline_stock_target_phone),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        singleLine = true,
                    )
                    ShopListGroup {
                        activeProducts.forEachIndexed { index, product ->
                            ShopListPanel(ShopListPosition(index, activeProducts.size)) {
                                ShopTextField(
                                    value = quantities[product.id].orEmpty(),
                                    onValueChange = { value -> if (value.isEmpty() || value.all(Char::isDigit)) quantities[product.id] = value },
                                    label = stringResource(R.string.offline_stock_quantity_label, product.title),
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !busy,
                                    supporting = stringResource(R.string.offline_stock_on_hand, indianNumber(product.quantity)),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                )
                            }
                        }
                    }
                    ShopPrimaryButton(stringResource(R.string.offline_stock_save_allocation),
                        enabled = !busy && shop.products.size <= 450 && targetDesignation.isNotBlank() && activeProducts.all { product ->
                            quantities[product.id]?.toLongOrNull()?.let { it <= product.quantity } == true
                        }) {
                        val values = activeProducts.associate { it.id to requireNotNull(quantities[it.id]?.toLongOrNull()) }
                        val reducesHeldStock = activeProducts.any { product ->
                            (shop.offlineStockAllocations[product.id]?.remaining ?: 0L) > values.getValue(product.id)
                        }
                        if (shop.offlineStockAllocations.values.any {
                                it.remaining > 0 && it.designationId != targetDesignation
                            } || reducesHeldStock || stockSync.pendingOfflineSales > 0
                        ) confirmReplacement = true
                        else onAssignOfflineCheckout(targetDesignation, values, false, {}, {})
                    }
                }
            }
            if (confirmRetirement) AlertDialog(
                onDismissRequest = { if (!busy) confirmRetirement = false },
                title = { Text(stringResource(R.string.offline_stock_retire_confirmation_title)) },
                text = { Text(stringResource(R.string.offline_stock_retire_confirmation_help)) },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        confirmRetirement = false
                        onRetireOfflineCheckout(true, {}, {})
                    }) { Text(stringResource(R.string.offline_stock_retire_confirmation_confirm)) }
                },
                dismissButton = {
                    TextButton(enabled = !busy, onClick = { confirmRetirement = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
            if (confirmReplacement) AlertDialog(
                onDismissRequest = { if (!busy) confirmReplacement = false },
                title = { Text(stringResource(R.string.offline_stock_replace_title)) },
                text = { Text(stringResource(R.string.offline_stock_replace_help)) },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        confirmReplacement = false
                        val values = activeProducts.associate { it.id to requireNotNull(quantities[it.id]?.toLongOrNull()) }
                        onAssignOfflineCheckout(targetDesignation, values, true, {}, {})
                    }) { Text(stringResource(R.string.offline_stock_continue)) }
                },
                dismissButton = {
                    TextButton(enabled = !busy, onClick = { confirmReplacement = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
            val unmatched = shop.products.filter { it.id in sync.cutoverProductIds }
            if (unmatched.isNotEmpty()) ShopGroup(spacing = ShopSpacing.small) {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    ShopSectionHeader(stringResource(R.string.catalog_cutover_review))
                    Text(stringResource(R.string.catalog_cutover_review_help))
                    ShopListGroup {
                        unmatched.forEachIndexed { index, product ->
                            ShopListRow(
                                title = product.title,
                                supporting = shop.categories.single { it.id == product.categoryId }.name,
                                position = ShopListPosition(index, unmatched.size),
                            )
                        }
                    }
                }
            }
            if (sync.reviews == null) Text(stringResource(R.string.catalog_review_connect))
            if (conflicts == 0 && sync.reviews != null) Text(stringResource(R.string.catalog_no_conflicts))
            val reviews = sync.reviews.orEmpty()
            val displayedConflicts = reviews.size + sync.permissionConflicts.size
            if (displayedConflicts > 0) ShopListGroup {
                sync.permissionConflicts.forEachIndexed { index, mutation ->
                    ShopListPanel(ShopListPosition(index, displayedConflicts)) {
                        Text(stringResource(
                            if (mutation.conflict == CATALOG_PERMISSION_REVOKED) R.string.catalog_access_revoked
                            else R.string.catalog_access_denied,
                        ))
                        mutation.edits().forEach { edit ->
                            Text(edit.after.catalogName() ?: edit.before.orEmpty().catalogName()
                                ?: stringResource(R.string.catalog_record))
                        }
                    }
                }
                reviews.forEachIndexed { index, review ->
                    val position = ShopListPosition(index + sync.permissionConflicts.size, displayedConflicts)
                    CatalogConflictCard(shop, review, busy, position) { decision ->
                        onDecision(review, decision)
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogConflictCard(
    shop: ShopSnapshot,
    review: CatalogConflictReview,
    busy: Boolean,
    position: ShopListPosition,
    onDecision: (CatalogDecision) -> Unit,
) {
    ShopListPanel(position) {
        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            ShopSectionHeader(stringResource(
                if (review.possibleDuplicate) R.string.catalog_possible_duplicate else R.string.catalog_competing_edit,
            ))
            for (duplicate in review.duplicates) {
                Text(stringResource(R.string.catalog_matching_product, duplicate.catalogName().orEmpty(), duplicate["sku"].toString()))
            }
            for (edit in review.mutation.edits()) {
                val current = review.current[edit.key].orEmpty()
                val proposed = edit.after.catalogReviewFields()
                val before = edit.before.orEmpty().catalogReviewFields()
                val confirmed = current.catalogReviewFields()
                Text(current.catalogName() ?: edit.after.catalogName() ?: stringResource(R.string.catalog_record),
                    style = MaterialTheme.typography.titleSmall)
                for ((field, value) in proposed) {
                    if (edit.before != null && value == before[field]) continue
                    Text(catalogFieldLabel(field), style = MaterialTheme.typography.titleSmall)
                    if (edit.before != null) {
                        Text(stringResource(R.string.catalog_confirmed_value, catalogValue(shop, field, confirmed[field])))
                    }
                    Text(stringResource(R.string.catalog_proposed_value, catalogValue(shop, field, value)))
                }
            }
            ShopPrimaryButton(stringResource(
                if (review.possibleDuplicate) R.string.catalog_keep_both else R.string.catalog_use_proposal,
            ), enabled = !busy) { onDecision(CatalogDecision.Proposed) }
            ShopSecondaryButton(onClick = { onDecision(CatalogDecision.Confirmed) },
                modifier = Modifier.fillMaxWidth(), enabled = !busy,
            ) {
                Text(stringResource(
                    if (review.possibleDuplicate) R.string.catalog_keep_local else R.string.catalog_keep_confirmed,
                ))
            }
        }
    }
}

private fun Map<String, Any?>.catalogReviewFields(): Map<String, Any?> {
    val details = (get("details") as? String)?.let { JSONObject(it).toCatalogMap() }.orEmpty()
    return (this + details) - setOf("details", "id", "version", "priceVersion", "priceOperationId", "photo")
}

private fun Map<String, Any?>.catalogName(): String? =
    (get("details") as? String)?.let { JSONObject(it).optString("title") }
        ?: (get("name") ?: get("code")) as? String

@Composable
private fun catalogFieldLabel(field: String): String = stringResource(when (field) {
    "title" -> R.string.title
    "description" -> R.string.catalog_compare_description
    "category" -> R.string.category_2
    "price" -> R.string.selling_price_2
    "quantity" -> R.string.opening_stock
    "threshold" -> R.string.catalog_compare_threshold
    "locations" -> R.string.catalog_compare_locations
    "models" -> R.string.catalog_compare_fitment
    "name" -> R.string.catalog_compare_name
    "sku" -> R.string.catalog_compare_sku
    "values" -> R.string.catalog_compare_attributes
    "history" -> R.string.product_historical_attributes
    "fields" -> R.string.product_fields
    "required" -> R.string.required
    "type" -> R.string.field_type
    "make" -> R.string.make
    "code", "namespace" -> R.string.catalog_compare_barcode
    "target", "product" -> R.string.catalog_compare_product
    "definition" -> R.string.catalog_compare_attribute
    "archived", "retired" -> R.string.catalog_compare_status
    "kind" -> R.string.catalog_compare_barcode_target
    "unit" -> R.string.catalog_compare_unit
    else -> R.string.catalog_record
})

@Composable
private fun catalogValue(shop: ShopSnapshot, field: String, value: Any?): String {
    val empty = stringResource(R.string.catalog_value_empty)
    fun name(id: String) = shop.categories.firstOrNull { it.id == id }?.name
        ?: shop.models.firstOrNull { it.id == id }?.name
        ?: shop.makes.firstOrNull { it.id == id }?.name
        ?: shop.locations.firstOrNull { it.id == id }?.name
        ?: shop.attributes.firstOrNull { it.id == id }?.name
        ?: shop.options.firstOrNull { it.id == id }?.name
        ?: shop.products.firstOrNull { it.id == id }?.title
        ?: shop.templates.firstOrNull { it.id == id }?.catalog?.title
        ?: id
    fun display(item: Any?): String = when (item) {
        is List<*> -> item.joinToString { display(it) }
        is Map<*, *> -> item.entries.joinToString { (key, value) ->
            val fieldValue = display(value)
            if (key in setOf("text", "decimal", "choices")) fieldValue else "${name(key.toString())} · $fieldValue"
        }
        null -> ""
        is String -> name(item)
        else -> item.toString()
    }
    return when {
        value is Boolean -> stringResource(if (value) R.string.catalog_value_yes else R.string.catalog_value_no)
        field == "price" && value is Long -> stringResource(R.string.rupee_amount, indianNumber(value))
        field in setOf("title", "description", "name", "code", "unit") -> value?.toString().orEmpty()
        else -> display(value)
    }.ifEmpty { empty }
}
