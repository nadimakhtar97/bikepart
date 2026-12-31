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
class MixedApprovalClientTest {
    private val id = "11111111-1111-4111-8111-111111111111"
    private val primaryId = "22222222-2222-4222-8222-222222222222"
    private val scope = PrimaryCheckoutScope("demo-bikepart-ci", "bikepart-shop", "33333333-3333-4333-8333-333333333333", "44444444-4444-4444-8444-444444444444", 0)
    private fun base(id: String, type: String, target: JSONObject) = JSONObject()
        .put("schemaVersion", 1).put("requestId", id).put("type", type).put("policyVersion", 1).put("scope", scope.json())
        .put("target", target).put("reason", "Join shop").put("requesterUid", "applicant").put("status", "PENDING")
        .put("revision", 1).put("createdAt", 1000).put("updatedAt", 1000).put("expiresAt", 2000)
        .put("decision", JSONObject.NULL).put("effect", JSONObject().put("state", "NOT_STARTED"))
    private fun access() = base(id, "SHOP_ACCESS", JSONObject().put("applicantUid", "applicant"))
    private fun primary() = base(primaryId, "PRIMARY_DEVICE_SELECTION", JSONObject().put("installationId", "a".repeat(64))
        .put("deviceLabel", "Synthetic phone").put("prior", JSONObject().put("state", "unconfigured").put("authorityEpoch", JSONObject.NULL).put("installationId", JSONObject.NULL)))

    @Test fun adminCanReadMixedListAndUnknownTypesFailClosed() = runBlocking {
        val client = ApprovalHubClient(scope, "admin", PrimaryCheckoutTransport { action, data ->
            assertEquals("List", action); assertEquals("review", data.getString("mode"))
            JSONObject().put("items", JSONArray().put(primary()).put(access())).put("next", JSONObject.NULL).put("reviewAllowed", true)
        })
        val page = client.listTyped("review", null, 10)
        assertEquals(listOf(primaryId, id), page.items.map { it.requestId })
        assertTrue(page.items[0] is TypedApprovalEntry.PrimarySelection)
        assertTrue(page.items[1] is TypedApprovalEntry.ShopAccess)
        val bad = ApprovalHubClient(scope, "admin", PrimaryCheckoutTransport { _, _ ->
            JSONObject().put("items", JSONArray().put(access().put("type", "UNSUPPORTED"))).put("next", JSONObject.NULL).put("reviewAllowed", true)
        })
        assertTrue(runCatching { bad.listTyped("review", null, 10) }.isFailure)
    }

