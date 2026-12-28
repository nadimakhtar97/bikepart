package com.nadim.bikepart.ui.products

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopSection

@Composable
internal fun FindingSummary(shop: ShopSnapshot, product: Product) {
    ShopSection(stringResource(R.string.finding_fitment_locations)) {
        Text(if (product.modelIds.isEmpty()) stringResource(R.string.fitment_unknown) else stringResource(R.string.fitment_assigned), style = MaterialTheme.typography.bodyMedium)
        val assignedRows = buildList {
            shop.models.filter { it.id in product.modelIds }.forEach { model ->
                val make = shop.makes.single { it.id == model.makeId }
                add(make.name + " · " + model.name + if (make.retired || model.retired) stringResource(R.string.retired_suffix) else "")
            }
            shop.locations.filter { it.id in product.locationIds }.forEach {
                add(
                    stringResource(
                        if (it.retired) R.string.location_retired else R.string.location,
                        it.name
                    )
                )
            }
        }
        if (assignedRows.isNotEmpty()) ShopListGroup {
            assignedRows.forEachIndexed { index, label ->
                ShopListRow(label, position = ShopListPosition(index, assignedRows.size), minHeight = 56.dp, wrapText = true)
            }
        }
        if (product.locationIds.isEmpty()) Text(stringResource(R.string.no_finding_locations_assigned), style = MaterialTheme.typography.bodyMedium)
    }
}
