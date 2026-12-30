package com.nadim.bikepart.sync

import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PrimaryLostRecoveryControllerTest {
    @Test fun uncertainCountsRetryExactIdentityAndRefreshDoesNotReapplyStock() = runBlocking {
        val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0L)
        val member = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
        val actor = "a".repeat(64)
        val recoveryId = UUID.randomUUID().toString()
        val productId = UUID.randomUUID().toString()
        val countId = UUID.randomUUID().toString()
        var counted = false
        var writes = 0
        var lost = true
        var sent: JSONObject? = null
        fun recovery() = JSONObject().put("recoveryId", recoveryId).put("authorityEpoch", 1L).put("state", "counting")
            .put("lastConfirmedSequence", if (counted) 2L else 1L).put("countedProducts", if (counted) 1L else 0L)
            .put("resolvedRequests", 0L).put("scanPhase", JSONObject.NULL).put("verifiedStock", 0L).put("verifiedCatalog", 0L)
        val status = PrimaryAuthorityStatus("recovery-required", actor, 1L, 1L)
        val client = PrimaryCheckoutClient(scope, member.uid) { action, data ->
            when (action) {
                "AuthorityStatus" -> JSONObject().put("state", status.state).put("primaryInstallationId", actor)
                    .put("authorityEpoch", 1L).put("lastConfirmedSequence", if (counted) 2L else 1L)
                "LostRecoveryStatus" -> recovery()
                "LostCountPage" -> JSONObject().put("products", JSONArray().put(JSONObject()
                    .put("productId", productId).put("title", "Synthetic").put("onHand", if (counted) "4" else "5")
                    .put("archived", false).put("deleted", true)
                    .put("countedQuantity", if (counted) "4" else JSONObject.NULL)
                    .put("countVersion", if (counted) 1L else JSONObject.NULL)))
                    .put("nextProductId", productId).put("done", true)
                "RecordLostCounts" -> {
                    val exact = data.getJSONArray("counts").getJSONObject(0)
                    assertEquals(countId, exact.getString("requestId"))
                    assertEquals("4", exact.getString("quantity"))
                    if (!counted) { counted = true; writes++; sent = exact }
                    else assertEquals(sent.toString(), exact.toString())
                    if (lost) { lost = false; throw PrimaryCheckoutFailure("retry") }
                    JSONObject().put("counts", JSONArray().put(JSONObject().put("productId", productId).put("quantity", "4")
                        .put("version", 1L).put("resultRevision", 2L))).put("lastConfirmedSequence", 2L).put("countedProducts", 1L)
                }
                else -> error("Unexpected action: $action")
            }
        }
        val controller = PrimaryLostRecoveryController(client, member)
        var state: PrimaryLostRecoveryUiState? = null
        suspend fun act(action: PrimaryLostRecoveryAction) = controller.execute(state, action, { true }) { state = it }
        act(PrimaryLostRecoveryAction.Discover(status))
        val input = PrimaryLostCountInput(productId, 4L, countId, null)
        assertTrue(runCatching { act(PrimaryLostRecoveryAction.Record(listOf(input))) }.isFailure)
        assertEquals(listOf(input), state?.uncertainCounts)
        assertEquals(1, writes)
        act(PrimaryLostRecoveryAction.RetryCounts)
        assertTrue(requireNotNull(state).uncertainCounts.isEmpty())
        assertEquals(4L, state?.page?.products?.single()?.countedQuantity)
        assertEquals(1, writes)
        act(PrimaryLostRecoveryAction.Refresh)
        assertEquals(4L, state?.page?.products?.single()?.countedQuantity)
        assertEquals(1, writes)
    }
}