    @Test fun approvalSendsExactRoleGrantAndVerifiesEffect() = runBlocking {
        val grant = ShopAccessApprovalGrant(ShopRole.Staff, setOf(ShopPermission.Checkout, ShopPermission.ReceiveStock))
        fun completed(resultRole: String) = access().put("status", "APPROVED").put("revision", 2).put("updatedAt", 1001)
            .put("decision", JSONObject().put("byUid", "admin").put("at", 1001).put("reason", "").put("grant", grant.json()))
            .put("effect", JSONObject().put("state", "COMPLETED").put("result", JSONObject().put("kind", "SHOP_ACCESS_GRANTED")
                .put("role", resultRole).put("permissions", JSONArray(listOf("checkout", "receiveStock")))))
        val client = ApprovalHubClient(scope, "admin", PrimaryCheckoutTransport { action, data ->
            assertEquals("Decision", action); assertEquals(id, data.getString("requestId"))
            assertEquals("staff", data.getJSONObject("grant").getString("role"))
            assertEquals(listOf("checkout", "receiveStock"), (0..1).map { data.getJSONObject("grant").getJSONArray("permissions").getString(it) })
            completed("staff")
        })
        assertEquals(grant, client.reviewShopAccess(id, 1, true, "", grant).grant)
        val bad = ApprovalHubClient(scope, "admin", PrimaryCheckoutTransport { _, _ -> completed("owner") })
        assertTrue(runCatching { bad.reviewShopAccess(id, 1, true, "", grant) }.isFailure)
        assertTrue(runCatching { client.reviewShopAccess(id, 1, true, "", ShopAccessApprovalGrant(ShopRole.Admin, emptySet())) }.isFailure)
        assertTrue(runCatching { client.reviewShopAccess(id, 1, true, "", null) }.isFailure)
    }
    @Test fun replacementUsesSignedDistinctTypeAndAcceptsOnlyDrainEffect() = runBlocking {
        val request = PrimarySelectionApprovalRequest(primaryId, scope, "a".repeat(64), "Replacement phone",
            PrimarySelectionPrior("active", 7, "b".repeat(64)), "Replace counter", PrimaryDeviceApprovalKind.Replacement)
        assertEquals("PRIMARY_DEVICE_REPLACEMENT", request.json().getString("type"))
        assertEquals(request, parsePrimarySelectionApprovalRequest(request.json()))
        assertTrue(runCatching { request.copy(kind = PrimaryDeviceApprovalKind.Selection).normalized() }.isFailure)
        assertTrue(runCatching { request.copy(prior = PrimarySelectionPrior("retired", 7, "b".repeat(64))).normalized() }.isFailure)
        fun completed(kind: String, state: String, epoch: Long) = base(primaryId, "PRIMARY_DEVICE_REPLACEMENT", request.json().getJSONObject("target"))
            .put("reason", request.reason).put("status", "APPROVED").put("revision", 2).put("updatedAt", 1001)
            .put("decision", JSONObject().put("byUid", "admin").put("at", 1001).put("reason", ""))
            .put("effect", JSONObject().put("state", "COMPLETED").put("result", JSONObject().put("kind", kind).put("state", state).put("authorityEpoch", epoch)))
        val client = ApprovalHubClient(scope, "admin", PrimaryCheckoutTransport { action, data ->
            assertEquals("Detail", action); assertEquals(primaryId, data.getString("requestId"))
            completed("PRIMARY_DRAIN_REQUESTED", "draining", 7)
        })
        val entry = client.detailTyped(primaryId) as TypedApprovalEntry.PrimaryReplacement
        assertEquals(PrimaryDeviceApprovalKind.Replacement, entry.record.request.kind)
        assertEquals("draining", entry.record.effect.primaryState)
        for (bad in listOf(completed("PRIMARY_SELECTED", "preparing", 7), completed("PRIMARY_DRAIN_REQUESTED", "draining", 8))) {
            val malformed = ApprovalHubClient(scope, "admin", PrimaryCheckoutTransport { _, _ -> bad })
            assertTrue(runCatching { malformed.detailTyped(primaryId) }.isFailure)
        }
    }
    @Test fun permissionChangeOnlySendsOwnDeltaAndVerifiesExactUnionEffect() = runBlocking {
        fun pending() = base(id, "PERMISSION_CHANGE", JSONObject().put("subjectUid", "applicant").put("role", "owner")
            .put("priorPermissions", JSONArray(listOf("receiveStock"))).put("permissionIds", JSONArray(listOf("readSales")))
            .put("expectedGrantRevision", 4))
        val requester = ApprovalHubClient(scope, "applicant", PrimaryCheckoutTransport { action, data ->
            assertEquals("CreatePermissionChange", action)
            assertEquals(setOf("requestId", "permissionIds", "reason"),data.keys().asSequence().toSet())
            pending()
        })
        val request = requester.createPermissionChange(id, setOf(ShopPermission.ReadSales), "Join shop")
        assertEquals(setOf(ShopPermission.ReceiveStock), request.priorPermissions)
        assertEquals(setOf(ShopPermission.ReadSales), request.permissionIds)
        fun completed(revision: Long, permissions: List<String>) = pending().put("status", "APPROVED").put("revision", 2).put("updatedAt", 1001)
            .put("decision", JSONObject().put("byUid", "admin").put("at", 1001).put("reason", ""))
            .put("effect", JSONObject().put("state", "COMPLETED").put("result", JSONObject().put("kind", "PERMISSION_GRANTED")
                .put("role", "owner").put("active", true).put("grantRevision", revision).put("permissions", JSONArray(permissions))))
        val admin = ApprovalHubClient(scope, "admin", PrimaryCheckoutTransport { _, data ->
            assertTrue(!data.has("grant")); completed(5, listOf("readSales", "receiveStock"))
        })
        assertEquals(5L, admin.reviewPermissionChange(id, 1, true, "").resultGrantRevision)
        for (bad in listOf(completed(6, listOf("readSales", "receiveStock")), completed(5,listOf("readSales")),
            completed(5,listOf("checkout","readSales","receiveStock")))) {
            val malformed = ApprovalHubClient(scope, "admin", PrimaryCheckoutTransport { _, _ -> bad })
            assertTrue(runCatching { malformed.detailTyped(id) }.isFailure)
        }
    }

}
