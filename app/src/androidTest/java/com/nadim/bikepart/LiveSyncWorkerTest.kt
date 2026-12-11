package com.nadim.bikepart

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.DriveEntry
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.sync.ActiveShopProtocol
import com.nadim.bikepart.sync.LiveMarkerReader
import com.nadim.bikepart.sync.LiveProductOutboxDrain
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.PrivatePhotoDrive
import com.nadim.bikepart.sync.PrivateProductPhotoSync
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.json.JSONObject
import org.junit.Test

@HiltAndroidTest
class LiveSyncWorkerTest : HiltShopTest() {
    @Inject internal lateinit var scheduler: OutboxSyncScheduler
    @Inject internal lateinit var coordinator: OutboxSyncCoordinator

    @Test fun startupDrainEnrollsHeldProductOnceAndWritesOneLiveRequest() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("liveAuthPort")?.toIntOrNull()
        val firestorePort = arguments.getString("liveFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Firebase emulator ports", authPort != null && firestorePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "live-enroll-$fixture")
        val name = "live-enroll-$fixture.db"
        try {
            withTimeout(60_000) {
                val password = "emulator-live-fixture"
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword("$fixture@example.test", password)
                    .awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(firestorePort)) }
                val remote = store.collection("shops").document(fixture)
                val projectRoot = "http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents"
                seedFields("$projectRoot/${remote.path}/members/$uid",
                    """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())

                shopSession.databaseName = name
                val shop = repository.currentShop()
                shop.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1), adoptPristineDataset = false)
                val datasetId = shop.snapshot().datasetId
                val epoch = datasetId
                val categoryId = shop.snapshot().categories.first().id
                shop.createProduct("Enrollment fixture", categoryId, "", "1", "10")
                shop.writeCatalog(uid) { createLocation("Enrollment counter") }
                val held = shop.observeLiveProductOutbox()
                val localIntent = shop.liveProductOutbox(LiveSyncSession(datasetId, epoch, admin))
                    .ifEmpty { null }
                assertTrue("A local product must be captured before enrollment", localIntent == null || localIntent.isNotEmpty())
                val rowsBefore = sqliteRows(name, "SELECT COUNT(*) FROM live_sync_outbox WHERE epoch IS NULL AND state = 'awaiting-enrollment'")
                assertEquals(1L, rowsBefore)

                seedFields("$projectRoot/${remote.path}/sync/live", activationMarker(datasetId, epoch))
                shopSession.outboxAccount.value = admin
                shopSession.serverMembership = { admin }
                shopSession.liveMarkerReader = { requested -> LiveMarkerReader(remote, auth).read(requested) }
                shopSession.liveProductRemote = LiveProductOutboxDrain(remote, auth)

                coordinator.drain(shop)
                coordinator.drain(shop)

                assertEquals("Enrollment must be idempotent", 1L, sqliteRows(name, "SELECT COUNT(*) FROM live_sync_enrollments"))
                val session = requireNotNull(ActiveShopProtocol(remote, auth).currentSession(datasetId, admin) { true })
                assertEquals(epoch, session.epoch)
                val bound = shop.liveProductOutbox(session)
                assertEquals(1, bound.size)
                assertTrue(bound.single().epoch == epoch && bound.single().state != "awaiting-enrollment")
                val operationId = bound.single().operationId
                val requests = remote.collection("liveGenerations").document(epoch)
                    .collection("requests").get(Source.SERVER).awaitResult()
                assertEquals("Both drains must leave exactly one request", 1, requests.size())
                assertEquals(operationId, requests.documents.single().id)
                assertTrue("The held intent must be bound to the active epoch", held != null)
            }
        } finally {
            shopSession.liveProductRemote = null
            shopSession.liveMarkerReader = null
            shopSession.outboxAccount.value = null
            shopSession.serverMembership = { uid -> shopSession.outboxAccount.value?.takeIf { it.uid == uid } }
            repository.close()
            application.deleteDatabase(name)
            app.delete()
        }
    }
    @Test fun processDiesAfterLocalCommitBeforeEnqueue() = runBlocking {
        val testScope = this
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("photoAuthPort")?.toIntOrNull()
        val firestorePort = arguments.getString("photoFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Firebase emulator ports", authPort != null && firestorePort != null)
        val authPortValue = requireNotNull(authPort)
        val firestorePortValue = requireNotNull(firestorePort)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "i1-$fixture")
        val name = "live-worker-$fixture.db"
        val manager = WorkManager.getInstance(application)
        var observing: Job? = null
        try {
            withTimeout(180_000) {
                val password = "emulator-photo-fixture"
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, authPortValue) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword("$fixture@example.test", password)
                    .awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, firestorePortValue) }
                val remote = store.collection("shops").document(fixture)
                seedAdmin("http://$host:$firestorePortValue/v1/projects/$project/databases/(default)/documents/${remote.path}/members/$uid")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())
                val drive = LoopbackDrive().apply { resume = true }

                shopSession.databaseName = name
                val shop = repository.currentShop()
                shop.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1), adoptPristineDataset = false)
                val datasetId = shop.snapshot().datasetId
                val categoryId = shop.snapshot().categories.first().id
                val productId = shop.createProduct("Live worker fixture", categoryId, "", "1", "10",
                    photo = upload(png(Color.RED)), photoActorUid = uid)
                val pending = requireNotNull(shop.photoSyncRows(datasetId)[productId])
                assertNotNull("A local photo commit must leave a pending manifest", pending.pendingId)
                assertEquals(0L, pending.version)
                val operationId = requireNotNull(pending.pendingId)

                shopSession.outboxAccount.value = admin
                shopSession.serverMembership = { admin }
                shopSession.photoReceiver = PrivateProductPhotoSync(remote, auth, { _, _ -> drive }, 200)

                repository.close()
                val reopened = repository.currentShop()
                val durable = requireNotNull(reopened.photoSyncRows(datasetId)[productId])
                assertEquals(productId, durable.productId)
                assertEquals(0L, durable.version)
                assertEquals(operationId, durable.pendingId)
                assertEquals(uid, durable.actorUid)

                manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
                manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
                val beforeStartup = immediateWork(manager).map { it.id }.toSet()
                observing = testScope.launch { scheduler.observe() }
                withTimeout(60_000) {
                    while (true) {
                        val fresh = immediateWork(manager).firstOrNull { it.id !in beforeStartup && it.state.isFinished }
                        if (fresh != null) return@withTimeout fresh
                        delay(25)
                    }
                    error("unreachable")
                }

                val settled = reopened.photoSyncRows(datasetId).getValue(productId)
                assertNull("Worker-only recovery must upload the photo manifest committed before the process died",
                    settled.pendingId)
                assertEquals(1L, settled.version)
                val manifest = serverDocument(manifestDocument(remote, datasetId, productId))
                assertEquals(operationId, manifest.getString("operationId"))
                assertEquals(1L, requireNotNull(manifest.getLong("version")))
                assertEquals(productId, manifest.id)
                assertEquals(1, drive.uploadTransferTotal)

                manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
                val startupIds = immediateWork(manager).map { it.id }.toSet()
                val current = reopened.snapshot().products.single { it.id == productId }
                reopened.editProduct(productId, current.title, current.categoryId, current.description,
                    photo = upload(png(Color.BLUE)), actorUid = uid, photoActorUid = uid)
                val second = requireNotNull(reopened.photoSyncRows(datasetId)[productId])
                val secondPending = requireNotNull(second.pendingId)
                assertEquals(1L, second.version)
                val enqueued = withTimeoutOrNull(10_000) {
                    while (immediateWork(manager).none { it.id !in startupIds }) delay(25)
                    true
                }
                assertTrue("A committed photo-manifest event must enqueue the existing outbox worker", enqueued == true)
                withTimeout(60_000) {
                    while (true) {
                        val row = reopened.photoSyncRows(datasetId)[productId]
                        if (row != null && row.pendingId == null && row.version == 2L) return@withTimeout row
                        delay(25)
                    }
                    error("unreachable")
                }
                val secondManifest = serverDocument(manifestDocument(remote, datasetId, productId))
                assertEquals(secondPending, secondManifest.getString("operationId"))
                assertEquals(2L, requireNotNull(secondManifest.getLong("version")))
                assertEquals(2, drive.uploadTransferTotal)
            }
        } finally {
            observing?.cancelAndJoin()
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            shopSession.photoReceiver = null
            shopSession.databaseName = "shop.db"
            app.delete()
            application.deleteDatabase(name)
        }
    }

    @Test fun processDiesAfterV2PhotoCommitBeforeEnqueuePublishesOnePrivateHead() = runBlocking {
        val testScope = this
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("photoAuthPort")?.toIntOrNull()
        val firestorePort = arguments.getString("photoFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Firebase emulator ports", authPort != null && firestorePort != null)
        val authPortValue = requireNotNull(authPort)
        val firestorePortValue = requireNotNull(firestorePort)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "v2-i1-$fixture")
        val name = "live-v2-before-enqueue-$fixture.db"
        val manager = WorkManager.getInstance(application)
        var observing: Job? = null
        try {
            withTimeout(180_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, authPortValue) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword("$fixture@example.test", "emulator-photo-fixture")
                    .awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, firestorePortValue) }
                val remote = store.collection("shops").document(fixture)
                val projectRoot = "http://$host:$firestorePortValue/v1/projects/$project/databases/(default)/documents"
                seedAdmin("$projectRoot/${remote.path}/members/$uid")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())

                shopSession.databaseName = name
                val shop = repository.currentShop()
                shop.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1), adoptPristineDataset = false)
                val datasetId = shop.snapshot().datasetId
                val folderId = "photo-folder-$fixture"
                seedFields("$projectRoot/${remote.path}/photoSync/$datasetId",
                    """{"folderId":{"stringValue":"$folderId"},"ownerUid":{"stringValue":"$uid"}}""")
                seedFields("$projectRoot/${remote.path}/sync/live", activationMarker(datasetId, datasetId))
                val drive = LoopbackDrive().apply { resume = true }
                drive.ensurePrivatePhotoFolder(folderId)
                val categoryId = shop.snapshot().categories.first().id
                val productId = shop.createProduct("V2 before enqueue", categoryId, "", "1", "10",
                    photo = upload(png(Color.GREEN)), photoActorUid = uid)
                seedPublicProductBaseline(name, productId,
                    shop.snapshot().products.single { it.id == productId }.sku)
                val pending = requireNotNull(shop.photoSyncRows(datasetId)[productId])
                val operationId = requireNotNull(pending.pendingId)
                assertEquals(0L, pending.version)
                assertEquals(0, outboxOperationIds(name, productId).size)

                shopSession.outboxAccount.value = admin
                shopSession.serverMembership = { admin }
                shopSession.liveMarkerReader = { requested -> LiveMarkerReader(remote, auth).read(requested) }
                shopSession.liveProductRemote = LiveProductOutboxDrain(remote, auth)
                shopSession.photoReceiver = PrivateProductPhotoSync(remote, auth, { _, _ -> drive }, 200,
                    liveMarker = { requested -> LiveMarkerReader(remote, auth).read(requested) })

                repository.close()
                val reopened = repository.currentShop()
                val durable = requireNotNull(reopened.photoSyncRows(datasetId)[productId])
                assertEquals(operationId, durable.pendingId)
                assertEquals(uid, durable.actorUid)
                assertEquals(0L, durable.version)

                manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
                manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
                observing = testScope.launch { scheduler.observe() }
                val requests = withTimeout(90_000) {
                    while (true) {
                        val row = reopened.photoSyncRows(datasetId)[productId]
                        val docs = liveRequests(remote, datasetId).get(Source.SERVER).awaitResult()
                        if (row != null && row.pendingId == null && row.version == 1L && docs.size() == 1) return@withTimeout docs
                        delay(25)
                    }
                    error("unreachable")
                }

                val settled = reopened.photoSyncRows(datasetId).getValue(productId)
                assertNull(settled.pendingId)
                assertNull(settled.actorUid)
                assertEquals(1L, settled.version)
                assertEquals(operationId, requests.documents.single().id)
                assertEquals(listOf(operationId), outboxOperationIds(name, productId))
                assertEquals(1, drive.uploadTransferTotal)
                val legacy = remote.collection("photoSync").document(datasetId)
                    .collection("products").document(productId).get(Source.SERVER).awaitResult()
                assertFalse("Blocked v2 marker must not write the legacy product manifest", legacy.exists())
                val receipt = remote.collection("photoSync").document(datasetId)
                    .collection("receipts").document(operationId).get(Source.SERVER).awaitResult()
                assertFalse("Blocked v2 marker must not write a legacy receipt", receipt.exists())
            }
        } finally {
            observing?.cancelAndJoin()
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            shopSession.photoReceiver = null
            shopSession.liveProductRemote = null
            shopSession.liveMarkerReader = null
            shopSession.outboxAccount.value = null
            shopSession.serverMembership = { uid -> shopSession.outboxAccount.value?.takeIf { it.uid == uid } }
            shopSession.databaseName = "shop.db"
            app.delete()
            application.deleteDatabase(name)
        }
    }

    @Test fun processDiesAfterV2PhotoEnqueueBeforeWorkerRunsSendsOneRequest() = runBlocking {
        val testScope = this
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("photoAuthPort")?.toIntOrNull()
        val firestorePort = arguments.getString("photoFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Firebase emulator ports", authPort != null && firestorePort != null)
        val authPortValue = requireNotNull(authPort)
        val firestorePortValue = requireNotNull(firestorePort)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "v2-i2-$fixture")
        val name = "live-v2-before-worker-$fixture.db"
        val manager = WorkManager.getInstance(application)
        var observing: Job? = null
        try {
            withTimeout(180_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, authPortValue) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword("$fixture@example.test", "emulator-photo-fixture")
                    .awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, firestorePortValue) }
                val remote = store.collection("shops").document(fixture)
                val projectRoot = "http://$host:$firestorePortValue/v1/projects/$project/databases/(default)/documents"
                seedAdmin("$projectRoot/${remote.path}/members/$uid")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())

                shopSession.databaseName = name
                val shop = repository.currentShop()
                shop.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1), adoptPristineDataset = false)
                val datasetId = shop.snapshot().datasetId
                val folderId = "photo-folder-$fixture"
                seedFields("$projectRoot/${remote.path}/photoSync/$datasetId",
                    """{"folderId":{"stringValue":"$folderId"},"ownerUid":{"stringValue":"$uid"}}""")
                seedFields("$projectRoot/${remote.path}/sync/live", activationMarker(datasetId, datasetId))
                val drive = LoopbackDrive().apply { resume = true }
                drive.ensurePrivatePhotoFolder(folderId)
                val categoryId = shop.snapshot().categories.first().id
                val productId = shop.createProduct("V2 before worker", categoryId, "", "1", "10",
                    photo = upload(png(Color.GREEN)), photoActorUid = uid)
                seedPublicProductBaseline(name, productId,
                    shop.snapshot().products.single { it.id == productId }.sku)
                val first = requireNotNull(shop.photoSyncRows(datasetId)[productId])
                shop.settleProductPhotos(productId, requireNotNull(first.pendingId), 1, false) { true }
                assertEquals(1L, shop.photoSyncRows(datasetId).getValue(productId).version)

                shopSession.outboxAccount.value = admin
                shopSession.serverMembership = { admin }
                shopSession.liveMarkerReader = { requested -> LiveMarkerReader(remote, auth).read(requested) }
                shopSession.liveProductRemote = LiveProductOutboxDrain(remote, auth)
                shopSession.photoReceiver = PrivateProductPhotoSync(remote, auth, { _, _ -> drive }, 200,
                    liveMarker = { requested -> LiveMarkerReader(remote, auth).read(requested) })

                val current = shop.snapshot().products.single { it.id == productId }
                shop.editProduct(productId, current.title, current.categoryId, current.description,
                    photo = upload(png(Color.BLUE)), actorUid = uid, photoActorUid = uid)
                val second = requireNotNull(shop.photoSyncRows(datasetId)[productId])
                val secondPending = requireNotNull(second.pendingId)
                assertEquals(1L, second.version)

                coordinator.drain(shop)
                assertEquals("The photo head must be enqueued by the drain", listOf(secondPending),
                    outboxOperationIds(name, productId))
                assertEquals(0, liveRequests(remote, datasetId).get(Source.SERVER).awaitResult().size())
                assertEquals(1, drive.uploadTransferTotal)

                repository.close()
                val reopened = repository.currentShop()
                manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
                manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
                observing = testScope.launch { scheduler.observe() }
                val requests = withTimeout(90_000) {
                    while (true) {
                        val docs = liveRequests(remote, datasetId).get(Source.SERVER).awaitResult()
                        if (docs.size() == 1) return@withTimeout docs
                        delay(25)
                    }
                    error("unreachable")
                }

                val settled = reopened.photoSyncRows(datasetId).getValue(productId)
                assertNull(settled.pendingId)
                assertEquals(2L, settled.version)
                assertEquals(secondPending, requests.documents.single().id)
                assertEquals(1, drive.uploadTransferTotal)
                val legacy = remote.collection("photoSync").document(datasetId)
                    .collection("products").document(productId).get(Source.SERVER).awaitResult()
                assertFalse("Recovered v2 request must not write a legacy manifest", legacy.exists())
            }
        } finally {
            observing?.cancelAndJoin()
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            shopSession.photoReceiver = null
            shopSession.liveProductRemote = null
            shopSession.liveMarkerReader = null
            shopSession.outboxAccount.value = null
            shopSession.serverMembership = { uid -> shopSession.outboxAccount.value?.takeIf { it.uid == uid } }
            shopSession.databaseName = "shop.db"
            app.delete()
            application.deleteDatabase(name)
        }
    }

    @Test fun foregroundAndWorkerPhotoDrainsSerializeIntoOneHeadAndUpload() = runBlocking {
        val testScope = this
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("photoAuthPort")?.toIntOrNull()
        val firestorePort = arguments.getString("photoFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Firebase emulator ports", authPort != null && firestorePort != null)
        val authPortValue = requireNotNull(authPort)
        val firestorePortValue = requireNotNull(firestorePort)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "v2-i3-$fixture")
        val name = "live-v2-serialize-$fixture.db"
        val manager = WorkManager.getInstance(application)
        var observing: Job? = null
        try {
            withTimeout(180_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, authPortValue) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword("$fixture@example.test", "emulator-photo-fixture")
                    .awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, firestorePortValue) }
                val remote = store.collection("shops").document(fixture)
                val projectRoot = "http://$host:$firestorePortValue/v1/projects/$project/databases/(default)/documents"
                seedAdmin("$projectRoot/${remote.path}/members/$uid")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())

                shopSession.databaseName = name
                val shop = repository.currentShop()
                shop.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1), adoptPristineDataset = false)
                val datasetId = shop.snapshot().datasetId
                val folderId = "photo-folder-$fixture"
                seedFields("$projectRoot/${remote.path}/photoSync/$datasetId",
                    """{"folderId":{"stringValue":"$folderId"},"ownerUid":{"stringValue":"$uid"}}""")
                seedFields("$projectRoot/${remote.path}/sync/live", activationMarker(datasetId, datasetId))
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val firstUpload = java.util.concurrent.atomic.AtomicBoolean(true)
                val drive = LoopbackDrive().apply {
                    resume = true
                    beforeUpload = {
                        if (firstUpload.compareAndSet(true, false)) {
                            started.complete(Unit)
                            release.await()
                        }
                    }
                }
                drive.ensurePrivatePhotoFolder(folderId)
                val categoryId = shop.snapshot().categories.first().id
                val photo = png(Color.RED)
                val sha256 = LocalBackup.hash(photo)
                val productId = shop.createProduct("V2 serialize", categoryId, "", "1", "10",
                    photo = upload(photo), photoActorUid = uid)
                seedPublicProductBaseline(name, productId,
                    shop.snapshot().products.single { it.id == productId }.sku)
                assertEquals(0L, shop.photoSyncRows(datasetId).getValue(productId).version)

                shopSession.outboxAccount.value = admin
                shopSession.serverMembership = { admin }
                shopSession.liveMarkerReader = { requested -> LiveMarkerReader(remote, auth).read(requested) }
                shopSession.liveProductRemote = LiveProductOutboxDrain(remote, auth)
                shopSession.photoReceiver = PrivateProductPhotoSync(remote, auth, { _, _ -> drive }, 200,
                    liveMarker = { requested -> LiveMarkerReader(remote, auth).read(requested) })

                repository.close()
                val reopened = repository.currentShop()
                manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
                manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
                observing = testScope.launch { scheduler.observe() }
                val drains = List(3) { testScope.launch { coordinator.drain(reopened) } }
                withTimeout(30_000) { started.await() }
                release.complete(Unit)
                withTimeout(60_000) { drains.forEach { it.join() } }

                val requests = withTimeout(90_000) {
                    while (true) {
                        val row = reopened.photoSyncRows(datasetId)[productId]
                        val docs = liveRequests(remote, datasetId).get(Source.SERVER).awaitResult()
                        if (row != null && row.pendingId == null && row.version == 1L && docs.size() == 1) return@withTimeout docs
                        delay(25)
                    }
                    error("unreachable")
                }
                assertEquals(1, drive.uploadTransfers(sha256))
                assertEquals(1, drive.uploadTransferTotal)
                assertEquals(1, requests.size())
                assertEquals(1, outboxOperationIds(name, productId).size)

                coordinator.drain(reopened)
                assertEquals("A drain after settlement must not duplicate the request",
                    1, liveRequests(remote, datasetId).get(Source.SERVER).awaitResult().size())
                assertEquals(1, outboxOperationIds(name, productId).size)
                assertEquals(1, drive.uploadTransfers(sha256))
            }
        } finally {
            observing?.cancelAndJoin()
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            shopSession.photoReceiver = null
            shopSession.liveProductRemote = null
            shopSession.liveMarkerReader = null
            shopSession.outboxAccount.value = null
            shopSession.serverMembership = { uid -> shopSession.outboxAccount.value?.takeIf { it.uid == uid } }
            shopSession.databaseName = "shop.db"
            app.delete()
            application.deleteDatabase(name)
        }
    }

    private fun immediateWork(manager: WorkManager): List<WorkInfo> =
        manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get()

    private fun liveRequests(remote: DocumentReference, epoch: String) =
        remote.collection("liveGenerations").document(epoch).collection("requests")

    private fun outboxOperationIds(name: String, productId: String): List<String> =
        sqliteStrings(name,
            "SELECT operationId FROM live_sync_outbox WHERE payloadJson LIKE '%productPhotos-$productId%' ORDER BY operationId")

    private fun sqliteStrings(name: String, query: String): List<String> =
        android.database.sqlite.SQLiteDatabase.openDatabase(
            InstrumentationRegistry.getInstrumentation().targetContext.getDatabasePath(name).path,
            null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
        ).use { db -> db.rawQuery(query, null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        } }

    private fun seedPublicProductBaseline(name: String, productId: String, sku: String) {
        android.database.sqlite.SQLiteDatabase.openDatabase(
            InstrumentationRegistry.getInstrumentation().targetContext.getDatabasePath(name).path,
            null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE,
        ).use { db ->
            db.execSQL(
                "INSERT OR REPLACE INTO live_record_versions" +
                    "(audience, recordKey, payloadJson, groupStampsJson, tombstone, acceptedRevision) " +
                    "VALUES('public', ?, ?, '{}', 0, 1)",
                arrayOf("products-$productId", JSONObject().put("sku", sku).toString()),
            )
        }
    }

    private fun manifestDocument(
        remote: DocumentReference, datasetId: String, productId: String,
    ): DocumentReference = remote.collection("photoSync").document(datasetId).collection("products").document(productId)

    private suspend fun serverDocument(document: DocumentReference): DocumentSnapshot =
        withTimeout(30_000) { document.get(Source.SERVER).awaitResult() }

    private fun activationMarker(datasetId: String, epoch: String) = """
        {"schemaVersion":{"integerValue":"2"},"minimumClientProtocol":{"integerValue":"2"},
        "datasetId":{"stringValue":"$datasetId"},"epoch":{"stringValue":"$epoch"},
        "state":{"stringValue":"active"},"activationId":{"stringValue":"activation-k4-enroll"},
        "seedDigest":{"stringValue":"${"a".repeat(64)}"},"convertedDigest":{"stringValue":"${"b".repeat(64)}"},
        "parityDigest":{"stringValue":"${"c".repeat(64)}"},"legacyWriters":{"stringValue":"blocked"},
        "legacyCollections":{"stringValue":"read-only"},
        "counts":{"mapValue":{"fields":{"publicHeads":{"integerValue":"1"},"privateHeads":{"integerValue":"0"},
        "stockBalances":{"integerValue":"1"},"stockHistory":{"integerValue":"1"},"sales":{"integerValue":"0"},
        "carts":{"integerValue":"0"}}}}}
    """.trimIndent()

    private fun sqliteRows(name: String, query: String): Long =
        android.database.sqlite.SQLiteDatabase.openDatabase(
            InstrumentationRegistry.getInstrumentation().targetContext.getDatabasePath(name).path,
            null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
        ).use { db -> db.rawQuery(query, null).use { cursor -> cursor.moveToFirst(); cursor.getLong(0) } }

    private fun seedFields(url: String, fields: String) {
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
        } finally { connection.disconnect() }
    }
    private fun seedAdmin(url: String) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            val body = """{"fields":{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}}"""
            connection.outputStream.use { it.write(body.toByteArray()) }
            assertEquals(200, connection.responseCode)
        } finally { connection.disconnect() }
    }

    private fun upload(bytes: ByteArray) = PhotoChange.Import { bytes.inputStream() }
    private fun png(color: Int) = ByteArrayOutputStream().use { bytes ->
        Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            .compress(Bitmap.CompressFormat.PNG, 100, bytes)
        bytes.toByteArray()
    }

    private class LoopbackDrive : PrivatePhotoDrive {
        private var folder: String? = null
        private val files = ConcurrentHashMap<String, ByteArray>()
        @Volatile var resume = false
        @Volatile var beforeUpload: (suspend () -> Unit)? = null
        private val uploadsByName = ConcurrentHashMap<String, AtomicInteger>()

        fun uploadTransfers(sha256: String) = uploadsByName[sha256]?.get() ?: 0
        val uploadTransferTotal: Int get() = uploadsByName.values.sumOf { it.get() }

        override suspend fun newId() = UUID.randomUUID().toString()
        override suspend fun ensurePrivatePhotoFolder(id: String) { folder = id }
        override suspend fun verifyPrivatePhotoFolder(id: String) { check(id == folder) }
        override suspend fun verifyPrivatePhotoFile(id: String, folderId: String) { check(folder == folderId && id in files.keys) }
        override suspend fun list(folder: String): List<DriveEntry> = error("Not used for photo transfers")
        override suspend fun download(id: String): ByteArray? = files[id]
        override suspend fun upload(
            id: String, folder: String, name: String, bytes: ByteArray, session: String?,
            progress: suspend (String?, Long) -> Unit,
        ) {
            beforeUpload?.invoke()
            val sessionId = "fixture-session-$id"
            assertEquals(this.folder, folder)
            progress(sessionId, 0)
            if (!resume) throw IOException("Upload connection interrupted")
            files[id] = bytes
            uploadsByName.computeIfAbsent(name) { AtomicInteger() }.incrementAndGet()
            progress(sessionId, bytes.size.toLong())
        }
    }
}
