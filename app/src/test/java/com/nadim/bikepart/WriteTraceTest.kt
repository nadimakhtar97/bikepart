package com.nadim.bikepart

import com.nadim.bikepart.shop.StockWrite
import org.junit.Assert.assertEquals
import org.junit.Test
import timber.log.Timber

class WriteTraceTest {
    @Test fun stockReplayAndCartConflictHaveDistinctFixedOutcomes() {
        val lines = mutableListOf<String>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                assertEquals(null, t)
                lines += "$tag $message"
            }
        }
        Timber.plant(tree)
        try {
            StockWrite.Correction.report(true)
            StockWrite.Correction.report(false)
            WriteFailure.CartConflict.report()
            WriteFailure.Unknown.report()
        } finally {
            Timber.uproot(tree)
        }
        assertEquals(listOf(
            "BikePartStock at=Shop.correctStock step=correction outcome=committed",
            "BikePartStock at=Shop.correctStock step=correction outcome=replayed",
            "BikePartShop at=ShopViewModel.writeAuthorized step=write outcome=failed reason=cart_conflict",
            "BikePartShop at=ShopViewModel.writeAuthorized step=write outcome=failed reason=unknown",
        ), lines)
    }
}
