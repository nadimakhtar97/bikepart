package com.nadim.bikepart.ui.products

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SellingPriceEditTest {
    @Test fun untouchedPriceIsOmittedFromProductEdit() {
        assertNull(sellingPriceEditOrNull("80", "80"))
        assertNull(sellingPriceEditOrNull("80", " 80 "))
    }

    @Test fun editedPriceIsSubmittedForNormalValidation() {
        assertEquals("110", sellingPriceEditOrNull("80", "110"))
        assertEquals("", sellingPriceEditOrNull("80", ""))
    }

    @Test fun newProductHasNoExistingPriceToEdit() {
        assertNull(sellingPriceEditOrNull(null, "80"))
    }
}
