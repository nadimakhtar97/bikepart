package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.core.app.ActivityScenario
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.printing.LabelPrinter
import com.nadim.bikepart.printing.UsbLabelPrinter
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CartRow
import com.nadim.bikepart.shop.DriveTransportFactory
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.ui.carts.CartList
import com.nadim.bikepart.ui.theme.BikepartTheme
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

/** Behavioral tracer for the complete cart aggregate write seam. */
class SharedCartSyncTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun outbox(name: String): List<String> = SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, 0,
    ).use { db ->
        db.rawQuery("SELECT payloadJson FROM live_sync_outbox ORDER BY editedAtMillis,counter,operationId", null).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    private fun cartFields(payload: String, cartId: String): JSONObject {
        val change = JSONObject(payload).getJSONArray("changes").getJSONObject(0)
        assertEquals("cart", change.getString("audience"))
        assertEquals("carts-$cartId", change.getString("recordKey"))
        return change.getJSONObject("fields")
    }

    private fun cartStamp(time: Long) = JSONObject().put("editedAtMillis", time.toString())
        .put("counter", "0").put("actorId", "console").put("operationId", UUID.randomUUID().toString())

    private fun cartLines(vararg lines: Triple<String, Long, Long>): JSONArray = JSONArray().apply {
        lines.sortedBy { it.first }.forEach { (productId, quantity, price) ->
            put(JSONObject().put("productId", productId).put("quantity", quantity.toString())
                .put("quotedPriceRupees", price.toString()))
        }
    }

    private fun completeCartFields(cartId: String, number: Long, originDeviceId: String, originLabel: String,
        customer: String, lines: JSONArray, editVersion: Long, terminal: Boolean = false): JSONObject = JSONObject()
        .put("cartId", cartId).put("number", number.toString()).put("customer", customer)
        .put("lines", lines).put("originDeviceId", originDeviceId).put("originLabel", originLabel)
        .put("editVersion", editVersion.toString()).put("terminal", terminal)

    private fun cartRecord(cartId: String, fields: JSONObject, stamps: Map<String, Long>,
        terminal: Boolean = false): JSONObject {
        val stampsJson = JSONObject()
        fields.keys().forEach { field -> stampsJson.put(field, cartStamp(stamps[field] ?: 100L)) }
        if (terminal) stampsJson.put("\$deleted", cartStamp(stamps["\$deleted"] ?: 100L))
        return JSONObject().put("recordKey", "carts-$cartId").put("fields", fields).put("stamps", stampsJson)
            .put("deleted", terminal).put("dependencies", JSONArray())
    }

    private fun cartCommit(session: LiveSyncSession, revision: Long, change: JSONObject): String {
        val payload = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
            .put("epoch", session.epoch).put("revision", revision).put("operationId", UUID.randomUUID().toString())
            .put("audience", "cart").put("complete", true)
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(listOf(change))))))
            .put("dependencies", JSONArray())
        val digest = LocalBackup.hash(canonicalLiveJson(payload).toByteArray(Charsets.UTF_8))
        return payload.put("digest", digest).toString()
    }

    private fun cartAudienceCount(name: String): Int = outbox(name).count { payload ->
        val changes = JSONObject(payload).getJSONArray("changes")
        (0 until changes.length()).any { index -> changes.getJSONObject(index).getString("audience") == "cart" }
    }

    private fun productCommit(session: LiveSyncSession, revision: Long, productId: String, sku: String,
        title: String, description: String, categoryId: String, price: Long, stampTime: Long): String {
        val operation = UUID.randomUUID().toString()
        val fields = JSONObject().put("sku", sku).put("title", title).put("description", description)
            .put("priceRupees", price.toString()).put("threshold", JSONObject.NULL).put("archived", false)
            .put("categoryAttributes", JSONObject().put("categoryId", categoryId)
                .put("attributes", JSONObject()).put("historicalAttributes", JSONArray()))
        val stamps = JSONObject()
        fields.keys().forEach { key -> stamps.put(key, JSONObject().put("editedAtMillis", stampTime.toString())
            .put("counter", "0").put("actorId", "synthetic-console").put("operationId", operation)) }
        val dependencies = JSONArray(listOf("categories-$categoryId"))
        val change = JSONObject().put("recordKey", "products-$productId").put("fields", fields)
            .put("stamps", stamps).put("deleted", false).put("dependencies", dependencies)
        val payload = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
            .put("epoch", session.epoch).put("revision", revision).put("operationId", operation)
            .put("audience", "public").put("complete", true).put("dependencies", dependencies)
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(listOf(change))))))
        return payload.put("digest", LocalBackup.hash(canonicalLiveJson(payload).toByteArray(Charsets.UTF_8)))
            .toString()
    }

    @Test
    fun sameLineGroupLwwAndIndependentHeaderMerge() = runBlocking {
        val name = "shared-cart-lww-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val first = shop.createProduct("Synthetic merge first", category, "", "5", "25")
                val second = shop.createProduct("Synthetic merge second", category, "", "5", "40")
                val cartId = shop.createCart()
                val cart = shop.snapshot().carts.single()
                val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                    ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
                fun fields(customer: String, lines: JSONArray, editVersion: Long) = completeCartFields(
                    cartId, cart.number, cart.originDeviceId, cart.originLabel, customer, lines, editVersion)

                val initial = fields("", cartLines(Triple(first, 1, 25)), 0)
                assertTrue(shop.stageLiveCommit(cartCommit(session, 1,
                    cartRecord(cartId, initial, mapOf("base" to 100L))), session) { true })
                assertEquals(listOf(first), shop.snapshot().carts.single().lines.map { it.productId })

                val header = fields("Ann", cartLines(Triple(first, 1, 25)), 1)
                assertTrue(shop.stageLiveCommit(cartCommit(session, 2,
                    cartRecord(cartId, header, mapOf("customer" to 200L, "editVersion" to 200L))), session) { true })
                assertEquals("Ann", shop.snapshot().carts.single().customer)

                val lineGroup = fields("Ann", cartLines(Triple(second, 3, 40)), 2)
                assertTrue(shop.stageLiveCommit(cartCommit(session, 3,
                    cartRecord(cartId, lineGroup, mapOf("customer" to 200L, "lines" to 300L, "editVersion" to 300L))),
                    session) { true })
                val independent = shop.snapshot().carts.single()
                assertEquals("Ann", independent.customer)
                assertEquals(listOf(second), independent.lines.map { it.productId })

                val winner = cartLines(Triple(first, 2, 25), Triple(second, 3, 40))
                val loser = cartLines(Triple(first, 5, 25))
                assertTrue(shop.stageLiveCommit(cartCommit(session, 4,
                    cartRecord(cartId, fields("Ann", winner, 4),
                        mapOf("customer" to 200L, "lines" to 500L, "editVersion" to 500L))), session) { true })
                assertFalse(shop.stageLiveCommit(cartCommit(session, 5,
                    cartRecord(cartId, fields("Ann", loser, 5),
                        mapOf("customer" to 200L, "lines" to 400L, "editVersion" to 400L))), session) { true })
                val merged = shop.snapshot().carts.single()
                assertEquals(listOf(first, second).sorted(), merged.lines.map { it.productId }.sorted())
                assertEquals(2L, merged.lines.single { it.productId == first }.quantity)
                assertEquals(170L, merged.totalRupees)

                val before = shop.snapshot()
                val withTotal = fields("Ann", winner, 6).put("total", "170")
                try {
                    shop.stageLiveCommit(cartCommit(session, 6, cartRecord(cartId, withTotal, emptyMap())), session) { true }
                    fail("A cart total field must never be merged")
                } catch (_: IllegalArgumentException) {
                } catch (_: org.json.JSONException) {
                }
                assertEquals(before, shop.snapshot())
                assertFalse(shop.snapshot().carts.single().lines.isEmpty())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun createSaveAndDiscardSyncAsOneAggregate() = runBlocking {
        val name = "shared-cart-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val product = shop.createProduct(
                    "Synthetic shared-cart pad",
                    shop.snapshot().categories.first().id,
                    "",
                    "3",
                    "80",
                )
                val cartId = shop.createCart(actorUid = "synthetic-member")
                val createdOutbox = outbox(name)
                assertEquals("Creating an empty cart must capture its aggregate intent", 1, createdOutbox.size)
                val created = cartFields(createdOutbox.single(), cartId)
                assertEquals(cartId, created.getString("cartId"))
                assertEquals("", created.getString("customer"))
                assertEquals(0, created.getJSONArray("lines").length())
                assertEquals(false, created.getBoolean("terminal"))

                shop.saveCart(cartId, 0, "Synthetic customer", mapOf(product to "2"), actorUid = "synthetic-member", customerPhone = "+1 202 555 0100")
                val saved = cartFields(outbox(name).last(), cartId)
                assertFalse(outbox(name).any { it.contains("202 555 0100") || it.contains("customerPhone") })
                assertEquals(cartId, saved.getString("cartId"))
                assertEquals("Synthetic customer", saved.getString("customer"))
                assertEquals(1, saved.getJSONArray("lines").length())
                val line = saved.getJSONArray("lines").getJSONObject(0)
                assertEquals(product, line.getString("productId"))
                assertEquals("2", line.getString("quantity"))
                assertEquals("80", line.getString("quotedPriceRupees"))

                val clearedVersion = shop.saveCart(cartId, 1, "Synthetic customer", emptyMap(), actorUid = "synthetic-member")
                val cleared = cartFields(outbox(name).last(), cartId)
                assertEquals(0, cleared.getJSONArray("lines").length())
                assertEquals("Synthetic customer", cleared.getString("customer"))

                shop.discardCart(cartId, clearedVersion, actorUid = "synthetic-member")
                val discardPayload = outbox(name).last()
                assertEquals("delete", JSONObject(discardPayload).getString("kind"))
                val discarded = cartFields(discardPayload, cartId)
                assertEquals(cartId, discarded.getString("cartId"))
                assertTrue(discarded.getBoolean("terminal"))
                assertTrue(shop.snapshot().carts.none { it.id == cartId })
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun saleCommitClosesSharedCartAndOldDraftCannotReopenIt() = runBlocking {
        val name = "shared-cart-sale-terminal-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val product = shop.createProduct(
                    "Synthetic terminal cart pad",
                    shop.snapshot().categories.first().id,
                    "",
                    "5",
                    "25",
                )
                val cartId = shop.createCart(actorUid = "synthetic-member")
                val version = shop.saveCart(cartId, 0, "Synthetic buyer", mapOf(product to "1"),
                    actorUid = "synthetic-member")
                val cart = shop.snapshot().carts.single { it.id == cartId }

                val sale = shop.checkoutNew(cartId, version, "25", actorUid = "synthetic-member")
                assertEquals(cartId, sale.cartId)
                assertTrue(shop.snapshot().carts.none { it.id == cartId })

                val terminal = outbox(name).filter { JSONObject(it).getString("kind") == "delete" }
                assertEquals("Checkout must close the shared cart with one terminal intent", 1, terminal.size)
                val fields = cartFields(terminal.single(), cartId)
                assertEquals(cartId, fields.getString("cartId"))
                assertTrue("The checkout cart intent must be terminal", fields.getBoolean("terminal"))

                val staleFields = completeCartFields(cartId, cart.number, cart.originDeviceId,
                    cart.originLabel, "Stale buyer", cartLines(Triple(product, 1, 25)), version)
                val staleRecord = cartRecord(cartId, staleFields, mapOf("customer" to 999L))
                val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                    ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
                assertFalse(shop.stageLiveCommit(cartCommit(session, 1, staleRecord), session) { true })
                assertTrue(shop.snapshot().carts.none { it.id == cartId })

                val retried = shop.checkout(cartId, version, "25")
                assertEquals(sale.id, retried.id)
                assertEquals(1, shop.salesForTest().size)
                assertEquals(4L, shop.snapshot().products.single { it.id == product }.quantity)
                assertTrue(shop.snapshot().carts.none { it.id == cartId })
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun bothPhonesCartOneRemainDistinct() = runBlocking {
        val nameA = "shared-cart-a-${UUID.randomUUID()}.db"
        val nameB = "shared-cart-b-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, nameA).use { phoneA ->
                Shop.open(context, nameB).use { phoneB ->
                    val cartA = phoneA.createCart(actorUid = "synthetic-member")
                    val cartB = phoneB.createCart(actorUid = "synthetic-member")
                    val databaseA = Shop.openDatabase(context, nameA)
                    val rowA = try { requireNotNull(databaseA.dao().cart(cartA)) } finally { databaseA.close() }
                    val databaseB = Shop.openDatabase(context, nameB)
                    val rowB = try { requireNotNull(databaseB.dao().cart(cartB)) } finally { databaseB.close() }
                    assertEquals(1L, rowA.number)
                    assertEquals(1L, rowB.number)
                    assertNotEquals(cartA, cartB)
                    assertTrue(rowA.originDeviceId.isNotBlank())
                    assertTrue(rowB.originDeviceId.isNotBlank())
                    assertNotEquals(rowA.originDeviceId, rowB.originDeviceId)

                    val convergenceDatabase = Shop.openDatabase(context, nameA)
                    try {
                        convergenceDatabase.dao().insertCart(
                            CartRow(
                                id = rowB.id,
                                number = rowB.number,
                                customer = rowB.customer,
                                editVersion = rowB.editVersion,
                                stockReductions = rowB.stockReductions,
                                originDeviceId = rowB.originDeviceId,
                                originLabel = rowB.originLabel,
                            )
                        )
                    } finally {
                        convergenceDatabase.close()
                    }

                    val converged = phoneA.snapshot()
                    assertEquals(setOf(cartA, cartB), converged.carts.map { it.id }.toSet())
                    assertEquals(listOf(1L, 1L), converged.carts.map { it.number }.sorted())
                    val localCart = converged.carts.single { it.id == cartA }
                    val remoteCart = converged.carts.single { it.id == cartB }
                    assertTrue(converged.localOriginDeviceId.isNotBlank())
                    assertEquals(rowA.originDeviceId, converged.localOriginDeviceId)
                    assertEquals(rowA.originDeviceId, localCart.originDeviceId)
                    assertEquals(rowB.originDeviceId, remoteCart.originDeviceId)
                    assertEquals(rowB.originLabel, remoteCart.originLabel)

                    val lookupDatabase = Shop.openDatabase(context, nameA)
                    try {
                        assertEquals(cartA, lookupDatabase.dao().cart(cartA)?.id)
                        assertEquals(cartB, lookupDatabase.dao().cart(cartB)?.id)
                    } finally {
                        lookupDatabase.close()
                    }

                    val secondLocal = phoneA.createCart(actorUid = "synthetic-member")
                    val afterSecond = phoneA.snapshot()
                    assertEquals(2L, afterSecond.carts.single { it.id == secondLocal }.number)
                    assertEquals(3, afterSecond.carts.size)
                }
            }
        } finally {
            context.deleteDatabase(nameA)
            context.deleteDatabase(nameB)
        }
    }

    @Test
    fun remoteStockClampAndPriceChangeDoNotEchoAsUserEdits() = runBlocking {
        val name = "shared-cart-projection-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val categoryId = shop.snapshot().categories.first().id
                val productId = shop.createProduct("Synthetic projection pad", categoryId, "", "5", "80")
                val cartId = shop.createCart(actorUid = "synthetic-member")
                shop.saveCart(cartId, 0, "Synthetic customer", mapOf(productId to "4"), actorUid = "synthetic-member")
                val initial = shop.snapshot().carts.single { it.id == cartId }
                assertEquals("create and save are the only local cart intents", 2, cartAudienceCount(name))

                val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                    ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
                val product = shop.snapshot().products.single { it.id == productId }
                assertTrue(shop.stageLiveCommit(productCommit(session, 1, productId, product.sku,
                    product.title, product.description, product.categoryId, 90, 1), session) { true })
                assertTrue(shop.applyConfirmedStock(session.datasetId, productId, 2, 1,
                    UUID.randomUUID().toString()))

                val clamped = shop.snapshot().carts.single { it.id == cartId }
                assertEquals(2L, clamped.lines.single().quantity)
                assertEquals(90L, clamped.lines.single().quotedPriceRupees)
                assertEquals(mapOf(productId to 2L), clamped.stockReductions)
                assertEquals("remote projections must not enqueue cart edits", 2, cartAudienceCount(name))

                val currentFields = completeCartFields(cartId, initial.number, initial.originDeviceId,
                    initial.originLabel, clamped.customer, cartLines(Triple(productId, 2, 90)), clamped.editVersion)
                shop.stageLiveCommit(cartCommit(session, 1, cartRecord(cartId, currentFields,
                    currentFields.keys().asSequence().associateWith { 400L })), session) { true }

                val staleFields = completeCartFields(cartId, initial.number, initial.originDeviceId,
                    initial.originLabel, clamped.customer, cartLines(Triple(productId, 4, 80)), clamped.editVersion + 1)
                assertTrue(shop.stageLiveCommit(cartCommit(session, 2, cartRecord(cartId, staleFields,
                    staleFields.keys().asSequence().associateWith { 500L })), session) { true })

                val projected = shop.snapshot().carts.single { it.id == cartId }
                assertEquals(2L, projected.lines.single().quantity)
                assertEquals(90L, projected.lines.single().quotedPriceRupees)
                assertEquals(mapOf(productId to 2L), projected.stockReductions)
                assertEquals(cartId, projected.id)
                assertEquals(initial.number, projected.number)
                assertEquals(initial.originDeviceId, projected.originDeviceId)
                assertEquals(initial.originLabel, projected.originLabel)
                assertEquals("stale aggregate must not echo a cart intent", 2, cartAudienceCount(name))

                val revisionBefore = shop.snapshot().revision
                assertFalse(shop.stageLiveCommit(productCommit(session, 2, productId, product.sku,
                    product.title, product.description, product.categoryId, 90, 10), session) { true })
                val repeatedSnapshot = shop.snapshot()
                val repeated = repeatedSnapshot.carts.single { it.id == cartId }
                assertEquals("an unchanged projection must not bump editVersion",
                    projected.editVersion, repeated.editVersion)
                assertEquals(projected.lines, repeated.lines)
                assertEquals("an unchanged projection must not advance the visible revision",
                    revisionBefore, repeatedSnapshot.revision)
                assertEquals(2, outbox(name).size)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun equalCartNumbersRemainVisiblyDistinct() {
        val shop = ShopSnapshot(
            categories = emptyList(), products = emptyList(), revision = 1,
            appearance = Appearance.Light, localOriginDeviceId = "device-a",
            carts = listOf(
                Cart("local-uuid", 1, "", 0, emptyList(), originDeviceId = "device-a", originLabel = "This phone"),
                Cart("remote-uuid", 1, "", 0, emptyList(), originDeviceId = "device-b", originLabel = "Other phone"),
            ),
        )
        var opened: String? = null
        compose.setContent {
            BikepartTheme {
                CartList(
                    shop = shop,
                    busy = false,
                    onOpen = { opened = it },
                    onDelete = {},
                    onSelectionModeChanged = {},
                )
            }
        }

        compose.onNodeWithText("Cart 1", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Cart 1 · Other phone", useUnmergedTree = true).assertIsDisplayed()

        compose.onNode(hasText("Cart 1") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals("local-uuid", opened) }
        compose.onNode(hasText("Cart 1 · Other phone") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals("remote-uuid", opened) }
    }
}

@HiltAndroidTest
class SharedCartDraftTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Inject internal lateinit var automaticBackup: AutomaticBackup
    @Inject internal lateinit var driveTransports: DriveTransportFactory
    @Inject internal lateinit var syncCoordinator: ShopSyncCoordinator
    @Inject internal lateinit var offlineDevice: Provider<OfflineCheckoutDevice>
    @Inject internal lateinit var firebaseAuth: FirebaseAuth
    @Inject internal lateinit var sharedShop: SharedShop
    @Inject internal lateinit var printerFactory: UsbLabelPrinter.Factory
    @Inject internal lateinit var labelPrinter: Provider<LabelPrinter>

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun await(text: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private fun click(text: String) {
        val target = if (text == "Carts") {
            hasText(text) and hasClickAction() and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        } else {
            hasText(text) and hasClickAction()
        }
        compose.onNode(target).performClick()
    }

    @Test fun remoteCartEditMarksBufferedDraftStaleWithoutErasingTyping() {
        val token = System.nanoTime().toString()
        val databaseName = "shared-cart-draft-$token.db"
        val title = "Draft part $token"
        lateinit var productId: String
        lateinit var cartId: String
        lateinit var initial: Cart
        runBlocking {
            Shop.open(context, databaseName).use { shop ->
                productId = shop.createProduct(title, shop.snapshot().categories.first().id, "", "5", "25")
                cartId = shop.createCart()
                shop.saveCart(cartId, 0, "", mapOf(productId to "1"))
                initial = shop.snapshot().carts.single { it.id == cartId }
            }
        }
        shopSession.databaseName = databaseName
        val quantityMatcher = hasContentDescription("Increase quantity of $title")
        val customerMatcher = hasSetTextAction() and hasContentDescription(context.getString(R.string.cart_customer_label))
        var model: ShopViewModel? = null

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { model = ViewModelProvider(it)[ShopViewModel::class.java] }
            await("Carts")
            click("Carts")
            await("Cart 1")
            click("Cart 1")
            compose.waitUntil(15_000) { compose.onAllNodes(quantityMatcher).fetchSemanticsNodes().isNotEmpty() }

            compose.onNode(quantityMatcher).performScrollTo().assertIsDisplayed()
            val viewModel = requireNotNull(model)
            compose.runOnIdle { repeat(2) { viewModel.stepCart(productId, 1) } }
            runBlocking {
                repository.currentShop().saveCart(cartId, 1, "Remote customer", mapOf(productId to "1"))
            }

            try {
                compose.waitUntil(15_000) {
                    compose.onAllNodes(hasTestTag("cart-draft-stale")).fetchSemanticsNodes().isNotEmpty()
                }
            } catch (timeout: ComposeTimeoutException) {
                val committed = runBlocking { repository.currentShop().snapshot().carts.singleOrNull() }
                throw AssertionError(
                    "Stale notice did not appear. committed=$committed draft=${viewModel.cartDraft.value} " +
                        "busy=${viewModel.busy.value} error=${viewModel.error.value?.message}",
                    timeout,
                )
            }
            compose.onNodeWithText("3").assertExists()
            compose.onNode(customerMatcher).assert(!hasText("Remote customer"))
            compose.onNodeWithText("Saved cart total: ₹25").assertExists()
            assertEquals(1L, requireNotNull(viewModel.cartDraft.value).cart.editVersion)

            compose.onNodeWithTag("cart-draft-retry").performScrollTo().performClick()
            try {
                compose.waitUntil(15_000) {
                    runBlocking {
                        repository.currentShop().snapshot().carts.singleOrNull()?.let { cart ->
                            cart.customer == "Remote customer" &&
                                cart.lines.singleOrNull()?.productId == productId &&
                                cart.lines.single().quantity == 3L &&
                                cart.editVersion == 3L &&
                                viewModel.cartDraft.value?.dirty == false
                        } == true
                    }
                }
            } catch (timeout: ComposeTimeoutException) {
                val committed = runBlocking { repository.currentShop().snapshot().carts.singleOrNull() }
                throw AssertionError(
                    "Retry did not commit. committed=$committed draft=${viewModel.cartDraft.value} " +
                        "busy=${viewModel.busy.value} error=${viewModel.error.value?.message}",
                    timeout,
                )
            }
            assertTrue(compose.onAllNodes(hasTestTag("cart-draft-stale")).fetchSemanticsNodes().isEmpty())
            assertNull(viewModel.error.value)
            val committed = runBlocking { repository.currentShop().snapshot() }
            assertEquals(1, committed.carts.size)
            val cart = committed.carts.single()
            assertEquals(initial.id, cart.id)
            assertEquals(initial.number, cart.number)
            assertEquals(initial.originDeviceId, cart.originDeviceId)
            assertEquals(initial.originLabel, cart.originLabel)
        }
    }
}
