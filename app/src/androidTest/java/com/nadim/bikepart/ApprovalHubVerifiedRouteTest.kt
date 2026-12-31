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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Real OAuth-emulator actors, signed request and Firestore decision; the
 * Hilt session changes only the shop fixture and guarded local connection. */
@HiltAndroidTest
class ApprovalHubVerifiedRouteTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun adminReviewsSignedRequestThroughInAppRoutes() {
        grantNotificationPermission()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val project = "demo-bikepart-ci"
        val shopId = "bikepart-shop"
        val auth = FirebaseAuth.getInstance()
        val adminUid = requireNotNull(auth.currentUser?.uid)
        val ownerApp = FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
            .setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build(), "approval-owner-${UUID.randomUUID()}")
        val ownerAuth = FirebaseAuth.getInstance(ownerApp).apply { useEmulator("127.0.0.1", 9099) }
        lateinit var scope: PrimaryCheckoutScope
        lateinit var ownerClient: ApprovalHubClient
        lateinit var signer: PrimaryCheckoutDeviceSigner
        val wakeFile = java.io.File(context.noBackupFilesDir, "synthetic-approval-wake-${UUID.randomUUID()}")
        val requestId = UUID.randomUUID().toString()
        val alias = "approval-ui-owner-${UUID.randomUUID()}"
        try {
            runBlocking {
                val ownerUid = requireNotNull(ownerAuth.signInAnonymously().awaitResult().user).uid
                val dataset = Shop.open(context, shopSession.databaseName).use { it.datasetId() }
                scope = PrimaryCheckoutScope(project, shopId, dataset, UUID.randomUUID().toString(), 0)
                val root = "http://127.0.0.1:8080/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                for ((uid, role) in listOf(adminUid to "admin", ownerUid to "owner")) {
                    PhoneSetupFixture.seed("$root/members/$uid", JSONObject().put("active", true)
                        .put("role", role).put("permissions", JSONArray()).put("displayName", if (role == "owner") "Ravi" else "Admin"))
                }
                PhoneSetupFixture.seed("$root/sync/live", JSONObject().put("schemaVersion", 2)
                    .put("minimumClientProtocol", 2).put("state", "active").put("datasetId", dataset).put("epoch", scope.liveEpoch))
                signer = PrimaryCheckoutDeviceKeyStore(alias).createForEnrollment()
                val primary = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutHttpTransport(ownerAuth, ownerUid, project, 5001))
                assertEquals(signer.publicIdentity.installationId, primary.enroll(signer))
                ownerClient = ApprovalHubClient(scope, ownerUid,
                    PrimaryCheckoutHttpTransport(ownerAuth, ownerUid, project, 5001, SignedCallableFamily.ApprovalHub))
                shopSession.approvalHubEnabled = true
                shopSession.validated.value = true
                shopSession.liveMarkerOverride = LiveMarker(scope.liveEpoch, 0)
                shopSession.approvalHubFactory = { datasetId, marker, member, current ->
                    if (!current()) null else ApprovalHubClient(scope.copy(datasetId = datasetId,
                        liveEpoch = marker.epoch, checkoutFence = marker.checkoutRevision), member.uid,
                        PrimaryCheckoutHttpTransport(auth, member.uid, project, 5001, SignedCallableFamily.ApprovalHub))
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(30_000) { compose.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("More").performClick()
                compose.onNodeWithText("Notifications").performScrollTo().performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("No pending requests").fetchSemanticsNodes().isNotEmpty() }
                val created = runBlocking { ownerClient.create(PrimarySelectionApprovalRequest(requestId, scope,
                    signer.publicIdentity.installationId, "Samsung S23", PrimarySelectionPrior("unconfigured", null, null), "Counter setup"), signer) }
                // Model the OS notification permission being denied. The accepted
                // opaque hint still wakes the real in-app inbox; no manual refresh.
                val store = ApprovalNotificationRegistrationStore(wakeFile)
                val binding = UUID.randomUUID().toString()
                val installation = "a".repeat(64)
                store.replace(ApprovalNotificationRegistrationRecord(adminUid, scope, installation, "b".repeat(64),
                    binding, System.currentTimeMillis() + 60_000))
                assertTrue(ApprovalNotificationDelivery(store, show = { error("Denied notification must not post") })
                    .receive(ApprovalNotificationHint(requestId, created.revision, binding).data(), adminUid, installation,
                        false, { auth.currentUser?.uid == adminUid }))
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Primary phone access").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Primary phone access").performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Ravi · Owner").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Ravi · Owner").assertIsDisplayed()
                compose.onNodeWithText("Samsung S23").assertIsDisplayed()
                val admin = ShopMembership(adminUid, ShopRole.Admin, emptySet())
                // Existing local workspace may remain usable while remote
                // access is unavailable, but approval details/actions must not.
                shopSession.setTestAccess(ShopAccess(adminUid, admin, ShopAccess.Status.Offline))
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithText("Ravi · Owner").fetchSemanticsNodes().isEmpty() &&
                        compose.onAllNodesWithText("Approve").fetchSemanticsNodes().isEmpty()
                }
                shopSession.setTestAccess(ShopAccess(adminUid, admin, ShopAccess.Status.Verified))
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithText("Ravi · Owner").fetchSemanticsNodes().isNotEmpty() ||
                        compose.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty()
                }
                if (compose.onAllNodesWithText("Ravi · Owner").fetchSemanticsNodes().isEmpty()) {
                    compose.onNodeWithText("More").performClick()
                    compose.onNodeWithText("Notifications").performScrollTo().performClick()
                    compose.waitUntil(30_000) {
                        compose.onAllNodesWithText("Primary phone access").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("Primary phone access").performClick()
                    compose.waitUntil(30_000) {
                        compose.onAllNodesWithText("Ravi · Owner").fetchSemanticsNodes().isNotEmpty()
                    }
                }
                compose.onNodeWithText("Approve").performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Approved").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Activate this phone").assertDoesNotExist()
                runBlocking { assertEquals("APPROVED", ownerClient.detail(requestId).status) }
                compose.onNodeWithContentDescription("Back").performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("No pending requests").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("History").performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Primary phone access").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Approved").assertIsDisplayed()
            }
        } finally {
            wakeFile.delete()
            ownerAuth.signOut()
            ownerApp.delete()
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
}
