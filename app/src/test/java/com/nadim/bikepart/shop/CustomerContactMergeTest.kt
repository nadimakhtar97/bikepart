package com.nadim.bikepart.shop

import org.junit.Assert.*
import org.junit.Test

class CustomerContactMergeTest {
    @Test fun fieldsMergeIndependentlyInAnyDeliveryOrder() {
        val phone = "919876543210"
        val first = contactFromSale(phone, "First", "Old address", 1, "sale-1")
        val second = contactFromSale(phone, "New name", "", 2, "sale-2")
        val third = contactFromSale(phone, "", "New address", 3, "sale-3")
        val ordered = mergeCustomerContact(mergeCustomerContact(first, second), third)
        val reversed = mergeCustomerContact(mergeCustomerContact(third, second), first)
        assertEquals(ordered, reversed)
        assertEquals("New name", ordered.name)
        assertEquals("New address", ordered.address)
        assertEquals(ordered, mergeCustomerContact(ordered, first))
    }
    @Test fun tiesUseSaleIdentityAndUnknownCountryIsNotGuessed() {
        val phone = "919876543210"
        val a = contactFromSale(phone, "Earlier", "", 2, "a")
        val b = contactFromSale(phone, "Later", "", 2, "b")
        assertEquals(b, mergeCustomerContact(a, b))
        assertEquals(b, mergeCustomerContact(b, a))
        assertEquals(phone, normalizeCustomerPhone("98765 43210"))
        assertEquals(phone, normalizeCustomerPhone("+91 98765-43210"))
        assertNull(normalizeCustomerPhone("919876543210"))
        assertNull(normalizeCustomerPhone("1234"))
        assertEquals("14155552671", normalizeCustomerPhone("+1 (415) 555-2671"))
    }
}
