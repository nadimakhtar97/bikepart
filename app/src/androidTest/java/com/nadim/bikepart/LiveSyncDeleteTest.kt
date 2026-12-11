package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.CatalogSearch
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.shop.resolveScan
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveSyncDeleteTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
    private suspend fun withShop(action: suspend (Shop, String) -> Unit) {
        val name = "live-delete-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { action(it, name) } } finally { context.deleteDatabase(name) }
    }
    private fun intents(name: String): List<JSONObject> = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null,
        SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery("SELECT payloadJson FROM live_sync_outbox ORDER BY editedAtMillis,counter,operationId", null).use { rows ->
            buildList { while (rows.moveToNext()) add(JSONObject(rows.getString(0))) }
        }
    }

    // Supplemental persistence/failure checks, not retroactive behavioral RED claims.
    @Test fun queueFailureRollsBackDeleteAndRestoreWithTheirDurableIntent() = runBlocking { withShop { shop, name ->
        val id = shop.createProduct("Synthetic atomic pad", shop.snapshot().categories.first().id, "", "3", "80")
        fun rejectQueue() = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
            db.execSQL("CREATE TRIGGER reject_lifecycle BEFORE INSERT ON live_sync_outbox BEGIN SELECT RAISE(ABORT, 'synthetic queue failure'); END")
        }
        fun allowQueue() = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { it.execSQL("DROP TRIGGER reject_lifecycle") }
        val before = shop.snapshot()
        rejectQueue()
        assertTrue(runCatching { shop.deleteProduct(id, admin) }.exceptionOrNull() is android.database.SQLException)
        assertEquals(before, shop.snapshot())
        assertTrue(intents(name).isEmpty())
        allowQueue()
        shop.deleteProduct(id, admin)
        val deleted = shop.snapshot()
        val original = intents(name).single().toString()
        rejectQueue()
        assertTrue(runCatching { shop.restoreProduct(id, admin) }.exceptionOrNull() is android.database.SQLException)
        assertEquals(deleted, shop.snapshot())
        assertEquals(original, intents(name).single().toString())
        allowQueue()
    } }

    @Test fun portableRestoreRetainsDeletedStockAndCartReferencesWithoutUploadingOldWork() = runBlocking { withShop { shop, _ ->
        val id = shop.createProduct("Synthetic portable tombstone", shop.snapshot().categories.first().id, "", "3", "80")
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "Synthetic retained cart", mapOf(id to "1"))
        shop.deleteProduct(id, admin)
        val expected = shop.snapshot()
        val capture = shop.captureLocalBackup()
        val portable = com.nadim.bikepart.shop.LocalBackup.read(context, capture.file)
        assertEquals("1", portable.tables.getValue("products").records.single()["deleted"])
        assertFalse(portable.tables.containsKey("live_sync_outbox"))
        shop.validateLocalRestore(capture.file).use { staged -> assertEquals(expected, staged.snapshot) }
    } }

    @Test fun existingReceiptRemainsIdempotentlyReadableAfterProductDeletion() = runBlocking { withShop { shop, _ ->
        val id = shop.createProduct("Synthetic receipt pad", shop.snapshot().categories.first().id, "", "3", "80")
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "Synthetic sale", mapOf(id to "1"))
        val receipt = shop.checkout(cart, 1, "80")
        shop.deleteProduct(id, admin)
        assertEquals(receipt, shop.checkout(cart, -1, "invalid retry"))
        assertEquals(2L, shop.snapshot().products.single().quantity)
    } }

    @Test fun legacyCatalogRefreshCannotImplicitlyRestoreADeletedIdentity() = runBlocking { withShop { shop, _ ->
        val id = shop.createProduct("Synthetic legacy pad", shop.snapshot().categories.first().id, "", "0", "80")
        val old = shop.snapshot()
        shop.applyConfirmedCatalog(com.nadim.bikepart.shop.ConfirmedCatalog.fromSnapshot(old, 1), false)
        shop.deleteProduct(id, admin)
        shop.applyConfirmedCatalog(com.nadim.bikepart.shop.ConfirmedCatalog.fromSnapshot(old, 2), false)
        assertTrue("A retired protocol has no authority to clear the explicit lifecycle flag", shop.snapshot().products.single().deleted)
    } }

    @Test fun deletedProductIsNotAvailableForSelection() = runBlocking { withShop { shop, _ ->
        val id = shop.createProduct("Synthetic deleted pad", shop.snapshot().categories.first().id, "", "3", "80")
        shop.deleteProduct(id, admin)
        assertFalse(shop.snapshot().products.single().availableForSelection)
    } }

    @Test fun deletedProductIsExcludedFromCatalogSearch() = runBlocking { withShop { shop, _ ->
        val id = shop.createProduct("Synthetic deleted pad", shop.snapshot().categories.first().id, "", "3", "80")
        shop.deleteProduct(id, admin)
        assertTrue(CatalogSearch(shop.snapshot()).find().isEmpty())
    } }

    @Test fun deletedProductCannotBeResolvedFromItsStableQr() = runBlocking { withShop { shop, _ ->
        val id = shop.createProduct("Synthetic deleted pad", shop.snapshot().categories.first().id, "", "3", "80")
        val qr = ItemQr.product(shop.snapshot().datasetId, id)
        shop.deleteProduct(id, admin)
        assertTrue(runCatching { shop.snapshot().resolveScan(qr) }.isFailure)
    } }

    @Test fun deletedProductCannotReceiveStockOrSellingPriceEdits() = runBlocking { withShop { shop, _ ->
        val id = shop.createProduct("Synthetic deleted pad", shop.snapshot().categories.first().id, "", "3", "80")
        shop.deleteProduct(id, admin)
        val before = shop.snapshot()
        assertTrue(runCatching { shop.receiveStock(UUID.randomUUID().toString(), id, "1", "20") }.isFailure)
        assertEquals(before, shop.snapshot())
        assertTrue(runCatching { shop.setSellingPrice(id, "90") }.isFailure)
        assertEquals(before, shop.snapshot())
    } }

    @Test fun deletedCartLineCannotBeSoldButCanBeExplicitlyRemoved() = runBlocking { withShop { shop, _ ->
        val id = shop.createProduct("Synthetic deleted pad", shop.snapshot().categories.first().id, "", "3", "80")
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "Synthetic draft", mapOf(id to "1"))
        shop.deleteProduct(id, admin)
        val before = shop.snapshot()
        assertTrue("A deleted line must block cash checkout", runCatching { shop.checkoutNew(cart, 1, "80") }.isFailure)
        assertEquals(before, shop.snapshot())
        assertTrue("A deleted line's quantity must not be edited", runCatching { shop.saveCart(cart, 1, "Synthetic draft", mapOf(id to "2")) }.isFailure)
        assertEquals(before, shop.snapshot())
        shop.saveCart(cart, 1, "Synthetic draft", mapOf(id to "0"))
        assertTrue(shop.snapshot().carts.single().lines.isEmpty())
        assertNull(shop.receipt(cart))
    } }

    @Test fun confirmedStockReductionCannotSilentlyRemoveADeletedCartLine() = runBlocking { withShop { shop, _ ->
        val category = shop.snapshot().categories.first().id
        val first = shop.createProduct("Synthetic deleted pad", category, "", "3", "80")
        val second = shop.createProduct("Synthetic deleted bolt", category, "", "3", "10")
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "Synthetic deleted lines", mapOf(first to "1", second to "1"))
        shop.deleteProduct(first, admin)
        shop.deleteProduct(second, admin)
        assertTrue(shop.applyConfirmedStock(shop.snapshot().datasetId, first, 0, 1, UUID.randomUUID().toString()))
        assertEquals("Deleted lines must remain until explicitly removed even when stock reaches zero", 2, shop.snapshot().carts.single().lines.size)
        val current = shop.snapshot().carts.single()
        shop.saveCart(cart, current.editVersion, current.customer, mapOf(first to "1", second to "0"))
        assertEquals(first, shop.snapshot().carts.single().lines.single().productId)
        assertTrue(runCatching { shop.checkoutNew(cart, shop.snapshot().carts.single().editVersion, "80") }.isFailure)
    } }

    @Test fun multipleDeletedLinesCanBeRemovedOneAtATimeWithoutEditingTheRemainingLine() = runBlocking { withShop { shop, _ ->
        val category = shop.snapshot().categories.first().id
        val first = shop.createProduct("Synthetic deleted pad", category, "", "3", "80")
        val second = shop.createProduct("Synthetic deleted bolt", category, "", "3", "10")
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "Synthetic two deleted lines", mapOf(first to "1", second to "1"))
        shop.deleteProduct(first, admin)
        shop.deleteProduct(second, admin)
        val result = runCatching { shop.saveCart(cart, 1, "Synthetic two deleted lines", mapOf(first to "0", second to "1")) }
        assertTrue("Removing one deleted line must retain another unchanged deleted line", result.isSuccess)
        assertEquals(second, shop.snapshot().carts.single().lines.single().productId)
        assertTrue(runCatching { shop.checkoutNew(cart, result.getOrThrow(), "80") }.isFailure)
        shop.saveCart(cart, result.getOrThrow(), "Synthetic two deleted lines", mapOf(second to "0"))
        assertTrue(shop.snapshot().carts.single().lines.isEmpty())
        assertEquals(listOf(3L, 3L), shop.snapshot().products.map { it.quantity })
    } }

    @Test fun onlyExplicitAdminRestoreClearsTombstoneWithANewerDurableIntent() = runBlocking {
        withShop { shop, name ->
            val id = shop.createProduct("Synthetic restore pad", shop.snapshot().categories.first().id, "", "3", "80")
            shop.deleteProduct(id, admin)
            val deleted = shop.snapshot()
            for (role in listOf(ShopRole.Staff, ShopRole.Owner)) {
                val member = ShopMembership("synthetic-other", role, com.nadim.bikepart.sync.ShopPermission.entries.toSet())
                assertTrue("Even every delegated permission must not authorize restoration", runCatching { shop.restoreProduct(id, member) }.isFailure)
                assertEquals(deleted, shop.snapshot())
                assertEquals(1, intents(name).size)
            }
            shop.restoreProduct(id, admin)
            assertFalse("An explicit authorized restoration must clear the tombstone", shop.snapshot().products.single().deleted)
            assertEquals(deleted.products.single().copy(deleted = false), shop.snapshot().products.single())
            val queued = intents(name)
            assertEquals(listOf("delete", "restore"), queued.map { it.getString("kind") })
            assertNotEquals(queued[0].getString("operationId"), queued[1].getString("operationId"))
            val stamps = queued.map { com.nadim.bikepart.sync.LiveEditStamp(it.getString("editedAtMillis").toLong(),
                it.getString("counter").toLong(), it.getString("actorUid"), it.getString("operationId")) }
            assertTrue(stamps[1] > stamps[0])
            shop.restoreProduct(id, admin)
            assertEquals(2, intents(name).size)
        }
    }

    @Test fun localDeletePreservesStockCartSaleOpeningAndStableIdentityWhileQueuingTombstone() = runBlocking {
        withShop { shop, name ->
            val id = shop.createProduct("Synthetic retained pad", shop.snapshot().categories.first().id, "", "3", "80")
            val sold = shop.createCart()
            shop.saveCart(sold, 0, "Synthetic receipt", mapOf(id to "1"))
            val receipt = shop.checkoutNew(sold, 1, "80")
            val open = shop.createCart()
            shop.saveCart(open, 0, "Synthetic draft", mapOf(id to "1"))
            val before = shop.snapshot()
            val opening = shop.openingHistory(id)
            shop.deleteProduct(id, admin)
            val after = shop.snapshot()
            assertTrue("Deletion must create an independent tombstone even with stock and cart references", after.products.single().deleted)
            assertFalse(after.products.single().archived)
            assertEquals(before.products.single().copy(deleted = true), after.products.single())
            assertEquals(before.carts, after.carts)
            assertEquals(receipt, shop.receipt(sold))
            assertEquals(opening, shop.openingHistory(id))
            assertEquals(before.datasetId, after.datasetId)
            assertEquals(Math.addExact(before.revision, 1L), after.revision)
            val intent = intents(name).single()
            assertEquals("delete", intent.getString("kind"))
            assertEquals(admin.uid, intent.getString("actorUid"))
            val change = intent.getJSONArray("changes").getJSONObject(0)
            assertEquals("products-$id", change.getString("recordKey"))
            assertEquals(0, change.getJSONObject("fields").length())
            shop.deleteProduct(id, admin)
            assertEquals(after, shop.snapshot())
            assertEquals(1, intents(name).size)
        }
    }
}
