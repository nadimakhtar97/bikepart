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
import com.google.firebase.firestore.Source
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

/** Two synthetic actors on the local Firebase services. The Admin UI must use
 * the same exact typed grant callable as the transport; no direct member write. */
@HiltAndroidTest
class ShopAccessAdminVerifiedRouteTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun adminApprovesApplicantWithExplicitStaffGrant() {
        grantNotificationPermission()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val project = "demo-bikepart-ci"
        val shopId = "bikepart-shop"
        val auth = FirebaseAuth.getInstance()
        val adminUid = requireNotNull(auth.currentUser?.uid)
        val id = UUID.randomUUID().toString()
        val email = "$id@example.test"
        val password = "synthetic-password-123"
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build(), "approval-applicant-$id")
        val applicantAuth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", 9099) }
        lateinit var scope: PrimaryCheckoutScope
        lateinit var applicantUid: String
        lateinit var adminClient: ApprovalHubClient
        try {
            runBlocking {
                applicantUid = requireNotNull(applicantAuth.createUserWithEmailAndPassword(email, password).awaitResult().user).uid
                verifyEmulatorUser(project, applicantUid)
                applicantAuth.signOut()
                assertTrue(requireNotNull(applicantAuth.signInWithEmailAndPassword(email, password).awaitResult().user).isEmailVerified)
                val dataset = Shop.open(context, shopSession.databaseName).use { it.datasetId() }
                scope = PrimaryCheckoutScope(project, shopId, dataset, UUID.randomUUID().toString(), 0)
                val root = "http://127.0.0.1:8080/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                PhoneSetupFixture.seed(root, JSONObject().put("name", "Synthetic shop"))
                PhoneSetupFixture.seed("$root/members/$adminUid", JSONObject().put("active", true)
                    .put("role", "admin").put("permissions", JSONArray()).put("displayName", "Synthetic admin"))
                PhoneSetupFixture.seed("$root/members/$applicantUid", JSONObject().put("active", false)
                    .put("role", "pendingApproval").put("permissions", JSONArray()).put("email", email).put("displayName", "Synthetic applicant"))
                PhoneSetupFixture.seed("$root/sync/live", JSONObject().put("schemaVersion", 2)
                    .put("minimumClientProtocol", 2).put("state", "active").put("datasetId", dataset).put("epoch", scope.liveEpoch))
                val pendingClient = PendingShopAccessApprovalClient(PrimaryCheckoutHttpTransport(applicantAuth, applicantUid, project, 5001, SignedCallableFamily.ApprovalHub))
                assertEquals("PENDING", pendingClient.create(id, "Need stock receiving access").status)
                adminClient = ApprovalHubClient(scope, adminUid, PrimaryCheckoutHttpTransport(auth, adminUid, project, 5001, SignedCallableFamily.ApprovalHub))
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
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Need stock receiving access").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Need stock receiving access").performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Assign role").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Staff").performScrollTo().performClick()
                compose.onNodeWithContentDescription("Receive stock").performScrollTo().performClick()
                compose.onNodeWithText("Approve access").reachShopAccessAction().performClick()
                compose.onNode(hasText("Confirm approval") and hasClickAction()).performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithText("Approved").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Activate this phone").assertDoesNotExist()
                runBlocking {
                    val result = (adminClient.detailTyped(id) as TypedApprovalEntry.ShopAccess).record
                    assertEquals("APPROVED", result.status)
                    assertEquals("COMPLETED", result.effectState)
                    assertEquals(ShopAccessApprovalGrant(ShopRole.Staff, setOf(ShopPermission.ReceiveStock)), result.grant)
                    val membership = FirebaseFirestore.getInstance(app).apply { useEmulator("127.0.0.1", 8080) }
                        .collection("shops").document(shopId).collection("members").document(applicantUid).get(Source.SERVER).awaitResult()
                    assertEquals(true, membership.getBoolean("active"))
                    assertEquals("staff", membership.getString("role"))
                    assertEquals(listOf("receiveStock"), membership.get("permissions"))
                }
            }
        } finally { applicantAuth.signOut(); app.delete() }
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
