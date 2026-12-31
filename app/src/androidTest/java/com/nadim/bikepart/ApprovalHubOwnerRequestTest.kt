package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.notifications.*
import com.nadim.bikepart.sync.*
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual Owner-sign-in, device enrollment, no-copy submission, Admin
 * disposition and separately verified Owner activation over localhost. */
@HiltAndroidTest
class ApprovalHubOwnerRequestTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    override val fixtureDatabase = "approval-owner-route-${UUID.randomUUID()}.db"
    override fun fixtureMembership(uid: String) = ShopMembership(uid, ShopRole.Owner, emptySet())

    @Test fun ownerRequestsFromSyncStatusAndActivatesOnlyAfterAdminDecision() {
        grantNotificationPermission()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val project = "demo-bikepart-ci"
        val shopId = "bikepart-shop"
        val auth = FirebaseAuth.getInstance()
        val ownerUid = requireNotNull(auth.currentUser?.uid)
        val adminApp = FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
            .setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build(), "approval-admin-${UUID.randomUUID()}")
        val adminAuth = FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1", 9099) }
        val alias = "approval-owner-route-${UUID.randomUUID()}"
        val signer = PrimaryCheckoutDeviceKeyStore(alias).createForEnrollment()
        val notificationSigner = PrimaryCheckoutDeviceKeyStore(APPROVAL_NOTIFICATION_KEY_ALIAS).createForEnrollment()
        val notificationStore = ApprovalNotificationRegistrationStore.forPhone(context)
        try {
            lateinit var admin: ApprovalHubClient
            runBlocking {
                val adminUid = requireNotNull(adminAuth.signInAnonymously().awaitResult().user).uid
                val dataset = Shop.open(context, shopSession.databaseName).use { it.datasetId() }
                val scope = PrimaryCheckoutScope(project, shopId, dataset, UUID.randomUUID().toString(), 0)
                val root = "http://127.0.0.1:8080/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                for ((uid, role) in listOf(ownerUid to "owner", adminUid to "admin")) {
                    PhoneSetupFixture.seed("$root/members/$uid", JSONObject().put("active", true)
                        .put("role", role).put("permissions", JSONArray()).put("displayName", if (role == "owner") "Ravi" else "Admin"))
                }
                val marker = JSONObject().put("schemaVersion", 2).put("minimumClientProtocol", 2).put("state", "active")
                    .put("datasetId", dataset).put("epoch", scope.liveEpoch)
                PhoneSetupFixture.seed("$root/sync/live", marker)
                PhoneSetupFixture.seed(fixtureMarkerPath, marker)
                admin = ApprovalHubClient(scope, adminUid,
                    PrimaryCheckoutHttpTransport(adminAuth, adminUid, project, 5001, SignedCallableFamily.ApprovalHub))
                shopSession.primaryCheckoutEnabled = true
                shopSession.approvalHubEnabled = true
                shopSession.validated.value = true
                shopSession.liveMarkerOverride = LiveMarker(scope.liveEpoch, 0)
                shopSession.primaryDeviceOverride = signer
                shopSession.primaryConnectionFactory = { id, live, member, current ->
                    if (!current()) null else {
                        val currentScope = scope.copy(datasetId = id, liveEpoch = live.epoch, checkoutFence = live.checkoutRevision)
                        val transport = PrimaryCheckoutHttpTransport(auth, member.uid, project, 5001)
                        PrimaryCheckoutConnection(PrimaryCheckoutClient(currentScope, member.uid, transport),
                            SecondaryCheckoutClient(currentScope, member.uid, transport), signer,
                            SecondaryStockRequestClient(currentScope, member.uid, transport))
                    }
                }
                shopSession.approvalHubFactory = { id, live, member, current ->
                    if (!current()) null else ApprovalHubClient(scope.copy(datasetId = id, liveEpoch = live.epoch,
                        checkoutFence = live.checkoutRevision), member.uid,
                        PrimaryCheckoutHttpTransport(auth, member.uid, project, 5001, SignedCallableFamily.ApprovalHub))
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.waitUntil(30_000) { compose.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("More").performClick()
                compose.onNodeWithText("Sync status").performScrollTo().performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Register this phone").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Register this phone").performScrollTo().performClick()
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithText("Request primary access").fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodes(hasText("Request primary access") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(signer.publicIdentity.installationId).assertDoesNotExist()
                compose.onNodeWithText("Request primary access").performScrollTo().performClick()
                compose.onNodeWithText("Reason (optional)").performTextInput("Set up counter")
                compose.onNodeWithText("Send request").performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("My request").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Pending").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Activate this phone").assertDoesNotExist()
                val request = runBlocking { admin.list("review", null, 25).items.single { it.requesterUid == ownerUid } }
                assertEquals("Set up counter", request.request.reason)
                assertEquals(signer.publicIdentity.installationId, request.request.installationId)
                runBlocking { assertFalse(repository.currentShop().hasLocalPrimaryAuthority()) }
                val registered = runBlocking {
                    val token = "synthetic-route-token-${UUID.randomUUID()}"
                    val client = ApprovalNotificationBindingClient(request.request.scope, ownerUid,
                        PrimaryCheckoutHttpTransport(auth, ownerUid, project, 5001, SignedCallableFamily.ApprovalHub))
                    ApprovalNotificationRegistration(notificationStore).ensure(ownerUid, request.request.scope,
                        notificationSigner.publicIdentity.installationId, token, { auth.currentUser?.uid == ownerUid }) {
                        client.bind(token, notificationSigner)
                    }
                } ?: error("Local notification binding failed")
                // Leave the detail first. A synthetic notification intent must
                // return to the verified result via MainActivity's actual entry.
                compose.onNodeWithContentDescription("Back").performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("My request").fetchSemanticsNodes().isEmpty() }
                val approved = runBlocking { admin.review(request.request.requestId, request.revision, "APPROVED", "") }
                assertEquals("APPROVED", approved.status)
                val hint = ApprovalNotificationHint(request.request.requestId, approved.revision, registered.bindingId)
                // Invoke the actual new-intent entry on the ActivityScenario's instance.
                // Starting a second task instance made the instrumentation close wait
                // on the original PAUSED activity, after all business assertions passed.
                scenario.onActivity { androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, ApprovalNotificationTap.intent(it, hint)) }
                compose.waitUntil(30_000) { compose.onAllNodesWithText("My request").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(30_000) {
                    compose.onAllNodes(hasText("Activate this phone") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                scenario.onActivity { assertNull(ApprovalNotificationTap.parse(it.intent)) }
                runBlocking { assertFalse(repository.currentShop().hasLocalPrimaryAuthority()) }
                compose.onNodeWithText("Activate this phone").performScrollTo().performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Primary phone ready").fetchSemanticsNodes().isNotEmpty() }
                runBlocking { assertTrue(repository.currentShop().hasLocalPrimaryAuthority()) }
            }
        } finally {
            notificationStore.clear()
            adminAuth.signOut(); adminApp.delete()
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias); deleteEntry(APPROVAL_NOTIFICATION_KEY_ALIAS) }
        }
    }
}
