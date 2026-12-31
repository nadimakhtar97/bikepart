package com.nadim.bikepart.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PendingShopAccessApprovalClientTest {
    private val id = "11111111-1111-4111-8111-111111111111"
    private fun result(status: String = "PENDING", revision: Int = 1) = JSONObject()
        .put("schemaVersion", 1).put("requestId", id).put("type", "SHOP_ACCESS").put("policyVersion", 1)
        .put("reason", "Join shop").put("status", status).put("revision", revision)
        .put("createdAt", 1000).put("updatedAt", if (revision == 1) 1000 else 1001).put("expiresAt", 2000)
        .put("decision", JSONObject.NULL).put("effect", JSONObject().put("state", "NOT_STARTED"))

    @Test fun pendingCreateOnlySendsStableIdAndReasonAndRejectsWorkspaceData() = runBlocking {
        var calls = 0
        val client = PendingShopAccessApprovalClient(PrimaryCheckoutTransport { action, data ->
            assertEquals("CreateShopAccess", action)
            assertEquals(setOf("requestId", "reason"), data.keys().asSequence().toSet())
            assertEquals(id, data.getString("requestId"))
            assertEquals("Join shop", data.getString("reason"))
            calls++
            result()
        })
        val created = client.create(id, " Join shop ")
        assertEquals(created, client.create(id, "Join shop"))
        assertEquals(2, calls)
        assertEquals("PENDING", created.status)
        val malformed = PendingShopAccessApprovalClient(PrimaryCheckoutTransport { _, _ -> result().put("scope", JSONObject()) })
        assertTrue(runCatching { malformed.create(id, "Join shop") }.isFailure)
        assertTrue(runCatching { client.create("not-a-uuid", "Join shop") }.isFailure)
        assertEquals(2, calls)
    }

    @Test fun uncertainCreateResponseRetriesTheRetainedExactRequest() = runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.io.File(context.noBackupFilesDir, "pending-approval-client-${java.util.UUID.randomUUID()}")
        val first = PendingShopAccessIntent(id, "Join shop")
        val attempts = mutableListOf<String>()
        try {
            val store = PendingShopAccessSubmissionStore(root)
            val lostResponse = PendingShopAccessApprovalClient(PrimaryCheckoutTransport { action, data ->
                assertEquals("CreateShopAccess", action)
                attempts += data.toString()
                throw java.io.IOException("Synthetic lost acknowledgement")
            })
            assertTrue(runCatching { lostResponse.submitRetained("applicant", store, first) }.isFailure)
            assertEquals(first, store.read("applicant"))
            val changedResponse = PendingShopAccessApprovalClient(PrimaryCheckoutTransport { _, data ->
                attempts += data.toString()
                result().put("reason", "Other request")
            })
            assertTrue(runCatching { changedResponse.submitRetained("applicant", store, first) }.isFailure)
            assertEquals(first, store.read("applicant"))
            val verified = PendingShopAccessApprovalClient(PrimaryCheckoutTransport { _, data ->
                attempts += data.toString()
                result()
            })
            assertEquals(id, verified.submitRetained("applicant", PendingShopAccessSubmissionStore(root),
                first.copy(requestId = "22222222-2222-4222-8222-222222222222")).requestId)
            assertEquals(1, attempts.distinct().size)
            assertEquals(3, attempts.size)
            assertEquals(null, store.read("applicant"))
        } finally { root.deleteRecursively() }
    }

    @Test fun pendingOwnListAndCancelAreBoundedAndRejectForeignResult() = runBlocking {
        val client = PendingShopAccessApprovalClient(PrimaryCheckoutTransport { action, data ->
            when (action) {
                "List" -> {
                    assertEquals("my", data.getString("mode"))
                    JSONObject().put("items", JSONArray().put(result())).put("next", JSONObject.NULL).put("reviewAllowed", false)
                }
                "Cancel" -> {
                    assertEquals(id, data.getString("requestId"))
                    assertEquals(1L, data.getLong("expectedRevision"))
                    result("CANCELLED", 2)
                }
                else -> error("unexpected action")
            }
        })
        assertEquals(id, client.list(null, 10).items.single().requestId)
        assertEquals("CANCELLED", client.cancel(id, 1).status)
        val foreign = PendingShopAccessApprovalClient(PrimaryCheckoutTransport { _, _ -> result().put("requestId", "22222222-2222-4222-8222-222222222222") })
        assertTrue(runCatching { foreign.detail(id) }.isFailure)
        assertTrue(runCatching { client.list(null, 51) }.isFailure)
    }
}
