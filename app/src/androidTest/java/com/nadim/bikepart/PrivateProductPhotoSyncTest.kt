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
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.DriveEntry
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.PrivatePhotoDrive
import com.nadim.bikepart.sync.PrivateProductPhotoSync
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class PrivateProductPhotoSyncTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()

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

    private enum class Download { Normal, Missing, Corrupt, Inaccessible }

    private class LoopbackDrive : PrivatePhotoDrive {
        private var folder: String? = null
        private val files = ConcurrentHashMap<String, ByteArray>()
        private var firstSession: String? = null
        @Volatile var resume = false
        @Volatile var reusedInterruptedSession = false
        @Volatile var download = Download.Normal
        val checked = MutableStateFlow(Download.Normal)

        val receiver = object : PrivatePhotoDrive by this {
            override suspend fun downloadPhoto(id: String): ByteArray? {
                val mode = download
                checked.value = mode
                return when (mode) {
                    Download.Normal -> files[id]
                    Download.Missing -> null
                    Download.Corrupt -> files[id]?.let { ByteArray(it.size) }
                    Download.Inaccessible -> throw IOException("Drive permission denied")
                }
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
            progress(sessionId, bytes.size.toLong())
        }
    }
}
