package com.nadim.bikepart.sync

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Test
import timber.log.Timber

class CheckoutConflictTraceTest {
    @Test fun reportsDistinctFixedReasonsWithoutEchoingUnknownDetails() {
        val lines = mutableListOf<String>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                assertEquals(null, t)
                assertEquals(Log.WARN, priority)
                assertEquals(null, tag)
                lines += message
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
        val prefix = "step=submit outcome=conflict reason="
        assertEquals(listOf(
            "${prefix}invalid_receipt",
            "${prefix}insufficient_unallocated_stock",
            "${prefix}stock_held",
            "${prefix}unknown",
        ), lines)
    }
}
