package com.nadim.bikepart

import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.StockHealth
import com.nadim.bikepart.shop.effectiveLowStockThreshold
import com.nadim.bikepart.shop.stockHealth
import org.junit.Assert.assertEquals
import org.junit.Test

class StockHealthTest {
    private val part = Product("pad", "BP-PAD", "Pad", "parts", "", 80, 1)

    @Test fun newAndExistingProductsAlertAtOnePiece() {
        for (stored in listOf(null, 0L, 1L)) {
            val product = part.copy(lowStockThreshold = stored)
            assertEquals(1L, effectiveLowStockThreshold(stored))
            assertEquals(StockHealth.OutOfStock, product.copy(quantity = 0).stockHealth)
            assertEquals(StockHealth.LowStock, product.stockHealth)
            assertEquals(StockHealth.InStock, product.copy(quantity = 2).stockHealth)
        }
    }

    @Test fun higherThresholdIsInclusiveAndNeverIncludesEmptyStock() {
        val product = part.copy(lowStockThreshold = 5)
        assertEquals(StockHealth.OutOfStock, product.copy(quantity = 0).stockHealth)
        assertEquals(StockHealth.LowStock, product.copy(quantity = 2).stockHealth)
        assertEquals(StockHealth.LowStock, product.copy(quantity = 5).stockHealth)
        assertEquals(StockHealth.InStock, product.copy(quantity = 6).stockHealth)
    }
}
