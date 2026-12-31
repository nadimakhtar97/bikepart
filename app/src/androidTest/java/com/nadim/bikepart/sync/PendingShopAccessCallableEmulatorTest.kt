package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real local Auth/Firestore/Functions transport, never a hosted project. */
@RunWith(AndroidJUnit4::class)
class PendingShopAccessCallableEmulatorTest {
    @Test fun verifiedApplicantCanRequestReadAndCancelWithoutWorkspaceScope() = runBlocking {
        val project = "demo-bikepart-ci"
        val context = ApplicationProvider.getApplicationContext<Context>()
        val id = UUID.randomUUID().toString()
        val email = "$id@example.test"
        val password = "synthetic-password-123"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(context, options, "pending-applicant-$id")
        val adminApp = FirebaseApp.initializeApp(context, options, "pending-reviewer-$id")
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", 9099) }
                val user = requireNotNull(auth.createUserWithEmailAndPassword(email, password).awaitResult().user)
                val uid = user.uid
                val root = "http://127.0.0.1:8080/v1/projects/$project/databases/(default)/documents/shops/bikepart-shop"
                // Only the emulator admin test fixture can seed the pending member and live marker.
                postJson("PATCH", root, firestoreFields("name" to text("Synthetic shop")))
                val scope = PrimaryCheckoutScope(project, "bikepart-shop", UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0)
                postJson("PATCH", "$root/sync/live", firestoreFields("schemaVersion" to number(2),
                    "minimumClientProtocol" to number(2), "datasetId" to text(scope.datasetId),
                    "epoch" to text(scope.liveEpoch), "state" to text("active")))
                postJson("PATCH", "$root/members/$uid", firestoreFields("active" to JSONObject().put("booleanValue", false),
                    "role" to text("pendingApproval"), "permissions" to JSONObject().put("arrayValue", JSONObject().put("values", JSONArray())),
                    "email" to text(email), "displayName" to text("Synthetic applicant")))
                val client = PendingShopAccessApprovalClient(PrimaryCheckoutHttpTransport(auth, uid, project, 5001, SignedCallableFamily.ApprovalHub))
                assertEquals("approval-denied", (runCatching { client.create(id, "Join shop") }.exceptionOrNull() as PrimaryCheckoutFailure).reason)
                // Auth Emulator management endpoint, used solely by this test to establish a verified identity.
                postJson("POST", "http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/projects/$project/accounts:update",
                    JSONObject().put("localId", uid).put("emailVerified", true))
                auth.signOut()
                val verified = requireNotNull(auth.signInWithEmailAndPassword(email, password).awaitResult().user)
                assertTrue(verified.isEmailVerified)
                val record = client.create(id, "Join shop")
                assertEquals("PENDING", record.status)
                assertEquals(record, client.create(id, "Join shop"))
                assertEquals(record, client.detail(id))
                assertEquals(record, client.list(null, 10).items.single())
                assertEquals("CANCELLED", client.cancel(id, record.revision).status)
                assertEquals("CANCELLED", client.detail(id).status)
                val next = client.create(UUID.randomUUID().toString(), "Try again")
                val adminAuth = FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1", 9099) }
                val admin = requireNotNull(adminAuth.signInAnonymously().awaitResult().user).uid
                postJson("PATCH", "$root/members/$admin", firestoreFields("active" to JSONObject().put("booleanValue", true),
                    "role" to text("admin"), "permissions" to JSONObject().put("arrayValue", JSONObject().put("values", JSONArray()))))
                val adminClient = ApprovalHubClient(scope, admin, PrimaryCheckoutHttpTransport(adminAuth, admin, project, 5001, SignedCallableFamily.ApprovalHub))
                val review = adminClient.listTyped("review", null, 10).items.single { it.requestId == next.requestId } as TypedApprovalEntry.ShopAccess
                assertEquals(uid, review.requesterUid)
                val grant = ShopAccessApprovalGrant(ShopRole.Staff, setOf(ShopPermission.Checkout))
                val approved = adminClient.reviewShopAccess(next.requestId, next.revision, true, "", grant)
                assertEquals("APPROVED", approved.status); assertEquals(grant, approved.grant)
                assertEquals("COMPLETED", approved.effectState)
                val membership = FirebaseFirestore.getInstance(app).apply { useEmulator("127.0.0.1", 8080) }
                    .collection("shops").document("bikepart-shop").collection("members").document(uid).get(Source.SERVER).awaitResult()
                assertEquals(true, membership.getBoolean("active")); assertEquals("staff", membership.getString("role"))
                assertEquals(listOf("checkout"), membership.get("permissions"))
                // The pending-only decoder refuses a full active-workspace record. Normal fresh membership opens the app.
                assertTrue(runCatching { client.detail(next.requestId) }.isFailure)
            }
        } finally { FirebaseAuth.getInstance(app).signOut(); FirebaseAuth.getInstance(adminApp).signOut(); app.delete(); adminApp.delete() }
    }
    private fun text(value: String) = JSONObject().put("stringValue", value)
    private fun number(value: Int) = JSONObject().put("integerValue", value.toString())
    private fun firestoreFields(vararg values: Pair<String, JSONObject>) = JSONObject().put("fields", JSONObject().apply {
        for ((key, value) in values) put(key, value)
    })
    private suspend fun postJson(method: String, url: String, body: JSONObject) = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().encodeToByteArray()) }
            assertEquals(200, connection.responseCode)
            connection.inputStream.close()
        } finally { connection.disconnect() }
    }
}
