package com.nadim.bikepart.ui.products

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import com.nadim.bikepart.ui.theme.ShopSpacing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopSectionHeader

@Composable
internal fun FindingSummary(shop: ShopSnapshot, product: Product) {
    Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        ShopSectionHeader(stringResource(R.string.finding_fitment_locations))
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
        assignedRows.forEach { label -> Text(label, style = MaterialTheme.typography.bodyLarge) }
        if (product.locationIds.isEmpty()) Text(stringResource(R.string.no_finding_locations_assigned), style = MaterialTheme.typography.bodyMedium)
    }
}
