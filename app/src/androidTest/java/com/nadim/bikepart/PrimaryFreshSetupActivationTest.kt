package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.RestoreBoundary
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.PrimaryCheckoutClient
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import com.nadim.bikepart.sync.PrimaryFreshSetupProjection
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.primaryHistoryAudience
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Synthetic local-only ledger fixtures deliberately seed state before binding authority.
// Keep fixture mode explicit; real shared activation is verified in PrimaryCheckoutCallableEmulatorTest.
class PrimaryFreshSetupActivationTest {
    @Test fun onlyVerifiedIsolatedStageCanFlipAndPreserveFollowerCursors(): Unit = runBlocking {
        withTimeout(60_000) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val targetName = "primary-setup-target-${UUID.randomUUID()}.db"
        val stageName = "primary-setup-stage-${UUID.randomUUID()}.db"
        val member = ShopMembership("synthetic-reader", ShopRole.Staff, emptySet())
        try {
            Shop.open(context, stageName, primarySharedRuntime = false).use { stage ->
                val id = stage.createProduct("Synthetic pad", stage.snapshot().categories.first().id, "", "0", "20")
                val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", stage.datasetId(), UUID.randomUUID().toString(), 0L)
                stage.applySetupCatalogBaseline("public", emptyList(), LiveSyncSession(scope.datasetId, scope.liveEpoch, member))
                var changed = false
                fun client(actor: ShopMembership) = PrimaryCheckoutClient(scope, actor.uid) { action, _ ->
                    when (action) {
                        "AuthorityStatus" -> JSONObject().put("state", "active").put("primaryInstallationId", (if (changed) "b" else "a").repeat(64))
                            .put("authorityEpoch", 1L).put("lastConfirmedSequence", 1L)
                        "StockSnapshotPage" -> JSONObject().put("authorityEpoch", 1L).put("snapshotSequence", 1L)
                            .put("lastConfirmedSequence", 1L).put("afterProductId", JSONObject.NULL)
                            .put("nextProductId", id).put("done", true).put("stockHeads", JSONArray().put(JSONObject()
                                .put("schemaVersion", 1).put("datasetId", scope.datasetId).put("liveEpoch", scope.liveEpoch)
                                .put("authorityEpoch", 1L).put("productId", id).put("operationId", id).put("revision", 1L).put("onHand", "7")))
                        "HistoryPage" -> JSONObject().put("authorityEpoch", 1L).put("audienceKey", primaryHistoryAudience(actor))
                            .put("afterSequence", 0L).put("nextSequence", 1L).put("lastConfirmedSequence", 1L)
                            .put("entries", JSONArray().put(JSONObject().put("sequence", 1L).put("authorityEpoch", 1L).put("kind", "hidden")))
                        else -> error("Unexpected $action")
                    }
                }
                val setup = PrimaryFreshSetupProjection(client(member), member)
                val proof = setup.load(stage) { true }
                val other = member.copy(uid = "other-reader")
                assertTrue(runCatching { PrimaryFreshSetupProjection(client(other), other).load(stage) { true } }.isFailure)
                Shop.open(context, targetName, primarySharedRuntime = false).use { target ->
                    assertTrue(target.isUnsetLocalSeed())
                    // A changed authority at the actual journal boundary must
                    // leave the old placeholder active, not a half-installed copy.
                    assertTrue(runCatching {
                        target.activateTrustedPrimarySetup(stage, proof, member, 0L, 0L,
                            verifyImmediatelyBeforeFlip = { setup.recheck(stage, proof) { true } },
                            boundary = { if (it == RestoreBoundary.RootPrepared) changed = true })
                    }.isFailure)
                    assertTrue(target.isUnsetLocalSeed())
                    changed = false
                    target.activateTrustedPrimarySetup(stage, proof, member, 0L, 0L,
                        verifyImmediatelyBeforeFlip = { setup.recheck(stage, proof) { true } })
                }
                Shop.open(context, targetName, primarySharedRuntime = false).use { reopened ->
                    assertEquals(scope.datasetId, reopened.datasetId())
                    assertEquals(7L, reopened.snapshot().products.single().quantity)
                    assertEquals(1L, reopened.primaryProjectionSequence(scope, 1L))
                    assertEquals(1L, reopened.primaryHistorySequence(scope, 1L, member))
                    assertTrue(reopened.primaryLocalAuthority() == null)
                    assertTrue(reopened.restoreOrigin() == null)
                    assertTrue(reopened.salesForTest().isEmpty())
                }
            }
        } finally {
            context.deleteDatabase(targetName)
            context.deleteDatabase(stageName)
        }
        }
    }
}
