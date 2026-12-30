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

    @Test fun primaryOfflineContactSharesExactlyOnceSignedSaleAndSurvivesReopen() = runBlocking {
        val name = "contact-primary-" + UUID.randomUUID() + ".db"
        val alias = "contact-primary-key-" + UUID.randomUUID()
        val device = com.nadim.bikepart.sync.PrimaryCheckoutDeviceKeyStore(alias).createForEnrollment()
        val owner = com.nadim.bikepart.sync.ShopMembership("synthetic-owner", com.nadim.bikepart.sync.ShopRole.Owner, emptySet())
        try {
            val saleId = Shop.open(context, name).use { shop ->
                val product = shop.createProduct("Synthetic primary stock", shop.snapshot().categories.first().id, "", "3", "10")
                val scope = com.nadim.bikepart.sync.PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(),
                    UUID.randomUUID().toString(), 0L)
                val db = Shop.openDatabase(context, name)
                try { db.dao().putPrimaryAuthority(com.nadim.bikepart.shop.PrimaryLocalAuthorityRow(projectId = scope.projectId,
                    shopId = scope.shopId, datasetId = scope.datasetId, liveEpoch = scope.liveEpoch, checkoutFence = scope.checkoutFence,
                    authorityEpoch = 1L, installationId = device.publicIdentity.installationId)) } finally { db.close() }
                val cart = shop.createSaleDraft()
                val version = shop.saveCart(cart, 0, "Synthetic buyer", mapOf(product to "1"),
                    customerPhone = "+1 202 555 0100", customerAddress = "Synthetic private address")
                val first = shop.checkoutAsPrimary(scope, device, owner, cart, version, "10") { true }
                assertEquals(first, shop.checkoutAsPrimary(scope, device, owner, cart, version, "10") { true })
                assertEquals(2L, shop.snapshot().products.single { it.id == product }.quantity)
                assertEquals(1, shop.salesForTest().size)
                val ledger = shop.pendingPrimaryLedger().single()
                assertEquals(first.id, ledger.operationId)
                assertFalse(ledger.payload.contains("Synthetic private address"))
                assertEquals(first.id, shop.customerContactOutbox().single().saleId)
                first.id
            }
            Shop.open(context, name).use { reopened ->
                assertEquals(saleId, reopened.customerContactOutbox().single().saleId)
                assertEquals(saleId, reopened.pendingPrimaryLedger().single().operationId)
                assertEquals("Synthetic private address", reopened.findCustomerContacts("5550100").single().address)
            }
        } finally {
            context.deleteDatabase(name)
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }


}
