package com.nadim.bikepart

import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.ui.products.ArchiveSearch
import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveSearchTest {
    @Test fun repeatedQueriesKeepTitleSkuMatchingAndOriginalOrder() {
        val products = List(1000) {
            Product("p$it", "SYN-$it", "Rear\u00a0pad $it", "parts", "", 10, 1,
                archived = it % 2 == 0, deleted = it % 2 == 1)
        }
        val search = ArchiveSearch(products)
        for (query in listOf("", "rear  PAD", "ＳＹＮ-99", "999  syn", "missing", "  ", "pad 2")) {
            val expected = products.filter {
                LookupNames.key(it.title + " " + it.sku).contains(LookupNames.key(query))
            }
            assertEquals(query, expected, search.find(query))
        }
    }
}
