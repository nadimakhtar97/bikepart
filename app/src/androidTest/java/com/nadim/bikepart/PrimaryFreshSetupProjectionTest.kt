package com.nadim.bikepart

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.BalanceRow
import com.nadim.bikepart.shop.ProductRow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.PrimaryCheckoutClient
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import com.nadim.bikepart.sync.PrimaryFreshSetupProjection
import com.nadim.bikepart.sync.PrimarySetupStageIdentity
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.primaryHistoryAudience
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Synthetic local-only ledger fixtures deliberately seed state before binding authority.
// Keep fixture mode explicit; real shared activation is verified in PrimaryCheckoutCallableEmulatorTest.
class PrimaryFreshSetupProjectionTest {
    private val member = ShopMembership("synthetic-reader", ShopRole.Staff, emptySet())
    private fun id(index: Int) = "00000000-0000-4000-8000-${index.toString().padStart(12, '0')}"
    private fun status(sequence: Long, state: String = "active") = JSONObject().put("state", state)
        .put("primaryInstallationId", "a".repeat(64)).put("authorityEpoch", 1L).put("lastConfirmedSequence", sequence)

    /** A 50k catalog exercises real Room pages, durable cursor resume, a
     * synthetic transport constrained to the real server's wire contract. */
    @Test fun fiftyThousandHeadsResumeWithoutWholeCatalogRewrite(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "primary-fresh-scale-" + UUID.randomUUID() + ".db"
        val size = 50_000
        try {
            val start = android.os.SystemClock.elapsedRealtime()
            val scope = Shop.open(context, name, primarySharedRuntime = false).use { shop ->
                val category = shop.snapshot().categories.first().id
                val db = Shop.openDatabase(context, name)
                try {
                    db.withTransaction {
                        for (i in 1..size) {
                            db.dao().insertProduct(ProductRow(id(i), "BP-${id(i)}", "Synthetic part $i", category, "", 10L))
                            db.dao().insertBalance(BalanceRow(id(i), 0L))
                        }
                    }
                } finally { db.close() }
                PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
            }
            var snapshotCalls = 0
            var interrupt = true
            val client = PrimaryCheckoutClient(scope, member.uid) { action, data ->
                when (action) {
                    "AuthorityStatus" -> status(size.toLong())
                    "StockSnapshotPage" -> {
                        val cursor = if (data.isNull("afterProductId")) null else data.getString("afterProductId")
                        val after = cursor?.takeLast(12)?.toInt() ?: 0
                        assertEquals(200, data.getInt("limit"))
                        assertEquals(if (after == 0) null else size.toLong(),
                            if (data.isNull("snapshotSequence")) null else data.getLong("snapshotSequence"))
                        snapshotCalls++
                        if (interrupt && snapshotCalls == 2) throw CancellationException("synthetic interruption")
                        val end = minOf(size, after + 200)
                        val heads = JSONArray()
                        for (i in after+1..end) heads.put(JSONObject().put("schemaVersion", 1)
                            .put("datasetId", scope.datasetId).put("liveEpoch", scope.liveEpoch).put("authorityEpoch", 1L)
                            .put("productId", id(i)).put("operationId", id(i)).put("revision", i.toLong())
                            .put("onHand", (i % 7).toString()))
                        JSONObject().put("authorityEpoch", 1L).put("snapshotSequence", size.toLong())
                            .put("lastConfirmedSequence", size.toLong()).put("afterProductId", cursor ?: JSONObject.NULL)
                            .put("nextProductId", id(end)).put("done", end == size).put("stockHeads", heads)
                    }
                    else -> error("Unexpected $action during stock-only setup")
                }
            }
            val setup = PrimaryFreshSetupProjection(client, member)
            Shop.open(context, name, primarySharedRuntime = false).use { shop ->
                assertTrue(runCatching { setup.downloadStock(shop, client.status()) { true } }.exceptionOrNull() is CancellationException)
                assertEquals(id(200), shop.primaryStockSnapshotProgress(scope, 1L)?.lastProductId)
            }
            interrupt = false
            Shop.open(context, name, primarySharedRuntime = false).use { shop ->
                assertEquals(size.toLong(), setup.downloadStock(shop, client.status()) { true })
                assertEquals(251, snapshotCalls) // 250 successful pages, one interrupted request
                shop.requirePrimarySetupStock(scope, 1L, size.toLong())
                val rebindStarted = android.os.SystemClock.elapsedRealtime()
                val replacement = com.nadim.bikepart.sync.PrimaryAuthorityStatus("preparing", "b".repeat(64), 2L, size.toLong())
                assertTrue(runCatching { shop.rebindPrimaryFollower(scope, replacement.copy(lastConfirmedSequence = size.toLong()-1), member) { true } }.isFailure)
                shop.rebindPrimaryFollower(scope, replacement, member) { true }
                assertEquals(size.toLong(), shop.primaryProjectionSequence(scope, 2L))
                shop.requirePrimarySetupStock(scope, 2L, size.toLong())
                assertEquals(251, snapshotCalls)
                assertTrue(runCatching { shop.primaryProjectionSequence(scope, 1L) }.isFailure)
                android.util.Log.i("PrimarySetupScale", "rebind_products=$size elapsedMs=${android.os.SystemClock.elapsedRealtime()-rebindStarted}")
                val db = Shop.openDatabase(context, name)
                try {
                    val rows = db.dao().checkoutBalances(listOf(id(1), id(200), id(size)))
                    assertEquals(mapOf(id(1) to 1L, id(200) to 4L, id(size) to 6L),
                        rows.associate { it.productId to it.quantity })
                } finally { db.close() }
            }
            android.util.Log.i("PrimarySetupScale", "products=$size pages=$snapshotCalls elapsedMs=${android.os.SystemClock.elapsedRealtime()-start}")
        } finally { context.deleteDatabase(name) }
    }

