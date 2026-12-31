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
import com.nadim.bikepart.sync.*
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual verified Owner More screen → fixed local callable → typed inbox and
 * exact server-approved grant. Refresh does not authorize from response JSON. */
@HiltAndroidTest
class PermissionChangeVerifiedRouteTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    override val fixtureDatabase = "permission-change-${UUID.randomUUID()}.db"
    override fun fixtureMembership(uid: String) = ShopMembership(uid,ShopRole.Owner,setOf(ShopPermission.ReceiveStock))
    @Test fun requestOwnMissingPermissionAndObserveTypedApproval() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val project = "demo-bikepart-ci"
        val shopId = "bikepart-shop"
        val auth = FirebaseAuth.getInstance()
        val ownerUid = requireNotNull(auth.currentUser?.uid)
        val adminApp = FirebaseApp.initializeApp(context,FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build(),"permission-admin-${UUID.randomUUID()}")
        val adminAuth=FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1",9099) }
        try {
            lateinit var admin: ApprovalHubClient
            runBlocking {
                val adminUid=requireNotNull(adminAuth.signInAnonymously().awaitResult().user).uid
                val dataset=Shop.open(context,shopSession.databaseName).use{it.datasetId()}
                val scope=PrimaryCheckoutScope(project,shopId,dataset,UUID.randomUUID().toString(),0)
                val root="http://127.0.0.1:8080/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                PhoneSetupFixture.seed("$root/members/$ownerUid",JSONObject().put("active",true).put("role","owner")
                    .put("permissions",JSONArray(listOf("receiveStock"))).put("grantRevision",4))
                PhoneSetupFixture.seed("$root/members/$adminUid",JSONObject().put("active",true).put("role","admin").put("permissions",JSONArray()))
                val marker=JSONObject().put("schemaVersion",2).put("minimumClientProtocol",2).put("state","active").put("datasetId",dataset).put("epoch",scope.liveEpoch)
                PhoneSetupFixture.seed("$root/sync/live",marker);PhoneSetupFixture.seed(fixtureMarkerPath,marker)
                admin=ApprovalHubClient(scope,adminUid,PrimaryCheckoutHttpTransport(adminAuth,adminUid,project,5001,SignedCallableFamily.ApprovalHub))
                shopSession.approvalHubEnabled=true
                shopSession.validated.value=true
                shopSession.liveMarkerOverride=LiveMarker(scope.liveEpoch,0)
                shopSession.approvalHubFactory={ id,live,member,current ->
                    if(!current()) null else ApprovalHubClient(scope.copy(datasetId=id,liveEpoch=live.epoch,checkoutFence=live.checkoutRevision),member.uid,
                        PrimaryCheckoutHttpTransport(auth,member.uid,project,5001,SignedCallableFamily.ApprovalHub))
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(30_000){compose.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty()}
                compose.onNodeWithText("More").performClick()
                compose.onNodeWithText("Request permissions").performScrollTo().performClick()
                compose.waitUntil(30_000){ compose.onAllNodes(hasTestTag("permission-change-readSales") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("permission-change-checkout").assertIsNotEnabled()
                compose.onNodeWithTag("permission-change-receiveStock").assertIsNotEnabled()
                compose.onNodeWithTag("permission-change-readSales").performScrollTo().performClick()
                val send=compose.onNodeWithText("Send request");if(!send.isDisplayed())send.performScrollTo();send.performClick()
                compose.waitUntil(30_000){compose.onAllNodesWithText("Pending").fetchSemanticsNodes().isNotEmpty()}
                val record=runBlocking { (admin.listTyped("review",null,25).items.single{it.requesterUid==ownerUid} as TypedApprovalEntry.PermissionChange).record }
                assertEquals(setOf(ShopPermission.ReceiveStock),record.priorPermissions)
                assertEquals(setOf(ShopPermission.ReadSales),record.permissionIds)
                assertEquals(4L,record.expectedGrantRevision)
                val result=runBlocking { admin.reviewPermissionChange(record.requestId,record.revision,true,"") }
                assertEquals(5L,result.resultGrantRevision);assertEquals(ShopRole.Owner,result.role)
                compose.onNodeWithText("Refresh").performClick()
                compose.waitUntil(30_000){compose.onAllNodesWithText("Permissions approved").fetchSemanticsNodes().isNotEmpty()}
                val refresh=compose.onNodeWithText("Refresh access");if(!refresh.isDisplayed())refresh.performScrollTo();refresh.assertIsEnabled()
            }
        } finally { adminAuth.signOut();adminApp.delete() }
    }
}
