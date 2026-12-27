package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.room.withTransaction
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.*
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveFindingApplyTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun id() = UUID.randomUUID().toString()
    private suspend fun fixture(action: suspend (Shop, String, LiveSyncSession, Product) -> Unit) {
        val name = "finding-apply-${id()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val product = shop.createProduct("Synthetic finding pad", category, "", "3", "80")
            val session = LiveSyncSession(shop.snapshot().datasetId, id(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            action(shop, name, session, shop.snapshot().products.single { it.id == product })
        } } finally { context.deleteDatabase(name) }
    }
    private fun fields(p: Product) = JSONObject().put("sku", p.sku).put("title", p.title)
        .put("description", p.description).put("priceRupees", p.priceRupees.toString())
        .put("threshold", JSONObject.NULL).put("archived", false)
        .put("categoryAttributes", JSONObject().put("categoryId", p.categoryId).put("attributes", JSONObject()).put("historicalAttributes", JSONArray()))
    private fun lookup(name: String) = JSONObject().put("name", name).put("retired", false)
    private fun record(key: String, fields: JSONObject, time: Long = 1, deleted: Boolean = false): JSONObject {
        val stamp = JSONObject().put("editedAtMillis", time.toString()).put("counter", "0").put("actorId", "synthetic-console").put("operationId", id())
        return JSONObject().put("recordKey", key).put("fields", fields).put("deleted", deleted)
            .put("stamps", JSONObject().apply { fields.keys().forEach { put(it, stamp) }; if (deleted) put("\$deleted", stamp) })
            .put("dependencies", JSONArray(liveFieldDependencies(key, fields).sorted()))
    }
    private fun commit(s: LiveSyncSession, revision: Long, vararg records: JSONObject): String {
        val deps = records.flatMap { r -> val a = r.getJSONArray("dependencies"); (0 until a.length()).map { a.getString(it) } }.distinct().sorted()
        val body = JSONObject().put("schemaVersion", 2).put("datasetId", s.datasetId).put("epoch", s.epoch)
            .put("revision", revision).put("operationId", id()).put("audience", "public").put("complete", true)
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(records.toList())))))
            .put("dependencies", JSONArray(deps))
        return body.put("digest", LocalBackup.hash(canonicalLiveJson(body).toByteArray(Charsets.UTF_8))).toString()
    }
    private fun scalar(name: String, sql: String): Long = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery(sql, null).use { rows -> assertTrue(rows.moveToFirst()); rows.getLong(0) }
    }
    private fun checkFk(name: String) { SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery("PRAGMA foreign_key_check", null).use { assertFalse(it.moveToFirst()) }
    } }

    // Supplemental post-change coverage: these exercise the shared projection added by the RED/GREEN tracers above.
    // Lookup rename has no public Shop command yet; seed its real business row and
    // immutable capture together through the same Room queue helper, not a mocked projection.
    private suspend fun pendingRename(shop: Shop, name: String, session: LiveSyncSession, key: String, text: String) {
        val before = shop.snapshot()
        val lookupId = key.substringAfter('-')
        val after = if (key.startsWith("makes-")) before.copy(makes = before.makes.map { if (it.id == lookupId) it.copy(name = text) else it })
            else before.copy(locations = before.locations.map { if (it.id == lookupId) it.copy(name = text) else it })
        val db = Shop.openDatabase(context, name)
        try { db.withTransaction {
            val dao = db.dao()
            if (key.startsWith("makes-")) dao.updateMake(dao.makes().single { it.id == lookupId }.copy(name = text, normalizedName = LookupNames.key(text)))
            else dao.updateLocation(dao.locations().single { it.id == lookupId }.copy(name = text, normalizedName = LookupNames.key(text)))
            dao.queueLiveProductEdit(before, after, session.member.uid, id(), includePrivateCost = false)
        } } finally { db.close() }
    }
    @Test fun fullSetsClearIndependentlyOmittedFieldsPreserveAndOlderSetsLose() = runBlocking { fixture { shop, name, session, p ->
        val make = shop.createMake("Synthetic set make")
        val model = shop.createModel(make, "Synthetic set model")
        val location = shop.createLocation("Synthetic set shelf")
        val queued = scalar(name, "SELECT COUNT(*) FROM live_sync_outbox")
        shop.stageLiveCommit(commit(session, 1, record("products-${p.id}", fields(p)
            .put("fitments", JSONArray(listOf(model))).put("locations", JSONArray(listOf(location))))), session) { true }
        shop.stageLiveCommit(commit(session, 2, record("products-${p.id}", fields(p).put("fitments", JSONArray()), 2)), session) { true }
        assertTrue(shop.snapshot().products.single().modelIds.isEmpty())
        assertEquals(setOf(location), shop.snapshot().products.single().locationIds)
        shop.stageLiveCommit(commit(session, 3, record("products-${p.id}", fields(p).put("locations", JSONArray()), 3)), session) { true }
        assertTrue(shop.snapshot().products.single().locationIds.isEmpty())
        shop.stageLiveCommit(commit(session, 4, record("products-${p.id}", fields(p).put("fitments", JSONArray(listOf(model)))
            .put("locations", JSONArray(listOf(location))), 1)), session) { true }
        Shop.open(context, name).use { reopened ->
            assertTrue(reopened.snapshot().products.single().modelIds.isEmpty())
            assertTrue(reopened.snapshot().products.single().locationIds.isEmpty())
            assertEquals(p.quantity, reopened.snapshot().products.single().quantity)
            assertEquals(4L, reopened.liveSyncAppliedRevision(session))
        }
        assertEquals(queued, scalar(name, "SELECT COUNT(*) FROM live_sync_outbox"))
        checkFk(name)
    } }

    @Test fun newerPendingFitmentsOverlayIndependentlyAndAcknowledgmentsReprojectBothSets() = runBlocking { fixture { shop, name, session, p ->
        val make = shop.createMake("Synthetic overlay make")
        val firstModel = shop.createModel(make, "Synthetic first overlay model")
        val secondModel = shop.createModel(make, "Synthetic second overlay model")
        val location = shop.createLocation("Synthetic overlay shelf")
        shop.stageLiveCommit(commit(session, 1, record("products-${p.id}", fields(p).put("fitments", JSONArray()).put("locations", JSONArray()))), session) { true }
        val path = "shops/synthetic-apply"
        assertTrue(shop.enrollLiveProductEdits(path, session) { true })
        shop.writeCatalog(session.member.uid) { editProduct(p.id, p.title, p.categoryId, p.description, modelIds = setOf(firstModel)) }
        val first = shop.liveProductOutbox(session).single()
        shop.writeCatalog(session.member.uid) { editProduct(p.id, p.title, p.categoryId, p.description, modelIds = setOf(secondModel)) }
        val second = shop.liveProductOutbox(session).single { it.operationId != first.operationId }
        shop.stageLiveCommit(commit(session, 2, record("products-${p.id}", fields(p).put("fitments", JSONArray())
            .put("locations", JSONArray(listOf(location))), 2)), session) { true }
        assertEquals(setOf(secondModel), shop.snapshot().products.single().modelIds)
        assertEquals(setOf(location), shop.snapshot().products.single().locationIds)
        assertTrue(shop.acknowledgeLiveProduct(first, path, session, 2) { true })
        assertEquals(setOf(secondModel), shop.snapshot().products.single().modelIds)
        assertEquals(second.operationId, shop.liveProductOutbox(session).single().operationId)
        assertTrue(shop.acknowledgeLiveProduct(second, path, session, 2) { true })
        assertTrue(shop.snapshot().products.single().modelIds.isEmpty())
        assertEquals(setOf(location), shop.snapshot().products.single().locationIds)
        assertEquals(0L, scalar(name, "SELECT COUNT(*) FROM live_sync_outbox"))
        assertEquals(p.quantity, shop.snapshot().products.single().quantity)
        checkFk(name)
    } }

    @Test fun missingFindingDependencyStagesWholeGraphBeforeAnyBusinessWrites() = runBlocking { fixture { shop, name, session, p ->
        val location = id(); val missing = id()
        val before = shop.snapshot()
        val payload = commit(session, 1,
            record("locations-$location", lookup("Synthetic must not partially appear")),
            record("products-${p.id}", fields(p).put("title", "Synthetic must not partially rename")
                .put("fitments", JSONArray(listOf(missing))).put("locations", JSONArray(listOf(location)))))
        assertFalse(shop.stageLiveCommit(payload, session) { true })
        Shop.open(context, name).use { reopened ->
            assertEquals(before, reopened.snapshot())
            assertEquals(0L, reopened.liveSyncAppliedRevision(session))
            assertFalse(reopened.stageLiveCommit(payload, session) { true })
        }
        assertEquals(1L, scalar(name, "SELECT COUNT(*) FROM live_sync_inbox WHERE revision=1"))
        assertEquals(1L, scalar(name, "SELECT COUNT(*) FROM live_sync_errors WHERE messageCode='waiting-dependency' AND retryState='waiting'"))
        assertEquals(0L, scalar(name, "SELECT COUNT(*) FROM live_record_versions"))
        checkFk(name)
    } }

    @Test fun acceptedLookupNamesCannotBeHiddenByPendingRename() = runBlocking { fixture { shop, name, session, _ ->
        val make = shop.createMake("Synthetic accepted reserved make")
        shop.stageLiveCommit(commit(session, 1, record("makes-$make", lookup("Synthetic accepted reserved make"))), session) { true }
        pendingRename(shop, name, session, "makes-$make", "Synthetic optimistic renamed make")
        val before = shop.snapshot()
        val failure = runCatching { shop.stageLiveCommit(commit(session, 2,
            record("makes-${id()}", lookup("synthetic accepted reserved make"), 2)), session) { true } }.exceptionOrNull()
        assertEquals("duplicate-make-name", failure?.message)
        assertEquals(before, shop.snapshot())
        assertEquals(1L, shop.liveSyncAppliedRevision(session))
    } }

    @Test fun validAcceptedLookupNamesWaitForConflictingOptimisticNames() = runBlocking { fixture { shop, name, session, _ ->
        val location = shop.createLocation("Synthetic accepted original shelf")
        shop.stageLiveCommit(commit(session, 1, record("locations-$location", lookup("Synthetic accepted original shelf"))), session) { true }
        pendingRename(shop, name, session, "locations-$location", "Synthetic optimistic shelf collision")
        val before = shop.snapshot()
        assertFalse(shop.stageLiveCommit(commit(session, 2,
            record("locations-${id()}", lookup("synthetic optimistic shelf collision"), 2)), session) { true })
        assertEquals(before, shop.snapshot())
        assertEquals(1L, shop.liveSyncAppliedRevision(session))
        assertEquals(1L, scalar(name, "SELECT COUNT(*) FROM live_sync_errors WHERE messageCode='pending-uniqueness-conflict' AND retryState='waiting'"))
        checkFk(name)
    } }

    @Test fun retiredLocationBlocksNewSelectionButNamesRemainReservedAndModelsAreNamespaced() = runBlocking { fixture { shop, name, session, p ->
        val make = shop.createMake("Synthetic namespace make one")
        val otherMake = shop.createMake("Synthetic namespace make two")
        shop.createModel(make, "Synthetic shared model name")
        val otherModel = id()
        val location = shop.createLocation("Synthetic retired reserved shelf")
        shop.retireLocation(location)
        assertTrue(shop.stageLiveCommit(commit(session, 1,
            record("models-$otherModel", lookup("Synthetic shared model name").put("makeId", otherMake))), session) { true })
        assertEquals(otherMake, shop.snapshot().models.single { it.id == otherModel }.makeId)
        val failure = runCatching { shop.stageLiveCommit(commit(session, 2,
            record("products-${p.id}", fields(p).put("locations", JSONArray(listOf(location))), 2)), session) { true } }.exceptionOrNull()
        assertEquals("retired-location-selection", failure?.message)
        val collision = runCatching { shop.stageLiveCommit(commit(session, 2,
            record("locations-${id()}", lookup("synthetic retired reserved shelf"), 2)), session) { true } }.exceptionOrNull()
        assertEquals("duplicate-location-name", collision?.message)
        checkFk(name)
    } }

    @Test fun remoteRetirementStagesAnInvalidPendingSelectionWithoutBusinessWrites() = runBlocking { fixture { shop, name, session, p ->
        val make = shop.createMake("Synthetic pending retirement make")
        val model = shop.createModel(make, "Synthetic pending retirement model")
        shop.stageLiveCommit(commit(session, 1, record("products-${p.id}", fields(p).put("fitments", JSONArray()))), session) { true }
        shop.writeCatalog(session.member.uid) { editProduct(p.id, p.title, p.categoryId, p.description, modelIds = setOf(model)) }
        val before = shop.snapshot()
        assertFalse("A valid accepted retirement must wait for resolution of an incompatible optimistic selection",
            shop.stageLiveCommit(commit(session, 2, record("makes-$make", lookup("Synthetic pending retirement make").put("retired", true), 2)), session) { true })
        assertEquals(before, shop.snapshot())
        assertEquals(1L, shop.liveSyncAppliedRevision(session))
        assertEquals(1L, scalar(name, "SELECT COUNT(*) FROM live_sync_inbox WHERE revision=2"))
        assertEquals(1L, scalar(name, "SELECT COUNT(*) FROM live_sync_errors WHERE messageCode='pending-retired-selection-conflict' AND retryState='waiting'"))
    } }

    @Test fun optimisticSelectionIsNotEvidenceForAcceptedRetiredSelection() = runBlocking { fixture { shop, name, session, p ->
        val make = shop.createMake("Synthetic evidence make")
        val model = shop.createModel(make, "Synthetic evidence model")
        shop.stageLiveCommit(commit(session, 1,
            record("products-${p.id}", fields(p).put("fitments", JSONArray()).put("locations", JSONArray()))), session) { true }
        shop.writeCatalog(session.member.uid) { editProduct(p.id, p.title, p.categoryId, p.description, modelIds = setOf(model)) }
        assertEquals(setOf(model), shop.snapshot().products.single().modelIds)
        assertEquals(1L, scalar(name, "SELECT COUNT(*) FROM live_sync_outbox"))
        val before = shop.snapshot()
        val failure = runCatching { shop.stageLiveCommit(commit(session, 2,
            record("products-${p.id}", fields(p).put("fitments", JSONArray(listOf(model))), 2),
            record("makes-$make", lookup("Synthetic evidence make").put("retired", true), 2)), session) { true } }.exceptionOrNull()
        assertEquals("A pending selection is not previous accepted evidence", "retired-model-selection", failure?.message)
        assertEquals(before, shop.snapshot())
        assertEquals(1L, shop.liveSyncAppliedRevision(session))
    } }

    @Test fun modelCannotMoveToAnotherMake() = runBlocking { fixture { shop, _, session, _ ->
        val first = shop.createMake("Synthetic first make")
        val second = shop.createMake("Synthetic second make")
        val model = shop.createModel(first, "Synthetic fixed model")
        val before = shop.snapshot()
        val failure = runCatching { shop.stageLiveCommit(commit(session, 1,
            record("models-$model", lookup("Synthetic fixed model").put("makeId", second))), session) { true } }.exceptionOrNull()
        assertEquals("immutable-model-make", failure?.message)
        assertEquals(before, shop.snapshot())
        assertEquals(0L, shop.liveSyncAppliedRevision(session))
    } }

    @Test fun normalizedLookupCollisionsAreRejectedBeforeSql() = runBlocking {
        for (family in listOf("makes", "models", "locations")) fixture { shop, name, session, _ ->
            val make = shop.createMake("Synthetic reserved make")
            shop.createModel(make, "Synthetic reserved model")
            shop.createLocation("Synthetic reserved shelf")
            val value = when (family) {
                "makes" -> lookup("synthetic reserved make")
                "models" -> lookup("synthetic reserved model").put("makeId", make)
                else -> lookup("synthetic reserved shelf")
            }
            val before = shop.snapshot()
            val failure = runCatching { shop.stageLiveCommit(commit(session, 1, record("$family-${id()}", value)), session) { true } }.exceptionOrNull()
            val code = when (family) { "makes" -> "duplicate-make-name"; "models" -> "duplicate-model-name"; else -> "duplicate-location-name" }
            assertEquals("$family must fail normalized preflight rather than a SQL constraint", code, failure?.message)
            assertEquals(before, shop.snapshot())
            assertEquals(0L, shop.liveSyncAppliedRevision(session))
            checkFk(name)
        }
    }

    @Test fun tombstonesRetainSelectionsButBlockNewRetiredReferences() = runBlocking { fixture { shop, name, session, p ->
        val make = shop.createMake("Synthetic retained make")
        val model = shop.createModel(make, "Synthetic retained model")
        val location = shop.createLocation("Synthetic retained shelf")
        shop.editProduct(p.id, p.title, p.categoryId, p.description, modelIds = setOf(model), locationIds = setOf(location))
        val selected = fields(p).put("fitments", JSONArray(listOf(model))).put("locations", JSONArray(listOf(location)))
        shop.stageLiveCommit(commit(session, 1, record("products-${p.id}", selected)), session) { true }
        shop.stageLiveCommit(commit(session, 2, record("makes-$make", JSONObject(), 2, true),
            record("models-$model", JSONObject(), 2, true), record("locations-$location", JSONObject(), 2, true),
            record("models-${id()}", JSONObject(), 2, true)), session) { true }
        val retired = shop.snapshot()
        assertTrue("A fields-empty make tombstone must retire the retained row", retired.makes.single().retired)
        assertTrue(retired.models.single().retired)
        assertTrue(retired.locations.single().retired)
        assertEquals(setOf(model), retired.products.single().modelIds)
        val other = shop.createProduct("Synthetic unselected pad", p.categoryId, "", "0", "80")
        val target = shop.snapshot().products.single { it.id == other }
        val failure = runCatching { shop.stageLiveCommit(commit(session, 3,
            record("products-$other", fields(target).put("fitments", JSONArray(listOf(model))), 3)), session) { true } }.exceptionOrNull()
        assertEquals("retired-model-selection", failure?.message)
        assertEquals(2L, shop.liveSyncAppliedRevision(session))
        assertEquals(setOf(model), shop.snapshot().products.single { it.id == p.id }.modelIds)
        checkFk(name)
    } }

    @Test fun reversedFindingGraphAppliesAtomicallyWithoutEchoAndSurvivesReopen() = runBlocking { fixture { shop, name, session, p ->
        val make = id(); val model = id(); val location = id()
        val before = shop.snapshot()
        val queued = scalar(name, "SELECT COUNT(*) FROM live_sync_outbox")
        assertTrue(shop.stageLiveCommit(commit(session, 1,
            record("products-${p.id}", fields(p).put("fitments", JSONArray(listOf(model))).put("locations", JSONArray(listOf(location)))),
            record("models-$model", lookup("Synthetic model").put("makeId", make)),
            record("locations-$location", lookup("Synthetic shelf")),
            record("makes-$make", lookup("Synthetic make"))), session) { true })
        Shop.open(context, name).use { reopened ->
            val after = reopened.snapshot()
            assertEquals("Accepted makes must materialize", setOf(make), after.makes.map { it.id }.toSet())
            assertEquals(make, after.models.single { it.id == model }.makeId)
            assertEquals(setOf(model), after.products.single().modelIds)
            assertEquals(setOf(location), after.products.single().locationIds)
            assertEquals(p.quantity, after.products.single().quantity)
            assertEquals(before.revision + 1, after.revision)
            assertEquals(1L, reopened.liveSyncAppliedRevision(session))
            assertEquals(queued, scalar(name, "SELECT COUNT(*) FROM live_sync_outbox"))
            checkFk(name)
        }
    } }
}
