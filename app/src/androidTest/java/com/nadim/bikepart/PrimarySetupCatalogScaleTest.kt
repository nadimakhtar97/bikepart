package com.nadim.bikepart

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PrimarySetupCatalogScaleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun id(n: Long) = UUID(0L, n).toString()
    private fun record(key: String, fields: JSONObject, revision: Long, dependencies: Set<String> = emptySet(),
        deleted: Boolean = false): LiveRecord {
        val stamp = LiveEditStamp(revision + 100, 0, "synthetic-admin", id(revision + 100_000))
        return LiveRecord(key, fields, fields.keys().asSequence().associateWith { stamp } +
            if (deleted) mapOf("\$deleted" to stamp) else emptyMap(), deleted, dependencies)
    }
    private fun product(id: String, category: String, revision: Long, title: String = "Synthetic part", archived: Boolean = false): LiveRecord =
        record("products-$id", JSONObject().put("sku", "BP-${id.uppercase()}").put("title", title)
            .put("description", "").put("priceRupees", "80").put("threshold", JSONObject.NULL).put("archived", archived)
            .put("categoryAttributes", JSONObject().put("categoryId", category).put("attributes", JSONObject())),
            revision, setOf("categories-$category"))
    private fun commit(session: LiveSyncSession, revision: Long, records: List<LiveRecord>, opening: LiveStockInitialization? = null) =
        LiveCommit(session.datasetId, session.epoch, "public", revision, records, "synthetic", "", listOfNotNull(opening))

    @Test fun completeFiftyThousandProductGraphUsesOneMaterializationAndKeepsOpeningEvidence() = runBlocking {
        val dbName = "primary-scale-catalog-${UUID.randomUUID()}.db"
        val dataset = UUID.randomUUID().toString()
        val session = LiveSyncSession(dataset, UUID.randomUUID().toString(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
        val category = id(80_000)
        val started = SystemClock.elapsedRealtime()
        try {
            Shop.open(context, dbName, primarySharedRuntime = true).use { staged ->
                staged.retargetDatasetForSetup(dataset)
                val count = 50_000
                val evidence = PrimarySetupCatalogEvidence(session, "public", count.toLong())
                val heads = ArrayList<SetupCatalogHead>(count + 1)
                heads += SetupCatalogHead(record("categories-$category", JSONObject().put("name", "Synthetic catalog").put("position", "9"), 0), true)
                for (n in 1..count) {
                    val sku = id(n.toLong())
                    val rec = product(sku, category, n.toLong(), "Synthetic part $n")
                    evidence.accept(commit(session, n.toLong(), listOf(rec), LiveStockInitialization(sku, sku, (n % 7).toLong(), n.toLong())))
                    heads += SetupCatalogHead(rec, false)
                }
                val proof = evidence.finish(heads)
                staged.applyTrustedPrimarySetupCatalog(proof) { true }
                assertEquals(count.toLong(), staged.liveSyncAppliedRevision(session))
                val snapshot = staged.snapshot()
                assertEquals(count, snapshot.products.size)
                assertTrue(snapshot.products.all { it.quantity == 0L }) // current stock must still be downloaded
                assertEquals((49_999 % 7).toLong(), staged.openingHistory(id(49_999)).single().quantity)
                assertTrue(staged.openingHistory(id(49_994)).isEmpty()) // 49,994 is divisible by seven
                Log.i("PrimaryCatalogScale", "catalog_products=$count elapsed_ms=${SystemClock.elapsedRealtime() - started}")
            }
        } finally { context.deleteDatabase(dbName) }
        Unit
    }

    @Test fun staleHeadMissingOpeningAndMissingCommitNeverProduceAProof() = runBlocking {
        val dataset = UUID.randomUUID().toString()
        val session = LiveSyncSession(dataset, UUID.randomUUID().toString(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
        val category = id(80_000); val sku = id(1)
        val cat = SetupCatalogHead(record("categories-$category", JSONObject().put("name", "Synthetic catalog"), 0), true)
        val original = product(sku, category, 1)
        val changed = product(sku, category, 2, "Changed")
        val evidence = PrimarySetupCatalogEvidence(session, "public", 2)
        evidence.accept(commit(session, 1, listOf(original), LiveStockInitialization(sku, sku, 3, 100)))
        assertTrue(runCatching { evidence.finish(listOf(cat, SetupCatalogHead(original, false))) }.isFailure)
        evidence.accept(commit(session, 2, listOf(changed)))
        assertTrue(runCatching { evidence.finish(listOf(cat, SetupCatalogHead(original, false))) }.isFailure)
        val complete = PrimarySetupCatalogEvidence(session, "public", 2)
        complete.accept(commit(session, 1, listOf(original), LiveStockInitialization(sku, sku, 3, 100)))
        complete.accept(commit(session, 2, listOf(changed)))
        val proof = complete.finish(listOf(cat, SetupCatalogHead(changed, false)))
        assertEquals(1L, proof.openings.single().revision)
        assertEquals(2L, proof.records.single { it.record.recordKey == "products-$sku" }.revision)
        val missing = PrimarySetupCatalogEvidence(session, "public", 1)
        missing.accept(commit(session, 1, listOf(original)))
        assertTrue(runCatching { missing.finish(listOf(cat, SetupCatalogHead(original, false))) }.isFailure)
        Unit
    }

    @Test fun retiredSelectionsOriginalCustomOwnerAliasTransitionsAndPrivateOpeningCostSurviveSnapshot() = runBlocking {
        val dbName = "primary-setup-audit-${UUID.randomUUID()}.db"
        val dataset = UUID.randomUUID().toString()
        val session = LiveSyncSession(dataset, UUID.randomUUID().toString(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
        val c1 = id(80_001); val c2 = id(80_002); val p1 = id(1); val p2 = id(2)
        val make = id(80_003); val model = id(80_004); val location = id(80_005); val definition = id(80_006); val option = id(80_007)
        fun currentRecord(key: String, fields: JSONObject, rev: Long, deleted: Boolean = false) =
            record(key, fields, rev, liveFieldDependencies(key, fields), deleted)
        fun category(id: String, name: String) = SetupCatalogHead(record("categories-$id", JSONObject().put("name", name), 0), true)
        fun lookup(key: String, name: String, retired: Boolean, rev: Long, parent: Pair<String,String>? = null): LiveRecord {
            val fields = JSONObject().put("name", name).put("retired", retired)
            parent?.let { fields.put(it.first, it.second) }
            return currentRecord(key, fields, rev)
        }
        fun firstProduct(category: String, revision: Long): LiveRecord {
            val fields = product(p1, category, revision, "Original pad", archived = revision > 1).fields
            fields.put("fitments", org.json.JSONArray(listOf(model))).put("locations", org.json.JSONArray(listOf(location)))
            fields.getJSONObject("categoryAttributes").getJSONObject("attributes").put(definition,
                JSONObject().put("choices", org.json.JSONArray(listOf(option))))
            if (revision == 1L) fields.getJSONObject("categoryAttributes").put("historicalAttributes",
                org.json.JSONArray(listOf(JSONObject().put("id", id(80_008)).put("definitionId", definition)
                    .put("value", JSONObject().put("choices", org.json.JSONArray(listOf(option)))))))
            return currentRecord("products-$p1", fields, revision)
        }
        fun alias(target: String, rev: Long) = currentRecord("aliases-${com.nadim.bikepart.shop.liveAliasId("external", "sample-code")}",
            JSONObject().put("namespace", "external").put("code", "sample-code").put("targetKind", "Product").put("targetId", target), rev)
        val evidence = PrimarySetupCatalogEvidence(session, "public", 5)
        val activeMake = lookup("makes-$make", "Synthetic make", false, 1)
        val activeModel = lookup("models-$model", "Synthetic model", false, 1, "makeId" to make)
        val activeLocation = lookup("locations-$location", "Synthetic shelf", false, 1)
        val def = currentRecord("attributes-$definition", JSONObject().put("owner", JSONObject().put("categoryId", c1).put("productId", p1))
            .put("name", "Synthetic option").put("type", "SingleChoice").put("required", false).put("unit", "").put("retired", false), 1)
        val activeOption = lookup("options-$option", "Synthetic selected", false, 1, "definitionId" to definition)
        evidence.accept(commit(session, 1, listOf(activeMake, activeModel, activeLocation, def, activeOption, firstProduct(c1, 1)),
            LiveStockInitialization(p1, p1, 3, 100)))
        evidence.accept(commit(session, 2, listOf(product(p2, c2, 2)), LiveStockInitialization(p2, p2, 0, 101)))
        evidence.accept(commit(session, 3, listOf(alias(p1, 3))))
        val retiredModel = lookup("models-$model", "Synthetic model", true, 4, "makeId" to make)
        val retiredLocation = lookup("locations-$location", "Synthetic shelf", true, 4)
        val retiredOption = lookup("options-$option", "Synthetic selected", true, 4, "definitionId" to definition)
        val moved = firstProduct(c2, 4)
        val finalAlias = alias(p2, 4)
        evidence.accept(commit(session, 4, listOf(retiredModel, retiredLocation, retiredOption, moved, finalAlias)))
        val deleted = currentRecord("products-$p2", JSONObject(), 5, deleted = true)
        evidence.accept(commit(session, 5, listOf(deleted)))
        val proof = evidence.finish(listOf(category(c1, "First"), category(c2, "Second")) +
            listOf(activeMake, retiredModel, retiredLocation, def, retiredOption, moved, finalAlias, deleted).map { SetupCatalogHead(it, false) })
        val cost = currentRecord("openingCosts-$p1", JSONObject().put("openingOperationId", p1).put("buyingPrice", "22"), 1)
        val deletedCost = currentRecord("productCosts-$p2", JSONObject().put("buyingPrice", "15"), 1)
        val privateEvidence = PrimarySetupCatalogEvidence(session, "private", 1)
        privateEvidence.accept(LiveCommit(session.datasetId, session.epoch, "private", 1, listOf(cost, deletedCost), "synthetic", ""))
        val privateProof = privateEvidence.finish(listOf(SetupCatalogHead(cost, false), SetupCatalogHead(deletedCost, false)))
        try {
            Shop.open(context, dbName, primarySharedRuntime = true).use { staged ->
                staged.retargetDatasetForSetup(dataset)
                staged.applyTrustedPrimarySetupCatalog(proof) { true }
                staged.applyTrustedPrimarySetupCatalog(privateProof) { true }
                val snapshot = staged.snapshot()
                val retained = snapshot.products.single { it.id == p1 }
                assertEquals(c2, retained.categoryId)
                assertTrue(retained.archived)
                assertEquals(setOf(model), retained.modelIds)
                assertEquals(setOf(location), retained.locationIds)
                assertEquals(com.nadim.bikepart.shop.AttributeValue.Choices(setOf(option)), retained.attributes[definition])
                assertEquals(c1, snapshot.attributes.single { it.id == definition }.categoryId)
                assertEquals(1, retained.historicalAttributes.size)
                assertTrue(snapshot.products.single { it.id == p2 }.deleted)
                assertEquals(15L, snapshot.products.single { it.id == p2 }.buyingPriceRupees)
                assertEquals(22L, staged.openingHistory(p1).single().buyingPriceRupees)
                val audit = staged.restoreHistory().barcodeAssignments
                assertEquals(2, audit.size)
                assertEquals(p1, audit[0].targetId)
                assertEquals(p1, audit[1].previousTargetId)
                assertEquals(p2, audit[1].targetId)
                assertEquals(5L, staged.liveSyncAppliedRevision(session))
                assertEquals(1L, staged.liveSyncAppliedRevision(session, "private"))
            }
        } finally { context.deleteDatabase(dbName) }
        Unit
    }

}
