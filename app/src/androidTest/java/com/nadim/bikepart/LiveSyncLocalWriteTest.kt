package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveSyncLocalWriteTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun database(name: String) = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0)
    private fun intents(name: String): List<Map<String, String?>> = database(name).use { db ->
        db.rawQuery("SELECT * FROM live_sync_outbox ORDER BY editedAtMillis,counter,operationId", null).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.columnNames.indices.associate { rows.columnNames[it] to rows.getString(it) }) }
        }
    }
    private suspend fun withShop(test: suspend (Shop, String) -> Unit) {
        val name = "live-write-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { test(it, name) } } finally { context.deleteDatabase(name) }
    }

    @Test fun localProductAndIntentRollbackTogether() = runBlocking { withShop { shop, name ->
        val before = shop.snapshot()
        database(name).use { it.execSQL("""CREATE TRIGGER reject_live_intent BEFORE INSERT ON live_sync_outbox
            BEGIN SELECT RAISE(ABORT, 'synthetic queue failure'); END""") }
        try {
            shop.writeCatalog("synthetic-admin") { createProduct("Synthetic pad", before.categories.first().id, "", "0", "80") }
            fail("Product committed despite failure to persist its intent")
        } catch (_: android.database.SQLException) {
            assertEquals(before, shop.snapshot())
            assertTrue(intents(name).isEmpty())
            database(name).use { db ->
                db.rawQuery("SELECT lastIssuedMillis,counter FROM live_sync_clock", null).use { clock ->
                    if (clock.moveToFirst()) { assertEquals(0L, clock.getLong(0)); assertEquals(0L, clock.getLong(1)) }
                }
            }
        }
    } }

    @Test fun retryKeepsStampAndOperationIdAfterReopen() = runBlocking {
        val name = "live-reopen-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                shop.writeCatalog("synthetic-admin") { createProduct("Synthetic pad", snapshot().categories.first().id, "", "0", "80") }
            }
            val original = intents(name).single()
            Shop.open(context, name).use { it.snapshot() }
            assertEquals(original, intents(name).single())
            assertEquals("awaiting-enrollment", original["state"])
            assertNull(original["epoch"])
            val body = requireNotNull(original["payloadJson"])
            assertEquals(original["payloadDigest"], LocalBackup.hash(body.toByteArray(Charsets.UTF_8)))
            val json = JSONObject(body)
            assertEquals(original["operationId"], json.getString("operationId"))
            assertEquals(original["editedAtMillis"], json.getString("editedAtMillis"))
        } finally { context.deleteDatabase(name) }
    }

    @Test fun newerEditDoesNotReplaceEarlierQueuedBody() = runBlocking { withShop { shop, name ->
        val id = shop.writeCatalog("synthetic-admin") { createProduct("Synthetic pad", snapshot().categories.first().id, "", "0", "80") }
        val first = intents(name).single()
        shop.writeCatalog("synthetic-admin") { setSellingPrice(id, "90") }
        val after = intents(name)
        assertEquals(2, after.size)
        assertEquals(first, after.first())
        assertNotEquals(after[0]["operationId"], after[1]["operationId"])
        val fields = JSONObject(requireNotNull(after[1]["payloadJson"])).getJSONArray("changes").getJSONObject(0).getJSONObject("fields")
        assertEquals(setOf("priceRupees"), fields.keys().asSequence().toSet())
        assertEquals("90", fields.get("priceRupees"))
    } }

    @Test fun noOpDoesNotAllocateClockOrQueueAnotherIntent() = runBlocking { withShop { shop, name ->
        val id = shop.writeCatalog("synthetic-admin") { createProduct("Synthetic pad", snapshot().categories.first().id, "", "0", "80") }
        val before = intents(name)
        shop.writeCatalog("synthetic-admin") { setSellingPrice(id, "80") }
        assertEquals(before, intents(name))
    } }

    @Test fun legacyAndHeldLiveIntentRetainOneOperationIdentityForCutover() = runBlocking { withShop { shop, name ->
        shop.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1), false)
        shop.writeCatalog("synthetic-admin") {
            createProduct("Synthetic pad", snapshot().categories.first().id, "", "0", "80")
        }
        assertEquals(shop.catalogMutations().single().operationId, intents(name).single()["operationId"])
    } }

    @Test fun newProductCapturesImmutableOpeningAndNewCategoryBeforeFirstPublication() = runBlocking { withShop { shop, name ->
        val id = shop.writeCatalog("synthetic-admin") {
            val category = createCategory("Synthetic new category")
            createProduct("Synthetic created pad", category, "Offline creation", "3", "80", buyingPriceRupees = "41")
        }
        val original = intents(name).single()
        val product = shop.snapshot().products.single { it.id == id }
        assertEquals(3L, product.quantity)
        assertEquals(1, shop.openingHistory(id).size)
        assertEquals("create-product", original["kind"])
        val body = JSONObject(requireNotNull(original["payloadJson"]))
        val changes = body.getJSONArray("changes")
        val fields = (0 until changes.length()).map { changes.getJSONObject(it) }
            .single { it.getString("recordKey") == "products-$id" }.getJSONObject("fields")
        assertEquals("3", fields.getJSONObject("openingStock").getString("quantity"))
        assertEquals(shop.openingHistory(id).single().recordedAt.toString(), fields.getJSONObject("openingStock").getString("recordedAtMillis"))
        assertFalse(fields.has("buyingPriceRupees"))
        assertFalse(fields.has("onHand"))
        assertTrue((0 until changes.length()).any { changes.getJSONObject(it).getString("recordKey") == "categories-${product.categoryId}" })
        Shop.open(context, name).use { reopened ->
            assertEquals(product, reopened.snapshot().products.single())
            assertEquals(original, intents(name).single())
        }
    } }

    @Test fun explicitlyEnrolledCreationWithItsNewCategoryNeedsNoPriorProductBaseline() = runBlocking { withShop { shop, name ->
        // Local transaction boundary only. Remote enrollment verification is covered by emulator cases.
        val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
            ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
        assertTrue(shop.enrollLiveProductEdits("shops/synthetic", session) { true })
        shop.writeCatalog(session.member.uid) {
            createProduct("Synthetic new pad", createCategory("Synthetic new category"), "", "3", "80")
        }
        val original = intents(name).single()
        assertEquals("create-product", original["kind"])
        assertEquals("New identities must not wait for their own prior accepted head", "pending", original["state"])
        assertEquals(session.epoch, original["epoch"])
        assertEquals(session.epoch, JSONObject(requireNotNull(original["payloadJson"])).getString("epoch"))
        Shop.open(context, name).use { assertEquals(original, intents(name).single()) }
    } }

    @Test fun rejectedCreationRetainsLocalBusinessAndImmutableEvidenceWithoutAnAcceptedProduct() = runBlocking { withShop { shop, name ->
        val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
            ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
        assertTrue(shop.enrollLiveProductEdits("shops/synthetic", session) { true })
        val id = shop.writeCatalog(session.member.uid) {
            createProduct("Synthetic rejected pad", createCategory("Synthetic new category"), "", "3", "80")
        }
        val original = shop.liveProductOutbox(session).single()
        val before = shop.snapshot()
        shop.rejectLiveProduct(original, "clock-skew", session) { true }
        val rejected = shop.liveProductOutbox(session).single()
        assertEquals(original.copy(state = "rejected", errorCode = "clock-skew"), rejected)
        assertEquals(before, shop.snapshot())
        assertEquals(3L, shop.openingHistory(id).single().quantity)
        assertEquals("rejected", intents(name).single()["state"])
    } }

    @Test fun typedFindingCreationCarriesItsWholeGraphInsteadOfPublishingAnIncompleteCreation() = runBlocking { withShop { shop, name ->
        val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
            ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
        assertTrue(shop.enrollLiveProductEdits("shops/synthetic", session) { true })
        val id = shop.writeCatalog(session.member.uid) {
            val model = createModel(createMake("Synthetic make"), "Synthetic model")
            val location = createLocation("Synthetic shelf")
            createProduct("Synthetic finding groups", createCategory("Synthetic new category"), "", "3", "80",
                modelIds = setOf(model), locationIds = setOf(location))
        }
        assertEquals("pending", intents(name).single()["state"])
        val changes = JSONObject(requireNotNull(intents(name).single()["payloadJson"])).getJSONArray("changes")
        assertEquals(5, changes.length())
        val productFields = (0 until changes.length()).map { changes.getJSONObject(it) }
            .single { it.getString("recordKey") == "products-$id" }.getJSONObject("fields")
        assertEquals(1, productFields.getJSONArray("fitments").length())
        assertEquals(1, productFields.getJSONArray("locations").length())
        assertEquals(1, shop.snapshot().products.single { it.id == id }.modelIds.size)
        assertEquals(1, shop.snapshot().products.single { it.id == id }.locationIds.size)
    } }

    @Test fun receivingPricePersistsIntentWithArrivalAndRepricesOnlyDrafts() = runBlocking { withShop { shop, name ->
        val id = shop.createProduct("Synthetic receiving pad", shop.snapshot().categories.first().id, "", "3", "80")
        val sold = shop.createCart()
        shop.saveCart(sold, 0, "Synthetic sale", mapOf(id to "1"))
        val receipt = shop.checkout(sold, 1, "80")
        val draft = shop.createCart()
        shop.saveCart(draft, 0, "Synthetic draft", mapOf(id to "1"))
        val arrival = UUID.randomUUID().toString()
        shop.receiveStock(arrival, id, "2", "41", "90", "synthetic-admin")
        val product = shop.snapshot().products.single()
        assertEquals(90L, product.priceRupees)
        assertEquals(4L, product.quantity)
        assertEquals(1, shop.observeArrivalHistory(id).first().rows.size)
        assertEquals(90L, shop.snapshot().carts.single().lines.single().quotedPriceRupees)
        assertEquals(receipt, shop.receipt(sold))
        val captured = intents(name)
        assertEquals("Receiving's actual Shop entry point must persist its public price intent", 1, captured.size)
        val original = captured.single()
        val fields = JSONObject(requireNotNull(original["payloadJson"])).getJSONArray("changes").getJSONObject(0).getJSONObject("fields")
        assertEquals(setOf("priceRupees"), fields.keys().asSequence().toSet())
        assertEquals("90", fields.getString("priceRupees"))
        shop.receiveStock(arrival, id, "2", "41", "90", "synthetic-admin")
        assertEquals(captured, intents(name))
        Shop.open(context, name).use { reopened ->
            assertEquals(product, reopened.snapshot().products.single())
            assertEquals(receipt, reopened.receipt(sold))
            assertEquals(captured, intents(name))
        }
    } }

    @Test fun publicIntentCannotContainBuyingPriceOrPhotoBytes() = runBlocking { withShop { shop, name ->
        shop.writeCatalog("synthetic-admin") { createProduct("Synthetic pad", snapshot().categories.first().id, "", "0", "9223372036854775807") }
        val fields = JSONObject(requireNotNull(intents(name).single()["payloadJson"]))
            .getJSONArray("changes").getJSONObject(0).getJSONObject("fields")
        assertEquals("9223372036854775807", fields.get("priceRupees"))
        assertFalse(fields.has("buyingPriceRupees"))
        assertFalse(fields.has("quantity"))
        assertFalse(fields.has("photo"))
        assertFalse(fields.has("onHand"))
    } }
}
