package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.sync.LiveMarker
import com.nadim.bikepart.sync.LiveSyncSession
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Inbound Room -> actual ViewModel/navigation/screens. Only phone verification uses the emulators. */
@HiltAndroidTest
class LiveSyncReactiveScreensTest : VerifiedActivityTest() {
    override val fixtureDatabase = "live-reactive-${UUID.randomUUID()}.db"
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun await(text: String) {
        try {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("Waiting for $text\n${compose.onRoot().printToString()}", error)
        }
    }

    private fun click(text: String) {
        await(text)
        val node = compose.onNode(hasText(text) and hasClickAction() and !hasSetTextAction())
        if (text != "Add items" || !node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    private fun tab(text: String) {
        compose.onNode(hasText(text) and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.Role,
            androidx.compose.ui.semantics.Role.Tab,
        )).performClick()
    }

    /** Same complete, digest-validated entry point used by LiveShopSync, not a SQL/UI state replacement. */
    private fun applyProduct(shop: Shop, session: LiveSyncSession, revision: Long, title: String,
        description: String, price: Long = 80) = runBlocking {
        val product = shop.snapshot().products.single()
        val fields = JSONObject().put("sku", product.sku).put("title", title).put("description", description)
            .put("priceRupees", price.toString()).put("threshold", JSONObject.NULL).put("archived", false)
            .put("categoryAttributes", JSONObject().put("categoryId", product.categoryId)
                .put("attributes", JSONObject()).put("historicalAttributes", JSONArray()))
        val operation = UUID.randomUUID().toString()
        val stamps = JSONObject()
        fields.keys().forEach { key -> stamps.put(key, JSONObject().put("editedAtMillis", revision.toString())
            .put("counter", "0").put("actorId", "synthetic-console").put("operationId", operation)) }
        val dependencies = JSONArray(listOf("categories-${product.categoryId}"))
        val change = JSONObject().put("recordKey", "products-${product.id}").put("fields", fields)
            .put("stamps", stamps).put("deleted", false).put("dependencies", dependencies)
        val payload = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
            .put("epoch", session.epoch).put("revision", revision).put("operationId", operation)
            .put("audience", "public").put("complete", true).put("dependencies", dependencies)
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(listOf(change))))))
        payload.put("digest", LocalBackup.hash(canonicalLiveJson(payload).toByteArray(Charsets.UTF_8)))
        assertTrue(shop.stageLiveCommit(payload.toString(), session) { repository.isCurrent(shop) })
        assertEquals(title, shop.snapshot().products.single().title)
    }

    @Test fun stockSearchDetailsPickerAndReceiptObserveRoomChanges() {
        val name = fixtureDatabase
        val shop = runBlocking { repository.currentShop() }
        val id = runBlocking {
            shop.createProduct("Synthetic pad initial", shop.snapshot().categories.first().id,
                "Original description", "3", "80")
        }
        val session = LiveSyncSession(runBlocking { shop.snapshot().datasetId }, UUID.randomUUID().toString(), TestShopSession.admin.copy(uid = requireNotNull(shopSession.actorUid())))
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                await("New sale")
                tab("Stock")
                await("Synthetic pad initial")
                applyProduct(shop, session, 1, "Synthetic pad stock update", "Original description")
                await("Synthetic pad stock update")
                compose.onNodeWithText("Synthetic pad initial").assertDoesNotExist()

                // Keep the query and route unchanged while its matching set changes twice.
                val search = compose.onNodeWithContentDescription("Search products")
                search.performTextReplacement("needle-reactive")
                search.performImeAction()
                await("No matching")
                applyProduct(shop, session, 2, "Synthetic pad searchable", "needle-reactive")
                await("Synthetic pad searchable")
                search.assertTextContains("needle-reactive")
                applyProduct(shop, session, 3, "Synthetic pad searchable", "No longer matches")
                await("No matching")
                compose.onNodeWithText("Synthetic pad searchable").assertDoesNotExist()
                search.performTextReplacement("")
                search.performImeAction()
                click("Synthetic pad searchable")
                await("No longer matches")

                // Product identity is unchanged; open detail must not remember the old Product.
                applyProduct(shop, session, 4, "Synthetic pad detail update", "Description changed while open", 90)
                await("Synthetic pad detail update")
                await("Description changed while open")
                assertTrue(runBlocking {
                    shop.applyConfirmedStock(session.datasetId, id, 7, 1, UUID.randomUUID().toString())
                })
                await("7 pieces")
                compose.onNodeWithText("7 pieces").performScrollTo().assertIsDisplayed()

                compose.onNodeWithContentDescription("Back").performClick()
                tab("Home")
                click("New sale")
                click("Add items")
                val pickerSearch = compose.onNodeWithContentDescription("Search products for draft")
                pickerSearch.performTextReplacement("Synthetic pad")
                pickerSearch.performImeAction()
                await("On hand: 7 pieces")
                applyProduct(shop, session, 5, "Synthetic pad picker update", "Picker changed while open", 100)
                await("Synthetic pad picker update")
                pickerSearch.assertTextContains("Synthetic pad")
                compose.onNodeWithText("Synthetic pad detail update").assertDoesNotExist()
                assertTrue(runBlocking {
                    shop.applyConfirmedStock(session.datasetId, id, 6, 2, UUID.randomUUID().toString())
                })
                await("On hand: 6 pieces")
                click("Synthetic pad picker update")
                await("Saved on this phone")
                val cart = runBlocking { shop.snapshot().carts.single() }
                val attempt = runBlocking { shop.prepareOnlineCheckout(cart.id, cart.editVersion, "100", session.member.uid) }
                compose.onNodeWithText("Synthetic pad picker update").assertExists()

                // An already-open cart's historical-receipt subscription recovers the new receipt.
                val lines = mapOf(id to mapOf<String, Any>("beforeBalance" to 6L,
                    "resultBalance" to 5L, "resultRevision" to 3L))
                assertTrue(runBlocking {
                    shop.applyConfirmedSale(session.datasetId, attempt.payload, lines,
                        settleStock = true, acknowledgeQueuedSale = true, confirmedActorUid = session.member.uid)
                })
                await("Receipt saved on this phone")
                val receipt = runBlocking { shop.receipt(cart.id) }
                assertNotNull(receipt)
                assertEquals(100L, receipt!!.totalRupees)
                await("Cash sale · Sale ${receipt.displayNumber}")
                compose.onNodeWithText(receipt.id, substring = true).assertDoesNotExist()
                applyProduct(shop, session, 6, "Synthetic later catalog title", "Later catalog description", 120)
                compose.waitForIdle()
                compose.onNodeWithText("Synthetic pad picker update").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Synthetic later catalog title").assertDoesNotExist()
                assertEquals(receipt, runBlocking { shop.receipt(cart.id) })
                assertEquals(id, receipt.lines.single().productId)
                assertEquals(5L, runBlocking { shop.snapshot().products.single().quantity })
                android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,
                    null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery("SELECT payloadJson FROM live_sync_outbox", null).use { cursor ->
                        val localWrites = buildList {
                            while (cursor.moveToNext()) add(JSONObject(cursor.getString(0)).getJSONArray("changes"))
                        }
                        // The explicit picker add and terminal checkout are legitimate
                        // local cart edits; none of the remote catalog updates can echo.
                        assertEquals("One local draft creation and one terminal edit", 2, localWrites.size)
                        localWrites.forEach { changes ->
                            assertEquals(1, changes.length())
                            assertEquals("cart", changes.getJSONObject(0).getString("audience"))
                            assertEquals("carts-" + cart.id, changes.getJSONObject(0).getString("recordKey"))
                        }
                    }
                }
            }
        } finally {
            runBlocking { repository.close() }
            context.deleteDatabase(name)
        }
    }

    @Test fun syncStatusShowsInactiveStateFromShippedActivity() {
        val name = fixtureDatabase
        shopSession.liveMarkerOverride = null
        shopSession.liveEnrollmentOverride = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                await("More")
                compose.onNodeWithText("More").performClick()
                await("Sync status")
                compose.onNodeWithText("Sync status").performScrollTo().performClick()
                compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("This phone has not confirmed live sync for the shop.").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("This phone is not set up to send product edits yet.").assertExists()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun syncStatusShowsLiveEnrollmentFromShippedActivity() {
        val name = fixtureDatabase
        shopSession.liveMarkerOverride = LiveMarker(UUID.randomUUID().toString(), 0L)
        shopSession.liveEnrollmentOverride = true
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                await("More")
                compose.onNodeWithText("More").performClick()
                await("Sync status")
                compose.onNodeWithText("Sync status").performScrollTo().performClick()
                compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Live sync is active.").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("This phone is connected to send product edits.").assertExists()
                compose.onNodeWithText("A connection does not confirm that an edit synced. This screen has no history of confirmed edits.").assertExists()
                compose.onNodeWithContentDescription("0 edits saved on this phone, not sent").assertExists()
            }
        } finally {
            shopSession.liveMarkerOverride = null
            shopSession.liveEnrollmentOverride = null
            context.deleteDatabase(name)
        }
    }
}
