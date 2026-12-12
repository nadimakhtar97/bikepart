package com.nadim.bikepart.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.nadim.bikepart.R
import com.nadim.bikepart.ui.theme.BikepartTheme
import com.nadim.bikepart.ui.theme.ShopSpacing

/**
 * Shared-component previews. Every preview is stateless (literal props plus a
 * stub [PhotoLoader]) so it renders without a Shop instance. Cover light/dark
 * and 200% font scale per docs/ui-guidelines.md verification rules.
 */

@Preview(name = "Buttons", showBackground = true)
@Preview(name = "Buttons dark", showBackground = true, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ButtonsPreview() {
    BikepartTheme {
        Column(
            Modifier.padding(ShopSpacing.content),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small),
        ) {
            ShopPrimaryButton("Save product") {}
            ShopSecondaryButton(onClick = {}) { Text("Cancel") }
            ShopSecondaryButton(onClick = {}, enabled = false) { Text("Disabled") }
        }
    }
}

@Preview(name = "Chips", showBackground = true)
@Preview(name = "Chips dark", showBackground = true, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ChipsPreview() {
    BikepartTheme {
        Column(
            Modifier.padding(ShopSpacing.content),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                ShopChoiceChip(label = "All stock", selected = true, onClick = {})
                ShopChoiceChip(label = "Low stock", selected = false, onClick = {})
                ShopChoiceChip(label = "Disabled", selected = false, onClick = {}, enabled = false)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                ShopStatusChip("In stock", ShopStatusTone.Success)
                ShopStatusChip("Low stock", ShopStatusTone.Warning)
                ShopStatusChip("Out of stock", ShopStatusTone.Danger)
                ShopStatusChip("Other carts", ShopStatusTone.Accent)
                ShopStatusChip("Neutral", ShopStatusTone.Neutral)
            }
            SelectedLookupChips(
                options = listOf("1" to "Brake pads", "2" to "Clutch plate"),
                busy = false,
                onRemove = {},
            )
        }
    }
}

@Preview(name = "Tiles", showBackground = true)
@Preview(name = "Tiles dark", showBackground = true, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun TilesPreview() {
    BikepartTheme {
        Column(
            Modifier.padding(ShopSpacing.content),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small),
        ) {
            ShopTileGrid {
                ShopStatCard(
                    label = "Active products",
                    value = "128",
                    icon = R.drawable.ic_inventory,
                    modifier = it,
                )
            }
            ShopTileGrid {
                ShopActionTile(
                    label = "Add product",
                    icon = R.drawable.ic_add,
                    modifier = it,
                    onClick = {},
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                ShopIconTile(R.drawable.ic_stock)
                ShopStatusIconTile(R.drawable.ic_pending, ShopStatusTone.Warning)
            }
        }
    }
}

@Preview(name = "List rows", showBackground = true, widthDp = 360)
@Preview(name = "List rows dark", showBackground = true, widthDp = 360, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "List rows large text", showBackground = true, widthDp = 360, fontScale = 2f)
@Composable
private fun ListRowsPreview() {
    BikepartTheme {
        Column(Modifier.padding(ShopSpacing.content)) {
            ShopListGroup {
                ShopListRow(
                    title = "Rear brake pads — long product title that wraps",
                    supporting = "Brakes · Yamaha FZ",
                    meta = "₹1,250",
                    icon = R.drawable.ic_stock,
                    position = ShopListPosition(0, 3),
                    showChevron = true,
                )
                ShopListRow(
                    title = "Clutch plate",
                    supporting = "Engine · Honda Unicorn",
                    meta = "₹2,400",
                    icon = R.drawable.ic_stock,
                    position = ShopListPosition(1, 3),
                    onClick = {},
                    actionLabel = "Open clutch plate",
                )
                ShopListRow(
                    title = "Chain sprocket kit",
                    meta = "₹5,999",
                    position = ShopListPosition(2, 3),
                    selected = true,
                    onClick = {},
                )
            }
        }
    }
}

@Preview(name = "Search", showBackground = true, widthDp = 360)
@Preview(name = "Search dark", showBackground = true, widthDp = 360, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SearchPreview() {
    BikepartTheme {
        Column(
            Modifier.padding(ShopSpacing.content),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.content),
        ) {
            ShopSearchField(
                value = "",
                onValueChange = {},
                label = "Search products",
                supporting = "Search by name, category or fitment",
            )
            ShopSearchField(
                value = "brake",
                onValueChange = {},
                label = "Search products",
                scanLabel = "Scan",
                onScan = {},
            )
            ShopTextField(
                value = "12",
                onValueChange = {},
                label = "Pieces",
                error = "Enter a whole number",
            )
        }
    }
}

@Preview(name = "Feedback", showBackground = true, widthDp = 360)
@Preview(name = "Feedback dark", showBackground = true, widthDp = 360, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun FeedbackPreview() {
    BikepartTheme {
        Column(
            Modifier.padding(ShopSpacing.content),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.content),
        ) {
            ShopEmptyState(
                title = "No products found",
                description = "Try a different search or clear the filters.",
                icon = R.drawable.ic_stock,
            )
            ShopLoadingIndicator()
            ShopProgressIndicator(progress = { 0.6f })
            ShopIndeterminateProgressIndicator()
            Text(
                "Body text uses MaterialTheme roles.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Preview(name = "Photo", showBackground = true)
@Preview(name = "Photo dark", showBackground = true, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PhotoPreview() {
    BikepartTheme {
        Column(
            Modifier.padding(ShopSpacing.content),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small),
        ) {
            // Stub loader: no bytes, so the unavailable-photo placeholder shows.
            ProductPhoto(reference = null, load = { null })
            PhotoField(
                reference = null,
                uri = null,
                removed = false,
                busy = false,
                load = { null },
                select = {},
                remove = {},
                multipleUris = null,
                removeSelected = {},
            )
        }
    }
}
