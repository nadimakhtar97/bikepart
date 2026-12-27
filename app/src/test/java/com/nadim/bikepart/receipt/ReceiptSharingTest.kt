package com.nadim.bikepart.receipt

import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.SaleLine
import java.time.ZoneId
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class ReceiptSharingTest {
    private val sale = Sale("internal-sale-uuid", "internal-cart-uuid", 99, "Customer secret",
        1_700_000_000_000L, 1, 150, 200, 50,
        listOf(SaleLine("internal-product-uuid", "internal-sku", "Brake pad", "Parts", "private notes", "",
            2, 75, 10, 8, -2)), customerPhone = "98765 43210", displayNumber = 2)

    @Test fun normalizesValidIndianAndExplicitInternationalOnly() {
        assertEquals("919876543210", whatsappRecipient("98765 43210"))
        assertEquals("919876543210", whatsappRecipient("+91 98765-43210"))
        assertEquals("14155552671", whatsappRecipient("+1 (415) 555-2671"))
        for (value in listOf("", "98765", "0123456789", "919876543210", "0014155552671", "+91 1234567890", "+0123456789", "98765abc43210", "98765+43210", "+1234567890123456")) {
            assertNull(value, whatsappRecipient(value))
        }
    }

    @Test fun committedReceiptTextContainsOnlyCustomerFacingFinancialDetails() {
        val request = requireNotNull(receiptTextRequest(sale, ZoneId.of("Asia/Kolkata")))
        assertEquals("919876543210", request.recipient)
        assertTrue(request.message.contains("Sale 2"))
        assertTrue(request.message.contains("Brake pad"))
        assertTrue(request.message.contains("2 × ₹75 = ₹150"))
        assertTrue(request.message.contains("Total: ₹150"))
        assertTrue(request.message.contains("Cash received: ₹200"))
        assertTrue(request.message.contains("Change: ₹50"))
        for (secret in listOf("internal-sale-uuid", "internal-cart-uuid", "internal-product-uuid", "internal-sku", "Customer secret", "98765", "private notes")) assertFalse(secret, request.message.contains(secret))
        assertFalse(request.message.contains("Sale 99"))
        assertNull(receiptTextRequest(sale.copy(customerPhone = "123"), ZoneId.of("Asia/Kolkata")))
    }

    @Test fun consentMatchesCommittedRecipientAndOnlyFreshCompletionCanEmitOnce() = runBlocking {
        val shares = CheckoutReceiptShareEvents()
        val none = async(start = CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(100) { shares.events.first() } }
        shares.committed(sale, null, true)
        shares.committed(sale, "919876543211", true)
        shares.committed(sale, "919876543210", false)
        assertNull(none.await())
        val ready = async(start = CoroutineStart.UNDISPATCHED) { shares.events.first() }
        shares.committed(sale, "919876543210", true)
        assertEquals(sale.cartId, ready.await().cartId)
        val replay = async(start = CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(100) { shares.events.first() } }
        shares.committed(sale, "919876543210", true)
        assertNull(replay.await())
    }

    @Test fun noActiveReceiptScreenMeansNoDeferredExternalLaunch() = runBlocking {
        val shares = CheckoutReceiptShareEvents()
        shares.committed(sale, "919876543210", true)
        assertNull(withTimeoutOrNull(100) { shares.events.first() })
    }

    @Test fun invalidReceiptTotalsNeverCreateAnExternalRequest() = runBlocking {
        val invalid = sale.copy(lines = listOf(sale.lines.first().copy(quantity = Long.MAX_VALUE, quotedPriceRupees = 2)))
        assertNull(receiptTextRequest(invalid))
        val events = CheckoutReceiptShareEvents()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(100) { events.events.first() } }
        events.committed(invalid, "919876543210", true)
        assertNull(requireNotNull(pending.await()).request)
    }

    @Test fun longReceiptsAreNotSilentlyTruncated() {
        assertNull(receiptTextRequest(sale.copy(lines = List(400) { sale.lines.first() }), ZoneId.of("Asia/Kolkata")))
    }
}
