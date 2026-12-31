package com.nadim.bikepart

import com.nadim.bikepart.shop.*
import org.junit.Assert.assertEquals
import org.junit.Test

class LabelContentTest {
    private val product = Product("p", "INTERNAL", "Pad", "c", "Ceramic", 99, 3,
        attributes = mapOf("b" to AttributeValue.Text("Example")), modelIds = setOf("m"))
    private val shop = ShopSnapshot(listOf(Category("c", "Brakes")), listOf(product), 0, Appearance.System,
        attributes = listOf(CategoryAttribute("b", "c", "Brand", AttributeType.Text, false, "")),
        models = listOf(MotorcycleModel("m", "a", "SP 125")), makes = listOf(MotorcycleMake("a", "Honda")))

    @Test fun onlyStableProductFieldsReachArtwork() {
        val content = shop.labelContent(product)
        assertEquals(LabelContent("Pad", "Brakes", "Honda SP 125", "Example", "Ceramic"), content)
        assertEquals(content, shop.labelContent(product.copy(sku = "NEW", priceRupees = 234, quantity = 18)))
    }

    @Test fun missingReferencesDoNotLeakIdsOrInventBrand() {
        assertEquals(LabelContent("Pad", null, null, null, "Ceramic"),
            shop.copy(categories = emptyList(), makes = emptyList(), attributes = emptyList()).labelContent(product))
    }
}
