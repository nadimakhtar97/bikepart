package com.nadim.bikepart

import android.os.SystemClock
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.nadim.bikepart.printing.LabelPrinter
import com.nadim.bikepart.printing.UsbLabelPrinter
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.DriveTransportFactory
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import com.nadim.bikepart.sync.PrivateProductPhotoSync
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.ui.account.PhotoAuthorizationRequestResult
import com.nadim.bikepart.ui.account.PhotoAuthorizationRequester
import com.nadim.bikepart.ui.account.VerifiedAdminPhotoAuthorization
import com.nadim.bikepart.ui.account.ExplicitSetupPhotoAuthorization
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class AutomaticPhotoSyncTest : HiltShopTest() {
    @get:Rule val compose = createComposeRule()

    @Inject internal lateinit var automaticBackup: AutomaticBackup
    @Inject internal lateinit var driveTransports: DriveTransportFactory
    @Inject internal lateinit var syncCoordinator: ShopSyncCoordinator
    @Inject internal lateinit var offlineDevice: Provider<OfflineCheckoutDevice>
    @Inject internal lateinit var firebaseAuth: FirebaseAuth
    @Inject internal lateinit var sharedShop: SharedShop
    @Inject internal lateinit var printerFactory: UsbLabelPrinter.Factory
    @Inject internal lateinit var labelPrinter: Provider<LabelPrinter>

    @Test fun verifiedAdminAccountSetupRequestsPhotoConsentOnce() {
        val requests = AtomicInteger()
        val connections = mutableListOf<Triple<String, String, String>>()
        val requester = PhotoAuthorizationRequester {
            requests.incrementAndGet()
            PhotoAuthorizationRequestResult(accessToken = "synthetic-access-token")
        }
        val admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
        val verified = ShopAccess(admin.uid, admin, ShopAccess.Status.Verified)
        val unverified = verified.copy(status = ShopAccess.Status.Offline)
        val staff = ShopMembership("synthetic-admin", ShopRole.Staff, emptySet())
        var access by mutableStateOf(verified)

        compose.setContent {
            VerifiedAdminPhotoAuthorization(access, admin.uid, "admin@example.test", "dataset-1",
                "h1-generation", ProductPhotoSyncStatus.Connect, { Unit },
                { _, token -> connections += Triple(admin.uid, "dataset-1", token) }, requester)
        }
        compose.waitForIdle()
        assertEquals(1, requests.get())
        assertEquals(listOf(Triple(admin.uid, "dataset-1", "synthetic-access-token")), connections)

        compose.runOnUiThread { access = unverified }
        compose.waitForIdle()
        assertEquals(1, requests.get())

        compose.runOnUiThread { access = verified.copy(membership = staff) }
        compose.waitForIdle()
        assertEquals(1, requests.get())
        assertEquals(1, connections.size)
    }

    @Test fun setupConsentRequiresExplicitTapAndCancellationDoesNotPromptAgain() {
        val prompts = AtomicInteger()
        val connections = AtomicInteger()
        val requester = PhotoAuthorizationRequester { prompts.incrementAndGet(); null }
        val admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
        val verified = ShopAccess(admin.uid, admin, ShopAccess.Status.Verified)
        var access by mutableStateOf(verified)
        compose.setContent {
            ExplicitSetupPhotoAuthorization(
                access, admin.uid, "admin@example.test", "dataset", "setup-generation",
                { Unit }, { _, _ -> connections.incrementAndGet() }, requester,
            )
        }
        compose.waitForIdle()
        assertEquals(0, prompts.get())
        compose.onNodeWithTag("setup-photo-authorize").performClick()
        compose.waitForIdle()
        assertEquals(1, prompts.get())
        assertEquals(0, connections.get())
        compose.onNodeWithTag("photo-access-retry").assertIsDisplayed()
        compose.runOnUiThread { access = verified.copy(membership = admin.copy(role = ShopRole.Staff)) }
        compose.waitForIdle()
        assertEquals(1, prompts.get())
        compose.runOnUiThread { access = verified }
        compose.onNodeWithTag("setup-photo-authorize").assertIsDisplayed()
        assertEquals(1, prompts.get())
        assertEquals(0, connections.get())
    }

    @Test fun alreadyConnectedPhotoSyncStartsSilentlyWithoutConsent() {
        val requests = AtomicInteger()
        val connections = mutableListOf<Triple<String, String, String>>()
        val requester = PhotoAuthorizationRequester {
            requests.incrementAndGet()
            PhotoAuthorizationRequestResult(accessToken = "synthetic-access-token")
        }
        val admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
        val access = ShopAccess(admin.uid, admin, ShopAccess.Status.Verified)

        compose.setContent {
            VerifiedAdminPhotoAuthorization(access, admin.uid, "admin@example.test", "dataset-1",
                "h1-ready", ProductPhotoSyncStatus.Ready, { Unit },
                { _, token -> connections += Triple(admin.uid, "dataset-1", token) }, requester)
        }
        compose.waitForIdle()

        assertEquals(0, requests.get())
        assertEquals(emptyList<Triple<String, String, String>>(), connections)
    }

    @Test fun consentCancelledKeepsProductAndPendingPhoto() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "automatic-photo-sync-${UUID.randomUUID()}.db"
        val shop = runBlocking { Shop.open(context, name) }
        val adminUid = "synthetic-admin"
        try {
            val categoryId = runBlocking { shop.snapshot() }.categories.first().id
            val productId = runBlocking {
                shop.createProduct(
                    "H2 cancelled photo fixture",
                    categoryId,
                    "",
                    "1",
                    "10",
                    photo = PhotoChange.Import { byteArrayOf(1, 2, 3, 4).inputStream() },
                    photoActorUid = adminUid,
                )
            }
            val datasetId = runBlocking { shop.snapshot() }.datasetId
            assertNotNull(runBlocking { shop.pendingProductPhotos(datasetId, productId, adminUid) })

            var authorized = false
            val requests = AtomicInteger()
            val connections = mutableListOf<Triple<String, String, String>>()
            val requester = PhotoAuthorizationRequester {
                requests.incrementAndGet()
                if (authorized) PhotoAuthorizationRequestResult("synthetic-access-token") else PhotoAuthorizationRequestResult(accessToken = null)
            }
            val admin = ShopMembership(adminUid, ShopRole.Admin, emptySet())
            val access = ShopAccess(admin.uid, admin, ShopAccess.Status.Verified)

            compose.setContent {
                VerifiedAdminPhotoAuthorization(access, adminUid, "admin@example.test", datasetId,
                    "h2-generation", ProductPhotoSyncStatus.Connect, { Unit },
                    { _, token -> connections += Triple(adminUid, datasetId, token) }, requester)
            }
            compose.waitForIdle()

            assertEquals(1, requests.get())
            assertEquals(emptyList<Triple<String, String, String>>(), connections)
            compose.onNodeWithTag("photo-access-needed").assertIsDisplayed()
            compose.onNodeWithTag("photo-access-retry").assertIsDisplayed().assertIsEnabled()

            compose.waitForIdle()
            assertEquals(1, requests.get())

            assertNotNull(runBlocking { shop.pendingProductPhotos(datasetId, productId, adminUid) })
            assertEquals("H2 cancelled photo fixture", runBlocking { shop.snapshot() }.products.single { it.id == productId }.title)
            runBlocking { shop.editProduct(productId, "Renamed after denial", categoryId, "") }
            assertEquals("Renamed after denial", runBlocking { shop.snapshot() }.products.single { it.id == productId }.title)

            authorized = true
            compose.onNodeWithTag("photo-access-retry").performClick()
            compose.waitForIdle()
            assertEquals(2, requests.get())
            assertEquals(listOf(Triple(adminUid, datasetId, "synthetic-access-token")), connections)
        } finally {
            shop.close()
            runCatching { context.deleteDatabase(name) }
        }
    }

    @Test fun accountSwitchRejectsLateAuthorizationResult() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "h3-${UUID.randomUUID()}.db"
        val adminUid = "h3-admin"
        val admin = ShopMembership(adminUid, ShopRole.Admin, emptySet())
        val initialAccess = ShopAccess(adminUid, admin, ShopAccess.Status.Verified)
        val epochAccess = initialAccess.copy(
            membership = admin.copy(permissions = setOf(ShopPermission.EditProducts)),
        )
        val seeded = runBlocking { Shop.open(context, name) }
        val datasetId = runBlocking { seeded.snapshot().datasetId }
        seeded.close()

        shopSession.databaseName = name
        shopSession.photoReceiver = PrivateProductPhotoSync(
            FirebaseFirestore.getInstance().collection("h3-photo-fixtures").document(name),
            firebaseAuth,
            driveFor = { _, _, _ -> null },
        )
        shopSession.setTestAccess(initialAccess)

        val model = ShopViewModel(
            context, repository, shopSession, automaticBackup, driveTransports, syncCoordinator,
            offlineDevice, firebaseAuth, sharedShop, printerFactory, labelPrinter,
        )
        try {
            val request = runBlocking {
                withTimeout(15_000) {
                    var captured: PhotoAuthorizationRequest? = null
                    while (captured == null) {
                        captured = model.photoAuthorizationRequest(adminUid, datasetId)
                        if (captured == null) delay(50)
                    }
                    captured
                }
            }

            val token = CompletableDeferred<PhotoAuthorizationRequestResult?>()
            val requested = CountDownLatch(1)
            val connectCalls = AtomicInteger()
            val requester = PhotoAuthorizationRequester {
                requested.countDown()
                token.await()
            }
            var access by mutableStateOf(initialAccess)
            compose.setContent {
                VerifiedAdminPhotoAuthorization(
                    access, adminUid, "admin@example.test", datasetId, "h3-fixed-request-generation",
                    ProductPhotoSyncStatus.Connect,
                    request = { model.photoAuthorizationRequest(adminUid, datasetId) },
                    connect = { captured, accessToken ->
                        connectCalls.incrementAndGet()
                        model.connectPrivateProductPhotos(captured, accessToken)
                    },
                    requester = requester,
                )
            }
            compose.waitForIdle()
            assertTrue("Authorization request did not start", requested.await(10, TimeUnit.SECONDS))
            assertNotNull("Request-time authorization snapshot was not captured", request)

            // Same account and dataset, but a new access epoch. The callback is now stale.
            compose.runOnUiThread { access = epochAccess }
            shopSession.setTestAccess(epochAccess)
            compose.waitForIdle()
            shopSession.setTestAccess(initialAccess)
            compose.runOnUiThread { access = initialAccess }
            compose.waitForIdle()

            token.complete(PhotoAuthorizationRequestResult(accessToken = "late-stale-token"))
            compose.waitForIdle()
            assertEquals("Late result never reached the production connect callback", 1, connectCalls.get())
            val deadline = SystemClock.uptimeMillis() + 3_000
            while (model.photoSyncStatus.value == ProductPhotoSyncStatus.Connect &&
                SystemClock.uptimeMillis() < deadline
            ) {
                SystemClock.sleep(50)
            }
            assertEquals(
                "A stale authorization result must not connect or upload for the new session",
                ProductPhotoSyncStatus.Connect,
                model.photoSyncStatus.value,
            )
        } finally {
            shopSession.photoReceiver = null
            shopSession.databaseName = "shop.db"
            shopSession.setTestAccess()
            runBlocking { repository.close() }
            runCatching { context.deleteDatabase(name) }
        }
    }
}
