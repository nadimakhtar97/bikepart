package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import org.junit.Test
import timber.log.Timber

class CheckoutConflictTraceTest {
    @Test fun reportsDistinctFixedReasonsWithoutEchoingUnknownDetails() {
        val lines = mutableListOf<String>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                assertEquals(null, t)
                lines += "$tag $message"
            }
        }
        Timber.plant(tree)
        try {
            reportOnlineCheckoutConflict("invalid-receipt")
            reportOnlineCheckoutConflict("insufficient-unallocated-stock")
            reportOnlineCheckoutConflict("stock-held")
            reportOnlineCheckoutConflict("unexpected detail: sample-private-value")
        } finally {
            Timber.uproot(tree)
        }
        val prefix = "BikePartCheckout at=StockSync.checkoutOnline step=submit outcome=conflict reason="
        assertEquals(listOf(
            "${prefix}invalid_receipt",
            "${prefix}insufficient_unallocated_stock",
            "${prefix}stock_held",
            "${prefix}unknown",
        ), lines)
    }
}
