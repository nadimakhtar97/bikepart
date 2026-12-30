package com.nadim.bikepart.ui.products

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot

/** Display all assigned fitments and locations, including inactive historical choices. */
@Composable
internal fun FindingSummary(shop: ShopSnapshot, product: Product) {
    val fitments = shop.models.filter { it.id in product.modelIds }.map { model ->
        val make = shop.makes.single { it.id == model.makeId }
        make.name + " · " + model.name + if (make.retired || model.retired) stringResource(R.string.retired_suffix) else ""
    }
    val locations = shop.locations.filter { it.id in product.locationIds }.map {
        it.name + if (it.retired) stringResource(R.string.retired_suffix) else ""
    }
    DetailField(stringResource(R.string.finding_fitment_only),
        fitments.ifEmpty { listOf(stringResource(R.string.finding_unknown_fitment)) },
        R.drawable.ic_two_wheeler)
    DetailField(stringResource(R.string.location_2),
        locations.ifEmpty { listOf(stringResource(R.string.no_finding_locations_assigned)) },
        R.drawable.ic_location)
}
