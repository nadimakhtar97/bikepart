package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.*
import dagger.hilt.android.testing.HiltAndroidTest
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Actual MainActivity pending gate plus real local membership listener.
 * A separate Admin approves through the guarded callable, never a direct write. */
@HiltAndroidTest
class ShopAccessApplicantVerifiedRouteTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun approvalUnlocksOnlyAfterVerifiedMembershipAndNeverActivatesPrimary() {
        grantNotificationPermission()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val project = "demo-bikepart-ci"
        val shopId = "bikepart-shop"
        val auth = FirebaseAuth.getInstance()
        check(context.packageName == "com.nadim.bikepart.debug" && FirebaseApp.getInstance().options.projectId == project)
        val fixture = UUID.randomUUID().toString()
        val email = "$fixture@example.test"
        val password = "synthetic-password-123"
        val adminApp = FirebaseApp.initializeApp(context, FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build(), "approval-admin-$fixture")
        val adminAuth = FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1", 9099) }
        val firestore = FirebaseFirestore.getInstance()
        val shared = SharedShop(auth, firestore)
        lateinit var applicantUid: String
        lateinit var scope: PrimaryCheckoutScope
        lateinit var client: PendingShopAccessApprovalClient
        lateinit var adminClient: ApprovalHubClient
        try {
            runBlocking {
                // A fresh local identity is required; never reuse Auth data from a prior transient service.
                auth.signOut()
                applicantUid = requireNotNull(auth.createUserWithEmailAndPassword(email, password).awaitResult().user).uid
                verifyEmulatorUser(project, applicantUid)
                auth.signOut()
                assertTrue(requireNotNull(auth.signInWithEmailAndPassword(email, password).awaitResult().user).isEmailVerified)
                val adminUid = requireNotNull(adminAuth.signInAnonymously().awaitResult().user).uid
                val dataset = Shop.open(context, shopSession.databaseName).use { it.datasetId() }
                scope = PrimaryCheckoutScope(project, shopId, dataset, UUID.randomUUID().toString(), 0)
                val root = "http://127.0.0.1:8080/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                PhoneSetupFixture.seed(root, JSONObject().put("name", "Synthetic shop"))
                PhoneSetupFixture.seed("$root/members/$adminUid", JSONObject().put("active", true)
                    .put("role", "admin").put("permissions", JSONArray()))
                PhoneSetupFixture.seed("$root/members/$applicantUid", JSONObject().put("active", false)
                    .put("role", "pendingApproval").put("permissions", JSONArray()).put("email", email).put("displayName", "Synthetic applicant"))
                PhoneSetupFixture.seed("$root/sync/live", JSONObject().put("schemaVersion", 2)
                    .put("minimumClientProtocol", 2).put("state", "active").put("datasetId", dataset).put("epoch", scope.liveEpoch))
                client = PendingShopAccessApprovalClient(PrimaryCheckoutHttpTransport(auth, applicantUid, project, 5001, SignedCallableFamily.ApprovalHub))
                adminClient = ApprovalHubClient(scope, adminUid, PrimaryCheckoutHttpTransport(adminAuth, adminUid, project, 5001, SignedCallableFamily.ApprovalHub))
                shopSession.approvalHubEnabled = true
                shopSession.validated.value = true
                shopSession.liveMarkerOverride = LiveMarker(scope.liveEpoch, 0)
                shopSession.verifiedShopReader = VerifiedShopReader(shared.shop(), auth)
                shopSession.pendingApprovalFactory = { uid, current -> if (uid == applicantUid && current()) client else null }
                shopSession.accessObserverFactory = { update -> ShopAccessObserver(context, auth, shared, update) }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Send request").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("More").assertDoesNotExist()
                compose.onNodeWithText("Activate this phone").assertDoesNotExist()
                compose.onNodeWithText("Reason (optional)").performScrollTo().performTextInput("Need stock access")
                compose.onNodeWithText("Send request").reachShopAccessAction().performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Awaiting approval").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("More").assertDoesNotExist()
                val record = runBlocking { client.list(null, 25).items.single() }
                assertEquals("Need stock access", record.reason)
                assertEquals("PENDING", record.status)
                val grant = ShopAccessApprovalGrant(ShopRole.Staff, setOf(ShopPermission.ReceiveStock))
                runBlocking { assertEquals("APPROVED", adminClient.reviewShopAccess(record.requestId, record.revision, true, "", grant).status) }
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() ||
                        compose.onAllNodesWithText("Refresh status").fetchSemanticsNodes().isNotEmpty()
                }
                if (compose.onAllNodesWithText("More").fetchSemanticsNodes().isEmpty()) {
                    compose.onNodeWithText("Refresh status").reachShopAccessAction().performClick()
                }
                compose.waitUntil(30_000) { compose.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Access remains locked").assertDoesNotExist()
                compose.onNodeWithText("Activate this phone").assertDoesNotExist()
            }
        } finally { auth.signOut(); adminAuth.signOut(); adminApp.delete() }
    }

    private suspend fun verifyEmulatorUser(project: String, uid: String) = withContext(Dispatchers.IO) {
        require(project == "demo-bikepart-ci")
        val endpoint = URI("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/projects/$project/accounts:update")
        val connection = endpoint.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(JSONObject().put("localId", uid).put("emailVerified", true).toString().encodeToByteArray()) }
            assertEquals(200, connection.responseCode)
            connection.inputStream.close()
        } finally { connection.disconnect() }
    }
}

private fun SemanticsNodeInteraction.reachShopAccessAction(): SemanticsNodeInteraction = apply { if (!isDisplayed()) performScrollTo() }
