package com.nadim.bikepart

import dagger.hilt.android.testing.HiltAndroidTest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.DriveEntry
import com.nadim.bikepart.shop.DriveTransportFactory
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.printing.LabelPrinter
import com.nadim.bikepart.printing.UsbLabelPrinter
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import com.nadim.bikepart.sync.DrivePhoto
import com.nadim.bikepart.sync.PrivatePhotoDrive
import com.nadim.bikepart.sync.PrivateProductPhotoSync
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.LiveMarkerReader
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.awaitResult
import android.database.sqlite.SQLiteDatabase
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

@HiltAndroidTest
class PrivateProductPhotoSyncTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Inject internal lateinit var automaticBackup: AutomaticBackup
    @Inject internal lateinit var driveTransports: DriveTransportFactory
    @Inject internal lateinit var syncCoordinator: ShopSyncCoordinator
    @Inject internal lateinit var offlineDevice: Provider<OfflineCheckoutDevice>
    @Inject internal lateinit var firebaseAuth: FirebaseAuth
    @Inject internal lateinit var sharedShop: SharedShop
    @Inject internal lateinit var printerFactory: UsbLabelPrinter.Factory
    @Inject internal lateinit var labelPrinter: Provider<LabelPrinter>


    @Test fun authorizedStartupCreatesOrReusesPrivateFolderAutomatically() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = requireNotNull(arguments.getString("photoAuthPort")?.toIntOrNull()) {
            "photoAuthPort instrumentation argument is required"
        }
        val firestorePort = requireNotNull(arguments.getString("photoFirestorePort")?.toIntOrNull()) {
            "photoFirestorePort instrumentation argument is required"
        }
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "photo-resume-$fixture")
        val name = "photo-resume-$fixture.db"
        val bookkeeping = FolderBookkeeping()
        try {
            withTimeout(60_000) {
                val email = "$fixture@example.test"
                val password = "emulator-photo-fixture"
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, authPort) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword(email, password).awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, firestorePort) }
                val remote = store.collection("shops").document(fixture)
                seedAdmin("http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents/${remote.path}/members/$uid")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())
                val datasetId = Shop.open(application, name).use { it.snapshot().datasetId }

                val drive = FolderDrive(bookkeeping)
                shopSession.databaseName = name
                shopSession.photoReceiver = PrivateProductPhotoSync(remote, auth, { _, _, _ -> drive }, 200)
                shopSession.setTestAccess(ShopAccess(uid, admin, ShopAccess.Status.Verified))
                val model = ShopViewModel(
                    context, repository, shopSession, automaticBackup, driveTransports, syncCoordinator,
                    offlineDevice, firebaseAuth, sharedShop, printerFactory, labelPrinter,
                )
                withTimeout(20_000) { model.photoSyncStatus.first { it == ProductPhotoSyncStatus.Ready } }

                val settings = remote.collection("photoSync").document(datasetId).get(Source.SERVER).awaitResult()
                assertTrue("Private photo settings were not created", settings.exists())
                assertEquals(uid, settings.getString("ownerUid"))
                val folderId = requireNotNull(settings.getString("folderId"))
                assertEquals(1, bookkeeping.newIds.get())
                assertEquals(listOf(folderId), bookkeeping.ensured.toList())

                shopSession.photoReceiver = null
                shopSession.setTestAccess()
                val restartedDrive = FolderDrive(bookkeeping)
                val restarted = PrivateProductPhotoSync(remote, auth, { _, _, _ -> restartedDrive }, 200)
                shopSession.photoReceiver = restarted
                val status = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                Shop.open(application, name).use { shop ->
                    val running = launch { restarted.run(shop, admin, { true }) { status.value = it } }
                    try {
                        withTimeout(20_000) { status.first { it == ProductPhotoSyncStatus.Ready } }
                    } finally {
                        running.cancelAndJoin()
                    }
                    val restartedSettings = remote.collection("photoSync").document(datasetId).get(Source.SERVER).awaitResult()
                    assertTrue(restartedSettings.exists())
                    assertEquals(folderId, restartedSettings.getString("folderId"))
                    assertEquals(uid, restartedSettings.getString("ownerUid"))
                    assertEquals("Restart must reuse the private folder", 1, bookkeeping.newIds.get())
                    assertTrue(bookkeeping.ensured.all { it == folderId })
                    assertTrue(shop.snapshot().products.isEmpty())
                }
            }
        } finally {
            shopSession.photoReceiver = null
            shopSession.databaseName = "shop.db"
            shopSession.setTestAccess()
            runCatching { repository.close() }
            app.delete()
            runCatching { application.deleteDatabase(name) }
        }
    }

    @Test fun differentGoogleAccountCannotReadPrivateFolder() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = requireNotNull(arguments.getString("photoAuthPort")?.toIntOrNull()) {
            "photoAuthPort instrumentation argument is required"
        }
        val firestorePort = requireNotNull(arguments.getString("photoFirestorePort")?.toIntOrNull()) {
            "photoFirestorePort instrumentation argument is required"
        }
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val ownerApp = FirebaseApp.initializeApp(application, options, "photo-owner-$fixture")
        val otherApp = FirebaseApp.initializeApp(application, options, "photo-other-$fixture")
        val ownerName = "photo-owner-$fixture.db"
        val otherName = "photo-other-$fixture.db"
        var running: kotlinx.coroutines.Job? = null
        try {
            withTimeout(60_000) {
                val password = "emulator-photo-fixture"
                val ownerAuth = FirebaseAuth.getInstance(ownerApp).apply { useEmulator(host, authPort) }
                val otherAuth = FirebaseAuth.getInstance(otherApp).apply { useEmulator(host, authPort) }
                val uidA = requireNotNull(ownerAuth.createUserWithEmailAndPassword("owner-$fixture@example.test", password)
                    .awaitResult().user).uid
                val uidB = requireNotNull(otherAuth.createUserWithEmailAndPassword("other-$fixture@example.test", password)
                    .awaitResult().user).uid
                assertTrue("Test requires two different Google accounts", uidA != uidB)

                val ownerStore = FirebaseFirestore.getInstance(ownerApp).apply { useEmulator(host, firestorePort) }
                val otherStore = FirebaseFirestore.getInstance(otherApp).apply { useEmulator(host, firestorePort) }
                val ownerRemote = ownerStore.collection("shops").document(fixture)
                val otherRemote = otherStore.collection("shops").document(fixture)
                seedAdmin("http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents/${ownerRemote.path}/members/$uidA")
                seedAdmin("http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents/${otherRemote.path}/members/$uidB")
                val owner = ShopMembership(uidA, ShopRole.Admin, emptySet())
                val other = ShopMembership(uidB, ShopRole.Admin, emptySet())

                val ownerDrive = FolderDrive(FolderBookkeeping())
                val snapshot = Shop.open(application, ownerName).use { shop ->
                    val category = shop.snapshot().categories.first().id
                    shop.createProduct("Photo fixture brake pad", category, "", "2", "80",
                        photo = upload(png(Color.RED)), photoActorUid = uidA)
                    val current = shop.snapshot()
                    PrivateProductPhotoSync(ownerRemote, ownerAuth, { _, _, _ -> ownerDrive }, 200)
                        .connect(current.datasetId, owner, ownerDrive) { true }
                    current
                }
                val settings = ownerRemote.collection("photoSync").document(snapshot.datasetId).get(Source.SERVER).awaitResult()
                assertTrue("Owner must create the private settings document", settings.exists())
                assertEquals(uidA, settings.getString("ownerUid"))
                val folderId = requireNotNull(settings.getString("folderId"))

                val otherDrive = ForbiddenDrive()
                Shop.open(application, otherName).use { shopB ->
                    seedCatalog(application, otherName, snapshot)
                    assertEquals("The second phone must share the dataset identity", snapshot.datasetId, shopB.snapshot().datasetId)
                    val status = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    running = launch {
                        runCatching {
                            PrivateProductPhotoSync(otherRemote, otherAuth, { _, _, _ -> otherDrive }, 200)
                                .run(shopB, other, { true }) { status.value = it }
                        }
                    }
                    try {
                        withTimeout(20_000) { status.first { it == ProductPhotoSyncStatus.AccountMismatch } }
                    } finally {
                        running?.cancelAndJoin()
                        running = null
                    }

                    val unchanged = ownerRemote.collection("photoSync").document(snapshot.datasetId).get(Source.SERVER).awaitResult()
                    assertTrue("The private settings document must be preserved", unchanged.exists())
                    assertEquals(uidA, unchanged.getString("ownerUid"))
                    assertEquals(folderId, unchanged.getString("folderId"))
                    assertEquals(setOf("ownerUid", "folderId"), unchanged.data?.keys)
                    assertEquals("No Drive folder or file operation may be attempted", emptyList<String>(), otherDrive.calls.toList())
                    assertTrue("No foreign photo manifest may be applied", shopB.photoSyncRows(snapshot.datasetId).isEmpty())
                }
            }
        } finally {
            running?.cancelAndJoin()
            ownerApp.delete()
            otherApp.delete()
            runCatching { application.deleteDatabase(ownerName) }
            runCatching { application.deleteDatabase(otherName) }
        }
    }

    @Test fun applyingAPhotoHeadWithoutAVerifiedBlobKeepsThePreviousPhoto() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val fixture = UUID.randomUUID().toString()
        val photoA = png(Color.RED)
        val localName = "photo-blob-local-$fixture.db"
        val unrelatedBytes = "unrelated photo bytes $fixture".toByteArray()
        val unrelatedReference = PhotoReference(
            MessageDigest.getInstance("SHA-256").digest(unrelatedBytes).joinToString("") { "%02x".format(it) },
            unrelatedBytes.size.toLong(),
        )
        try {
            Shop.open(application, localName).use { local ->
                val category = local.snapshot().categories.first().id
                val localId = local.createProduct("Blob guard fixture", category, "", "1", "10", photo = upload(photoA))
                val datasetId = local.snapshot().datasetId
                val referenceA = requireNotNull(local.snapshot().products.single { it.id == localId }.photo)
                assertEquals(listOf(referenceA), photosOf(local, localId))
                assertArrayEquals(photoA, local.readPhoto(referenceA))
                val failure = try {
                    local.applyProductPhotos(datasetId, localId, 1, listOf(unrelatedReference)) { true }
                    null
                } catch (error: Throwable) {
                    error
                }
                assertTrue("Applying a photo without a verified blob must throw IOException", failure is IOException)
                assertEquals("A rejected application must keep the previous photo rows",
                    listOf(referenceA), photosOf(local, localId))
                assertArrayEquals(photoA, local.readPhoto(referenceA))
                assertEquals("A rejected application must not advance the photo-sync version",
                    0L, local.photoSyncRows(datasetId)[localId]?.version ?: 0L)
            }
        } finally {
            application.deleteDatabase(localName)
        }
    }

    @Test fun imageManifestHeadAppliesOnlyVerifiedBlob() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val name = "photo-live-manifest-${UUID.randomUUID()}.db"
        try {
            Shop.open(application, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val oldBytes = png(Color.RED)
                val productId = shop.createProduct("Manifest fixture brake pad", category, "", "1", "10",
                    photo = upload(oldBytes))
                val datasetId = shop.snapshot().datasetId
                val oldReference = requireNotNull(shop.snapshot().products.single { it.id == productId }.photo)
                assertEquals(listOf(oldReference), photosOf(shop, productId))

                val epoch = UUID.randomUUID().toString()
                val admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
                val session = LiveSyncSession(datasetId, epoch, admin)
                val key = "productPhotos-$productId"

                val verifiedBytes = png(Color.BLUE)
                val verifiedReference = referenceOf(verifiedBytes)
                shop.cacheSyncedPhoto(verifiedReference, verifiedBytes)
                val first = photoCommitJson(session, productId, 1, 1, verifiedReference, "file-verified", admin.uid)
                assertTrue(shop.stageLiveCommit(first, session) { true })
                assertEquals(listOf(verifiedReference), photosOf(shop, productId))
                assertEquals(1L, shop.photoSyncRows(datasetId).getValue(productId).version)
                assertEquals(1L, shop.liveSyncAppliedRevision(session, "private"))
                assertEquals(1, privateVersionCount(name, key))

                val missingBytes = png(Color.GREEN)
                val missingReference = referenceOf(missingBytes)
                val second = photoCommitJson(session, productId, 2, 2, missingReference, "file-missing", admin.uid)
                assertFalse("A missing blob must not advance the private checkpoint",
                    shop.stageLiveCommit(second, session) { true })
                assertEquals("A missing blob must keep the previous photo rows",
                    listOf(verifiedReference), photosOf(shop, productId))
                assertEquals("A missing blob must not advance the photo-sync version",
                    1L, shop.photoSyncRows(datasetId).getValue(productId).version)
                assertEquals(1L, shop.liveSyncAppliedRevision(session, "private"))
                assertEquals(listOf("waiting-photo-blob"), pendingErrorCodes(name, epoch, 2))

                shop.cacheSyncedPhoto(missingReference, missingBytes)
                assertTrue("Re-staging the same deferred commit must converge", shop.stageLiveCommit(second, session) { true })
                assertEquals(listOf(missingReference), photosOf(shop, productId))
                assertEquals(2L, shop.photoSyncRows(datasetId).getValue(productId).version)
                assertEquals(2L, shop.liveSyncAppliedRevision(session, "private"))
                assertEquals(1, privateVersionCount(name, key))

                val staff = LiveSyncSession(datasetId, epoch, ShopMembership("synthetic-staff", ShopRole.Staff,
                    setOf(com.nadim.bikepart.sync.ShopPermission.EditProducts)))
                val third = photoCommitJson(session, productId, 3, 3, missingReference, "file-staff", "synthetic-admin")
                assertFalse("A non-Admin must not apply a private photo head", shop.stageLiveCommit(third, staff) { true })
                assertEquals(listOf(missingReference), photosOf(shop, productId))
                assertEquals(2L, shop.photoSyncRows(datasetId).getValue(productId).version)
                assertEquals(2L, shop.liveSyncAppliedRevision(session, "private"))
            }
        } finally {
            runCatching { application.deleteDatabase(name) }
        }
    }

    @Test fun publishedPhotoEnqueuesOnePrivateHeadPerVersion() = runBlocking {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val name = "photo-live-outbox-${UUID.randomUUID()}.db"
        try {
            Shop.open(application, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val bytes = png(Color.CYAN)
                val productId = shop.createProduct("Outbox fixture brake pad", category, "", "1", "10", photo = upload(bytes))
                val product = shop.snapshot().products.single { it.id == productId }
                val reference = requireNotNull(product.photo)
                val datasetId = shop.snapshot().datasetId
                val admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
                val session = LiveSyncSession(datasetId, UUID.randomUUID().toString(), admin)
                val operationId = UUID.randomUUID().toString()
                val photos = listOf(DrivePhoto("photo-file-1", reference))

                assertTrue(shop.publishProductPhotosHead(datasetId, productId, operationId, 1, photos, admin) { true })
                assertTrue("Replaying the same accepted operation must be a no-op",
                    shop.publishProductPhotosHead(datasetId, productId, operationId, 1, photos, admin) { true })

                val rows = liveOutbox(name)
                assertEquals(1, rows.size)
                val row = rows.single()
                assertEquals("edit", row.getString("kind"))
                assertEquals("awaiting-enrollment", row.getString("state"))
                val payload = JSONObject(row.getString("payloadJson"))
                assertEquals("edit", payload.getString("kind"))
                val change = payload.getJSONArray("changes").singleObject()
                assertEquals("private", change.getString("audience"))
                assertEquals("productPhotos-$productId", change.getString("recordKey"))
                val fields = change.getJSONObject("fields")
                assertEquals(setOf("productId", "operationId", "version", "photos"), fields.keys().asSequence().toSet())
                assertEquals(productId, fields.getString("productId"))
                assertEquals(operationId, fields.getString("operationId"))
                assertEquals("1", fields.getString("version"))
                val photo = fields.getJSONArray("photos").singleObject()
                assertEquals("photo-file-1", photo.getString("fileId"))
                assertEquals(reference.sha256, photo.getString("sha256"))
                assertEquals(reference.sizeBytes.toString(), photo.getString("sizeBytes"))
                val dependencies = change.getJSONArray("dependencies").let { values ->
                    (0 until values.length()).map { values.getString(it) }
                }
                assertEquals(listOf("products-$productId"), dependencies)

                val staff = ShopMembership("synthetic-staff", ShopRole.Staff, setOf(com.nadim.bikepart.sync.ShopPermission.EditProducts))
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking {
                        shop.publishProductPhotosHead(datasetId, productId, UUID.randomUUID().toString(), 2, photos, staff) { true }
                    }
                }
                val afterStaff = liveOutbox(name)
                assertEquals("A rejected Staff call must not enqueue a row", 1, afterStaff.size)
                assertEquals(rows.single().getString("operationId"), afterStaff.single().getString("operationId"))
                assertEquals(session.datasetId, datasetId)
            }
        } finally {
            application.deleteDatabase(name)
        }
    }

    @Test fun activeV2MarkerPublishesPrivatePhotoHeadWithoutLegacyManifest() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("photoAuthPort")?.toIntOrNull()
        val firestorePort = arguments.getString("photoFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Firebase emulator ports", authPort != null && firestorePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "photo-blocked-$fixture")
        val name = "photo-blocked-$fixture.db"
        val projectRoot = "http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents"
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword("$fixture@example.test", "emulator-photo-fixture")
                    .awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(firestorePort)) }
                val remote = store.collection("shops").document(fixture)
                seedFields("$projectRoot/${remote.path}/members/$uid",
                    """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())
                val drive = LoopbackDrive().apply { resume = true }
                Shop.open(application, name).use { shop ->
                    val datasetId = shop.snapshot().datasetId
                    val folderId = "photo-folder-$fixture"
                    seedFields("$projectRoot/${remote.path}/photoSync/$datasetId",
                        """{"folderId":{"stringValue":"$folderId"},"ownerUid":{"stringValue":"$uid"}}""")
                    seedFields("$projectRoot/${remote.path}/sync/live", activationMarker(datasetId, datasetId))
                    drive.ensurePrivatePhotoFolder(folderId)
                    val categoryId = shop.snapshot().categories.first().id
                    val productId = shop.createProduct("Blocked photo fixture", categoryId, "", "1", "10",
                        photo = upload(png(Color.GREEN)), photoActorUid = uid)
                    val pending = requireNotNull(shop.photoSyncRows(datasetId)[productId])
                    val operationId = requireNotNull(pending.pendingId)
                    val receiver = PrivateProductPhotoSync(remote, auth, { _, _, _ -> drive }, 200,
                        liveMarker = { requested -> LiveMarkerReader(remote, auth).read(requested) })

                    receiver.drainPending(shop, admin, { true })

                    assertFalse("Blocked legacy photo writer must not publish a legacy manifest",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/products/$productId"))
                    assertFalse("Blocked legacy photo writer must not create a receipt",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/receipts/$operationId"))

                    val productRows = liveOutbox(name).filter { row ->
                        row.getString("payloadJson").contains("productPhotos-$productId")
                    }
                    assertEquals("Exactly one private photo head must be queued", 1, productRows.size)
                    val payload = JSONObject(productRows.single().getString("payloadJson"))
                    val change = payload.getJSONArray("changes").singleObject()
                    assertEquals("productPhotos-$productId", change.getString("recordKey"))
                    val fields = change.getJSONObject("fields")
                    assertEquals(operationId, fields.getString("operationId"))
                    assertEquals((pending.version + 1).toString(), fields.getString("version"))
                }
            }
        } finally {
            application.deleteDatabase(name)
            app.delete()
        }
    }
    @Test fun runWithActiveMarkerQueuesOneHeadAndWritesNoLegacyManifest() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("photoAuthPort")?.toIntOrNull()
        val firestorePort = arguments.getString("photoFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Firebase emulator ports", authPort != null && firestorePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "photo-run-$fixture")
        val name = "photo-run-$fixture.db"
        val projectRoot = "http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents"
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword("$fixture@example.test", "emulator-photo-fixture")
                    .awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(firestorePort)) }
                val remote = store.collection("shops").document(fixture)
                seedFields("$projectRoot/${remote.path}/members/$uid",
                    """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())
                val drive = LoopbackDrive().apply { resume = true }
                Shop.open(application, name).use { shop ->
                    val datasetId = shop.snapshot().datasetId
                    val folderId = "photo-folder-$fixture"
                    seedFields("$projectRoot/${remote.path}/photoSync/$datasetId",
                        """{"folderId":{"stringValue":"$folderId"},"ownerUid":{"stringValue":"$uid"}}""")
                    seedFields("$projectRoot/${remote.path}/sync/live", activationMarker(datasetId, datasetId))
                    drive.ensurePrivatePhotoFolder(folderId)
                    val categoryId = shop.snapshot().categories.first().id
                    val productId = shop.createProduct("Run photo fixture", categoryId, "", "1", "10",
                        photo = upload(png(Color.GREEN)), photoActorUid = uid)
                    val operationId = requireNotNull(shop.photoSyncRows(datasetId)[productId]?.pendingId)
                    val receiver = PrivateProductPhotoSync(remote, auth, { _, _, _ -> drive }, 200,
                        liveMarker = { requested -> LiveMarkerReader(remote, auth).read(requested) })
                    val status = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    val job = launch { receiver.run(shop, admin, { true }) { status.value = it } }
                    try {
                        withTimeout(30_000) {
                            while (true) {
                                val row = shop.photoSyncRows(datasetId)[productId]
                                if ((row != null && row.pendingId == null && row.version == 1L) ||
                                    status.value == ProductPhotoSyncStatus.Ready) return@withTimeout
                                delay(50)
                            }
                        }
                    } finally {
                        job.cancelAndJoin()
                    }
                    val productRows = liveOutbox(name).filter { row ->
                        row.getString("payloadJson").contains("productPhotos-$productId")
                    }
                    assertEquals("Exactly one private photo head must be queued", 1, productRows.size)
                    assertFalse("An active v2 marker must not write a legacy manifest",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/products/$productId"))
                    assertFalse("An active v2 marker must not write a legacy receipt",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/receipts/$operationId"))
                }
            }
        } finally {
            application.deleteDatabase(name)
            app.delete()
        }
    }

    @Test fun connectedStagingAutomaticallyUploadsAndReceiverConsentUnlocksPrivateBlob() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("photoAuthPort")?.toIntOrNull()
        val firestorePort = arguments.getString("photoFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Firebase emulator ports", authPort != null && firestorePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "stage-photo-run-$fixture")
        val name = "stage-photo-run-$fixture.db"
        val projectRoot = "http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents"
        val inboundName = "stage-photo-inbound-$fixture.db"
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword("$fixture@example.test", "emulator-photo-fixture")
                    .awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(firestorePort)) }
                val remote = store.collection("shops").document(fixture)
                seedFields("$projectRoot/${remote.path}/members/$uid",
                    """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())
                val drive = LoopbackDrive().apply { resume = true }
                Shop.open(application, name).use { shop ->
                    val datasetId = shop.snapshot().datasetId
                    seedFields("$projectRoot/${remote.path}/sync/live", activationMarker(datasetId, datasetId))
                    val categoryId = shop.snapshot().categories.first().id
                    val productId = shop.createProduct("Run photo fixture", categoryId, "", "1", "10",
                        photo = upload(png(Color.GREEN)), photoActorUid = uid)
                    val operationId = requireNotNull(shop.photoSyncRows(datasetId)[productId]?.pendingId)
                    val receiver = PrivateProductPhotoSync(remote, auth, { requestedUid, requestedDataset, _ ->
                        assertEquals(uid, requestedUid); assertEquals(datasetId, requestedDataset); drive
                    }, 200, liveMarker = { requested -> LiveMarkerReader(remote, auth).read(requested) }, stagingPhotoSync = true)
                    // Old or inactive dataset must not create a Drive folder or settings.
                    assertThrows(IllegalStateException::class.java) { runBlocking {
                        receiver.connect(UUID.randomUUID().toString(), admin, drive) { true }
                    } }
                    val staff = ShopMembership(uid, ShopRole.Staff, emptySet())
                    assertThrows(IllegalStateException::class.java) { runBlocking {
                        receiver.connect(datasetId, staff, drive) { true }
                    } }
                    val status = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    val job = launch { receiver.run(shop, admin, { true }) { status.value = it } }
                    try {
                        withTimeout(30_000) {
                            while (true) {
                                val row = shop.photoSyncRows(datasetId)[productId]
                                if (row != null && row.pendingId == null && row.version == 1L) return@withTimeout
                                delay(50)
                            }
                        }
                    } finally {
                        job.cancelAndJoin()
                    }
                    val productRows = liveOutbox(name).filter { row ->
                        row.getString("payloadJson").contains("productPhotos-$productId")
                    }
                    assertEquals("Exactly one private photo head must be queued", 1, productRows.size)
                    val settings = remote.collection("photoSync").document(datasetId).get(Source.SERVER).awaitResult()
                    assertEquals(uid, settings.getString("ownerUid"))
                    val privateChange = JSONObject(productRows.single().getString("payloadJson")).getJSONArray("changes").singleObject()
                    val fields = privateChange.getJSONObject("fields")
                    val photo = fields.getJSONArray("photos").singleObject()
                    val reference = PhotoReference(photo.getString("sha256"), photo.getString("sizeBytes").toLong())
                    val fileId = photo.getString("fileId")
                    assertEquals(1, drive.uploadTransferTotal)
                    seedCatalog(application, inboundName, shop.snapshot())
                    Shop.open(application, inboundName).use { inbound ->
                        val hasConsent = java.util.concurrent.atomic.AtomicBoolean(false)
                        val attempts = AtomicInteger()
                        val inboundSync = PrivateProductPhotoSync(remote, auth, { requestedUid, requestedDataset, _ ->
                            assertEquals(uid, requestedUid); assertEquals(datasetId, requestedDataset)
                            attempts.incrementAndGet()
                            drive.takeIf { hasConsent.get() }
                        }, 200, liveMarker = { requested -> LiveMarkerReader(remote, auth).read(requested) },
                            stagingPhotoSync = true)
                        val inboundStatus = MutableStateFlow(ProductPhotoSyncStatus.Retry)
                        val running = launch { inboundSync.run(inbound, admin, { true }) { inboundStatus.value = it } }
                        try {
                            withTimeout(15_000) { inboundStatus.first { it == ProductPhotoSyncStatus.Connect } }
                            assertTrue(attempts.get() > 0)
                            assertEquals(null, inbound.readPhoto(reference))
                            val session = LiveSyncSession(datasetId, datasetId, admin)
                            val commit = photoCommitJson(session, productId, 1, 1, reference, fileId, uid)
                            val records = com.nadim.bikepart.sync.LiveRecordWire.read(commit).records
                            assertEquals(com.nadim.bikepart.sync.PhotoBlobCache.Denied,
                                inboundSync.cacheInboundHeads(inbound, staff, records) { true })
                            assertEquals(com.nadim.bikepart.sync.PhotoBlobCache.Retry,
                                inboundSync.cacheInboundHeads(inbound, admin, records) { true })
                            hasConsent.set(true)
                            withTimeout(15_000) { inboundStatus.first { it == ProductPhotoSyncStatus.Ready } }
                            assertEquals(com.nadim.bikepart.sync.PhotoBlobCache.Cached,
                                inboundSync.cacheInboundHeads(inbound, admin, records) { true })
                            assertTrue(inbound.stageLiveCommit(commit, session) { true })
                            assertEquals(listOf(reference), photosOf(inbound, productId))
                            assertArrayEquals(shop.readPhoto(reference), inbound.readPhoto(reference))
                        } finally { running.cancelAndJoin() }
                    }
                    assertFalse("An active v2 marker must not write a legacy manifest",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/products/$productId"))
                    assertFalse("An active v2 marker must not write a legacy receipt",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/receipts/$operationId"))
                }
            }
        } finally {
            application.deleteDatabase(name)
            application.deleteDatabase(inboundName)
            app.delete()
        }
    }

    @Test fun markerReadFailurePublishesNothingAndWritesNoLegacyManifest() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("photoAuthPort")?.toIntOrNull()
        val firestorePort = arguments.getString("photoFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Firebase emulator ports", authPort != null && firestorePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(application, options, "photo-marker-failure-$fixture")
        val name = "photo-marker-failure-$fixture.db"
        val projectRoot = "http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents"
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.createUserWithEmailAndPassword("$fixture@example.test", "emulator-photo-fixture")
                    .awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(firestorePort)) }
                val remote = store.collection("shops").document(fixture)
                seedFields("$projectRoot/${remote.path}/members/$uid",
                    """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())
                val drive = LoopbackDrive().apply { resume = true }
                Shop.open(application, name).use { shop ->
                    val datasetId = shop.snapshot().datasetId
                    val folderId = "photo-folder-$fixture"
                    seedFields("$projectRoot/${remote.path}/photoSync/$datasetId",
                        """{"folderId":{"stringValue":"$folderId"},"ownerUid":{"stringValue":"$uid"}}""")
                    drive.ensurePrivatePhotoFolder(folderId)
                    val categoryId = shop.snapshot().categories.first().id
                    val productId = shop.createProduct("Marker failure fixture", categoryId, "", "1", "10",
                        photo = upload(png(Color.GREEN)), photoActorUid = uid)
                    val operationId = requireNotNull(shop.photoSyncRows(datasetId)[productId]?.pendingId)
                    val receiver = PrivateProductPhotoSync(remote, auth, { _, _, _ -> drive }, 200,
                        liveMarker = { throw IllegalStateException("live marker unavailable") })
                    val status = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    val job = launch { receiver.run(shop, admin, { true }) { status.value = it } }
                    try {
                        withTimeout(30_000) { status.first { it == ProductPhotoSyncStatus.Retry } }
                    } finally {
                        job.cancelAndJoin()
                    }
                    assertTrue("A marker read failure must queue nothing",
                        liveOutbox(name).none { it.getString("payloadJson").contains("productPhotos-") })
                    assertFalse("A marker read failure must not write a legacy manifest",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/products/$productId"))
                    assertFalse("A marker read failure must not write a legacy receipt",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/receipts/$operationId"))
                    assertEquals("A marker read failure must not upload bytes", 0, drive.uploadTransferTotal)

                    assertTrue("The worker drain must ask WorkManager to retry",
                        receiver.drainPending(shop, admin, { true }))
                    assertFalse("A failed drain must not write a legacy manifest",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/products/$productId"))
                    assertFalse("A failed drain must not write a legacy receipt",
                        ownerDocumentExists("$projectRoot/${remote.path}/photoSync/$datasetId/receipts/$operationId"))
                    assertEquals("A failed drain must not upload bytes", 0, drive.uploadTransferTotal)
                }
            }
        } finally {
            application.deleteDatabase(name)
            app.delete()
        }
    }
    private fun referenceOf(bytes: ByteArray): PhotoReference = PhotoReference(
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        bytes.size.toLong(),
    )

    private fun liveOutbox(name: String): List<JSONObject> {
        val path = InstrumentationRegistry.getInstrumentation().targetContext.getDatabasePath(name).path
        return SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT * FROM live_sync_outbox ORDER BY operationId", null).use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        add(JSONObject().apply {
                            rows.columnNames.indices.forEach { put(rows.columnNames[it], rows.getString(it)) }
                        })
                    }
                }
            }
        }
    }

    private fun JSONArray.singleObject(): JSONObject {
        assertEquals(1, length())
        return getJSONObject(0)
    }

    private fun photoCommitJson(session: LiveSyncSession, productId: String, revision: Long, version: Long,
        reference: PhotoReference, fileId: String, actorUid: String,
    ): String {
        val operationId = UUID.randomUUID().toString()
        val recordKey = "productPhotos-$productId"
        val stamp = JSONObject().put("editedAtMillis", (100L * revision).toString()).put("counter", "0")
            .put("actorId", actorUid).put("operationId", operationId)
        val photos = JSONArray().put(JSONObject().put("fileId", fileId).put("sha256", reference.sha256)
            .put("sizeBytes", reference.sizeBytes.toString()))
        val fields = JSONObject().put("productId", productId).put("operationId", operationId)
            .put("version", version.toString()).put("photos", photos)
        val stamps = JSONObject().apply {
            for (field in listOf("productId", "operationId", "version", "photos")) put(field, JSONObject(stamp.toString()))
        }
        val dependencies = JSONArray().put("products-$productId")
        val change = JSONObject().put("recordKey", recordKey).put("fields", fields).put("stamps", stamps)
            .put("deleted", false).put("dependencies", dependencies)
        val unsigned = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
            .put("epoch", session.epoch).put("revision", revision).put("operationId", operationId)
            .put("audience", "private").put("complete", true)
            .put("chunks", JSONArray().put(JSONObject().put("id", "0").put("changes", JSONArray().put(change))))
            .put("dependencies", JSONArray().put("products-$productId"))
        val digest = LocalBackup.hash(canonicalLiveJson(unsigned).toByteArray(Charsets.UTF_8))
        return canonicalLiveJson(JSONObject(unsigned.toString()).put("digest", digest))
    }

    private fun privateVersionCount(name: String, recordKey: String): Int {
        val path = InstrumentationRegistry.getInstrumentation().targetContext.getDatabasePath(name).path
        return SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM live_record_versions WHERE audience = ? AND recordKey = ?",
                arrayOf("private", recordKey)).use { rows ->
                assertTrue(rows.moveToFirst()); rows.getInt(0)
            }
        }
    }

    private fun pendingErrorCodes(name: String, epoch: String, revision: Long): List<String> {
        val path = InstrumentationRegistry.getInstrumentation().targetContext.getDatabasePath(name).path
        return SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT messageCode FROM live_sync_errors WHERE id = ? AND retryState = 'waiting'",
                arrayOf("$epoch:private:$revision")).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getString(0)) }
            }
        }
    }

    private fun activationMarker(datasetId: String, epoch: String) = """
        {"schemaVersion":{"integerValue":"2"},"minimumClientProtocol":{"integerValue":"2"},
        "datasetId":{"stringValue":"$datasetId"},"epoch":{"stringValue":"$epoch"},
        "state":{"stringValue":"active"},"activationId":{"stringValue":"activation-k4-photo"},
        "seedDigest":{"stringValue":"${"a".repeat(64)}"},"convertedDigest":{"stringValue":"${"b".repeat(64)}"},
        "parityDigest":{"stringValue":"${"c".repeat(64)}"},"legacyWriters":{"stringValue":"blocked"},
        "legacyCollections":{"stringValue":"read-only"},
        "counts":{"mapValue":{"fields":{"publicHeads":{"integerValue":"1"},"privateHeads":{"integerValue":"0"},
        "stockBalances":{"integerValue":"1"},"stockHistory":{"integerValue":"1"},"sales":{"integerValue":"0"},
        "carts":{"integerValue":"0"}}}}}
    """.trimIndent()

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

    /** Admin REST read: client reads of the deleted legacy path are PERMISSION_DENIED by design. */
    private fun ownerDocumentExists(url: String): Boolean {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            return connection.responseCode == 200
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

    private suspend fun photosOf(shop: Shop, productId: String): List<PhotoReference> {
        val product = shop.snapshot().products.single { it.id == productId }
        return listOfNotNull(product.photo) + product.additionalPhotos
    }

    private class FolderBookkeeping {
        val newIds = AtomicInteger()
        val ensured = CopyOnWriteArrayList<String>()
        private val generated = CopyOnWriteArrayList<String>()

        fun newId(): String = "photo-folder-${generated.size}-${UUID.randomUUID()}".also { generated += it }
    }

    private class FolderDrive(private val bookkeeping: FolderBookkeeping) : PrivatePhotoDrive {
        override suspend fun newId(): String {
            bookkeeping.newIds.incrementAndGet()
            return bookkeeping.newId()
        }

        override suspend fun ensurePrivatePhotoFolder(id: String) {
            bookkeeping.ensured += id
        }

        override suspend fun verifyPrivatePhotoFolder(id: String) = Unit
        override suspend fun verifyPrivatePhotoFile(id: String, folderId: String) = Unit
        override suspend fun list(folder: String): List<DriveEntry> = emptyList()
        override suspend fun download(id: String): ByteArray? = null
        override suspend fun upload(
            id: String, folder: String, name: String, bytes: ByteArray, session: String?,
            progress: suspend (String?, Long) -> Unit,
        ) = Unit
    }

    private class ForbiddenDrive : PrivatePhotoDrive {
        val calls = CopyOnWriteArrayList<String>()

        private fun reject(operation: String): Nothing {
            calls += operation
            throw AssertionError("Foreign account attempted Drive operation: $operation")
        }

        override suspend fun newId(): String = reject("newId")
        override suspend fun ensurePrivatePhotoFolder(id: String) = reject("ensurePrivatePhotoFolder")
        override suspend fun verifyPrivatePhotoFolder(id: String) = reject("verifyPrivatePhotoFolder")
        override suspend fun verifyPrivatePhotoFile(id: String, folderId: String) = reject("verifyPrivatePhotoFile")
        override suspend fun list(folder: String): List<DriveEntry> = reject("list")
        override suspend fun download(id: String): ByteArray? = reject("download")
        override suspend fun downloadPhoto(id: String): ByteArray? = reject("downloadPhoto")
        override suspend fun upload(
            id: String, folder: String, name: String, bytes: ByteArray, session: String?,
            progress: suspend (String?, Long) -> Unit,
        ) = reject("upload")
    }

    private class LoopbackDrive : PrivatePhotoDrive {
        private var folder: String? = null
        private val files = ConcurrentHashMap<String, ByteArray>()
        private var firstSession: String? = null
        @Volatile var resume = false
        @Volatile var reusedInterruptedSession = false
        private val uploadsByName = ConcurrentHashMap<String, AtomicInteger>()

        fun uploadTransfers(sha256: String) = uploadsByName[sha256]?.get() ?: 0
        val uploadTransferTotal: Int get() = uploadsByName.values.sumOf { it.get() }
        override suspend fun newId() = UUID.randomUUID().toString()
        override suspend fun ensurePrivatePhotoFolder(id: String) { folder = id }
        override suspend fun verifyPrivatePhotoFolder(id: String) { check(id == folder) }
        override suspend fun verifyPrivatePhotoFile(id: String, folderId: String) { check(folder == folderId && id in files.keys) }
        override suspend fun list(folder: String): List<DriveEntry> = error("Not used for photo transfers")
        override suspend fun download(id: String): ByteArray? = files[id]
        override suspend fun upload(id: String, folder: String, name: String, bytes: ByteArray, session: String?, progress: suspend (String?, Long) -> Unit) {
            val sessionId = "fixture-session-$id"
            assertEquals(this.folder, folder)
            progress(sessionId, 0)
            if (!resume) {
                firstSession = sessionId
                throw IOException("Upload connection interrupted")
            }
            if (session == firstSession && sessionId == firstSession) reusedInterruptedSession = true
            files[id] = bytes
            uploadsByName.computeIfAbsent(name) { AtomicInteger() }.incrementAndGet()
            progress(sessionId, bytes.size.toLong())
        }
    }
}
