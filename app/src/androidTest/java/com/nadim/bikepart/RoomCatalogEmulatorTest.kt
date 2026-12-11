package com.nadim.bikepart

import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.CatalogDecision
import com.nadim.bikepart.sync.LiveMarkerReader
import com.nadim.bikepart.sync.LiveProductOutboxDrain
import com.nadim.bikepart.sync.RoomCatalogSync
import com.nadim.bikepart.sync.RoomCatalogWire
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.StagedCheckoutBoundary
import com.nadim.bikepart.sync.StagedStockCheckout
import com.nadim.bikepart.sync.StockSync
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.sync.visibleTo
import com.nadim.bikepart.ui.ShopApp
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject

@HiltAndroidTest
class RoomCatalogEmulatorTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()
    @Inject internal lateinit var outbox: OutboxSyncCoordinator
    @Inject internal lateinit var scheduler: OutboxSyncScheduler

    @Test fun activeV2MarkerBlocksLegacyCatalogWritesAndQueuesLiveIntent() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("catalogAuthPort")?.toIntOrNull()
        val storePort = arguments.getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(context, options, "blocked-catalog-$fixture")
        val name = "blocked-catalog-$fixture.db"
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                val remote = store.collection("shops").document(fixture)
                seed("$root/members/$uid", """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                val member = ShopMembership(uid, ShopRole.Admin, emptySet())
                shopSession.databaseName = name
                shopSession.catalogReceiver = RoomCatalogSync(remote, auth)
                shopSession.outboxAccount.value = member
                shopSession.liveMarkerReader = { datasetId -> LiveMarkerReader(remote, auth).read(datasetId) }
                shopSession.liveProductRemote = LiveProductOutboxDrain(remote, auth)
                val shop = repository.currentShop()
                val product = shop.createProduct("Blocked legacy writer", shop.snapshot().categories.first().id, "", "1", "25")
                val catalog = ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1)
                publish(root, catalog)
                shop.applyConfirmedCatalog(catalog, adoptPristineDataset = false)
                assertTrue(shop.applyConfirmedStock(catalog.datasetId, product, 2, 1, "blocked-arrival"))
                shop.writeCatalog(uid) { createLocation("Blocked counter") }
                val mutation = shop.catalogMutations().single()
                val datasetId = shop.snapshot().datasetId
                val epoch = datasetId
                seed("$root/sync/live", activationMarker(datasetId, epoch))

                outbox.drain(shop)

                val active = remote.collection("roomCatalog").document("active").get(Source.SERVER).awaitResult()
                val generation = requireNotNull(active.getString("generation"))
                val legacy = remote.collection("roomCatalogEdits").document(generation)
                    .collection("records").document(mutation.operationId).get(Source.SERVER).awaitResult()
                assertFalse("An active v2 marker must block the legacy catalog writer", legacy.exists())

                val requests = remote.collection("liveGenerations").document(epoch)
                    .collection("requests").get(Source.SERVER).awaitResult()
                assertTrue("The same pass must enroll and drain a held live intent", requests.documents.isNotEmpty())
            }
        } finally {
            shopSession.liveProductRemote = null
            shopSession.liveMarkerReader = null
            shopSession.outboxAccount.value = null
            shopSession.catalogReceiver = null
            repository.close()
            context.deleteDatabase(name)
            app.delete()
        }
    }
    @Test fun catalogWorkerAndForegroundShareTheOriginalReceiptAfterATransientFailure() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("catalogAuthPort")?.toIntOrNull()
        val storePort = arguments.getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(context, options, "worker-catalog-$fixture")
        val manager = WorkManager.getInstance(context)
        val name = "worker-catalog-$fixture.db"
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                val remote = store.collection("shops").document(fixture)
                seed("$root/members/$uid", """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                val member = ShopMembership(uid, ShopRole.Admin, emptySet())
                shopSession.databaseName = name
                shopSession.catalogReceiver = RoomCatalogSync(remote, auth)
                shopSession.outboxAccount.value = member
                val shop = repository.currentShop()
                val product = shop.createProduct("Brake pads", shop.snapshot().categories.first().id, "", "2", "40")
                val catalog = ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1)
                publish(root, catalog)
                shop.applyConfirmedCatalog(catalog, adoptPristineDataset = false)
                assertTrue(shop.applyConfirmedStock(catalog.datasetId, product, 3, 1, "confirmed-arrival"))
                val location = shop.writeCatalog(uid) { createLocation("Counter") }
                val pending = shop.catalogMutations().single()

                store.disableNetwork().awaitResult()
                assertTrue(outbox.drain(shop))
                assertEquals(pending, shop.catalogMutations().single())
                store.enableNetwork().awaitResult()

                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                shopSession.serverMembership = {
                    started.complete(Unit)
                    release.await()
                    val document = remote.collection("members").document(uid).get(Source.SERVER).awaitResult()
                    member.takeIf { document.getBoolean("active") == true }
                }
                manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
                val foreground = async { outbox.drain(shop) }
                try {
                    started.await()
                    scheduler.enqueue()
                    while (manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get()
                            .none { it.state == WorkInfo.State.RUNNING }) delay(25)
                } finally {
                    release.complete(Unit)
                }
                assertFalse(foreground.await())
                while (manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get()
                        .none { it.state == WorkInfo.State.SUCCEEDED }) delay(25)

                val active = remote.collection("roomCatalog").document("active").get(Source.SERVER).awaitResult()
                val head = remote.collection("roomCatalogEdits").document(requireNotNull(active.getString("generation")))
                val revision = head.get(Source.SERVER).awaitResult()
                assertEquals(1L, revision.getLong("revision"))
                assertEquals(pending.operationId, revision.getString("operationId"))
                val receipt = head.collection("receipts").document(pending.operationId).get(Source.SERVER).awaitResult()
                assertEquals(listOf("locations-$location"), receipt.get("recordKeys"))
                assertTrue(shop.catalogMutations().isEmpty())

                shop.writeCatalog(uid) { createLocation("Back room") }
                val backgroundChange = shop.catalogMutations().single()
                scheduler.enqueue()
                while (shop.catalogMutations().isNotEmpty()) delay(25)

                val backgroundRevision = head.get(Source.SERVER).awaitResult()
                assertEquals(2L, backgroundRevision.getLong("revision"))
                assertEquals(backgroundChange.operationId, backgroundRevision.getString("operationId"))
                assertEquals(3L, shop.snapshot().products.single().quantity)
            }
        } finally {
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            shopSession.outboxAccount.value = null
            shopSession.catalogReceiver = null
            repository.close()
            context.deleteDatabase(name)
            app.delete()
        }
    }

    @Test fun aLargeCheckoutResumesAfterAStagedHoldAndRecoversItsCommittedReceipt() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val authPort = InstrumentationRegistry.getArguments().getString("catalogAuthPort")?.toIntOrNull()
        val storePort = InstrumentationRegistry.getArguments().getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(context, options, "staged-checkout-$fixture")
        val readerApp = FirebaseApp.initializeApp(context, options, "staged-stock-$fixture")
        val name = "staged-checkout-$fixture.db"
        val otherName = "staged-stock-$fixture.db"
        try {
            withTimeout(75_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                val remote = store.collection("shops").document(fixture)
                seed("$root/members/$uid", """
                    {"active":{"booleanValue":true},"role":{"stringValue":"owner"},
                    "permissions":{"arrayValue":{"values":[{"stringValue":"readSales"}]}}}
                """.trimIndent())
                val readerAuth = FirebaseAuth.getInstance(readerApp).apply { useEmulator(host, requireNotNull(authPort)) }
                val readerUid = requireNotNull(readerAuth.signInAnonymously().awaitResult().user).uid
                seed("$root/members/$readerUid", """
                    {"active":{"booleanValue":true},"role":{"stringValue":"staff"},
                    "permissions":{"arrayValue":{}}}
                """.trimIndent())
                val readerStore = FirebaseFirestore.getInstance(readerApp).apply { useEmulator(host, requireNotNull(storePort)) }
                val readerRemote = readerStore.collection("shops").document(fixture)
                lateinit var catalog: ConfirmedCatalog
                lateinit var cartId: String
                val cash = "240"
                Shop.open(context, name).use { shop ->
                    val category = shop.snapshot().categories.first().id
                    val products = List(24) { index ->
                        shop.createProduct("Fixture product ${index + 1}", category, "", "1", "10")
                    }
                    catalog = ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1)
                    shop.applyConfirmedCatalog(catalog, adoptPristineDataset = false)
                    publish(root, catalog)
                    for (productId in products) {
                        seed("$root/stockBalances/$productId", """
                            {"datasetId":{"stringValue":"${catalog.datasetId}"},"onHand":{"integerValue":"1"},
                            "revision":{"integerValue":"0"},"operationId":{"stringValue":""},
                            "allocationDesignationId":{"stringValue":""},"allocatedQuantity":{"integerValue":"0"}}
                        """.trimIndent())
                    }
                    cartId = shop.createCart()
                    shop.saveCart(cartId, 0, "", products.associateWith { "1" })
                    val stopped = StockSync(remote, auth, StagedStockCheckout(remote) { boundary ->
                        if (boundary == StagedCheckoutBoundary.HoldStaged) throw InterruptedCheckout()
                    })
                    val failure = runCatching { stopped.checkoutOnline(shop, cartId, 1, cash, uid) { true } }
                    assertTrue(failure.exceptionOrNull() is InterruptedCheckout)
                    assertTrue(shop.snapshot().products.all { it.quantity == 1L })
                    assertTrue(shop.salesForTest().isEmpty())
                }

                Shop.open(context, name).use { shop ->
                    val lostReply = StockSync(remote, auth, StagedStockCheckout(remote) { boundary ->
                        if (boundary == StagedCheckoutBoundary.ReceiptCommitted) throw InterruptedCheckout()
                    })
                    val failure = runCatching { lostReply.checkoutOnline(shop, cartId, 1, cash, uid) { true } }
                    assertTrue(failure.exceptionOrNull() is InterruptedCheckout)
                    assertTrue(shop.salesForTest().isEmpty())
                }

                val heldHeads = remote.collection("stockBalances").get(Source.SERVER).awaitResult().documents
                assertEquals(24, heldHeads.size)
                assertTrue(heldHeads.all { it.getLong("onHand") == 1L && it.get("checkoutHold") != null })
                Shop.open(context, otherName).use { other ->
                    other.applyConfirmedCatalog(catalog, adoptPristineDataset = true)
                    val reader = StockSync(readerRemote, readerAuth)
                    val receiver = launch { reader.run(other, ShopMembership(readerUid, ShopRole.Staff, emptySet())) }
                    try {
                        other.snapshots.first { state -> state.products.all { it.quantity == 0L } }
                        assertTrue(other.salesForTest().isEmpty())
                    } finally {
                        receiver.cancelAndJoin()
                    }
                    Shop.open(context, name).use { shop ->
                        val recovered = StockSync(remote, auth).checkoutOnline(shop, cartId, 1, cash, uid) { true }
                        assertEquals(cartId, recovered.id)
                        assertEquals(24, recovered.lines.size)
                        assertEquals(1, shop.salesForTest().size)
                        assertTrue(shop.snapshot().products.all { it.quantity == 0L })
                        assertTrue(shop.stockSyncOutbox().isEmpty())
                    }
                }
            }
        } finally {
            app.delete()
            readerApp.delete()
            context.deleteDatabase(name)
            context.deleteDatabase(otherName)
        }
    }

    @Test fun adminAllocationPublishesTheCurrentOfflinePhone() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val authPort = InstrumentationRegistry.getArguments().getString("catalogAuthPort")?.toIntOrNull()
        val storePort = InstrumentationRegistry.getArguments().getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(context, options, "offline-allocation-$fixture")
        val name = "offline-allocation-$fixture.db"
        try {
            withTimeout(45_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                val remote = store.collection("shops").document(fixture)
                seed("$root/members/$uid", """
                    {"active":{"booleanValue":true},"role":{"stringValue":"admin"},
                    "permissions":{"arrayValue":{"values":[]}}}
                """.trimIndent())
                Shop.open(context, name).use { shop ->
                    val category = shop.snapshot().categories.first().id
                    val productId = shop.createProduct("Allocated brake pad", category, "", "1", "120")
                    val catalog = ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1)
                    shop.applyConfirmedCatalog(catalog, adoptPristineDataset = false)
                    publish(root, catalog)
                    seed("$root/stockBalances/$productId", """
                        {"datasetId":{"stringValue":"${catalog.datasetId}"},"onHand":{"integerValue":"1"},
                        "revision":{"integerValue":"0"},"operationId":{"stringValue":""},
                        "allocationDesignationId":{"stringValue":""},"allocatedQuantity":{"integerValue":"0"}}
                    """.trimIndent())
                    val device = com.nadim.bikepart.sync.OfflineCheckoutDevice("a".repeat(64))
                    val receiver = StockSync(remote, auth)
                    receiver.assignOfflineAllocation(catalog.datasetId, device.designationId, mapOf(productId to 1L))
                    val designated = remote.collection("offlineCheckout").document("current")
                        .get(Source.SERVER).awaitResult()
                    assertEquals(device.designationId, designated.getString("designationId"))
                    val balance = remote.collection("stockBalances").document(productId)
                        .get(Source.SERVER).awaitResult()
                    assertEquals(1L, balance.getLong("allocatedQuantity"))
                    assertEquals(device.designationId, balance.getString("allocationDesignationId"))
                }
            }
        } finally {
            app.delete()
            context.deleteDatabase(name)
        }
    }

    @Test fun designatedPhoneSellsItsLastAllocatedUnitOfflineAndAppliesTheReceiptOnceAfterRestart() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val authPort = InstrumentationRegistry.getArguments().getString("catalogAuthPort")?.toIntOrNull()
        val storePort = InstrumentationRegistry.getArguments().getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val apps = List(2) { FirebaseApp.initializeApp(context, options, "offline-sale-$fixture-$it") }
        val names = List(2) { "offline-sale-$fixture-$it.db" }
        try {
            withTimeout(90_000) {
                val clients = apps.map { app ->
                    val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                    val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                    val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                    seed("$root/members/$uid", """
                        {"active":{"booleanValue":true},"role":{"stringValue":"admin"},
                        "permissions":{"arrayValue":{"values":[]}}}
                    """.trimIndent())
                    Triple(auth, store, ShopMembership(uid, ShopRole.Admin, emptySet()))
                }
                val (authA, storeA, memberA) = clients[0]
                val (authB, storeB, memberB) = clients[1]
                lateinit var productId: String
                lateinit var catalog: ConfirmedCatalog
                val remoteA = storeA.collection("shops").document(fixture)
                val remoteB = storeB.collection("shops").document(fixture)
                val deviceA = com.nadim.bikepart.sync.OfflineCheckoutDevice("a".repeat(64))
                val deviceB = com.nadim.bikepart.sync.OfflineCheckoutDevice("b".repeat(64))
                Shop.open(context, names[1]).use { phoneB ->
                    Shop.open(context, names[0]).use { phoneA ->
                        val category = phoneA.snapshot().categories.first().id
                        productId = phoneA.createProduct("Allocated brake pad", category, "", "1", "120")
                        catalog = ConfirmedCatalog.fromSnapshot(phoneA.snapshot(), 1)
                        phoneA.applyConfirmedCatalog(catalog, adoptPristineDataset = false)
                        phoneB.applyConfirmedCatalog(catalog, adoptPristineDataset = true)
                        publish(root, catalog)
                        seed("$root/stockBalances/$productId", """
                            {"datasetId":{"stringValue":"${catalog.datasetId}"},"onHand":{"integerValue":"1"},
                            "revision":{"integerValue":"0"},"operationId":{"stringValue":""},
                            "allocationDesignationId":{"stringValue":""},"allocatedQuantity":{"integerValue":"0"}}
                        """.trimIndent())

                        val syncA = StockSync(remoteA, authA, offlineDevice = deviceA)
                        val syncB = StockSync(remoteB, authB, offlineDevice = deviceB)
                        syncA.assignOfflineAllocation(catalog.datasetId, deviceA.designationId, mapOf(productId to 1L))
                        val workerA = launch { syncA.listen(phoneA, memberA) { true } }
                        val workerB = launch { syncB.listen(phoneB, memberB) { true } }
                        try {
                            phoneA.snapshots.first {
                                it.offlineStockAllocations[productId]?.let { allocation ->
                                    allocation.designationId == deviceA.designationId && allocation.remaining == 1L
                                } == true
                            }
                            phoneB.snapshots.first {
                                it.offlineStockAllocations[productId]?.let { allocation ->
                                    allocation.designationId == deviceA.designationId && allocation.remaining == 1L
                                } == true
                            }

                            storeA.disableNetwork().awaitResult()
                            val offlineCart = phoneA.createCart()
                            phoneA.saveCart(offlineCart, 0, "", mapOf(productId to "1"))
                            val offlineSale = phoneA.checkoutOffline(
                                offlineCart, 1, "120", deviceA, memberA.uid,
                            )
                            assertEquals(0L, phoneA.snapshot().products.single().quantity)
                            assertEquals(1, phoneA.queuedOfflineSales().size)
                            assertEquals(offlineSale.id, phoneA.stockSyncOutbox().single().operationId)

                            val otherCart = phoneB.createCart()
                            phoneB.saveCart(otherCart, 0, "", mapOf(productId to "1"))
                            assertTrue(runCatching {
                                phoneB.checkoutOffline(otherCart, 1, "120", deviceB, memberB.uid)
                            }.isFailure)
                            assertTrue(runCatching {
                                syncB.checkoutOnline(phoneB, otherCart, 1, "120", memberB.uid) { true }
                            }.isFailure)
                            assertTrue(phoneB.salesForTest().isEmpty())
                            assertTrue(phoneB.stockSyncOutbox().isEmpty())
                        } finally {
                            workerA.cancelAndJoin()
                            workerB.cancelAndJoin()
                        }
                    }

                    storeA.enableNetwork().awaitResult()
                    Shop.open(context, names[0]).use { reopened ->
                        val queued = reopened.stockSyncOutbox().single()
                        assertEquals(1, reopened.queuedOfflineSales().size)
                        assertEquals(1, reopened.salesForTest().size)
                        assertEquals(0L, reopened.snapshot().products.single().quantity)

                        val interrupted = StagedStockCheckout(remoteA) { boundary ->
                            if (boundary == StagedCheckoutBoundary.ReceiptCommitted) throw InterruptedCheckout()
                        }
                        val upload = runCatching {
                            interrupted.upload(queued, online = false, offlineDevice = deviceA)
                        }
                        if (upload.exceptionOrNull() !is InterruptedCheckout) {
                            throw AssertionError("Expected interruption after receipt commit: $upload", upload.exceptionOrNull())
                        }
                        val committed = remoteA.collection("sales").document(queued.operationId)
                            .get(Source.SERVER).awaitResult()
                        assertTrue(committed.exists())
                        assertEquals("confirmed", committed.getString("outcome"))

                        val recovered = StockSync(remoteA, authA, offlineDevice = deviceA)
                        val workerA = launch { recovered.run(reopened, memberA) }
                        val workerB = launch { StockSync(remoteB, authB, offlineDevice = deviceB).run(phoneB, memberB) }
                        try {
                            reopened.observeStockSyncOutbox().first { it.isEmpty() }
                            reopened.snapshots.first { reopened.salesForTest().singleOrNull()?.id == queued.operationId }
                            assertEquals(1, reopened.salesForTest().count { it.id == queued.operationId })
                            assertTrue(reopened.queuedOfflineSales().isEmpty())
                            assertEquals(0L, reopened.snapshot().products.single().quantity)
                            assertEquals(0L, reopened.snapshot().offlineStockAllocations[productId]?.remaining ?: 0L)

                            phoneB.snapshots.first { state ->
                                phoneB.salesForTest().any { it.id == queued.operationId } &&
                                    state.products.single().quantity == 0L &&
                                    (state.offlineStockAllocations[productId]?.remaining ?: 0L) == 0L
                            }
                            val settled = remoteA.collection("stockBalances").document(productId)
                                .get(Source.SERVER).awaitResult()
                            assertEquals(0L, settled.getLong("onHand"))
                            assertEquals(0L, settled.getLong("allocatedQuantity"))
                            assertEquals("", settled.getString("allocationDesignationId"))
                            assertEquals(null, settled.get("checkoutHold"))
                            assertEquals(1, remoteA.collection("sales").get(Source.SERVER).awaitResult().size())

                            val replay = StagedStockCheckout(remoteA)
                                .upload(queued, online = false, offlineDevice = deviceA)
                            assertTrue(replay is com.nadim.bikepart.sync.SaleUploadResult.Confirmed)
                            assertEquals(1, reopened.salesForTest().count { it.id == queued.operationId })
                            assertEquals(1, remoteA.collection("sales").get(Source.SERVER).awaitResult().size())
                        } finally {
                            workerA.cancelAndJoin()
                            workerB.cancelAndJoin()
                        }
                    }
                }
            }
        } finally {
            apps.forEach(FirebaseApp::delete)
            names.forEach(context::deleteDatabase)
        }
    }

    @Test fun revokedOfflineSaleCanBeReviewedOnceAndRetiredPhoneCannotUploadLateSale() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val authPort = InstrumentationRegistry.getArguments().getString("catalogAuthPort")?.toIntOrNull()
        val storePort = InstrumentationRegistry.getArguments().getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val apps = List(2) { FirebaseApp.initializeApp(context, options, "offline-review-$fixture-$it") }
        val names = List(2) { "offline-review-$fixture-$it.db" }
        var phase = "starting emulator clients"
        try {
            withTimeout(120_000) {
                val clients = apps.mapIndexed { index, app ->
                    val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                    val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                    val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                    val role = if (index == 0) "owner" else "admin"
                    val permissions = if (index == 0) listOf("checkout") else emptyList()
                    val grants = permissions.joinToString(",") { """{"stringValue":"$it"}""" }
                    seed("$root/members/$uid", """
                        {"active":{"booleanValue":true},"role":{"stringValue":"$role"},
                        "permissions":{"arrayValue":{"values":[$grants]}}}
                    """.trimIndent())
                    val membership = if (index == 0) {
                        ShopMembership(uid, ShopRole.Owner, setOf(ShopPermission.Checkout))
                    } else ShopMembership(uid, ShopRole.Admin, emptySet())
                    Triple(auth, store, membership)
                }
                phase = "creating shop databases"
                val (authA, storeA, memberA) = clients[0]
                val (authB, storeB, memberB) = clients[1]
                val remoteA = storeA.collection("shops").document(fixture)
                val remoteB = storeB.collection("shops").document(fixture)
                val oldDevice = com.nadim.bikepart.sync.OfflineCheckoutDevice("c".repeat(64))
                val replacement = com.nadim.bikepart.sync.OfflineCheckoutDevice("d".repeat(64))

                Shop.open(context, names[0]).use { phoneA ->
                    Shop.open(context, names[1]).use { phoneB ->
                        val category = phoneA.snapshot().categories.first().id
                        val productId = phoneA.createProduct("Reconcile brake pad", category, "", "2", "120")
                        val catalog = ConfirmedCatalog.fromSnapshot(phoneA.snapshot(), 1)
                        phoneA.applyConfirmedCatalog(catalog, adoptPristineDataset = false)
                        phoneB.applyConfirmedCatalog(catalog, adoptPristineDataset = true)
                        publish(root, catalog)
                        seed("$root/stockBalances/$productId", """
                            {"datasetId":{"stringValue":"${catalog.datasetId}"},"onHand":{"integerValue":"2"},
                            "revision":{"integerValue":"0"},"operationId":{"stringValue":""},
                            "allocationDesignationId":{"stringValue":""},"allocatedQuantity":{"integerValue":"0"}}
                        """.trimIndent())

                        phase = "assigning initial allocation"
                        val syncA = StockSync(remoteA, authA, offlineDevice = oldDevice)
                        val syncB = StockSync(remoteB, authB)
                        syncB.assignOfflineAllocation(catalog.datasetId, oldDevice.designationId, mapOf(productId to 2L))
                        phase = "synchronizing allocation to the designated phone"
                        val workers = listOf(launch { syncA.run(phoneA, memberA) })
                        val initialHead = remoteB.collection("stockBalances").document(productId)
                            .get(Source.SERVER).awaitResult()
                        assertTrue(phoneB.applyConfirmedStock(catalog.datasetId, productId,
                            requireNotNull(initialHead.getLong("onHand")),
                            requireNotNull(initialHead.getLong("revision")),
                            requireNotNull(initialHead.getString("operationId")),
                            requireNotNull(initialHead.getString("allocationDesignationId")),
                            requireNotNull(initialHead.getLong("allocatedQuantity"))))
                        try {
                            phase = "waiting for phone A allocation"
                            phoneA.snapshots.first {
                                it.offlineStockAllocations[productId]?.remaining == 2L
                            }
                            assertEquals(2L, phoneB.snapshot().offlineStockAllocations.getValue(productId).remaining)
                            storeA.disableNetwork().awaitResult()
                            val cart = phoneA.createCart()
                            phoneA.saveCart(cart, 0, "Customer", mapOf(productId to "1"))
                            val completed = phoneA.checkoutOffline(cart, 1, "120", oldDevice, memberA.uid)
                            val queued = phoneA.stockSyncOutbox().single { it.operationId == completed.id }
                            assertEquals(1L, phoneA.snapshot().products.single().quantity)
                            assertEquals(1L, phoneA.snapshot().offlineStockAllocations.getValue(productId).remaining)

                            seed("$root/members/${memberA.uid}", """
                                {"active":{"booleanValue":false},"role":{"stringValue":"owner"},
                                "permissions":{"arrayValue":{"values":[{"stringValue":"checkout"}]}}}
                            """.trimIndent())
                            storeA.enableNetwork().awaitResult()

                            phase = "waiting for revoked sale review"
                            phoneA.observeStockSyncOutbox().first { rows ->
                                rows.singleOrNull { it.operationId == completed.id }?.conflict == "awaiting-admin-review"
                            }
                            phase = "waiting for Admin review"
                            val adminState = syncB.observeAdminState().first { state ->
                                state.offlineSaleReviews.any { it.saleId == completed.id }
                            }
                            assertEquals(oldDevice.designationId, adminState.activeDesignationId)
                            val admin = adminState.offlineSaleReviews.single { it.saleId == completed.id }
                            assertTrue(admin.payloadJson.contains("Customer"))

                            phase = "reconciling offline sale"
                            syncB.reconcileOfflineSale(phoneB, completed.id, memberB.uid)
                            val sale = remoteB.collection("sales").document(completed.id).get(Source.SERVER).awaitResult()
                            assertTrue(sale.exists())
                            assertEquals("confirmed", sale.getString("outcome"))
                            val review = remoteB.collection("offlineSaleReviews").document(completed.id)
                                .get(Source.SERVER).awaitResult()
                            assertEquals("confirmed", review.getString("state"))
                            assertEquals(memberB.uid, review.getString("reviewedBy"))
                            var balance = remoteB.collection("stockBalances").document(productId)
                                .get(Source.SERVER).awaitResult()
                            assertEquals(1L, balance.getLong("onHand"))
                            assertEquals(1L, balance.getLong("allocatedQuantity"))

                            val replay = StagedStockCheckout(remoteB).upload(
                                queued, online = false, reconciliationId = completed.id, reviewerUid = memberB.uid,
                            )
                            assertTrue(replay is com.nadim.bikepart.sync.SaleUploadResult.Confirmed)
                            assertEquals(1, remoteB.collection("sales").get(Source.SERVER).awaitResult().size())

                            phase = "creating late offline sale"
                            storeA.disableNetwork().awaitResult()
                            val lateCart = phoneA.createCart()
                            phoneA.saveCart(lateCart, 0, "", mapOf(productId to "1"))
                            val lateSale = phoneA.checkoutOffline(lateCart, 1, "120", oldDevice, memberA.uid)
                            val lateRow = phoneA.stockSyncOutbox().single { it.operationId == lateSale.id }
                            phase = "retiring phone"
                            assertTrue(runCatching {
                                syncB.retireOfflineCheckout(catalog.datasetId, reconciliationConfirmed = false)
                            }.isFailure)
                            syncB.retireOfflineCheckout(catalog.datasetId, reconciliationConfirmed = true)
                            balance = remoteB.collection("stockBalances").document(productId).get(Source.SERVER).awaitResult()
                            assertEquals(1L, balance.getLong("allocatedQuantity"))
                            assertEquals(oldDevice.designationId, balance.getString("allocationDesignationId"))
                            val retiredDesignation = remoteB.collection("offlineCheckout").document("current")
                                .get(Source.SERVER).awaitResult()
                            assertEquals("", retiredDesignation.getString("designationId"))
                            assertEquals(memberB.uid, retiredDesignation.getString("retiredBy"))
                            assertTrue(retiredDesignation.getTimestamp("retiredAt") != null)

                            val lateUpload = runCatching {
                                StagedStockCheckout(remoteA).submitOfflineSaleForReview(lateRow, oldDevice)
                            }
                            assertTrue(lateUpload.isFailure || lateUpload.getOrNull() == false)
                            assertEquals(1, remoteB.collection("sales").get(Source.SERVER).awaitResult().size())

                            phase = "assigning replacement phone"
                            syncB.assignOfflineAllocation(catalog.datasetId, replacement.designationId,
                                mapOf(productId to 1L), confirmReplacement = true)
                            val active = remoteB.collection("offlineCheckout").document("current")
                                .get(Source.SERVER).awaitResult()
                            assertEquals(replacement.designationId, active.getString("designationId"))
                            balance = remoteB.collection("stockBalances").document(productId).get(Source.SERVER).awaitResult()
                            assertEquals(1L, balance.getLong("allocatedQuantity"))
                            assertEquals(replacement.designationId, balance.getString("allocationDesignationId"))
                            val retiredPhoneRetry = runCatching {
                                StagedStockCheckout(remoteA).submitOfflineSaleForReview(lateRow, oldDevice)
                            }
                            assertTrue(retiredPhoneRetry.isFailure || retiredPhoneRetry.getOrNull() == false)
                            assertEquals(1, remoteB.collection("sales").get(Source.SERVER).awaitResult().size())
                        } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                            throw AssertionError("Timed out during phase: $phase", error)
                        } finally {
                            workers.forEach { it.cancelAndJoin() }
                        }
                    }
                }
            }
        } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("Timed out during phase: $phase", error)
        } finally {
            apps.forEach(FirebaseApp::delete)
            names.forEach(context::deleteDatabase)
        }
    }

    private class InterruptedCheckout : IllegalStateException()

    @Test fun competingOnlineCheckoutsLeaveOneReceiptAndOneStockDeductionInRoom() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val authPort = InstrumentationRegistry.getArguments().getString("catalogAuthPort")?.toIntOrNull()
        val storePort = InstrumentationRegistry.getArguments().getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val apps = List(2) { FirebaseApp.initializeApp(context, options, "checkout-$fixture-$it") }
        val names = List(2) { "checkout-$fixture-$it.db" }
        try {
            withTimeout(75_000) {
                Shop.open(context, names[0]).use { first ->
                    Shop.open(context, names[1]).use { second ->
                        val phones = listOf(first, second)
                        val category = first.snapshot().categories.first().id
                        val productId = first.createProduct("Last brake pad", category, "", "1", "120")
                        val catalog = ConfirmedCatalog.fromSnapshot(first.snapshot(), 1)
                        first.applyConfirmedCatalog(catalog, adoptPristineDataset = false)
                        second.applyConfirmedCatalog(catalog, adoptPristineDataset = true)
                        publish(root, catalog)
                        seed("$root/stockBalances/$productId", """
                            {"datasetId":{"stringValue":"${catalog.datasetId}"},"onHand":{"integerValue":"1"},
                            "revision":{"integerValue":"0"},"operationId":{"stringValue":""},
                            "allocationDesignationId":{"stringValue":""},"allocatedQuantity":{"integerValue":"0"}}
                        """.trimIndent())

                        val clients = apps.mapIndexed { index, app ->
                            val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                            val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                            val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                            val role = if (index == 0) ShopRole.Owner else ShopRole.Admin
                            val grants = setOf(ShopPermission.ReadSales, ShopPermission.ReceiveStock, ShopPermission.CorrectStock)
                            val wireGrants = grants.joinToString(",") { """{"stringValue":"${it.wireName}"}""" }
                            seed("$root/members/$uid", """
                                {"active":{"booleanValue":true},"role":{"stringValue":"${role.name.lowercase()}"},
                                "permissions":{"arrayValue":{"values":[$wireGrants]}}}
                            """.trimIndent())
                            val member = ShopMembership(uid, role, grants)
                            StockSync(store.collection("shops").document(fixture), auth) to member
                        }
                        val carts = phones.map { phone ->
                            phone.createCart().also { phone.saveCart(it, 0, "", mapOf(productId to "1")) }
                        }
                        val results = phones.indices.map { index ->
                            async {
                                val (sync, member) = clients[index]
                                try {
                                    sync.checkoutOnline(phones[index], carts[index], 1, "120", member.uid) { true }
                                } catch (rejected: IllegalStateException) {
                                    if (!rejected.message.orEmpty().contains("Stock changed before checkout")) throw rejected
                                    null
                                }
                            }
                        }.awaitAll()
                        val sale = results.filterNotNull().single()
                        assertTrue(first.stockSyncOutbox().isEmpty())
                        assertTrue(second.stockSyncOutbox().isEmpty())

                        val workers = clients.mapIndexed { index, (sync, member) ->
                            launch { sync.run(phones[index], member) }
                        }
                        try {
                            phones.forEach { phone ->
                                val snapshot = phone.snapshots.first { state ->
                                    state.products.single().quantity == 0L && phone.salesForTest().size == 1
                                }
                                assertEquals(sale.id, phone.salesForTest().single().id)
                                assertTrue(snapshot.carts.all { it.lines.isEmpty() })
                            }

                            val actor = clients.first().second.uid
                            val arrivalId = UUID.randomUUID().toString()
                            val correctionId = UUID.randomUUID().toString()
                            val store = FirebaseFirestore.getInstance(apps.first())
                            store.disableNetwork().awaitResult()
                            try {
                                first.receiveStock(arrivalId, productId, "2", "60", actorUid = actor)
                                first.correctStock(correctionId, productId, CorrectionKind.Loss, "1", "Damaged", actor)
                                assertEquals(1L, first.snapshot().products.single().quantity)
                                assertEquals(0L, second.snapshot().products.single().quantity)
                            } finally {
                                store.enableNetwork().awaitResult()
                            }
                            val reconciled = withTimeoutOrNull(35_000) {
                                combine(second.snapshots, second.observeArrivalHistory(productId), second.observeCorrectionHistory(productId)) { state, arrivals, corrections ->
                                    state.takeIf { it.products.single().quantity == 1L &&
                                        arrivals.rows.size == 1 && corrections.rows.size == 1 }
                                }.first { it != null }
                            }
                            val pending = first.stockSyncOutbox().map { it.kind to it.conflict }
                            assertEquals("Pending movements after reconnect: $pending", 1, reconciled?.let { second.salesForTest().size })
                            first.observeStockSyncOutbox().first { it.isEmpty() }

                            val nextCart = first.createCart()
                            first.saveCart(nextCart, 0, "", mapOf(productId to "1"))
                            first.prepareOnlineCheckout(nextCart, 1, "120", actor)
                            first.receiveStock(UUID.randomUUID().toString(), productId, "2", "60", actorUid = actor)
                            val earlyArrival = withTimeoutOrNull(1_500) {
                                second.observeArrivalHistory(productId).first { it.rows.size == 2 }
                            }
                            assertEquals(null, earlyArrival)
                            val nextSale = clients.first().first.checkoutOnline(first, nextCart, 1, "120", actor) { true }
                            combine(second.snapshots, second.observeArrivalHistory(productId)) { state, arrivals ->
                                state.products.single().quantity == 2L && arrivals.rows.size == 2 &&
                                    second.salesForTest().size == 2
                            }.first { it }
                            assertEquals(nextSale.id, second.receipt(nextSale.cartId)?.id)
                            first.observeStockSyncOutbox().first { it.isEmpty() }
                        } finally {
                            workers.forEach { it.cancelAndJoin() }
                        }
                    }
                }
                names.forEach { name ->
                    Shop.open(context, name).use { phone ->
                        assertEquals(2L, phone.snapshot().products.single().quantity)
                        assertEquals(2, phone.salesForTest().size)
                    }
                }
            }
        } finally {
            apps.forEach(FirebaseApp::delete)
            names.forEach(context::deleteDatabase)
        }
    }

    @Test fun staffReopensOfflineAndReceivesOnlyCompletePublicationsOnReconnect() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("catalogAuthPort")?.toIntOrNull()
        val storePort = arguments.getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(context, options, "staff-$fixture")
        val sourceName = "source-$fixture.db"
        val targetName = "target-$fixture.db"
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                val remote = store.collection("shops").document(fixture)
                val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
                val staff = ShopMembership(uid, ShopRole.Staff, emptySet())
                val admin = ShopMembership("fixture-admin", ShopRole.Admin, emptySet())
                seed("$root/members/$uid", """{"active":{"booleanValue":true},"role":{"stringValue":"staff"},"permissions":{"arrayValue":{}}}""")
                val receiver = RoomCatalogSync(remote, auth, adoptPristineDataset = true)
                val initial = Shop.open(context, sourceName).use { source ->
                    val category = source.snapshot().categories.first().id
                    source.createProduct("Catalog brake pad", category, "", "7", "120", buyingPriceRupees = "74")
                    ConfirmedCatalog.fromSnapshot(source.snapshot(), 1)
                }
                publish(root, initial)
                Shop.open(context, targetName).use { target ->
                    val running = launch { receiver.run(target, staff) { true } }
                    try {
                        target.snapshots.first { it.products.singleOrNull()?.quantity == 7L }
                        val product = target.snapshot().products.single()
                        target.editProduct(product.id, product.title, product.categoryId, product.description, buyingPriceRupees = "55")
                        store.disableNetwork().awaitResult()
                    } finally {
                        running.cancelAndJoin()
                    }
                }
                val update = initial.copy(sequence = 2, products = listOf(initial.products.single().copy(quantity = 3)))
                publish(root, update, missingLastPage = true)
                Shop.open(context, targetName).use { target ->
                    val running = launch { receiver.run(target, staff) { true } }
                    try {
                        assertEquals(7L, target.snapshot().products.single().quantity)
                        store.enableNetwork().awaitResult()
                        // The server confirms the newer manifest but its missing page leaves Room intact.
                        delay(1_500)
                        assertEquals(7L, target.snapshot().products.single().quantity)
                        publish(root, update.copy(sequence = 3), corruptFingerprint = true)
                        delay(1_500)
                        assertEquals(7L, target.snapshot().products.single().quantity)
                        publish(root, update.copy(sequence = 4))
                        val confirmed = target.snapshots.first { it.products.single().quantity == 3L }
                        val public = requireNotNull(confirmed.visibleTo(staff))
                        assertEquals(0L, public.products.single().buyingPriceRupees)
                        assertEquals(55L, confirmed.visibleTo(admin)?.products?.single()?.buyingPriceRupees)
                        assertEquals(initial.products.single().price.sku, public.products.single().sku)
                        assertTrue(public.openings.isEmpty())
                    } finally {
                        running.cancelAndJoin()
                    }
                }

                val screenUpdate = update.copy(sequence = 5, products = listOf(update.products.single().copy(quantity = 9)))
                verifyNativeScreens(targetName, receiver, staff, screenUpdate) { publish(root, screenUpdate) }
            }
        } finally {
            app.delete()
        }
    }

    @Test fun scopedCutoverSeedDownloadsIntoBothAdminPhonesAndKeepsUnmatchedProductForReview() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("catalogAuthPort")?.toIntOrNull()
        val storePort = arguments.getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-cutover"
        val fixture = UUID.randomUUID().toString()
        val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val apps = List(2) { FirebaseApp.initializeApp(context, options, "cutover-$fixture-$it") }
        val names = List(2) { "cutover-$fixture-$it.db" }
        try {
            withTimeout(75_000) {
                val initial = Shop.open(context, names[0]).use { source ->
                    val category = source.snapshot().categories.first().id
                    source.createProduct("Selected seed pad", category, "", "7", "120")
                    ConfirmedCatalog.fromSnapshot(source.snapshot(), 1)
                }
                val independent = Shop.open(context, names[1]).use { target ->
                    val category = target.snapshot().categories.first().id
                    target.createProduct("Independent pad", category, "", "3", "80")
                    target.snapshot()
                }
                val generation = UUID.randomUUID()
                // The trusted cutover command activates exactly these documents atomically.
                seed("$root/roomCatalog/cutover", """
                    {"phase":{"stringValue":"activated"},"generation":{"stringValue":"$generation"},
                    "secondaryDatasetId":{"stringValue":"${independent.datasetId}"},
                    "secondaryRevision":{"stringValue":"${independent.revision}"}}
                """.trimIndent())
                publish(root, initial, generation = generation)

                for ((index, app) in apps.withIndex()) {
                    val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                    val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                    val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                    val remote = store.collection("shops").document(fixture)
                    seed("$root/members/$uid", """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                    val receiver = RoomCatalogSync(remote, auth)
                    val member = ShopMembership(uid, ShopRole.Admin, emptySet())
                    Shop.open(context, names[index]).use { phone ->
                        val job = launch { receiver.run(phone, member) { true } }
                        try {
                            phone.snapshots.first { it.datasetId == initial.datasetId &&
                                phone.appliedCatalogSequence(initial.datasetId) == 1L }
                        } finally {
                            job.cancelAndJoin()
                        }
                    }
                    verifyNativeScreens(names[index], receiver, member, initial)
                }
            }
        } finally {
            shopSession.setTestAccess()
            shopSession.catalogReceiver = null
            shopSession.databaseName = "shop.db"
            apps.forEach(FirebaseApp::delete)
            names.forEach(context::deleteDatabase)
        }
    }

    @Test fun eitherAdminCanSyncOfflineCatalogEditsAfterReopening() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("catalogAuthPort")?.toIntOrNull()
        val storePort = arguments.getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val apps = List(2) { FirebaseApp.initializeApp(context, options, "admin-$fixture-$it") }
        val names = List(2) { "admin-$fixture-$it.db" }
        try {
            withTimeout(90_000) {
                val clients = apps.map { app ->
                    val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                    val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                    val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                    val remote = store.collection("shops").document(fixture)
                    seed("$root/members/$uid", """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                    Triple(store, ShopMembership(uid, ShopRole.Admin, emptySet()),
                        RoomCatalogSync(remote, auth, adoptPristineDataset = true))
                }
                val initial = Shop.open(context, names[0]).use { ConfirmedCatalog.fromSnapshot(it.snapshot(), 1) }
                publish(root, initial)

                val productId = Shop.open(context, names[0]).use { source ->
                    val (store, admin, sync) = clients[0]
                    val job = launch { sync.run(source, admin) { true } }
                    try {
                        source.snapshots.first { it.revision > 0 }
                        store.disableNetwork().awaitResult()
                        val category = source.writeCatalog(admin.uid) { createCategory("Offline ignition") }
                        val model = source.writeCatalog(admin.uid) {
                            createModel(createMake("Offline motorcycles"), "Road 125")
                        }
                        val location = source.writeCatalog(admin.uid) { createLocation("Shelf 4") }
                        val field = source.writeCatalog(admin.uid) {
                            createAttribute(category, "Thread", AttributeType.Text)
                        }
                        val id = source.writeCatalog(admin.uid) {
                            createProduct("Ignition coil", category, "First batch", "8", "230",
                                attributes = mapOf(field to AttributeValue.Text("M5")),
                                modelIds = setOf(model), locationIds = setOf(location), buyingPriceRupees = "140")
                        }
                        source.writeCatalog(admin.uid) {
                            linkBarcode("01234567890", BarcodeTarget(BarcodeTargetKind.Product, id))
                        }
                        id
                    } finally {
                        job.cancelAndJoin()
                    }
                }

                val publication = Shop.open(context, names[0]).use { source ->
                    Shop.open(context, names[1]).use { target ->
                        val (sourceStore, sourceAdmin, sourceSync) = clients[0]
                        val (targetStore, targetAdmin, targetSync) = clients[1]
                        var targetJob = launch { targetSync.run(target, targetAdmin) { true } }
                        try {
                            val local = source.snapshot().products.single()
                            assertEquals(productId, local.id)
                            // Let Firestore commit while local acknowledgement is interrupted.
                            val sourcePath = context.getDatabasePath(names[0]).path
                            SQLiteDatabase.openDatabase(sourcePath, null, 0).use { db ->
                                db.execSQL("""CREATE TRIGGER interrupt_catalog_ack BEFORE DELETE ON catalog_mutations
                                    BEGIN SELECT RAISE(ABORT, 'interrupt catalogue acknowledgement'); END""")
                            }
                            sourceStore.enableNetwork().awaitResult()
                            var sourceJob = launch { sourceSync.run(source, sourceAdmin) { true } }
                            try {
                                val received = target.snapshots.first {
                                    it.barcodeAliases.singleOrNull()?.target?.id == productId
                                }
                                val product = received.products.single()
                                assertEquals(6, source.catalogMutations().size)
                                sourceJob.cancelAndJoin()
                                SQLiteDatabase.openDatabase(sourcePath, null, 0).use { db ->
                                    db.execSQL("DROP TRIGGER interrupt_catalog_ack")
                                }
                                sourceJob = launch { sourceSync.run(source, sourceAdmin) { true } }
                                source.observeCatalogMutations().first { it.isEmpty() }
                                assertEquals(local.sku, product.sku)
                                assertEquals(8L, product.quantity)
                                assertEquals(230L, product.priceRupees)
                                assertEquals(0L, product.buyingPriceRupees)
                                assertEquals("Offline ignition", received.categories.single { it.id == product.categoryId }.name)
                                assertEquals("Road 125", received.models.single { it.id in product.modelIds }.name)
                                assertEquals("Shelf 4", received.locations.single { it.id in product.locationIds }.name)
                                assertEquals(local.attributes, product.attributes)
                                assertEquals(ItemQr.product(initial.datasetId, productId),
                                    ItemQr.product(received.datasetId, product.id))
                                targetStore.disableNetwork().awaitResult()
                                targetJob.cancelAndJoin()
                                editThroughStock(names[1], targetAdmin)
                                assertEquals(260L, target.snapshot().products.single().priceRupees)
                                targetStore.enableNetwork().awaitResult()
                                targetJob = launch { targetSync.run(target, targetAdmin) { true } }
                                val edited = source.snapshots.first { it.products.single().priceRupees == 260L }
                                    .products.single()
                                assertEquals("Ignition coil, revised", edited.title)
                                assertEquals("New packaging", edited.description)
                                assertEquals(local.sku, edited.sku)
                                assertEquals(140L, edited.buyingPriceRupees)

                                sourceStore.disableNetwork().awaitResult()
                                targetJob.cancelAndJoin()
                                targetStore.disableNetwork().awaitResult()
                                val independentLocation = source.snapshot().locations.single().id
                                source.writeCatalog(sourceAdmin.uid) {
                                    editProduct(productId, edited.title, edited.categoryId, edited.description,
                                        sellingPriceRupees = "290")
                                }
                                target.writeCatalog(targetAdmin.uid) {
                                    editProduct(productId, edited.title, edited.categoryId, edited.description,
                                        locationIds = emptySet())
                                }
                                sourceStore.enableNetwork().awaitResult()
                                source.observeCatalogMutations().first { it.isEmpty() }
                                targetStore.enableNetwork().awaitResult()
                                targetJob = launch { targetSync.run(target, targetAdmin) { true } }
                                for (phone in listOf(source, target)) {
                                    val combined = phone.snapshots.first {
                                        it.products.single().priceRupees == 290L && independentLocation !in it.products.single().locationIds
                                    }.products.single()
                                    assertEquals(edited.sku, combined.sku)
                                }
                                target.observeCatalogMutations().first { it.isEmpty() }

                                targetJob.cancelAndJoin()
                                targetStore.disableNetwork().awaitResult()
                                target.writeCatalog(targetAdmin.uid) {
                                    editProduct(productId, edited.title, edited.categoryId, edited.description,
                                        sellingPriceRupees = "320")
                                }
                                source.writeCatalog(sourceAdmin.uid) {
                                    editProduct(productId, edited.title, edited.categoryId, edited.description,
                                        sellingPriceRupees = "310")
                                }
                                source.observeCatalogMutations().first { it.isEmpty() }
                                assertEquals(320L, target.snapshot().products.single().priceRupees)
                                targetStore.enableNetwork().awaitResult()
                                targetJob = launch { targetSync.run(target, targetAdmin) { true } }
                                target.observeCatalogMutations().first { it.singleOrNull()?.conflict != null }
                                assertEquals(310L, source.snapshot().products.single().priceRupees)
                                assertEquals(310L, target.snapshot().products.single().priceRupees)
                                sourceJob.cancelAndJoin()
                                val priceReview = sourceSync.status.first {
                                    it.reviews?.singleOrNull() != null
                                }.reviews!!.single()
                                assertTrue(sourceSync.resolve(priceReview, CatalogDecision.Proposed))
                                sourceJob = launch { sourceSync.run(source, sourceAdmin) { true } }
                                for (phone in listOf(source, target)) {
                                    val resolved = phone.snapshots.first { it.products.single().priceRupees == 320L }
                                    assertEquals(edited.sku, resolved.products.single().sku)
                                }
                                target.observeCatalogMutations().first { it.isEmpty() }

                                targetStore.disableNetwork().awaitResult()
                                val duplicate = target.writeCatalog(targetAdmin.uid) {
                                    createProduct(edited.title.uppercase(), edited.categoryId, "", "1", "260", allowSimilar = true)
                                }
                                target.writeCatalog(targetAdmin.uid) {
                                    linkBarcode("01234567891", BarcodeTarget(BarcodeTargetKind.Product, duplicate))
                                }
                                target.writeCatalog(targetAdmin.uid) { createLocation("Independent shelf") }
                                targetStore.enableNetwork().awaitResult()
                                val afterConflict = source.snapshots.first {
                                    it.locations.any { location -> location.name == "Independent shelf" }
                                }
                                assertEquals(listOf(productId), afterConflict.products.map { it.id })
                                assertEquals(listOf("01234567890"), afterConflict.barcodeAliases.map { it.code })
                                val retained = target.observeCatalogMutations().first {
                                    it.size == 2 && it.firstOrNull()?.conflict != null
                                }
                                assertEquals("possible duplicate product", retained.first().conflict)
                                assertEquals(null, retained.last().conflict)
                                val review = sourceSync.status.first {
                                    it.reviews?.singleOrNull()?.possibleDuplicate == true
                                }.reviews!!.single()
                                assertEquals(edited.sku, review.duplicates.single()["sku"])
                                assertTrue(sourceSync.resolve(review, CatalogDecision.Proposed))
                                assertFalse(sourceSync.resolve(review, CatalogDecision.Proposed))
                                val accepted = source.snapshots.first {
                                    it.barcodeAliases.any { alias -> alias.code == "01234567891" && alias.target.id == duplicate }
                                }
                                target.observeCatalogMutations().first { it.isEmpty() }
                                assertEquals(setOf(productId, duplicate), accepted.products.map { it.id }.toSet())
                                assertEquals(2, accepted.products.map { it.sku }.distinct().size)
                                assertEquals(edited.sku, accepted.products.single { it.id == productId }.sku)
                                ConfirmedCatalog.fromSnapshot(accepted, 1)
                            } finally {
                                sourceJob.cancelAndJoin()
                            }
                        } finally {
                            targetJob.cancelAndJoin()
                        }
                    }
                }
                val (_, admin, receiver) = clients[0]
                verifyNativeScreens(
                    names[0], receiver, admin, publication)
            }
        } finally {
            apps.forEach(FirebaseApp::delete)
            names.forEach(context::deleteDatabase)
        }
    }

    private suspend fun RoomCatalogSync.run(shop: Shop, member: ShopMembership, sessionCurrent: () -> Boolean) {
        val lock = Mutex()
        listen(shop, member,
            withSyncLock = { sync -> lock.withLock { sync() } },
            onReceived = { current ->
                lock.withLock { !drain(shop, shop.snapshot().datasetId, member, current) }
            },
            sessionCurrent = sessionCurrent,
        )
    }

    private fun editThroughStock(databaseName: String, admin: ShopMembership) {
        shopSession.databaseName = databaseName
        shopSession.setTestAccess(ShopAccess(admin.uid, admin, ShopAccess.Status.Offline))
        fun await(text: String) = compose.waitUntil(15_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                await("Stock")
                compose.onNodeWithText("Stock").performClick()
                await("Ignition coil")
                compose.onNodeWithText("Ignition coil").performScrollTo().performClick()
                compose.onNodeWithText("Edit details").performScrollTo().performClick()
                compose.onNodeWithText("Title (required)").performTextReplacement("Ignition coil, revised")
                compose.onNodeWithText("Description").performScrollTo().performTextReplacement("New packaging")
                compose.onNodeWithContentDescription("Selling price (whole rupees)")
                    .performScrollTo().performTextReplacement("260")
                compose.onNodeWithText("Save product").performScrollTo().performClick()
                await("Selling price pending sync")
            }
        } finally {
            shopSession.setTestAccess()
            shopSession.databaseName = "shop.db"
        }
    }

    private fun verifyNativeScreens(
        databaseName: String,
        receiver: RoomCatalogSync,
        member: ShopMembership,
        publication: ConfirmedCatalog,
        publish: () -> Unit = {},
    ) {
        shopSession.databaseName = databaseName
        shopSession.catalogReceiver = receiver
        shopSession.setTestAccess(ShopAccess(member.uid, member, ShopAccess.Status.Verified))
        var frame: ((String) -> Unit)? = null
        fun await(text: String) = compose.waitUntil(15_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ShopApp(camera = { result, _ ->
                            SideEffect { frame = result }
                            Text("Fixture scanner")
                        })
                    }
                }
                await("Stock")
                compose.onNodeWithText("Stock").performClick()
                val product = publication.products.first()
                await(product.details.title)
                publish()
                val search = compose.onNodeWithContentDescription("Search products")
                search.performTextInput(product.price.sku)
                search.performImeAction()
                await(product.details.title)
                compose.onNodeWithText(product.details.title).performScrollTo().performClick()
                val quantity = "${product.quantity} pieces"
                await(quantity)
                compose.onNodeWithText(quantity).performScrollTo().assertIsDisplayed()
                if (member.role == ShopRole.Staff) {
                    compose.onNodeWithText("Buying price", substring = true).assertDoesNotExist()
                }
                compose.onNodeWithContentDescription("Back").performClick()
                compose.onNodeWithContentDescription("Scan stock").performClick()
                await("Fixture scanner")
                compose.runOnIdle { requireNotNull(frame)(ItemQr.product(publication.datasetId, product.id)) }
                await(product.details.title)
                await("On hand: ${product.quantity} pieces")
                compose.onAllNodesWithText(
                    product.price.sku,
                    substring = true,
                    useUnmergedTree = true
                )
                    .assertCountEquals(0)
            }
        } finally {
            shopSession.setTestAccess()
            shopSession.catalogReceiver = null
            shopSession.databaseName = "shop.db"
        }
    }

    private fun activationMarker(datasetId: String, epoch: String) = """
        {"schemaVersion":{"integerValue":"2"},"minimumClientProtocol":{"integerValue":"2"},
        "datasetId":{"stringValue":"$datasetId"},"epoch":{"stringValue":"$epoch"},
        "state":{"stringValue":"active"},"activationId":{"stringValue":"activation-k4-catalog"},
        "seedDigest":{"stringValue":"${"a".repeat(64)}"},"convertedDigest":{"stringValue":"${"b".repeat(64)}"},
        "parityDigest":{"stringValue":"${"c".repeat(64)}"},"legacyWriters":{"stringValue":"blocked"},
        "legacyCollections":{"stringValue":"read-only"},
        "counts":{"mapValue":{"fields":{"publicHeads":{"integerValue":"1"},"privateHeads":{"integerValue":"0"},
        "stockBalances":{"integerValue":"1"},"stockHistory":{"integerValue":"1"},"sales":{"integerValue":"0"},
        "carts":{"integerValue":"0"}}}}}
    """.trimIndent()
    private fun publish(root: String, catalog: ConfirmedCatalog, missingLastPage: Boolean = false,
        corruptFingerprint: Boolean = false, generation: UUID = UUID.randomUUID(),
    ) {
        val bytes = RoomCatalogWire.encode(catalog)
        val fingerprint = if (corruptFingerprint) "0".repeat(64) else {
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }
        val midpoint = bytes.size / 2
        val pages = listOf(bytes.copyOfRange(0, midpoint), bytes.copyOfRange(midpoint, bytes.size))
        for ((index, page) in pages.withIndex()) {
            if (missingLastPage && index == pages.lastIndex) break
            val value = Base64.encodeToString(page, Base64.NO_WRAP)
            seed("$root/roomCatalogGenerations/$generation/pages/$index", """{"payload":{"bytesValue":"$value"}}""")
        }
        seed("$root/roomCatalog/active", """
            {"wireVersion":{"integerValue":"1"},"datasetId":{"stringValue":"${catalog.datasetId}"},
            "generation":{"stringValue":"$generation"},"sequence":{"integerValue":"${catalog.sequence}"},
            "pageCount":{"integerValue":"${pages.size}"},"size":{"integerValue":"${bytes.size}"},"sha256":{"stringValue":"$fingerprint"}}
        """.trimIndent())
    }

    private fun seed(url: String, fields: String) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            val body = JSONObject().put("fields", JSONObject(fields)).toString()
            connection.outputStream.use { it.write(body.toByteArray()) }
            assertEquals(200, connection.responseCode)
        } finally {
            connection.disconnect()
        }
    }
}
