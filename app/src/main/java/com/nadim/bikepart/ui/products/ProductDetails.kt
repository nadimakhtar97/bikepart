package com.nadim.bikepart.ui.products

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.sync.ShopRole
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.appliesTo
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.missingRequired
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.catalog.attributeDisplay
import com.nadim.bikepart.shop.DraftPhoto
import com.nadim.bikepart.ui.components.ProductPhotoViewer
import com.nadim.bikepart.ui.components.viewPhoto
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ProductPhoto
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.stock.StockHealthIndicator
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun ProductDetails(
    shop: ShopSnapshot, product: Product, loadPhoto: PhotoLoader, busy: Boolean,
    onCorrection: (CorrectionKind) -> Unit, onArchive: () -> Unit, onReceive: () -> Unit,
    onLabels: () -> Unit, threshold: @Composable () -> Unit = {}, history: @Composable () -> Unit = {},
    onDelete: () -> Unit = {}, onRestore: () -> Unit = {},
) {
    val access = LocalShopMembership.current
    val canEdit = access.allows(Screen.Edit)
    var confirmDelete by rememberSaveable(product.id, canEdit, product.availableForSelection) { mutableStateOf(false) }
    val canReceive = access.allows(Screen.Arrival)
    val canCorrect = access.allows(Screen.Correction)
    val canLabel = access.allows(Screen.Labels)
    val canReadBuyingPrices = access?.role == ShopRole.Admin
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
    // Photos and cost are private Admin data, even if a caller still holds an older snapshot.
    val photos = if (canReadBuyingPrices) (listOfNotNull(product.photo) + product.additionalPhotos)
        .map { DraftPhoto(reference = it) } else emptyList()
    // Hoist viewer and pager state so switching between a row and a stacked summary
    // does not close the viewer or forget the currently selected photo.
    var viewing by rememberSaveable(product.id, canReadBuyingPrices) { mutableStateOf<Int?>(null) }
    val pager = key(product.id, canReadBuyingPrices) { rememberPagerState { photos.size } }
    viewing?.let { ProductPhotoViewer(photos, it, loadPhoto, close = { viewing = null }) }
    val colors = MaterialTheme.colorScheme
    val summary: @Composable ColumnScope.() -> Unit = {
        Text(product.title, style = MaterialTheme.typography.titleLarge)
        Text(shop.categories.single { it.id == product.categoryId }.name, style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant)
        Spacer(Modifier.height(ShopSpacing.tiny))
        Text(stringResource(R.string.selling_price, indianNumber(product.priceRupees)), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.pieces, indianNumber(product.quantity)), style = MaterialTheme.typography.titleLarge)
        if (product.deleted) Text(stringResource(R.string.product_lifecycle_deleted), style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        else if (product.archived) Text(stringResource(R.string.product_archived_label), style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        else StockHealthIndicator(product)
        if (canReadBuyingPrices) Text(stringResource(R.string.product_buying_price, indianNumber(product.buyingPriceRupees)),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerLow) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(ShopSpacing.content)) {
            // Keep the title and price full width at large system text or narrow windows.
            val stackHeader = LocalDensity.current.fontScale >= 1.5f || maxWidth < 280.dp
            if (stackHeader) Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                InlineProductGallery(photos, loadPhoto, pager, Modifier.fillMaxWidth()) { viewing = it }
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny), content = summary)
            } else Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.content), verticalAlignment = Alignment.Top) {
                InlineProductGallery(photos, loadPhoto, pager, Modifier.width(112.dp)) { viewing = it }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny), content = summary)
            }
        }
    }
    if (shop.missingRequired(product.id).isNotEmpty()) Text(stringResource(R.string.product_catalog_incomplete), style = MaterialTheme.typography.bodyMedium)
    ProductQuickActions(product, busy, canReceive, canCorrect, canLabel, onReceive, onCorrection, onLabels)
    FindingSummary(shop, product)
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
                    minHeight = 56.dp,
                    wrapText = true,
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
                    minHeight = 56.dp,
                    wrapText = true,
                )
            }
        }
    }
    threshold()
    history()
    // Availability changes belong below everyday work and history, not amongst stock actions.
    if (product.deleted) ShopSection(stringResource(R.string.product_lifecycle_availability)) {
        Text(stringResource(R.string.product_lifecycle_deleted_desc), style = MaterialTheme.typography.bodyMedium)
        if (access?.role == ShopRole.Admin) ShopSecondaryButton(
            onClick = onRestore, enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget),
        ) { Text(stringResource(R.string.product_lifecycle_restore)) }
    }
    if (product.availableForSelection && canEdit) {
        ShopSection(stringResource(R.string.product_archive_section)) {
            Text(stringResource(R.string.product_archive_desc), style = MaterialTheme.typography.bodyMedium)
            ShopSecondaryButton(onClick = onArchive, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.product_archive_btn))
            }
        }
        ShopSection(stringResource(R.string.product_lifecycle_availability)) {
            Text(stringResource(R.string.product_lifecycle_delete_desc), style = MaterialTheme.typography.bodyMedium)
            ShopSecondaryButton(
                onClick = { confirmDelete = true }, enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error),
            ) { Text(stringResource(R.string.product_lifecycle_delete)) }
        }
    }
}

