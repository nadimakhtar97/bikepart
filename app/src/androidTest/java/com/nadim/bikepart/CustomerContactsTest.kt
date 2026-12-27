package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.CustomerContact
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Shop
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CustomerContactsTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun onlyCompletedSaleCreatesContactAndBlankFieldsNeverErasePreviousValues() = runBlocking {
        val name = "customer-contacts-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val product = shop.createProduct("Synthetic contact test", shop.snapshot().categories.first().id, "", "5", "10")
                val canceled = shop.createSaleDraft()
                val canceledVersion = shop.saveCart(canceled, 0, "Not a contact", mapOf(product to "1"),
                    customerPhone = "9876543210", customerAddress = "Canceled address")
                assertTrue(shop.findCustomerContacts("98765").isEmpty())
                shop.discardCart(canceled, canceledVersion)
                assertTrue(shop.findCustomerContacts("98765").isEmpty())

                suspend fun sale(customer: String, address: String, phone: String = "98765 43210"): String {
                    val cart = shop.createSaleDraft()
                    val v = shop.saveCart(cart, 0, customer, mapOf(product to "1"),
                        customerPhone = phone, customerAddress = address)
                    shop.checkout(cart, v, "10")
                    return cart
                }
                val first = sale("Synthetic customer", "First address")
                assertEquals(listOf(CustomerContact("919876543210", "Synthetic customer", "First address")), shop.findCustomerContacts("98765"))
                val original = requireNotNull(shop.receipt(first))
                Thread.sleep(2)
                sale("", "", "+91 98765-43210")
                assertEquals(listOf(CustomerContact("919876543210", "Synthetic customer", "First address")), shop.findCustomerContacts("919876"))
                Thread.sleep(2)
                sale("Edited name", "Updated address")
                assertEquals(listOf(CustomerContact("919876543210", "Edited name", "Updated address")), shop.findCustomerContacts("543210"))
                sale("Invalid", "No contact", "1234")
                assertTrue(shop.findCustomerContacts("1234").isEmpty())
                assertEquals(original, shop.receipt(first))
                assertEquals(1L, shop.snapshot().products.single { it.id == product }.quantity)
                assertTrue(shop.customerContactOutbox().isEmpty())
                val capture = shop.captureLocalBackup()
                try {
                    val archive = LocalBackup.read(context, capture.file)
                    assertTrue("customer_contacts" in archive.tables)
                    assertFalse("customer_contact_outbox" in archive.tables)
                    shop.validateLocalRestore(capture.file).use { restored ->
                        assertEquals("Updated address", restored.history.customerContacts.single().address)
                    }
                } finally { capture.file.delete() }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun offlineContactSharesTheExactlyOnceCommittedSaleJournalAndSurvivesReopen() = runBlocking {
        val name = "contact-offline-${UUID.randomUUID()}.db"
        try {
            val device = com.nadim.bikepart.sync.OfflineCheckoutDevice("a".repeat(64))
            val saleId = Shop.open(context, name).use { shop ->
                val product = shop.createProduct("Synthetic offline stock", shop.snapshot().categories.first().id, "", "3", "10")
                shop.installOfflineAllocation(device.designationId, mapOf(product to 2L))
                val cart = shop.createSaleDraft()
                val version = shop.saveCart(cart, 0, "Synthetic buyer", mapOf(product to "1"),
                    customerPhone = "+1 202 555 0100", customerAddress = "Offline private address")
                val sale = shop.checkoutOffline(cart, version, "10", device, "synthetic-actor")
                assertEquals(sale, shop.checkoutOffline(cart, version, "10", device, "synthetic-actor"))
                assertEquals(2L, shop.snapshot().products.single { it.id == product }.quantity)
                assertEquals(1L, shop.snapshot().offlineStockAllocations.getValue(product).remaining)
                assertEquals(1, shop.salesForTest().size)
                assertEquals(sale.id, shop.stockSyncOutbox().single().operationId)
                assertFalse(shop.stockSyncOutbox().single().payload.contains("Offline private address"))
                assertEquals(sale.id, shop.customerContactOutbox().single().saleId)
                sale.id
            }
            Shop.open(context, name).use { reopened ->
                assertEquals(saleId, reopened.customerContactOutbox().single().saleId)
                assertEquals(saleId, reopened.stockSyncOutbox().single().operationId)
                assertEquals("Offline private address", reopened.findCustomerContacts("5550100").single().address)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun lostOnlineAcknowledgmentUsesCapturedPrivateAddressOnlyAfterConfirmationAndExactlyOnce() = runBlocking {
        val name = "contact-online-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val product = shop.createProduct("Synthetic stock", shop.snapshot().categories.first().id, "", "3", "10")
                val cart = shop.createSaleDraft()
                val v = shop.saveCart(cart, 0, "Synthetic buyer", mapOf(product to "1"),
                    customerPhone = "+91 9876543210", customerAddress = "Private test address")
                val attempt = shop.prepareOnlineCheckout(cart, v, "10", "cashier")
                assertFalse(attempt.payload.contains("Private test address"))
                assertTrue(shop.findCustomerContacts("98765").isEmpty())
                assertTrue(shop.customerContactOutbox().isEmpty())
                val lines = mapOf(product to mapOf("beforeBalance" to 3L, "resultBalance" to 2L, "resultRevision" to 1L))
                assertTrue(shop.applyConfirmedSale(attempt.datasetId, attempt.payload, lines,
                    settleStock = false, acknowledgeQueuedSale = true, confirmedActorUid = "cashier"))
                assertEquals("Private test address", shop.findCustomerContacts("98765").single().address)
                val queued = shop.customerContactOutbox().single()
                assertEquals(cart, queued.saleId)
                assertEquals("Private test address", queued.address)
                assertTrue(shop.applyConfirmedSale(attempt.datasetId, attempt.payload, lines,
                    settleStock = false, acknowledgeQueuedSale = true, confirmedActorUid = "cashier"))
                assertEquals(listOf(queued), shop.customerContactOutbox())
                assertEquals(1, shop.salesForTest().count { it.cartId == cart })
            }
        } finally { context.deleteDatabase(name) }
    }
}
