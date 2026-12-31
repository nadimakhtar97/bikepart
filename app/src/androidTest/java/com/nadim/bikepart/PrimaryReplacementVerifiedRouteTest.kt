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

/** Real local signed replacement request from Sync Status. Admin approval
 * opens only normal drain of the old authority, never local activation. */
@HiltAndroidTest
class PrimaryReplacementVerifiedRouteTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    override val fixtureDatabase = "approval-replacement-route-${UUID.randomUUID()}.db"
    override fun fixtureMembership(uid: String) = ShopMembership(uid, ShopRole.Owner, emptySet())

    @Test fun ownerRequestsNormalDrainWithoutSelectingOrActivatingReplacement() {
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
        val alias = "approval-replacement-route-${UUID.randomUUID()}"
        val signer = PrimaryCheckoutDeviceKeyStore(alias).createForEnrollment()
        val oldAlias = "old-primary-${UUID.randomUUID()}"
        val oldIdentity = PrimaryCheckoutDeviceKeyStore(oldAlias).createForEnrollment().publicIdentity
        try {
            lateinit var admin: ApprovalHubClient
            lateinit var owner: PrimaryCheckoutClient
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
                PhoneSetupFixture.seed("$root/checkoutAuthority/current", JSONObject().put("schemaVersion", 1)
                    .put("state", "active").put("datasetId", dataset).put("liveEpoch", scope.liveEpoch)
                    .put("authorityEpoch", 7).put("primaryInstallationId", oldIdentity.installationId)
                    .put("publicKeySpki", oldIdentity.spkiBase64Url).put("lastConfirmedSequence", 0))
                owner = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutHttpTransport(auth, ownerUid, project, 5001))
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
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(30_000) { compose.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("More").performClick()
                compose.onNodeWithText("Sync status").performScrollTo().performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Register this phone").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Register this phone").performScrollTo().performClick()
                compose.waitUntil(30_000) { compose.onAllNodes(hasText("Request replacement") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(signer.publicIdentity.installationId).assertDoesNotExist()
                compose.onNodeWithText("Request replacement").performScrollTo().performClick()
                compose.onNodeWithText("Reason (optional)").performScrollTo().performTextInput("Replace counter")
                val send = compose.onNodeWithText("Send replacement request")
                if (!send.isDisplayed()) send.performScrollTo()
                compose.waitUntil(30_000) { compose.onAllNodes(hasText("Send replacement request") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                send.performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("My request").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Pending").fetchSemanticsNodes().isNotEmpty() }
                val request = runBlocking { (admin.listTyped("review", null, 25).items.single { it.requesterUid == ownerUid } as TypedApprovalEntry.PrimaryReplacement).record }
                assertEquals("Replace counter", request.request.reason)
                assertEquals(oldIdentity.installationId, request.request.prior.installationId)
                assertEquals(signer.publicIdentity.installationId, request.request.installationId)
                runBlocking {
                    val before = owner.status()
                    assertEquals("active", before.state)
                    assertEquals(oldIdentity.installationId, before.primaryInstallationId)
                    assertFalse(repository.currentShop().hasLocalPrimaryAuthority())
                    val approved = admin.review(request.request.requestId, request.revision, "APPROVED", "", PrimaryDeviceApprovalKind.Replacement)
                    assertEquals("draining", approved.effect.primaryState)
                    val after = owner.status()
                    assertEquals("draining", after.state)
                    assertEquals(oldIdentity.installationId, after.primaryInstallationId)
                    assertEquals(7L, after.authorityEpoch)
                    assertFalse(repository.currentShop().hasLocalPrimaryAuthority())
                }
                compose.onNodeWithText("Refresh").performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Drain requested").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Activate this phone").assertDoesNotExist()
                compose.onNodeWithText("View Sync status").assertExists()
            }
        } finally {
            adminAuth.signOut(); adminApp.delete()
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias); deleteEntry(oldAlias) }
        }
    }
}
