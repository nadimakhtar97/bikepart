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
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.DriveEntry
import com.nadim.bikepart.shop.DriveTransportFactory
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.ProductPhotoSyncRow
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

    @Test fun anInterruptedUploadResumesAfterReopeningAndBothPhonesKeepVerifiedPhotos() = runBlocking {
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
        val sourceApp = FirebaseApp.initializeApp(application, options, "photo-source-$fixture")
        val targetApp = FirebaseApp.initializeApp(application, options, "photo-target-$fixture")
        val sourceName = "photo-source-$fixture.db"
        val targetName = "photo-target-$fixture.db"
        try {
            withTimeout(60_000) {
                val email = "$fixture@example.test"
                val password = "emulator-photo-fixture"
                val sourceAuth = FirebaseAuth.getInstance(sourceApp).apply { useEmulator(host, requireNotNull(authPort)) }
                val targetAuth = FirebaseAuth.getInstance(targetApp).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(sourceAuth.createUserWithEmailAndPassword(email, password).awaitResult().user).uid
                assertEquals(uid, targetAuth.signInWithEmailAndPassword(email, password).awaitResult().user?.uid)
                val sourceStore = FirebaseFirestore.getInstance(sourceApp).apply { useEmulator(host, requireNotNull(firestorePort)) }
                val targetStore = FirebaseFirestore.getInstance(targetApp).apply { useEmulator(host, requireNotNull(firestorePort)) }
                val remote = sourceStore.collection("shops").document(fixture)
                seedAdmin("http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents/${remote.path}/members/$uid")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())
                val drive = LoopbackDrive()
                val sender = PrivateProductPhotoSync(remote, sourceAuth, { _, _ -> drive }, 200)
                val receiver = PrivateProductPhotoSync(targetStore.collection("shops").document(fixture), targetAuth,
                    { _, _ -> drive.receiver }, 200)
                val first = png(Color.RED)
                val replacement = png(Color.BLUE)
                val catalog = Shop.open(application, sourceName).use { shop ->
                    val category = shop.snapshot().categories.first().id
                    shop.createProduct("Photo fixture brake pad", category, "", "2", "80", photo = upload(first), photoActorUid = uid)
                    ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1)
                }
                val productId = catalog.products.single().id
                val document = remote.collection("photoSync").document(catalog.datasetId).collection("products").document(productId)
                Shop.open(application, targetName).use { target -> assertTrue(target.applyConfirmedCatalog(catalog, true) { true }) }
                sender.connect(catalog.datasetId, admin, drive) { true }
                Shop.open(application, sourceName).use { source ->
                    val status = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    val sending = launch { sender.run(source, admin, { true }) { status.value = it } }
                    try {
                        status.first { it == ProductPhotoSyncStatus.Retry }
                        assertFalse(document.get(Source.SERVER).awaitResult().exists())
                    } finally { sending.cancelAndJoin() }
                }
                drive.resume = true
                Shop.open(application, sourceName).use { source ->
                    Shop.open(application, targetName).use { target ->
                        val status = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                        val sending = launch { sender.run(source, admin, { true }) }
                        val receiving = launch { receiver.run(target, admin, { true }) { status.value = it } }
                        try {
                            val initial = target.snapshots.first { it.products.single().photo != null }.products.single()
                            assertArrayEquals(first, target.readPhoto(requireNotNull(initial.photo)))
                            assertTrue(drive.reusedInterruptedSession)
                            drive.download = Download.Missing
                            source.editProduct(initial.id, initial.title, initial.categoryId, "", photo = upload(replacement), photoActorUid = uid)
                            status.first { it == ProductPhotoSyncStatus.Retry }
                            assertArrayEquals(first, target.readPhoto(requireNotNull(target.snapshot().products.single().photo)))
                            for (failure in listOf(Download.Corrupt, Download.Inaccessible)) {
                                drive.download = failure
                                drive.checked.first { it == failure }
                                assertEquals(initial.photo, target.snapshot().products.single().photo)
                            }
                            drive.download = Download.Normal
                            val changed = target.snapshots.first { it.products.single().photo != initial.photo }.products.single()
                            assertArrayEquals(replacement, target.readPhoto(requireNotNull(changed.photo)))
                        } finally {
                            sending.cancelAndJoin()
                            receiving.cancelAndJoin()
                        }
                    }
                }
                verifyNormalDetails(application, targetName, receiver, admin, "Photo fixture brake pad")
            }
        } finally {
            sourceApp.delete()
            targetApp.delete()
            application.deleteDatabase(sourceName)
            application.deleteDatabase(targetName)
        }
    }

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
                shopSession.photoReceiver = PrivateProductPhotoSync(remote, auth, { _, _ -> drive }, 200)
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
                val restarted = PrivateProductPhotoSync(remote, auth, { _, _ -> restartedDrive }, 200)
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
                val catalog = Shop.open(application, ownerName).use { shop ->
                    val category = shop.snapshot().categories.first().id
                    shop.createProduct("Photo fixture brake pad", category, "", "2", "80",
                        photo = upload(png(Color.RED)), photoActorUid = uidA)
                    val confirmed = ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1)
                    PrivateProductPhotoSync(ownerRemote, ownerAuth, { _, _ -> ownerDrive }, 200)
                        .connect(confirmed.datasetId, owner, ownerDrive) { true }
                    confirmed
                }
                val settings = ownerRemote.collection("photoSync").document(catalog.datasetId).get(Source.SERVER).awaitResult()
                assertTrue("Owner must create the private settings document", settings.exists())
                assertEquals(uidA, settings.getString("ownerUid"))
                val folderId = requireNotNull(settings.getString("folderId"))

                val otherDrive = ForbiddenDrive()
                Shop.open(application, otherName).use { shopB ->
                    assertTrue(shopB.applyConfirmedCatalog(catalog, true) { true })
                    assertEquals("The second phone must share the dataset identity", catalog.datasetId, shopB.snapshot().datasetId)
                    val status = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    running = launch {
                        runCatching {
                            PrivateProductPhotoSync(otherRemote, otherAuth, { _, _ -> otherDrive }, 200)
                                .run(shopB, other, { true }) { status.value = it }
                        }
                    }
                    try {
                        withTimeout(20_000) { status.first { it == ProductPhotoSyncStatus.AccountMismatch } }
                    } finally {
                        running?.cancelAndJoin()
                        running = null
                    }

                    val unchanged = ownerRemote.collection("photoSync").document(catalog.datasetId).get(Source.SERVER).awaitResult()
                    assertTrue("The private settings document must be preserved", unchanged.exists())
                    assertEquals(uidA, unchanged.getString("ownerUid"))
                    assertEquals(folderId, unchanged.getString("folderId"))
                    assertEquals(setOf("ownerUid", "folderId"), unchanged.data?.keys)
                    assertEquals("No Drive folder or file operation may be attempted", emptyList<String>(), otherDrive.calls.toList())
                    assertTrue("No foreign photo manifest may be applied", shopB.photoSyncRows(catalog.datasetId).isEmpty())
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

    @Test fun newerPhotoManifestWinsWithoutDuplicateBlobUpload() = runBlocking {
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
        val sourceApp = FirebaseApp.initializeApp(application, options, "photo-order-source-$fixture")
        val targetApp = FirebaseApp.initializeApp(application, options, "photo-order-target-$fixture")
        val sourceName = "photo-order-source-$fixture.db"
        val targetName = "photo-order-target-$fixture.db"
        try {
            withTimeout(60_000) {
                val email = "$fixture@example.test"
                val password = "emulator-photo-fixture"
                val sourceAuth = FirebaseAuth.getInstance(sourceApp).apply { useEmulator(host, requireNotNull(authPort)) }
                val targetAuth = FirebaseAuth.getInstance(targetApp).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(sourceAuth.createUserWithEmailAndPassword(email, password).awaitResult().user).uid
                assertEquals(uid, targetAuth.signInWithEmailAndPassword(email, password).awaitResult().user?.uid)
                val sourceStore = FirebaseFirestore.getInstance(sourceApp).apply { useEmulator(host, requireNotNull(firestorePort)) }
                val targetStore = FirebaseFirestore.getInstance(targetApp).apply { useEmulator(host, requireNotNull(firestorePort)) }
                val remote = sourceStore.collection("shops").document(fixture)
                seedAdmin("http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents/${remote.path}/members/$uid")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())
                val drive = LoopbackDrive().apply { resume = true }
                val sender = PrivateProductPhotoSync(remote, sourceAuth, { _, _ -> drive }, 200)
                val receiver = PrivateProductPhotoSync(targetStore.collection("shops").document(fixture), targetAuth,
                    { _, _ -> drive.receiver }, 200)
                val first = png(Color.RED)
                val second = png(Color.BLUE)
                val localEdit = png(Color.GREEN)
                val catalog = Shop.open(application, sourceName).use { shop ->
                    val category = shop.snapshot().categories.first().id
                    shop.createFromCatalog(CatalogDraft("Photo fixture ordered list", category, ""), "2", "80",
                        photo = upload(first), additionalPhotos = listOf(upload(second)), photoActorUid = uid)
                    ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1)
                }
                val productId = catalog.products.single().id
                Shop.open(application, targetName).use { target -> assertTrue(target.applyConfirmedCatalog(catalog, true) { true }) }
                val document = remote.collection("photoSync").document(catalog.datasetId)
                    .collection("products").document(productId)
                sender.connect(catalog.datasetId, admin, drive) { true }
                val source = Shop.open(application, sourceName)
                val target = Shop.open(application, targetName)
                var sending: kotlinx.coroutines.Job? = null
                var receiving: kotlinx.coroutines.Job? = null
                try {
                    val expected = photosOf(source, productId)
                    assertEquals("Fixture must hold an ordered pair", 2, expected.size)
                    val firstReference = expected[0]
                    val secondReference = expected[1]
                    sending = launch { sender.run(source, admin, { true }) }
                    val receiveStatus = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    receiving = launch { receiver.run(target, admin, { true }) { receiveStatus.value = it } }
                    awaitProduct(target, productId) { it.size == 2 }
                    assertEquals(expected, photosOf(target, productId))

                    val firstManifest = document.get(Source.SERVER).awaitResult()
                    assertEquals(1L, firstManifest.getLong("version"))
                    val firstWire = wirePhotos(firstManifest)
                    assertEquals(listOf(firstReference, secondReference), firstWire.map { it.reference })
                    assertEquals(1, drive.uploadTransfers(firstReference.sha256))
                    assertEquals(1, drive.uploadTransfers(secondReference.sha256))
                    assertEquals(2, drive.uploadTransferTotal)
                    assertEquals(1, drive.receivedBytes(firstWire[0].fileId))
                    assertEquals(1, drive.receivedBytes(firstWire[1].fileId))
                    assertEquals(2, drive.receivedByteTotal)

                    awaitRow(source, catalog.datasetId, productId) { it.version == 1L && it.pendingId == null }
                    val settled = source.photoSyncRows(catalog.datasetId).getValue(productId)
                    assertTrue("A successful publish must retain upload checkpoints", settled.uploads != "{}")
                    val sourceProduct = source.snapshot().products.single { it.id == productId }
                    source.editProduct(productId, sourceProduct.title, sourceProduct.categoryId, "",
                        photo = upload(first), photoActorUid = uid)
                    awaitRow(target, catalog.datasetId, productId) { it.version == 2L && it.pendingId == null }
                    assertEquals("A duplicate save must reuse the stored file identities",
                        firstWire.map { it.fileId }, wirePhotos(document.get(Source.SERVER).awaitResult()).map { it.fileId })
                    assertEquals("A duplicate save must not re-upload identical A bytes", 1,
                        drive.uploadTransfers(firstReference.sha256))
                    assertEquals("A duplicate save must not re-upload identical B bytes", 1,
                        drive.uploadTransfers(secondReference.sha256))
                    assertEquals("A duplicate save must transfer each distinct blob once", 2, drive.uploadTransferTotal)
                    assertEquals("A duplicate save must not download existing blobs", 2, drive.receivedByteTotal)
                    assertEquals(expected, photosOf(target, productId))
                    assertArrayEquals(first, target.readPhoto(photosOf(target, productId)[0]))
                    assertArrayEquals(second, target.readPhoto(photosOf(target, productId)[1]))

                    receiving.cancelAndJoin()
                    receiving = null
                    val replay = PrivateProductPhotoSync(targetStore.collection("shops").document(fixture), targetAuth,
                        { _, _ -> drive.receiver }, 200)
                    val replayStatus = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    receiving = launch { replay.run(target, admin, { true }) { replayStatus.value = it } }
                    withTimeout(20_000) { replayStatus.first { it == ProductPhotoSyncStatus.Ready } }
                    assertEquals("Replaying the winning manifest must not upload bytes", 2, drive.uploadTransferTotal)
                    assertEquals("Replaying the winning manifest must not download bytes", 2, drive.receivedByteTotal)
                    assertEquals(expected, photosOf(target, productId))
                    receiving.cancelAndJoin()
                    receiving = null

                    val winning = document.get(Source.SERVER).awaitResult()
                    assertEquals(2L, winning.getLong("version"))
                    val winningWire = wirePhotos(winning)
                    writePhotoManifest(emulatorDocumentUrl(host, requireNotNull(firestorePort), project, document), UUID.randomUUID().toString(),
                        1L, winningWire.reversed())
                    val stale = PrivateProductPhotoSync(targetStore.collection("shops").document(fixture), targetAuth,
                        { _, _ -> drive.receiver }, 200)
                    val staleStatus = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    receiving = launch { stale.run(target, admin, { true }) { staleStatus.value = it } }
                    withTimeout(20_000) { staleStatus.first { it == ProductPhotoSyncStatus.Ready } }
                    assertEquals("A superseded manifest must not reorder photos", expected, photosOf(target, productId))
                    assertEquals("A superseded manifest must not upload bytes", 2, drive.uploadTransferTotal)
                    assertEquals("A superseded manifest must not download bytes", 2, drive.receivedByteTotal)
                    assertArrayEquals(first, target.readPhoto(photosOf(target, productId)[0]))
                    assertArrayEquals(second, target.readPhoto(photosOf(target, productId)[1]))
                    receiving.cancelAndJoin()
                    receiving = null

                    val beforePending = target.snapshot().products.single { it.id == productId }
                    target.editProduct(productId, beforePending.title, beforePending.categoryId, "",
                        photo = upload(localEdit), photoActorUid = uid)
                    val localReference = requireNotNull(target.snapshot().products.single { it.id == productId }.photo)
                    assertEquals(listOf(localReference, secondReference), photosOf(target, productId))
                    assertTrue("Local edit must remain pending",
                        target.photoSyncRows(catalog.datasetId).getValue(productId).pendingId != null)
                    writePhotoManifest(emulatorDocumentUrl(host, requireNotNull(firestorePort), project, document), UUID.randomUUID().toString(),
                        3L, winningWire.reversed())
                    val guarded = PrivateProductPhotoSync(targetStore.collection("shops").document(fixture), targetAuth,
                        { _, _ -> drive.receiver }, 200)
                    val guardedStatus = MutableStateFlow(ProductPhotoSyncStatus.Connect)
                    receiving = launch { guarded.run(target, admin, { true }) { guardedStatus.value = it } }
                    withTimeout(20_000) {
                        guardedStatus.first { it == ProductPhotoSyncStatus.Ready || it == ProductPhotoSyncStatus.Conflict }
                    }
                    assertEquals("A pending local edit must not be overwritten by an inbound manifest",
                        listOf(localReference, secondReference), photosOf(target, productId))
                    assertArrayEquals(localEdit, target.readPhoto(localReference))
                    assertArrayEquals(second, target.readPhoto(secondReference))
                } finally {
                    receiving?.cancelAndJoin()
                    sending?.cancelAndJoin()
                    source.close()
                    target.close()
                }
            }
        } finally {
            sourceApp.delete()
            targetApp.delete()
            application.deleteDatabase(sourceName)
            application.deleteDatabase(targetName)
        }
    }

    @Test fun missingOrCorruptBlobKeepsPreviousImageAndRetries() = runBlocking {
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
        val photoA = png(Color.RED)
        val photoB = png(Color.BLUE)
        val localName = "photo-blob-local-$fixture.db"
        val unrelatedBytes = "unrelated photo bytes $fixture".toByteArray()
        val unrelatedReference = PhotoReference(
            MessageDigest.getInstance("SHA-256").digest(unrelatedBytes).joinToString("") { "%02x".format(it) },
            unrelatedBytes.size.toLong(),
        )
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

        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val sourceApp = FirebaseApp.initializeApp(application, options, "photo-blob-source-$fixture")
        val targetApp = FirebaseApp.initializeApp(application, options, "photo-blob-target-$fixture")
        val sourceName = "photo-blob-source-$fixture.db"
        val targetName = "photo-blob-target-$fixture.db"
        try {
            withTimeout(90_000) {
                val email = "$fixture@example.test"
                val password = "emulator-photo-fixture"
                val sourceAuth = FirebaseAuth.getInstance(sourceApp).apply { useEmulator(host, authPort) }
                val targetAuth = FirebaseAuth.getInstance(targetApp).apply { useEmulator(host, authPort) }
                val uid = requireNotNull(sourceAuth.createUserWithEmailAndPassword(email, password).awaitResult().user).uid
                assertEquals(uid, targetAuth.signInWithEmailAndPassword(email, password).awaitResult().user?.uid)
                val sourceStore = FirebaseFirestore.getInstance(sourceApp).apply { useEmulator(host, firestorePort) }
                val targetStore = FirebaseFirestore.getInstance(targetApp).apply { useEmulator(host, firestorePort) }
                val remote = sourceStore.collection("shops").document(fixture)
                seedAdmin("http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents/${remote.path}/members/$uid")
                val admin = ShopMembership(uid, ShopRole.Admin, emptySet())
                val drive = LoopbackDrive().apply { resume = true }
                val sender = PrivateProductPhotoSync(remote, sourceAuth, { _, _ -> drive }, 200)
                val receiver = PrivateProductPhotoSync(targetStore.collection("shops").document(fixture), targetAuth,
                    { _, _ -> drive.receiver }, 200)
                val catalog = Shop.open(application, sourceName).use { shop ->
                    val category = shop.snapshot().categories.first().id
                    shop.createProduct("Blob guard sync fixture", category, "", "1", "10",
                        photo = upload(photoA), photoActorUid = uid)
                    ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1)
                }
                val productId = catalog.products.single().id
                val document = remote.collection("photoSync").document(catalog.datasetId)
                    .collection("products").document(productId)
                Shop.open(application, targetName).use { target -> assertTrue(target.applyConfirmedCatalog(catalog, true) { true }) }
                sender.connect(catalog.datasetId, admin, drive) { true }
                val source = Shop.open(application, sourceName)
                val target = Shop.open(application, targetName)
                var sending: kotlinx.coroutines.Job? = null
                var receiving: kotlinx.coroutines.Job? = null
                try {
                    val emissions = CopyOnWriteArrayList<ProductPhotoSyncStatus>()
                    sending = launch { sender.run(source, admin, { true }) }
                    receiving = launch { receiver.run(target, admin, { true }) { emissions += it } }
                    awaitRow(target, catalog.datasetId, productId) { it.version == 1L && it.pendingId == null }
                    val referenceA = photosOf(target, productId).single()
                    assertArrayEquals(photoA, target.readPhoto(referenceA))

                    val sourceProduct = source.snapshot().products.single { it.id == productId }
                    val retriesBeforeMissing = emissions.count { it == ProductPhotoSyncStatus.Retry }
                    drive.download = Download.Missing
                    source.editProduct(productId, sourceProduct.title, sourceProduct.categoryId, sourceProduct.description,
                        photo = upload(photoB), photoActorUid = uid)
                    val referenceB = photosOf(source, productId).single()
                    withTimeout(20_000) {
                        while (emissions.count { it == ProductPhotoSyncStatus.Retry } <= retriesBeforeMissing) delay(50)
                    }
                    assertEquals("A missing blob must keep the previous photo", listOf(referenceA), photosOf(target, productId))
                    assertArrayEquals(photoA, target.readPhoto(referenceA))
                    assertEquals("A missing blob must not advance the photo manifest version",
                        1L, target.photoSyncRows(catalog.datasetId).getValue(productId).version)

                    val newTitle = "Blob guard title $fixture"
                    val newDescription = "Text-only update $fixture"
                    val textSource = source.snapshot().products.single { it.id == productId }
                    source.editProduct(productId, newTitle, textSource.categoryId, newDescription)
                    val textCatalog = ConfirmedCatalog.fromSnapshot(source.snapshot(), 2)
                    assertTrue(target.applyConfirmedCatalog(textCatalog, true) { true })
                    val targetText = target.snapshot().products.single { it.id == productId }
                    assertEquals(newTitle, targetText.title)
                    assertEquals(newDescription, targetText.description)
                    assertEquals("Text sync must keep the previous photo", listOf(referenceA), photosOf(target, productId))
                    assertArrayEquals(photoA, target.readPhoto(referenceA))
                    assertEquals("Text sync must not advance the photo manifest version",
                        1L, target.photoSyncRows(catalog.datasetId).getValue(productId).version)

                    val retriesBeforeCorrupt = emissions.count { it == ProductPhotoSyncStatus.Retry }
                    drive.download = Download.Corrupt
                    withTimeout(20_000) {
                        while (emissions.count { it == ProductPhotoSyncStatus.Retry } <= retriesBeforeCorrupt) delay(50)
                    }
                    assertEquals("A corrupt blob must keep the previous photo", listOf(referenceA), photosOf(target, productId))
                    assertArrayEquals(photoA, target.readPhoto(referenceA))
                    assertEquals("A corrupt blob must not advance the photo manifest version",
                        1L, target.photoSyncRows(catalog.datasetId).getValue(productId).version)

                    drive.download = Download.Normal
                    awaitProduct(target, productId) { it == listOf(referenceB) }
                    assertEquals("The verified blob must apply in order", listOf(referenceB), photosOf(target, productId))
                    assertArrayEquals(photoB, target.readPhoto(referenceB))
                    awaitRow(target, catalog.datasetId, productId) { it.version == 2L && it.pendingId == null }
                } finally {
                    receiving?.cancelAndJoin()
                    sending?.cancelAndJoin()
                    source.close()
                    target.close()
                }
            }
        } finally {
            sourceApp.delete()
            targetApp.delete()
            application.deleteDatabase(sourceName)
            application.deleteDatabase(targetName)
            application.deleteDatabase(localName)
        }
    }
    private fun verifyNormalDetails(application: Context, name: String, receiver: PrivateProductPhotoSync,
        admin: ShopMembership, title: String,
    ) {
        shopSession.databaseName = name
        shopSession.photoReceiver = receiver
        shopSession.setTestAccess(ShopAccess(admin.uid, admin, ShopAccess.Status.Verified))
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Stock").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Stock").performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(title).performScrollTo().performClick()
                val photo = application.getString(R.string.product_photo)
                compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(photo).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription(photo).assertIsDisplayed()
                val staff = ShopMembership("photo-staff", ShopRole.Staff, emptySet())
                compose.runOnIdle { shopSession.setTestAccess(ShopAccess(staff.uid, staff, ShopAccess.Status.Verified)) }
                compose.onAllNodesWithContentDescription(photo).assertCountEquals(0)
            }
        } finally {
            shopSession.setTestAccess()
            shopSession.photoReceiver = null
            shopSession.databaseName = "shop.db"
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
                    val receiver = PrivateProductPhotoSync(remote, auth, { _, _ -> drive }, 200,
                        liveMarker = { requested -> LiveMarkerReader(remote, auth).read(requested) })

                    receiver.drainPending(shop, admin, { true })

                    val legacy = remote.collection("photoSync").document(datasetId)
                        .collection("products").document(productId).get(Source.SERVER).awaitResult()
                    assertFalse("Blocked legacy photo writer must not publish a legacy manifest", legacy.exists())
                    val receipt = remote.collection("photoSync").document(datasetId)
                        .collection("receipts").document(operationId).get(Source.SERVER).awaitResult()
                    assertFalse("Blocked legacy photo writer must not create a receipt", receipt.exists())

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

    private suspend fun awaitProduct(shop: Shop, productId: String, condition: (List<PhotoReference>) -> Boolean) {
        withTimeout(30_000) {
            while (!condition(photosOf(shop, productId))) delay(50)
        }
    }

    private suspend fun awaitRow(shop: Shop, datasetId: String, productId: String,
        condition: (ProductPhotoSyncRow) -> Boolean,
    ) {
        withTimeout(30_000) {
            while (true) {
                val row = shop.photoSyncRows(datasetId)[productId]
                if (row != null && condition(row)) return@withTimeout
                delay(50)
            }
        }
    }

    private data class WirePhoto(val fileId: String, val reference: PhotoReference)

    @Suppress("UNCHECKED_CAST")
    private fun wirePhotos(snapshot: DocumentSnapshot): List<WirePhoto> =
        (snapshot.get("photos") as List<Map<String, Any>>).map { fields ->
            WirePhoto(fields["fileId"] as String,
                PhotoReference(fields["sha256"] as String, fields["sizeBytes"] as Long))
        }

    private fun emulatorDocumentUrl(host: String, port: Int, project: String, document: DocumentReference) =
        "http://$host:$port/v1/projects/$project/databases/(default)/documents/${document.path}"

    private fun writePhotoManifest(url: String, operationId: String, version: Long, photos: List<WirePhoto>) {
        val values = photos.joinToString(",") { photo ->
            """{"mapValue":{"fields":{"fileId":{"stringValue":"${photo.fileId}"},""" +
                """"sha256":{"stringValue":"${photo.reference.sha256}"},""" +
                """"sizeBytes":{"integerValue":"${photo.reference.sizeBytes}"}}}}"""
        }
        val body = """{"fields":{"operationId":{"stringValue":"$operationId"},""" +
            """"version":{"integerValue":"$version"},""" +
            """"photos":{"arrayValue":{"values":[$values]}}}}"""
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
            assertEquals(200, connection.responseCode)
        } finally { connection.disconnect() }
    }

    private enum class Download { Normal, Missing, Corrupt, Inaccessible }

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
        @Volatile var download = Download.Normal
        val checked = MutableStateFlow(Download.Normal)
        private val uploadsByName = ConcurrentHashMap<String, AtomicInteger>()
        private val receivedByFile = ConcurrentHashMap<String, AtomicInteger>()

        fun uploadTransfers(sha256: String) = uploadsByName[sha256]?.get() ?: 0
        val uploadTransferTotal: Int get() = uploadsByName.values.sumOf { it.get() }
        fun receivedBytes(fileId: String) = receivedByFile[fileId]?.get() ?: 0
        val receivedByteTotal: Int get() = receivedByFile.values.sumOf { it.get() }

        val receiver = object : PrivatePhotoDrive by this {
            override suspend fun downloadPhoto(id: String): ByteArray? {
                val mode = download
                checked.value = mode
                val bytes = when (mode) {
                    Download.Normal -> files[id]
                    Download.Missing -> null
                    Download.Corrupt -> files[id]?.let { ByteArray(it.size) }
                    Download.Inaccessible -> throw IOException("Drive permission denied")
                }
                if (bytes != null) receivedByFile.computeIfAbsent(id) { AtomicInteger() }.incrementAndGet()
                return bytes
            }
        }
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
