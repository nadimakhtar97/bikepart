package com.nadim.bikepart.ui.products

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.Icon
import androidx.compose.material3.carousel.CarouselDefaults
import androidx.compose.material3.carousel.HorizontalUncontainedCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.heading
import com.nadim.bikepart.ui.theme.shopIconPainter
import com.nadim.bikepart.shop.StockHealth
import com.nadim.bikepart.shop.stockHealth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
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
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun ProductDetails(
    shop: ShopSnapshot, product: Product, loadPhoto: PhotoLoader, busy: Boolean,
    onCorrection: (CorrectionKind) -> Unit, onReceive: () -> Unit,
    onLabels: () -> Unit, threshold: @Composable () -> Unit = {},
) {
    val access = LocalShopMembership.current
    val canReceive = access.allows(Screen.Arrival)
    val canCorrect = access.allows(Screen.Correction)
    val canLabel = access.allows(Screen.Labels)
    val canReadBuyingPrices = access?.role == ShopRole.Admin
    // Managed photos follow catalog-read authority; legacy photos and costs remain Admin-only.
    val canReadPhotos = canReadBuyingPrices || (access != null && shop.managedPhotoMode)
    val photos = if (canReadPhotos) (listOfNotNull(product.photo) + product.additionalPhotos)
        .map { DraftPhoto(reference = it) } else emptyList()
    // An empty gallery ends the viewing session. A later catalog refresh must not reopen it.
    var viewing by rememberSaveable(product.id, canReadPhotos, photos.isNotEmpty()) { mutableStateOf<Int?>(null) }
    viewing?.let { ProductPhotoViewer(photos, it, loadPhoto, close = { viewing = null }) }

    key(product.id, canReadPhotos) {
        InlineProductGallery(photos, loadPhoto) { viewing = it }
    }
    val colors = MaterialTheme.colorScheme
    ShopGroup(modifier = Modifier.testTag("productDetailsCard"), spacing = ShopSpacing.small) {
        val tone = when {
            product.deleted -> ShopStatusTone.Danger
            product.archived -> ShopStatusTone.Neutral
            product.stockHealth == StockHealth.OutOfStock -> ShopStatusTone.Danger
            product.stockHealth == StockHealth.LowStock -> ShopStatusTone.Warning
            else -> ShopStatusTone.Success
        }
        val status = when {
            product.deleted -> R.string.product_lifecycle_deleted
            product.archived -> R.string.product_archived_label
            else -> product.stockHealth.label
        }
        val category = shop.categories.single { it.id == product.categoryId }.name
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 232.dp && LocalDensity.current.fontScale < 1.3f) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small),
                    verticalAlignment = Alignment.Top) {
                    ProductIdentity(product.title, category, Modifier.weight(1f))
                    ProductStockBadge(stringResource(status), tone)
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
                ProductIdentity(product.title, category)
                ProductStockBadge(stringResource(status), tone)
            }
        }
        val price = stringResource(R.string.rupee_amount, indianNumber(product.priceRupees))
        val quantity = stringResource(R.string.pieces, indianNumber(product.quantity))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Keep full whole-rupee values visible, including very large amounts and system fonts.
            if (maxWidth >= 250.dp && LocalDensity.current.fontScale < 1.5f && price.length <= 12 && quantity.length <= 15) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                    DetailMetric(price, stringResource(R.string.selling_price_2), Modifier.weight(1f))
                    VerticalDivider(Modifier.fillMaxHeight().padding(vertical = ShopSpacing.tiny), color = colors.outlineVariant)
                    DetailMetric(quantity, stringResource(R.string.product_stock_quantity_label), Modifier.weight(1f))
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                DetailMetric(price, stringResource(R.string.selling_price_2))
                DetailMetric(quantity, stringResource(R.string.product_stock_quantity_label))
            }
        }
        if (!product.availableForSelection) Text(stringResource(R.string.product_inactive_retained),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        if (shop.missingRequired(product.id).isNotEmpty()) Text(stringResource(R.string.product_catalog_incomplete), style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider(color = colors.outlineVariant)
        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
            if (canReadBuyingPrices) DetailField(stringResource(R.string.buying_price),
                stringResource(R.string.rupee_amount, indianNumber(product.buyingPriceRupees)),
                R.drawable.ic_payments, Modifier.testTag("detailBuyingPrice"))
            FindingSummary(shop, product)
            val attributes = shop.attributes.filter { it.appliesTo(product.categoryId, product.id) && (!it.retired || it.id in product.attributes) }
            if (attributes.isNotEmpty()) {
                attributes.forEach { definition ->
                    val value = product.attributes[definition.id]
                    val display = if (value == null && definition.required && !definition.retired) stringResource(R.string.required_missing) else attributeDisplay(shop, value)
                    val fieldName = if (definition.retired) stringResource(R.string.retired_suffix_2, definition.name) else definition.name
                    val supportingText = if (value != null && definition.unit.isNotBlank())
                        stringResource(R.string.formatted_values_2, display, definition.unit)
                    else display
                    DetailField(fieldName, supportingText, R.drawable.ic_category)
                }
            }
            val opening = shop.openings[product.id]
            DetailField(stringResource(R.string.opening_stock),
                stringResource(R.string.product_pieces_short, indianNumber(opening?.quantity ?: 0L)),
                R.drawable.ic_inventory, Modifier.testTag("detailOpeningStock"))
            if (opening != null && canReadBuyingPrices) {
                DetailField(stringResource(R.string.product_opening_cost_label),
                    stringResource(R.string.product_unit_cost, indianNumber(opening.buyingPriceRupees)), R.drawable.ic_payments)
            }
            threshold()
        }
        if (product.historicalAttributes.isNotEmpty()) {
            ShopSectionHeader(stringResource(R.string.product_historical_attributes))
            product.historicalAttributes.forEach { (_, definitionId, value) ->
                val definition = shop.attributes.single { it.id == definitionId }
                val display = attributeDisplay(shop, value)
                val supportingText = if (definition.unit.isNotBlank()) stringResource(R.string.formatted_values_2, display, definition.unit) else display
                DetailField(definition.name, supportingText)
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Text(stringResource(R.string.product_details_description_label), style = MaterialTheme.typography.titleMedium)
        Text(product.description.ifBlank { stringResource(R.string.product_no_description) }, style = MaterialTheme.typography.bodyMedium)
    }
    ProductQuickActions(product, busy, canReceive, canCorrect, canLabel, onReceive, onCorrection, onLabels)
}

@Composable
private fun DetailMetric(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ProductIdentity(title: String, category: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() })
        Text(category, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Healthy inventory has a positive green cue, not the theme's pink tertiary accent. */
@Composable
private fun ProductStockBadge(label: String, tone: ShopStatusTone) {
    val modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (tone != ShopStatusTone.Success) {
        ShopStatusChip(label, tone, modifier)
        return
    }
    val light = MaterialTheme.colorScheme.surface.luminance() > .5f
    val container = if (light) Color(0xFFD9EED6) else Color(0xFF174B28)
    val content = if (light) Color(0xFF145522) else Color(0xFFBDEBB9)
    Surface(modifier, shape = CircleShape, color = container, contentColor = content) {
        Row(Modifier.padding(horizontal = ShopSpacing.small, vertical = ShopSpacing.tiny),
            horizontalArrangement = Arrangement.spacedBy(ShopSpacing.tiny), verticalAlignment = Alignment.CenterVertically) {
            Icon(shopIconPainter(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(16.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Read-only data is compact at normal scale; long values and larger fonts wrap without clipping. */
@Composable
internal fun DetailField(label: String, value: String, icon: Int = R.drawable.ic_category,
    modifier: Modifier = Modifier) = DetailField(label, listOf(value), icon, modifier)

@Composable
internal fun DetailField(label: String, values: List<String>, icon: Int, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small),
        verticalAlignment = Alignment.Top) {
        Icon(shopIconPainter(icon), contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
        BoxWithConstraints(Modifier.weight(1f)) {
            if (maxWidth >= 200.dp && LocalDensity.current.fontScale < 1.5f) {
                Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    Text(label, Modifier.weight(1f), color = color, style = MaterialTheme.typography.bodyMedium)
                    Column(Modifier.weight(1.25f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
                        values.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
                    }
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
                Text(label, color = color, style = MaterialTheme.typography.bodyMedium)
                values.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
            }
        }
    }
}

/** Large photo-first hero; previews retain the bounded decoder and exact read-only viewer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InlineProductGallery(photos: List<DraftPhoto>, load: PhotoLoader, onView: (Int) -> Unit) {
    if (photos.isEmpty()) {
        ProductPhoto(null, load, Modifier.fillMaxWidth().height(112.dp).clip(MaterialTheme.shapes.large))
        return
    }
    val state = rememberCarouselState { photos.size }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        val current = state.currentItem.coerceIn(photos.indices)
        BoxWithConstraints(Modifier.fillMaxWidth().testTag("productDetailsGallery")) {
            val height = (maxWidth * 0.49f).coerceIn(160.dp, 240.dp)
            if (photos.size == 1) {
                ProductPhoto(photos[0].reference, load,
                    Modifier.fillMaxWidth().height(height).clip(MaterialTheme.shapes.large)
                        .viewPhoto(0, onView))
            } else {
                HorizontalUncontainedCarousel(
                    state = state, itemWidth = (maxWidth - 36.dp).coerceAtLeast(1.dp),
                    itemSpacing = ShopSpacing.small,
                    flingBehavior = CarouselDefaults.singleAdvanceFlingBehavior(state),
                    modifier = Modifier.fillMaxWidth().height(height),
                ) { index ->
                    ProductPhoto(photos[index].reference, load, Modifier.fillMaxSize()
                        .maskClip(MaterialTheme.shapes.large).viewPhoto(index, onView))
                }
            }
            val trailing = if (photos.size > 1) 36.dp else 0.dp
            Surface(
                Modifier.align(Alignment.BottomEnd).padding(end = trailing + ShopSpacing.small, bottom = ShopSpacing.small),
                shape = CircleShape, color = Color.Black.copy(alpha = .72f), contentColor = Color.White,
            ) {
                Text(stringResource(R.string.photos_position, current + 1, photos.size),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = ShopSpacing.small, vertical = ShopSpacing.tiny)
                        .semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        if (photos.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small), verticalAlignment = Alignment.CenterVertically) {
            photos.indices.forEach { index ->
                Box(Modifier.size(if (current == index) 10.dp else 6.dp).background(
                    if (current == index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    CircleShape))
            }
        }
    }
}

private data class ProductQuickAction(val label: String, val icon: Int, val onClick: () -> Unit)

@Composable
private fun ProductQuickActions(
    product: Product, busy: Boolean, canReceive: Boolean, canCorrect: Boolean, canLabel: Boolean,
    onReceive: () -> Unit, onCorrection: (CorrectionKind) -> Unit, onLabels: () -> Unit,
) {
    val active = product.availableForSelection
    var choosingCorrection by rememberSaveable(product.id, active, canCorrect) { mutableStateOf(false) }
    val actions = buildList {
        if (active && canReceive) add(ProductQuickAction(
            stringResource(R.string.product_receive_stock),
            R.drawable.ic_inventory, onReceive,
        ))
        if (active && canCorrect) add(ProductQuickAction(
            stringResource(R.string.product_correct_stock),
            R.drawable.ic_inventory, { choosingCorrection = true },
        ))
        if (canLabel) add(ProductQuickAction(
            stringResource(R.string.product_preview_labels_short),
            R.drawable.ic_receipt, onLabels,
        ))
    }
    if (actions.isNotEmpty()) {
        ShopSectionHeader(stringResource(R.string.product_actions))
        BoxWithConstraints(Modifier.fillMaxWidth().testTag("productDetailsActions")) {
            val inline = maxWidth >= 280.dp && LocalDensity.current.fontScale < 1.5f
            if (inline) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                actions.forEach { action -> QuickActionButton(action, busy, Modifier.weight(1f).fillMaxHeight(), true) }
            } else Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                actions.forEach { action -> QuickActionButton(action, busy, Modifier.fillMaxWidth(), false) }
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

@Composable
private fun QuickActionButton(action: ProductQuickAction, busy: Boolean, modifier: Modifier, vertical: Boolean) {
    FilledTonalButton(
        onClick = action.onClick, enabled = !busy,
        modifier = modifier.heightIn(min = if (vertical) ShopSpacing.tileMinHeight else ShopSpacing.touchTarget),
        shape = MaterialTheme.shapes.large,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
        contentPadding = PaddingValues(horizontal = ShopSpacing.small, vertical = ShopSpacing.medium),
    ) {
        if (vertical) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            Icon(shopIconPainter(action.icon), contentDescription = null, modifier = Modifier.size(24.dp))
            Text(action.label, textAlign = TextAlign.Center)
        } else Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small), verticalAlignment = Alignment.CenterVertically) {
            Icon(shopIconPainter(action.icon), contentDescription = null, modifier = Modifier.size(24.dp))
            Text(action.label)
        }
    }
}
