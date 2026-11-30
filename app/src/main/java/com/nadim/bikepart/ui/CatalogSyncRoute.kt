package com.nadim.bikepart.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.microsoft.fluentui.compose.Scaffold
import com.nadim.bikepart.CatalogSyncOverview
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.sync.CatalogConflictReview
import com.nadim.bikepart.sync.CatalogDecision
import com.nadim.bikepart.sync.toCatalogMap
import com.nadim.bikepart.ui.theme.ShopSpacing
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
internal fun CatalogSyncRoute(
    shop: ShopSnapshot,
    sync: CatalogSyncOverview,
    busy: Boolean,
    onDecision: (CatalogConflictReview, CatalogDecision) -> Unit,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(stringResource(R.string.catalog_sync), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            val conflicts = sync.reviews?.size ?: sync.localConflicts
            val lastSync = sync.lastSuccessfulSync?.let { DateFormat.getDateTimeInstance().format(Date(it)) }
            ShopListGroup {
                Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    Text(pluralStringResource(R.plurals.catalog_pending_changes, sync.pending, sync.pending))
                    Text(pluralStringResource(R.plurals.catalog_conflict_count, conflicts, conflicts))
                    Text(stringResource(R.string.catalog_last_sync, lastSync ?: stringResource(R.string.catalog_never_synced)))
                    if (sync.localOnlyProducts > 0) Text(pluralStringResource(
                        R.plurals.catalog_local_products, sync.localOnlyProducts, sync.localOnlyProducts,
                    ))
                }
            }
            val unmatched = shop.products.filter { it.id in sync.cutoverProductIds }
            if (unmatched.isNotEmpty()) ShopListGroup {
                Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    ShopSectionHeader(stringResource(R.string.catalog_cutover_review))
                    Text(stringResource(R.string.catalog_cutover_review_help))
                    unmatched.forEach { product ->
                        Text(product.title, style = MaterialTheme.typography.titleSmall)
                        Text(product.sku)
                    }
                }
            }
            when {
                sync.reviews == null -> Text(stringResource(R.string.catalog_review_connect))
                sync.reviews.isEmpty() -> Text(stringResource(R.string.catalog_no_conflicts))
                else -> sync.reviews.forEach { review ->
                    CatalogConflictCard(shop, review, busy) { decision -> onDecision(review, decision) }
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
    onDecision: (CatalogDecision) -> Unit,
) {
    ShopListGroup {
        Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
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
