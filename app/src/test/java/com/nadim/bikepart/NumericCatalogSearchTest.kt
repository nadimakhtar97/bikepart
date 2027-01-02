package com.nadim.bikepart

import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.CatalogSearch
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ProductFilter
import com.nadim.bikepart.shop.ShopSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class NumericCatalogSearchTest {
    private val bolt = Product("z", "BP", "Bolt (８)", "parts", "", 20, 1)
    private val products = listOf(
        bolt,
        bolt.copy(id = "archived", archived = true),
        bolt.copy(id = "deleted", deleted = true),
        bolt.copy(id = "embedded", title = "Bolt 18 80 A8 8é 8.2 2.8"),
        bolt.copy(id = "a", title = "Bolt", attributes = mapOf("size" to AttributeValue.Decimal("008.00"))),
        bolt.copy(id = "zero", title = "Bolt 0"),
        bolt.copy(id = "minus", title = "Bolt -12"),
        bolt.copy(id = "plus", title = "Bolt +12"),
    )
    private val search = CatalogSearch(ShopSnapshot(emptyList(), products, 1L, Appearance.System))

    private fun ids(query: String) = search.find(ProductFilter(query = query)).map { it.id }

    @Test fun numericTokensKeepSnapshotOrderAndExcludeInactiveProducts() {
        assertEquals(listOf("z", "a"), ids("8"))
        assertEquals(listOf("z", "a"), ids("８ bolt"))
        assertEquals(listOf("zero"), ids("0"))
    }

    @Test fun decimalAttributesMatchEvenWhenTheLiteralIsAbsent() {
        assertEquals(listOf("a"), ids("8.000 bolt"))
        assertEquals(listOf("a"), ids("+８"))
        assertEquals(emptyList<String>(), ids("-8"))
    }

    @Test fun signedTokensKeepTheirSignsAfterNormalization() {
        assertEquals(listOf("minus"), ids("－１２"))
        assertEquals(listOf("plus"), ids("+12"))
    }
}
