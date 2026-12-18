package com.nadim.bikepart

import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.ui.stock.StockOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class StockOrderTest {
    @Test fun ordersAllMatchesWithoutChangingCatalogOrderOrBreakingTies() {
        val first = Product("1", "A", "washer", "parts", "", Long.MAX_VALUE, 4)
        val second = first.copy(id = "2", title = "Zinc bolt", priceRupees = 80)
        val last = first.copy(id = "3", title = "Bolt", quantity = 0)
        val matches = listOf(first, second, last)

        assertEquals(listOf(last, first, second), StockOrder.Name.applyTo(matches))
        assertEquals(listOf(last, first, second), StockOrder.Quantity.applyTo(matches))
        assertEquals(listOf(second, first, last), StockOrder.Price.applyTo(matches))
        assertEquals(listOf(first, second, last), StockOrder.Catalog.applyTo(matches))
    }
}
