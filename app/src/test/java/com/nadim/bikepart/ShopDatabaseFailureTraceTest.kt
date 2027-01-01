package com.nadim.bikepart

import org.junit.Assert.assertEquals
import org.junit.Test
import timber.log.Timber

class ShopDatabaseFailureTraceTest {
    @Test fun databaseFailuresEmitOnlyFixedSearchableWarnings() {
        val lines = mutableListOf<String>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                assertEquals(5, priority)
                assertEquals(null, tag)
                assertEquals(null, t)
                lines += message
            }
        }
        Timber.plant(tree)
        try {
            ShopDatabaseFailure.Open.report()
            ShopDatabaseFailure.Observe.report()
        } finally {
            Timber.uproot(tree)
        }
        assertEquals(listOf(
            "step=shop_database_open outcome=failed reason=unknown",
            "step=shop_database_observe outcome=failed reason=unknown",
        ), lines)
    }
}