    @Test fun missingHeadAndChangedAuthorityNeverBecomeReady() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "primary-fresh-incomplete-" + UUID.randomUUID() + ".db"
        try {
            Shop.open(context, name, primarySharedRuntime = false).use { shop ->
                val category = shop.snapshot().categories.first().id
                shop.createProduct("Synthetic part", category, "", "0", "5")
                val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
                val client = PrimaryCheckoutClient(scope, member.uid) { action, _ ->
                    when (action) {
                        "AuthorityStatus" -> status(0L)
                        "StockSnapshotPage" -> JSONObject().put("authorityEpoch", 1L).put("snapshotSequence", 0L)
                            .put("lastConfirmedSequence", 0L).put("afterProductId", JSONObject.NULL)
                            .put("nextProductId", JSONObject.NULL).put("done", true).put("stockHeads", JSONArray())
                        else -> error("Missing heads should stop immediately")
                    }
                }
                assertTrue(runCatching { PrimaryFreshSetupProjection(client, member).load(shop) { true } }.isFailure)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun audienceHistoryIsBoundedAndFinalStatusMustMatch() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "primary-fresh-history-" + UUID.randomUUID() + ".db"
        try {
            Shop.open(context, name, primarySharedRuntime = false).use { shop ->
                val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
                val audience = primaryHistoryAudience(member)
                var historyCalls = 0
                var wrongAuthority = false
                val client = PrimaryCheckoutClient(scope, member.uid) { action, data ->
                    when (action) {
                        "AuthorityStatus" -> status(1_000L).also { if (wrongAuthority) it.put("primaryInstallationId", "b".repeat(64)) }
                        "StockSnapshotPage" -> JSONObject().put("authorityEpoch", 1L).put("snapshotSequence", 1_000L)
                            .put("lastConfirmedSequence", 1_000L).put("afterProductId", JSONObject.NULL)
                            .put("nextProductId", JSONObject.NULL).put("done", true).put("stockHeads", JSONArray())
                        "HistoryPage" -> {
                            val after = data.getLong("afterSequence")
                            assertEquals(20, data.getInt("limit"))
                            assertEquals(if (after == 0L) null else audience, if (data.isNull("audienceKey")) null else data.getString("audienceKey"))
                            historyCalls++
                            val next = minOf(after + 20L, 1_000L)
                            val rows = JSONArray()
                            for (i in after+1..next) rows.put(JSONObject().put("sequence", i).put("authorityEpoch", 1L).put("kind", "hidden"))
                            JSONObject().put("authorityEpoch", 1L).put("audienceKey", audience).put("afterSequence", after)
                                .put("nextSequence", next).put("lastConfirmedSequence", 1_000L).put("entries", rows)
                        }
                        else -> error("Unexpected $action")
                    }
                }
                val setup = PrimaryFreshSetupProjection(client, member)
                val proof = setup.load(shop) { true }
                assertEquals(50, historyCalls)
                assertEquals(1_000L, shop.primaryHistorySequence(scope, 1L, member))
                setup.recheck(shop, proof) { true }
                wrongAuthority = true
                assertTrue(runCatching { setup.recheck(shop, proof) { true } }.isFailure)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun durableStageIdentityChangesWithExactGrantCatalogAndAuthorityButNotSaleSequence() = runBlocking {
        val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", UUID.randomUUID().toString(), UUID.randomUUID().toString(), 2L)
        var sequence = 4L
        var epoch = 1L
        var selected = "a".repeat(64)
        val client = PrimaryCheckoutClient(scope, member.uid) { action, _ ->
            check(action == "AuthorityStatus")
            status(sequence).put("authorityEpoch", epoch).put("primaryInstallationId", selected)
        }
        val setup = PrimaryFreshSetupProjection(client, member)
        val first = setup.stageIdentity(8L, 0L) { true }
        assertTrue(PrimarySetupStageIdentity.ownedName.matches(first.name()))
        sequence = 5L
        assertEquals(first.name(), setup.stageIdentity(8L, 0L) { true }.name())
        assertTrue(first.name() != setup.stageIdentity(9L, 0L) { true }.name())
        val newGrant = member.copy(permissions = setOf(ShopPermission.ReadSales))
        assertTrue(first.name() != PrimaryFreshSetupProjection(client, newGrant).stageIdentity(8L, 0L) { true }.name())
        selected = "b".repeat(64)
        assertTrue(first.name() != setup.stageIdentity(8L, 0L) { true }.name())
        selected = "a".repeat(64); epoch = 2L
        assertTrue(first.name() != setup.stageIdentity(8L, 0L) { true }.name())
        Unit
    }


    @Test fun historyAcrossAuthorityEpochsPreservesOriginalMovementEpochAndDoesNotChangeCurrentBalance() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "primary-cross-epoch-history-${UUID.randomUUID()}.db"
        val admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
        try {
            Shop.open(context, name, primarySharedRuntime = false).use { shop ->
                val category = shop.snapshot().categories.first().id
                val product = shop.createProduct("Synthetic epoch part", category, "", "10", "20", buyingPriceRupees = "17")
                val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
                val audience = primaryHistoryAudience(admin)
                fun movement(kind: String, sequence: Long, authorityEpoch: Long, before: String, after: String, quantity: String): JSONObject {
                    val operation = UUID.randomUUID().toString()
                    val payload = JSONObject().put("schemaVersion", 1).put("kind", kind).put("operationId", operation)
                        .put("productId", product).put("before", before).put("after", after).put("quantity", quantity)
                        .put("recordedAt", "100").apply {
                            if (kind == "correction") put("correctionKind", "Damage").put("reason", "Synthetic damage")
                            else put("unitCostRupees", "7")
                        }.toString()
                    return JSONObject().put("sequence", sequence).put("authorityEpoch", authorityEpoch).put("kind", kind)
                        .put("operationId", operation).put("payload", payload).put("payloadSha256", com.nadim.bikepart.sync.secondaryPayloadHash(payload))
                }
                val rows = JSONArray().put(movement("arrival", 1L, 1L, "8", "10", "2"))
                    .put(movement("correction", 2L, 2L, "10", "9", "1"))
                val body = JSONObject().put("authorityEpoch", 2L).put("audienceKey", audience).put("afterSequence", 0L)
                    .put("nextSequence", 2L).put("lastConfirmedSequence", 2L).put("entries", rows)
                val page = com.nadim.bikepart.sync.PrimaryHistoryPage.read(body, scope, 2L, 0L, null, 20)
                assertEquals(2L, shop.applyPrimaryHistoryPage(page, admin) { true })
                val history = shop.restoreHistory()
                assertEquals(1L, history.arrivals.single().authorityEpoch)
                assertEquals(2L, history.corrections.single().authorityEpoch)
                assertEquals(7L, history.arrivals.single().unitCostRupees)
                assertEquals(17L, shop.snapshot().products.single().buyingPriceRupees)
                assertEquals(10L, shop.snapshot().products.single().quantity)
                assertEquals(2L, shop.primaryHistorySequence(scope, 2L, admin))
                rows.getJSONObject(1).put("authorityEpoch", 3L)
                assertTrue(runCatching { com.nadim.bikepart.sync.PrimaryHistoryPage.read(body, scope, 2L, 0L, null, 20) }.isFailure)
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun partialReceiptHeadWithoutCursorRestartsOnlyReadOnlyProjectionAfterHandoff() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "primary-partial-rebind-" + UUID.randomUUID() + ".db"
        try {
            Shop.open(context, name, primarySharedRuntime = false).use { shop ->
                val product = shop.createProduct("Synthetic part", shop.snapshot().categories.first().id, "", "5", "10")
                val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
                val db = Shop.openDatabase(context, name)
                try {
                    db.dao().putPrimaryStockProjection(com.nadim.bikepart.shop.PrimaryStockProjectionRow(product,
                        scope.projectId, scope.shopId, scope.datasetId, scope.liveEpoch, scope.checkoutFence, 1L, 2L, 5L,
                        UUID.randomUUID().toString()))
                } finally { db.close() }
                shop.rebindPrimaryFollower(scope, com.nadim.bikepart.sync.PrimaryAuthorityStatus("preparing", "b".repeat(64), 2L, 3L), member) { true }
                assertEquals(5L, shop.snapshot().products.single().quantity)
                assertEquals(null, shop.primaryStockSnapshotProgress(scope, 2L))
                val reopened = Shop.openDatabase(context, name)
                try { assertTrue(reopened.dao().primaryStockProjections(listOf(product)).isEmpty()) } finally { reopened.close() }
            }
        } finally { context.deleteDatabase(name) }
    }

}
