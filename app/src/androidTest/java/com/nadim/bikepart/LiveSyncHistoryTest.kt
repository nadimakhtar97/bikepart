package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.MovementUploadResult
import com.nadim.bikepart.sync.SaleUploadResult
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.StagedStockCheckout
import com.nadim.bikepart.sync.StockSync
import com.nadim.bikepart.sync.awaitResult
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveSyncHistoryTest {
    @Test fun arrivalCorrectionAndSaleHistorySyncOnce() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        fun port(key: String) = requireNotNull(args.getString(key)?.toIntOrNull()) { "Required emulator argument: $key" }
        val authPort = port("liveAuthPort")
        val storePort = port("liveFirestorePort")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = UUID.randomUUID().toString()
        val names = List(2) { "history-$fixture-$it.db" }
        val options = firebaseOptions()
        val apps = List(2) { FirebaseApp.initializeApp(context, options, "history-$fixture-$it") }
        val stores = apps.map { emulatorStore(it, storePort) }
        val root = "http://127.0.0.1:$storePort/v1/projects/demo-bikepart-permissions/databases/(default)/documents/shops/$fixture"
        try {
            withTimeout(60_000) {
                val auths = apps.map { FirebaseAuth.getInstance(it).apply { useEmulator("127.0.0.1", authPort) } }
                val members = auths.map { auth ->
                    val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                    seed("$root/members/$uid", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
                    ShopMembership(uid, ShopRole.Admin, emptySet())
                }
                val remotes = stores.map { it.collection("shops").document(fixture) }
                val syncs = remotes.indices.map { StockSync(remotes[it], auths[it]) }
                Shop.open(context, names[0]).use { first ->
                    Shop.open(context, names[1]).use { second ->
                        val category = first.snapshot().categories.first().id
                        val target = first.createProduct("History target", category, "", "10", "100")
                        val sentinel = first.createProduct("Snapshot barrier", category, "", "10", "100")
                        val snapshot = first.snapshot()
                        seedCatalog(context, names[1], snapshot, productIds = setOf(sentinel))
                        seed("$root/roomCatalog/active", mapOf("datasetId" to snapshot.datasetId, "generation" to fixture))
                        for (id in listOf(target, sentinel)) seed("$root/stockBalances/$id", mapOf(
                            "datasetId" to snapshot.datasetId, "onHand" to 10L, "revision" to 0L,
                            "operationId" to "", "allocationDesignationId" to "", "allocatedQuantity" to 0L))
                        val epoch = UUID.randomUUID().toString()
                        seed("$root/sync/live", mapOf(
                            "state" to "active", "schemaVersion" to 2L, "minimumClientProtocol" to 2L,
                            "datasetId" to snapshot.datasetId, "epoch" to epoch, "activationId" to fixture,
                            "seedDigest" to "a".repeat(64), "parityDigest" to "b".repeat(64),
                            "legacyWriters" to "blocked"))
                        for (id in listOf(target, sentinel)) seed(
                            "$root/liveGenerations/$epoch/publicHeads/products-$id", mapOf("deleted" to false))
                        val actor = members[0].uid
                        val arrival = "a-${UUID.randomUUID()}"
                        val correction = "b-${UUID.randomUUID()}"
                        first.receiveStock(arrival, target, "3", "60", actorUid = actor, sharePrivateCost = true)
                        first.correctStock(correction, target, CorrectionKind.Loss, "1", "Synthetic loss", actor)
                        first.receiveStock("z-$fixture", sentinel, "1", "0", actorUid = actor)
                        val movements = first.stockSyncOutbox()
                        for (row in movements.sortedBy { it.operationId }) {
                            assertTrue(syncs[0].uploadStockMovement(row) is MovementUploadResult.Confirmed)
                            first.acknowledgeStockSync(row.operationId)
                        }
                        val cart = first.createCart()
                        first.saveCart(cart, 0, "Synthetic customer", mapOf(target to "1"), customerPhone = "+1 202 555 0100")
                        val sale = syncs[0].checkoutOnline(first, cart, 1, "100", actor) { true }
                        assertEquals("+1 202 555 0100", sale.customerPhone)

                        // No public revision document, no public commits, and no Room v2
                        // checkpoint. The seeded activation must allow real receipt/stock reads.
                        assertTrue(syncs[1].catalogReadyForStock(second, members[1]) { true })
                        val listener = launch { syncs[1].listen(second, members[1]) { true } }
                        try {
                            // Firestore orders this snapshot by document ID. The z-event proves
                            // both earlier target movements were attempted with no target in Room.
                            second.observeArrivalHistory(sentinel).first { it.rows.size == 1 }
                            assertTrue(second.snapshot().products.none { it.id == target })
                            seedCatalog(context, names[1], first.snapshot(), adoptDataset = false, productIds = setOf(target, sentinel))
                            // The fixture writes through a different Room handle. Publish a local
                            // revision as the real catalog importer would, without a Firestore write.
                            second.createCart()
                            val caughtUp = withTimeoutOrNull(5_000) {
                                second.observeArrivalHistory(target).first { it.rows.size == 1 }
                            }
                            assertNotNull("History received before its Room product must retry without another Firestore write", caughtUp)
                            second.observeCorrectionHistory(target).first { it.rows.size == 1 }
                            second.snapshots.first { second.receipt(cart)?.id == sale.id && it.products.single { p -> p.id == target }.quantity == 11L }
                            assertEquals(60L, second.observeArrivalHistory(target).first().rows.single().unitCostRupees)
                            assertEquals("Synthetic customer", second.receipt(cart)?.customer)
                            assertEquals("+1 202 555 0100", second.receipt(cart)?.customerPhone)
                        } finally { listener.cancelAndJoin() }
                        // Lost acknowledgment and listener restart both replay immutable identities.
                        movements.forEach { assertTrue(syncs[0].uploadStockMovement(it) is MovementUploadResult.Confirmed) }
                        val replay = launch { syncs[1].listen(second, members[1]) { true } }
                        try {
                            second.snapshots.first { it.products.single { p -> p.id == target }.quantity == 11L }
                            assertEquals(1, second.observeArrivalHistory(target).first().rows.size)
                            assertEquals(1, second.observeCorrectionHistory(target).first().rows.size)
                            assertEquals(sale.id, second.receipt(cart)?.id)
                            assertEquals(2, remotes[0].collection("stockOperations").whereEqualTo("productId", target).get(Source.SERVER).awaitResult().size())
                            assertEquals(1, remotes[0].collection("sales").get(Source.SERVER).awaitResult().size())
                        } finally { replay.cancelAndJoin() }

                        val device = com.nadim.bikepart.sync.OfflineCheckoutDevice("b".repeat(64))
                        val offline = StockSync(remotes[0], auths[0], offlineDevice = device)
                        val allocation = mapOf(sentinel to 1L)
                        offline.assignOfflineAllocation(snapshot.datasetId, device.designationId, allocation)
                        first.installOfflineAllocation(device.designationId, allocation)
                        val offlineCart = first.createCart()
                        val version = first.saveCart(offlineCart, 0, "", mapOf(sentinel to "1"),
                            customerPhone = "+1 202 555 0101")
                        val offlineSale = first.checkoutOffline(offlineCart, version, "100", device, actor)
                        val queued = first.stockSyncOutbox().single { it.operationId == offlineSale.id }
                        assertTrue(offline.uploadOfflineSale(queued) is SaleUploadResult.Confirmed)
                        val reconnect = launch { syncs[1].listen(second, members[1]) { true } }
                        try {
                            second.snapshots.first { second.receipt(offlineCart) != null }
                            assertEquals("+1 202 555 0101", second.receipt(offlineCart)?.customerPhone)
                        } finally { reconnect.cancelAndJoin() }
                    }
                }
                Shop.open(context, names[1]).use { reopened ->
                    val target = reopened.snapshot().products.single { it.title == "History target" }
                    assertEquals(11L, target.quantity)
                    assertEquals(1, reopened.observeArrivalHistory(target.id).first().rows.size)
                    assertEquals(1, reopened.observeCorrectionHistory(target.id).first().rows.size)
                }
            }
        } finally {
            stores.forEach { it.terminate().awaitResult() }
            apps.forEach(FirebaseApp::delete)
            names.forEach(context::deleteDatabase)
        }
    }

    @Test fun activeMarkerCheckoutIsIdempotentAndBlocksStaleDraft() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        fun port(key: String) = requireNotNull(args.getString(key)?.toIntOrNull()) { "Required emulator argument: $key" }
        val authPort = port("liveAuthPort")
        val storePort = port("liveFirestorePort")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = UUID.randomUUID().toString()
        val name = "marker-checkout-$fixture.db"
        val app = FirebaseApp.initializeApp(context, firebaseOptions(), "marker-$fixture")
        val store = emulatorStore(app, storePort)
        val root = "http://127.0.0.1:$storePort/v1/projects/demo-bikepart-permissions/databases/(default)/documents/shops/$fixture"
        try {
            withTimeout(90_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", authPort) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                seed("$root/members/$uid", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
                val remote = store.collection("shops").document(fixture)
                val sync = StockSync(remote, auth)
                val membership = ShopMembership(uid, ShopRole.Admin, emptySet())
                val epoch = UUID.randomUUID().toString()
                val fence = 7L
                var soldCart = ""
                Shop.open(context, name).use { shop ->
                    val category = shop.snapshot().categories.first().id
                    val product = shop.createProduct("Marker receipt target", category, "", "10", "100")
                    val foreignProduct = shop.createProduct("Marker foreign target", category, "", "5", "100")
                    val snapshot = shop.snapshot()
                    seedLiveBaseline(context, name, snapshot.datasetId)
                    seed("$root/roomCatalog/active", mapOf("datasetId" to snapshot.datasetId, "generation" to fixture))
                    for ((id, quantity) in listOf(product to 10L, foreignProduct to 5L)) seed("$root/stockBalances/$id", mapOf(
                        "datasetId" to snapshot.datasetId, "onHand" to quantity, "revision" to 0L,
                        "operationId" to "", "allocationDesignationId" to "", "allocatedQuantity" to 0L))
                    // The v2 fence is active for every checkout below. A mismatched attempt
                    // fence is rejected by firestore.rules, so this test cannot silently pass
                    // through the legacy no-marker path.
                    seed("$root/sync/live", mapOf(
                        "schemaVersion" to 2L, "minimumClientProtocol" to 2L,
                        "datasetId" to snapshot.datasetId, "epoch" to epoch,
                        "state" to "active", "checkoutFence" to fence,
                    ))
                    // Production rules fail closed on an accepted product identity while
                    // the marker is active (firestore.rules:353-357).
                    for (id in listOf(product, foreignProduct)) seed(
                        "$root/liveGenerations/$epoch/publicHeads/products-$id",
                        mapOf("deleted" to false),
                    )

                    val foreignCart = shop.createCart()
                    val foreignVersion = shop.saveCart(foreignCart, 0, "", mapOf(foreignProduct to "1"))
                    SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
                        db.execSQL("UPDATE carts SET originDeviceId = ? WHERE id = ?",
                            arrayOf(UUID.randomUUID().toString(), foreignCart))
                    }
                    val rejected = runCatching {
                        shop.prepareOnlineCheckout(foreignCart, foreignVersion, "100", uid)
                    }.exceptionOrNull()
                    assertTrue("Expected ForeignCartCheckout, got $rejected",
                        rejected is IllegalStateException && rejected::class.simpleName == "ForeignCartCheckout")
                    assertTrue("A foreign-origin cart must not queue a stock attempt",
                        shop.stockSyncOutbox().none { it.operationId == foreignCart })
                    assertFalse("A foreign-origin cart must not create a remote attempt",
                        remote.collection("stockCheckoutAttempts").document(foreignCart).get(Source.SERVER).awaitResult().exists())
                    assertFalse("A foreign-origin cart must not create a sale",
                        remote.collection("sales").document(foreignCart).get(Source.SERVER).awaitResult().exists())
                    assertEquals(5L, shop.snapshot().products.single { it.id == foreignProduct }.quantity)
                    assertEquals(5L, remote.collection("stockBalances").document(foreignProduct)
                        .get(Source.SERVER).awaitResult().getLong("onHand"))

                    val cart = shop.createCart()
                    soldCart = cart
                    val version = shop.saveCart(cart, 0, "Synthetic marker customer", mapOf(product to "1"))
                    val beforeCheckout = shop.snapshot().carts.single { it.id == cart }
                    val draft = shop.prepareOnlineCheckout(cart, version, "100", uid)

                    val first = sync.checkoutOnline(shop, cart, version, "100", uid) { true }
                    assertEquals("The receipt identity is the cart identity", cart, first.id)
                    val saleRef = remote.collection("sales").document(cart)
                    val firstSale = saleRef.get(Source.SERVER).awaitResult()
                    val firstSaleData = firstSale.data
                    assertEquals("confirmed", firstSale.getString("outcome"))
                    assertEquals(cart, firstSale.getString("saleId"))
                    assertEquals(cart, firstSale.getString("operationId"))
                    val attemptRef = remote.collection("stockCheckoutAttempts").document(cart)
                    val attempt = attemptRef.get(Source.SERVER).awaitResult()
                    assertEquals("committed", attempt.getString("state"))
                    assertEquals(epoch, attempt.getString("lifecycleEpoch"))
                    assertEquals(fence, attempt.getLong("lifecycleFence"))
                    assertEquals(1, remote.collection("sales").get(Source.SERVER).awaitResult().size())
                    assertEquals(9L, shop.snapshot().products.single { it.id == product }.quantity)
                    assertEquals(9L, remote.collection("stockBalances").document(product)
                        .get(Source.SERVER).awaitResult().getLong("onHand"))
                    assertEquals(1, shop.salesForTest().size)

                    val replay = sync.checkoutOnline(shop, cart, version, "100", uid) { true }
                    assertEquals(first.id, replay.id)
                    val reupload = StagedStockCheckout(remote).upload(draft, online = true)
                    assertTrue("Replaying the committed outbox row must return the existing receipt: $reupload",
                        reupload is SaleUploadResult.Confirmed)
                    val replayedSale = saleRef.get(Source.SERVER).awaitResult()
                    assertEquals("A replay must not mutate the immutable sale document", firstSaleData, replayedSale.data)
                    assertEquals(firstSale.getString("payloadJson"), replayedSale.getString("payloadJson"))
                    assertEquals(firstSale.get("stockLines"), replayedSale.get("stockLines"))
                    assertEquals(firstSale.get("receipt"), replayedSale.get("receipt"))
                    assertEquals(1, remote.collection("sales").get(Source.SERVER).awaitResult().size())
                    assertEquals(9L, remote.collection("stockBalances").document(product)
                        .get(Source.SERVER).awaitResult().getLong("onHand"))
                    assertEquals(9L, shop.snapshot().products.single { it.id == product }.quantity)
                    assertEquals(1, shop.salesForTest().size)

                    assertTrue("The sold cart must leave Room", shop.snapshot().carts.none { it.id == cart })

                    // Simulate an observing phone that has the sale receipt but no local tombstone.
                    // The sale-derived guard, not the tombstone, must reject the stale draft.
                    deleteLiveCartTombstone(name, cart)
                    val session = LiveSyncSession(snapshot.datasetId, epoch, membership)
                    shop.stageLiveCommit(cartCommit(session, 1L, beforeCheckout, uid), session) { true }
                    assertTrue("A stale draft must not resurrect a committed sale",
                        shop.snapshot().carts.none { it.id == cart })
                    assertEquals(cart, shop.receipt(cart)?.id)
                }
                val terminal = terminalCartIntents(name, soldCart)
                assertEquals("Exactly one terminal delete intent", 1, terminal.size)
                assertEquals("delete", terminal.single().first)
                assertTrue(terminal.single().second.getJSONObject("fields").getBoolean("terminal"))
                Shop.open(context, name).use { reopened ->
                    assertEquals(1, reopened.salesForTest().size)
                    assertEquals(soldCart, reopened.receipt(soldCart)?.id)
                    assertEquals(1, reopened.receipt(soldCart)?.lines?.size)
                    assertEquals(9L, reopened.snapshot().products.single { it.title == "Marker receipt target" }.quantity)
                    assertTrue("The sold cart must stay gone after process death",
                        reopened.snapshot().carts.none { it.id == soldCart })
                }
            }
        } finally {
            store.terminate().awaitResult()
            app.delete()
            context.deleteDatabase(name)
        }
    }

    private fun firebaseOptions(): FirebaseOptions = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
        .setProjectId("demo-bikepart-permissions").setApplicationId("1:123456789:android:123456789").build()

    private fun emulatorStore(app: FirebaseApp, storePort: Int): FirebaseFirestore =
        FirebaseFirestore.getInstance(app).apply { useEmulator("127.0.0.1", storePort) }

    private fun terminalCartIntents(name: String, cartId: String): List<Pair<String, JSONObject>> {
        val intents = mutableListOf<Pair<String, JSONObject>>()
        SQLiteDatabase.openDatabase(ApplicationProvider.getApplicationContext<Context>().getDatabasePath(name).path, null, 0).use { db ->
            db.rawQuery("SELECT kind, payloadJson FROM live_sync_outbox", null).use { rows ->
                while (rows.moveToNext()) {
                    val payload = JSONObject(rows.getString(1))
                    val changes = payload.getJSONArray("changes")
                    for (index in 0 until changes.length()) {
                        val change = changes.getJSONObject(index)
                        if (change.getString("recordKey") == "carts-$cartId") intents += rows.getString(0) to change
                    }
                }
            }
        }
        return intents
    }

    private fun deleteLiveCartTombstone(name: String, cartId: String) {
        SQLiteDatabase.openDatabase(ApplicationProvider.getApplicationContext<Context>().getDatabasePath(name).path, null, 0).use { db ->
            db.execSQL("DELETE FROM live_record_versions WHERE audience = ? AND recordKey = ?",
                arrayOf("cart", "carts-$cartId"))
        }
    }

    private fun cartCommit(session: LiveSyncSession, revision: Long, cart: Cart, actorUid: String): String {
        val fields = JSONObject()
            .put("cartId", cart.id).put("number", cart.number.toString())
            .put("customer", cart.customer)
            .put("lines", JSONArray().apply {
                cart.lines.sortedBy { it.productId }.forEach { line -> put(JSONObject()
                    .put("productId", line.productId)
                    .put("quantity", line.quantity.toString())
                    .put("quotedPriceRupees", line.quotedPriceRupees.toString())) }
            })
            .put("originDeviceId", cart.originDeviceId)
            .put("originLabel", cart.originLabel)
            .put("editVersion", cart.editVersion.toString())
            .put("terminal", false)
        val stamp = JSONObject().put("editedAtMillis", (System.currentTimeMillis() + 60_000).toString())
            .put("counter", "999").put("actorId", actorUid).put("operationId", UUID.randomUUID().toString())
        val stamps = JSONObject().apply { fields.keys().forEach { put(it, stamp) } }
        val record = JSONObject().put("recordKey", "carts-${cart.id}").put("fields", fields)
            .put("stamps", stamps).put("deleted", false).put("dependencies", JSONArray())
        val body = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
            .put("epoch", session.epoch).put("audience", "cart").put("revision", revision)
            .put("operationId", UUID.randomUUID().toString()).put("complete", true)
            .put("chunks", JSONArray().put(JSONObject().put("id", "0").put("changes", JSONArray().put(record))))
            .put("dependencies", JSONArray())
        val digest = LocalBackup.hash(canonicalLiveJson(body).toByteArray(Charsets.UTF_8))
        return JSONObject(body.toString()).put("digest", digest).toString()
    }

    private fun seed(url: String, fields: Map<String, Any>) {
        fun value(item: Any): JSONObject = when (item) {
            is String -> JSONObject().put("stringValue", item)
            is Boolean -> JSONObject().put("booleanValue", item)
            is Number -> JSONObject().put("integerValue", item.toString())
            is List<*> -> JSONObject().put("arrayValue", JSONObject())
            else -> error("Unsupported fixture value")
        }
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            val encoded = JSONObject()
            fields.forEach { (key, item) -> encoded.put(key, value(item)) }
            connection.outputStream.use { it.write(JSONObject().put("fields", encoded).toString().toByteArray()) }
            assertEquals(200, connection.responseCode)
        } finally { connection.disconnect() }
    }
}