/** One inline gallery (including the primary photo), with the same read-only fullscreen viewer. */
@Composable
private fun InlineProductGallery(
    photos: List<DraftPhoto>, load: PhotoLoader, pager: PagerState, modifier: Modifier, onView: (Int) -> Unit,
) {
    if (photos.isEmpty()) {
        ProductPhoto(null, load, modifier.height(112.dp))
        return
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
        if (photos.size > 1) Text(stringResource(R.string.photos_gallery), style = MaterialTheme.typography.labelMedium)
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxWidth().height(112.dp).testTag("productDetailsGallery"),
            userScrollEnabled = photos.size > 1,
        ) { index ->
            ProductPhoto(photos[index].reference, load, Modifier.fillMaxSize().viewPhoto(index, onView))
        }
        Text(
            stringResource(R.string.photos_position, pager.currentPage.coerceIn(photos.indices) + 1, photos.size),
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

private data class ProductQuickAction(val label: String, val supporting: String, val icon: Int, val onClick: () -> Unit)

@Composable
private fun ProductQuickActions(
    product: Product, busy: Boolean, canReceive: Boolean, canCorrect: Boolean, canLabel: Boolean,
    onReceive: () -> Unit, onCorrection: (CorrectionKind) -> Unit, onLabels: () -> Unit,
) {
    val active = product.availableForSelection
    var choosingCorrection by rememberSaveable(product.id, active, canCorrect) { mutableStateOf(false) }
    val actions = buildList {
        if (active && canReceive) add(ProductQuickAction(
            stringResource(R.string.product_receive_stock), stringResource(R.string.product_receive_stock_supporting),
            R.drawable.ic_inventory, onReceive,
        ))
        if (active && canCorrect) add(ProductQuickAction(
            stringResource(R.string.product_correct_stock), stringResource(R.string.product_correct_stock_supporting),
            R.drawable.ic_inventory, { choosingCorrection = true },
        ))
        if (canLabel) add(ProductQuickAction(
            stringResource(R.string.product_preview_labels), stringResource(R.string.product_preview_labels_supporting),
            R.drawable.ic_template, onLabels,
        ))
    }
    if (actions.isNotEmpty()) {
        ShopSectionHeader(stringResource(R.string.product_actions))
        ShopListGroup {
            actions.forEachIndexed { index, action ->
                ShopListRow(action.label, supporting = action.supporting, icon = action.icon, enabled = !busy,
                    onClick = action.onClick, position = ShopListPosition(index, actions.size), wrapText = true)
            }
        }
    }
    if (choosingCorrection && active && canCorrect) AlertDialog(
        onDismissRequest = { if (!busy) choosingCorrection = false },
        title = { Text(stringResource(R.string.product_correct_stock)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ShopListGroup {
                    CorrectionKind.entries.forEachIndexed { index, kind ->
                        ShopListRow(
                            stringResource(R.string.correction_record, stringResource(kind.label).lowercase()),
                            supporting = stringResource(when (kind) {
                                CorrectionKind.PhysicalCount -> R.string.product_physical_count_supporting
                                CorrectionKind.Damage -> R.string.product_damage_supporting
                                CorrectionKind.Loss -> R.string.product_loss_supporting
                            }),
                            enabled = !busy, onClick = { choosingCorrection = false; onCorrection(kind) },
                            position = ShopListPosition(index, CorrectionKind.entries.size), wrapText = true,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { choosingCorrection = false }, enabled = !busy,
                modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.cancel)) }
        },
    )
}
