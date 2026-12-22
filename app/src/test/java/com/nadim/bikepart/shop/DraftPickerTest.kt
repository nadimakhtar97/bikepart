package com.nadim.bikepart.shop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftPickerTest {
    @Test fun emptyStockStaysSearchableButCannotBePickedOrAdded() {
        val product = Product("part", "sku", "Brake pads", "parts", "", 25, 1)
        assertTrue(product.availableForDraftPicker)
        val empty = product.copy(quantity = 0)
        assertTrue(empty.availableForSelection)
        assertFalse(empty.availableForDraftPicker)
        assertFalse(product.copy(archived = true).availableForDraftPicker)
        assertFalse(product.copy(deleted = true).availableForDraftPicker)
    }

    @Test fun sameNumberDraftsHaveDifferentOriginsRegardlessOfCustomer() {
        val local = Cart("one", 1, "Sample", 0, emptyList(), originDeviceId = "here")
        val remote = local.copy(id = "two", originDeviceId = "there")
        assertFalse(local.isForeignOrigin("here"))
        assertTrue(remote.isForeignOrigin("here"))
    }
}
