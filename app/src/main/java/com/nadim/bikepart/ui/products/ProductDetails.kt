package com.nadim.bikepart.ui.products

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.sync.ShopRole
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.SellingPriceSyncStatus
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.appliesTo
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.missingRequired
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.catalog.attributeDisplay
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ProductPhoto
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.stock.StockHealthIndicator
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun ProductDetails(shop: ShopSnapshot, product: Product, onEdit: () -> Unit, onManage: () -> Unit, loadPhoto: PhotoLoader,
    busy: Boolean, onCopy: () -> Unit, onTemplate: () -> Unit, onCorrection: (CorrectionKind) -> Unit, onArchive: () -> Unit,
    onReceive: () -> Unit, onLabels: () -> Unit, sellingPriceStatus: SellingPriceSyncStatus?,
    correctionHistory: @Composable () -> Unit,
    onDelete: () -> Unit = {},
    onRestore: () -> Unit = {},
) {
    var confirmDelete by rememberSaveable(product.id) { mutableStateOf(false) }
    val access = LocalShopMembership.current
    val canEdit = access.allows(Screen.Edit)
    val canReceive = access.allows(Screen.Arrival)
    val canLabel = access.allows(Screen.Labels)
    val canReadBuyingPrices = access?.role == com.nadim.bikepart.sync.ShopRole.Admin
    if (confirmDelete && product.availableForSelection && canEdit) AlertDialog(
        onDismissRequest = { if (!busy) confirmDelete = false },
        title = { Text(stringResource(R.string.product_lifecycle_delete_confirm)) },
        text = { Text(stringResource(R.string.product_lifecycle_delete_desc), modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = { confirmDelete = false; onDelete() }, enabled = !busy,
                modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) {
                Text(stringResource(R.string.product_lifecycle_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = { confirmDelete = false }, enabled = !busy,
                modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.cancel)) }
        },
    )
    val colors = MaterialTheme.colorScheme
    // At large system text the photo would squeeze the title into a narrow column.
    val stackHeader = LocalDensity.current.fontScale >= 1.5f
    val summary: @Composable ColumnScope.() -> Unit = {
        Text(product.title, style = MaterialTheme.typography.titleLarge)
        Text(shop.categories.single { it.id == product.categoryId }.name, style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.pieces, indianNumber(product.quantity)), style = MaterialTheme.typography.headlineSmall)
        if (canReadBuyingPrices) Text(stringResource(R.string.product_buying_price, indianNumber(product.buyingPriceRupees)), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.selling_price, indianNumber(product.priceRupees)), style = MaterialTheme.typography.titleMedium)
        val statusLabel = when (sellingPriceStatus) {
            SellingPriceSyncStatus.Pending -> R.string.selling_price_sync_pending
            SellingPriceSyncStatus.Conflict -> R.string.selling_price_sync_conflict
            null -> null
        }
        if (statusLabel != null) Text(
            stringResource(statusLabel),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Spacer(Modifier.height(2.dp))
        if (product.deleted) Text(stringResource(R.string.product_lifecycle_deleted), style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        else if (product.archived) Text(stringResource(R.string.product_archived_label), style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        else StockHealthIndicator(product)
    }
    Surface(shape = MaterialTheme.shapes.medium, color = colors.primary.copy(alpha = .08f).compositeOver(colors.surface)) {
        if (stackHeader) Column(Modifier
            .fillMaxWidth()
            .padding(ShopSpacing.content),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
            ProductPhoto(product.photo, loadPhoto, Modifier.size(96.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp), content = summary)
        } else Row(Modifier
            .fillMaxWidth()
            .padding(ShopSpacing.content), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
            ProductPhoto(product.photo, loadPhoto, Modifier.size(104.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp), content = summary)
        }
    }
    if (product.additionalPhotos.isNotEmpty()) {
        ShopSection(stringResource(R.string.photos_gallery)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                items(listOfNotNull(product.photo) + product.additionalPhotos) { reference ->
                    ProductPhoto(reference, loadPhoto, Modifier.size(160.dp))
                }
            }
        }
    }
    if (product.availableForSelection && canEdit) ShopPrimaryButton(stringResource(R.string.product_edit_details), enabled = !busy, onClick = onEdit)
    if (shop.missingRequired(product.id).isNotEmpty()) Text(stringResource(R.string.product_catalog_incomplete), style = MaterialTheme.typography.bodyMedium)
    if (product.availableForSelection && access.allows(Screen.Correction)) {
        ShopSectionHeader(stringResource(R.string.product_correct_stock))
        ShopListGroup {
            CorrectionKind.entries.forEachIndexed { index, kind ->
                ShopListRow(
                    stringResource(R.string.correction_record, stringResource(kind.label).lowercase()),
                    supporting = when (kind) {
                        CorrectionKind.PhysicalCount -> stringResource(R.string.product_physical_count_supporting)
                        CorrectionKind.Damage -> stringResource(R.string.product_damage_supporting)
                        CorrectionKind.Loss -> stringResource(R.string.product_loss_supporting)
                    },
                    icon = R.drawable.ic_inventory,
                    enabled = !busy,
                    onClick = { onCorrection(kind) },
                    position = ShopListPosition(index, CorrectionKind.entries.size)
                )
            }
        }
    }
    ShopSection(stringResource(R.string.product_details_section)) {
        Text(product.description.ifBlank { stringResource(R.string.product_no_description) }, style = MaterialTheme.typography.bodyLarge)
        val attributes = shop.attributes.filter { it.appliesTo(product.categoryId, product.id) && (!it.retired || it.id in product.attributes) }
        if (attributes.isNotEmpty()) ShopListGroup {
            attributes.forEachIndexed { index, definition ->
                val value = product.attributes[definition.id]
                val display = if (value == null && definition.required && !definition.retired) stringResource(R.string.required_missing) else attributeDisplay(shop, value)
                val fieldName = if (definition.retired) stringResource(R.string.retired_suffix_2, definition.name) else definition.name
                val supportingText = if (value != null && definition.unit.isNotBlank())
                    stringResource(R.string.formatted_values_2, display, definition.unit)
                else display
                ShopListRow(
                    fieldName,
                    supporting = supportingText,
                    position = ShopListPosition(index, attributes.size),
                    minHeight = 56.dp
                )
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        val opening = shop.openings[product.id]
        Text(stringResource(R.string.opening_stock_pieces, indianNumber(opening?.quantity ?: 0L)), style = MaterialTheme.typography.bodyMedium)
        if (opening != null && canReadBuyingPrices) {
            Text(stringResource(R.string.opening_buying_price, indianNumber(opening.buyingPriceRupees)), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (product.historicalAttributes.isNotEmpty()) ShopSection(stringResource(R.string.product_historical_attributes)) {
        ShopListGroup {
            product.historicalAttributes.forEachIndexed { index, (_, definitionId, value) ->
                val definition = shop.attributes.single { it.id == definitionId }
                val display = attributeDisplay(shop, value)
                val supportingText = if (definition.unit.isNotBlank()) stringResource(R.string.formatted_values_2, display, definition.unit) else display
                ShopListRow(
                    definition.name,
                    supporting = supportingText,
                    position = ShopListPosition(index, product.historicalAttributes.size),
                    minHeight = 56.dp
                )
            }
        }
    }
    if (product.deleted) ShopSection(stringResource(R.string.product_lifecycle_availability)) {
        Text(stringResource(R.string.product_lifecycle_deleted_desc), style = MaterialTheme.typography.bodyMedium)
        if (access?.role == ShopRole.Admin) ShopSecondaryButton(
            onClick = onRestore, enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget),
        ) { Text(stringResource(R.string.product_lifecycle_restore)) }
    }
    correctionHistory()
    FindingSummary(shop, product)
    if ((product.archived || product.deleted) && canLabel) ShopListRow(stringResource(R.string.product_preview_labels), supporting = stringResource(R.string.product_preview_labels_supporting),
        icon = R.drawable.ic_template, enabled = !busy, onClick = onLabels)
    if (product.availableForSelection && (canEdit || canReceive || canLabel)) {
        ShopSectionHeader(stringResource(R.string.product_actions))
        val labelIndex = if (canReceive) 1 else 0
        val editIndex = labelIndex + if (canLabel) 1 else 0
        val count = editIndex + if (canEdit) 3 else 0
        ShopListGroup {
            if (canReceive) ShopListRow(stringResource(R.string.product_receive_stock), supporting = stringResource(R.string.product_receive_stock_supporting),
                icon = R.drawable.ic_inventory, enabled = !busy, onClick = onReceive, position = ShopListPosition(0, count))
            if (canLabel) ShopListRow(stringResource(R.string.product_preview_labels), supporting = stringResource(R.string.product_preview_labels_supporting),
                icon = R.drawable.ic_template, enabled = !busy, onClick = onLabels, position = ShopListPosition(labelIndex, count))
            if (canEdit) ShopListRow(stringResource(R.string.scanner_copy_catalog), supporting = stringResource(R.string.product_copy_catalog_supporting),
                icon = R.drawable.ic_add, enabled = !busy, onClick = onCopy, position = ShopListPosition(editIndex, count))
            if (canEdit) ShopListRow(stringResource(R.string.product_create_template), supporting = stringResource(R.string.product_create_template_supporting),
                icon = R.drawable.ic_template, enabled = !busy, onClick = onTemplate, position = ShopListPosition(editIndex + 1, count))
            if (canEdit) ShopListRow(
                stringResource(R.string.product_manage_fields),
                supporting = stringResource(R.string.product_manage_fields_supporting),
                icon = R.drawable.ic_settings, enabled = !busy, onClick = onManage, position = ShopListPosition(editIndex + 2, count))
        }
        if (canEdit) ShopSection(stringResource(R.string.product_lifecycle_availability)) {
            Text(stringResource(R.string.product_lifecycle_delete_desc), style = MaterialTheme.typography.bodyMedium)
            ShopSecondaryButton(
                onClick = { confirmDelete = true }, enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget),
            ) { Text(stringResource(R.string.product_lifecycle_delete)) }
        }
        if (canEdit) ShopSection(stringResource(R.string.product_archive_section)) {
            Text(stringResource(R.string.product_archive_desc), style = MaterialTheme.typography.bodyMedium)
            ShopSecondaryButton(onClick = onArchive, enabled = !busy, modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.product_archive_btn)) }
        }
    }
}
