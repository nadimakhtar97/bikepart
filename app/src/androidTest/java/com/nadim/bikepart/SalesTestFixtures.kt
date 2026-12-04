package com.nadim.bikepart

import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.toSale

internal suspend fun Shop.salesForTest() = restoreHistory().let { history ->
    val lines = history.saleLines.groupBy { it.saleId }
    history.sales.map { it.toSale(lines[it.id].orEmpty()) }
}
