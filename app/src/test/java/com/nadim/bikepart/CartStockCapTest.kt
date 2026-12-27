package com.nadim.bikepart

import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.canIncreaseDraftQuantity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CartStockCapTest {
    private val product = Product("sample", "SAMPLE-001", "Sample pad", "brakes", "", 50, 5)

    @Test fun incrementRequiresPositiveBufferedQuantityBelowCurrentStock() {
        assertTrue(product.canIncreaseDraftQuantity(1))
        assertTrue(product.canIncreaseDraftQuantity(4))
        assertFalse(product.canIncreaseDraftQuantity(5))
        assertFalse(product.canIncreaseDraftQuantity(6))
        assertFalse(product.canIncreaseDraftQuantity(0))
        assertFalse(product.canIncreaseDraftQuantity(-1))
        assertFalse(product.copy(quantity = 0).canIncreaseDraftQuantity(1))
    }

    @Test fun unavailableLinesAndLongLimitCannotIncrement() {
        assertFalse(product.copy(archived = true).canIncreaseDraftQuantity(1))
        assertFalse(product.copy(deleted = true).canIncreaseDraftQuantity(1))
        assertTrue(product.copy(quantity = Long.MAX_VALUE).canIncreaseDraftQuantity(Long.MAX_VALUE - 1))
        assertFalse(product.copy(quantity = Long.MAX_VALUE).canIncreaseDraftQuantity(Long.MAX_VALUE))
    }
}
