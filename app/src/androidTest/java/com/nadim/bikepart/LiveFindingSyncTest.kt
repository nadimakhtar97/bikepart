package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.*
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

/** Actual exported triggers, immutable requests and listeners; never a production fallback/reset. */
class LiveFindingSyncTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun id() = UUID.randomUUID().toString()
    private suspend fun await(label: String, condition: suspend () -> Boolean) {
        try { withTimeout(20_000) { while (!condition()) delay(25) } }
        catch (e: TimeoutCancellationException) { throw AssertionError("Timed out: $label", e) }
    }
    private inner class Fixture(val source: Shop, val receiver: Shop, val name: String, val receiverName: String,
        val session: LiveSyncSession, val auth: FirebaseAuth, val remote: DocumentReference, val root: String, val product: Product) {
        val base get() = remote.collection("liveGenerations").document(session.epoch)
        val drain get() = LiveProductOutboxDrain(remote, auth)
        fun rows() = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT operationId,payloadJson,payloadDigest,state FROM live_sync_outbox ORDER BY editedAtMillis,counter", null).use { r ->
                buildList { while (r.moveToNext()) add((0..3).map { r.getString(it) }) }
            }
        }
        suspend fun drainAll() = await("all finding intents accepted and retired") {
            drain.run(source, session) { true }
            val pending = rows()
            assertFalse("No finding intent may be terminally rejected: $pending", pending.any { it[3] == "rejected" })
            pending.isEmpty()
        }
        suspend fun head(key: String) = base.collection("publicHeads").document(key).get(Source.SERVER).awaitResult()
        suspend fun console(key: String, fields: JSONObject) = request("$root/liveGenerations/${session.epoch}/publicRecords/$key", fields)
        suspend fun delete(key: String) = request("$root/liveGenerations/${session.epoch}/publicRecords/$key", null)
        suspend fun localGraph(): Triple<String,String,String> {
            val make = source.writeCatalog(session.member.uid) { createMake("Synthetic live make") }; drainAll()
            val model = source.writeCatalog(session.member.uid) { createModel(make, "Synthetic live model") }; drainAll()
            val location = source.writeCatalog(session.member.uid) { createLocation("Synthetic live shelf") }; drainAll()
            await("second Room lookup graph") { receiver.snapshot().models.any { it.id == model } && receiver.snapshot().locations.any { it.id == location } }
            return Triple(make, model, location)
        }
        suspend fun select(model: String, location: String) {
            source.writeCatalog(session.member.uid) { editProduct(product.id, product.title, product.categoryId, product.description,
                modelIds = setOf(model), locationIds = setOf(location)) }
            drainAll()
            await("second Room exact finding sets") { receiver.snapshot().products.single { it.id == product.id }.let {
                it.modelIds == setOf(model) && it.locationIds == setOf(location) } }
        }
    }
    private suspend fun fixture(action: suspend Fixture.() -> Unit) = coroutineScope {
        fun port(key: String) = requireNotNull(InstrumentationRegistry.getArguments().getString(key)?.toIntOrNull()?.takeIf { it in 1..65535 }) { "Required emulator argument: $key" }
        val authPort = port("liveAuthPort"); val storePort = port("liveFirestorePort")
        val tag = id(); val name = "finding-sync-$tag.db"; val receiverName = "finding-receiver-$tag.db"
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId("demo-bikepart-permissions").setApplicationId("1:123456789:android:123456789").build(), tag)
        val store = FirebaseFirestore.getInstance(app).apply { useEmulator("127.0.0.1", storePort) }
        try {
            val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", authPort) }
            val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
            Shop.open(context, name).use { source -> Shop.open(context, receiverName).use { receiver ->
                val category = source.snapshot().categories.first().id
                val productId = source.createProduct("Synthetic finding part", category, "Synthetic details", "0", "80")
                val snapshot = source.snapshot(); val product = snapshot.products.single()
                receiver.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(snapshot, 1), true)
                val session = LiveSyncSession(snapshot.datasetId, id(), ShopMembership(uid, ShopRole.Staff, setOf(ShopPermission.EditProducts)))
                val remote = store.collection("shops").document(tag)
                val root = "http://127.0.0.1:$storePort/v1/projects/demo-bikepart-permissions/databases/(default)/documents/shops/$tag"
                request("$root/members/$uid", JSONObject().put("active", true).put("role", "staff").put("permissions", JSONArray(listOf("editProducts"))))
                request("$root/sync/live", JSONObject().put("schemaVersion", 2).put("minimumClientProtocol", 2).put("datasetId", session.datasetId).put("epoch", session.epoch).put("state", "active"))
                val f = Fixture(source, receiver, name, receiverName, session, auth, remote, root, product)
                f.console("categories-$category", JSONObject().put("name", "Synthetic live category").put("position", "0"))
                await("accepted category") { f.head("categories-$category").exists() }
                f.console("products-$productId", JSONObject().put("sku", product.sku).put("title", product.title).put("description", product.description)
                    .put("priceRupees", "80").put("threshold", JSONObject.NULL).put("archived", false)
                    .put("categoryAttributes", JSONObject().put("categoryId", category).put("attributes", JSONObject()).put("historicalAttributes", JSONArray())))
                await("accepted product") { f.head("products-$productId").exists() }
                val acceptedAt = requireNotNull(f.head("products-$productId").getString("stamps.title.editedAtMillis")).toLong()
                await("device edit clock after seed") { System.currentTimeMillis() > acceptedAt }
                assertTrue(f.drain.enrollExistingProductEdits(source, session) { true })
                val receiverListener = launch { LiveShopSync(remote, auth).listen(receiver, session) { true } }
                val sourceListener = launch { LiveShopSync(remote, auth).listen(source, session) { true } }
                try { f.action() } finally { sourceListener.cancelAndJoin(); receiverListener.cancelAndJoin() }
                SQLiteDatabase.openDatabase(context.getDatabasePath(receiverName).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery("SELECT COUNT(*) FROM live_sync_outbox", null).use { assertTrue(it.moveToFirst()); assertEquals(0L, it.getLong(0)) }
                    db.rawQuery("PRAGMA foreign_key_check", null).use { assertFalse(it.moveToFirst()) }
                }
            } }
        } finally {
            try { store.terminate().awaitResult() } finally { app.delete(); context.deleteDatabase(name); context.deleteDatabase(receiverName) }
        }
    }

    @Test fun localLookupsAndFindingCreationRetirementAndClearsReachSecondRoom() = runBlocking { fixture {
        val (make, model, location) = localGraph()
        select(model, location)
        val created = source.writeCatalog(session.member.uid) { createProduct("Synthetic stocked finding creation", product.categoryId, "", "3", "90",
            modelIds = setOf(model), locationIds = setOf(location)) }
        val operation = rows().single()[0]
        drainAll()
        await("new finding product plus immutable opening stock") { receiver.snapshot().products.any { it.id == created && it.quantity == 3L && it.modelIds == setOf(model) && it.locationIds == setOf(location) } }
        assertEquals("applied", base.collection("results").document(operation).get(Source.SERVER).awaitResult().getString("status"))
        // This Staff actor cannot read private immutable stock-operation records.
        // Verify the synthetic fixture via the Admin emulator boundary instead.
        val opening = readAdmin("$root/stockOperations/$operation").getJSONObject("fields")
        assertEquals("opening", opening.getJSONObject("kind").getString("stringValue"))
        assertEquals("3", opening.getJSONObject("quantity").getString("integerValue"))
        source.writeCatalog(session.member.uid) { retireMake(make); retireModel(model); retireLocation(location) }
        drainAll()
        await("lookup retirements retained") { receiver.snapshot().let { s -> s.makes.single { it.id == make }.retired && s.models.single { it.id == model }.retired && s.locations.single { it.id == location }.retired } }
        assertEquals(setOf(model), receiver.snapshot().products.single { it.id == product.id }.modelIds)
        assertTrue(receiver.snapshot().copyCatalog(product.id).modelIds.isEmpty())
        source.writeCatalog(session.member.uid) { editProduct(product.id, product.title, product.categoryId, product.description, modelIds = emptySet(), locationIds = emptySet()) }
        drainAll()
        await("explicit empty sets reach receiver") { receiver.snapshot().products.single { it.id == product.id }.let { it.modelIds.isEmpty() && it.locationIds.isEmpty() } }
        assertEquals(3L, receiver.snapshot().products.single { it.id == created }.quantity)
    } }

    @Test fun consoleReverseParentsRenameRetirementAndClearSetsReachSecondRoom() = runBlocking { fixture {
        val make = id(); val model = id(); val location = id()
        console("models-$model", JSONObject().put("makeId", make).put("name", "Synthetic reverse model").put("retired", false))
        assertFalse("A model without its make cannot become an accepted head", head("models-$model").exists())
        console("locations-$location", JSONObject().put("name", "Synthetic reverse shelf").put("retired", false))
        console("makes-$make", JSONObject().put("name", "Synthetic reverse make").put("retired", false))
        await("reverse model eventually accepted") { head("models-$model").exists() }
        await("reverse graph reaches both Rooms") { listOf(source, receiver).all { shop -> shop.snapshot().let { s -> s.models.any { it.id == model } && s.locations.any { it.id == location } } } }
        select(model, location)
        run {
            // Admin-only console surface is written through emulator REST, not this Staff SDK.
            val fields = JSONObject(requireNotNull(head("models-$model").get("fields") as? Map<*, *>))
            fields.put("name", "Synthetic console renamed model")
            console("models-$model", fields)
        }
        await("model rename reaches second Room") { receiver.snapshot().models.single { it.id == model }.name == "Synthetic console renamed model" }
        for (key in listOf("makes-$make", "models-$model", "locations-$location")) delete(key)
        await("console lookup tombstones reach second Room") { receiver.snapshot().let { s -> s.makes.single { it.id == make }.retired && s.models.single { it.id == model }.retired && s.locations.single { it.id == location }.retired } }
        assertEquals(setOf(model), receiver.snapshot().products.single().modelIds)
        val fields = JSONObject(requireNotNull(head("products-${product.id}").get("fields") as? Map<*, *>))
        fields.put("fitments", JSONArray())
        console("products-${product.id}", fields)
        await("console independent fitment clear") { receiver.snapshot().products.single().modelIds.isEmpty() }
        assertEquals(setOf(location), receiver.snapshot().products.single().locationIds)
        fields.put("locations", JSONArray())
        console("products-${product.id}", fields)
        await("console location clear") { receiver.snapshot().products.single().locationIds.isEmpty() }
    } }

    @Test fun completeFindingCreationGraphCommitsOnceAndReplayKeepsOpeningIdentity() = runBlocking { fixture {
        val created = source.writeCatalog(session.member.uid) {
            val make = createMake("Synthetic atomic make")
            val model = createModel(make, "Synthetic atomic model")
            val shelf = createLocation("Synthetic atomic bin")
            createProduct("Synthetic atomic finding part", createCategory("Synthetic atomic category"), "", "4", "100",
                modelIds = setOf(model), locationIds = setOf(shelf))
        }
        val original = rows().single()
        val body = JSONObject(original[1])
        val queued = source.liveProductOutbox(session).single()
        assertEquals("create-product", body.getString("kind"))
        assertEquals(5, body.getJSONArray("changes").length())
        drainAll()
        await("complete new graph visible in second Room") { receiver.snapshot().products.any { it.id == created && it.quantity == 4L && it.modelIds.size == 1 && it.locationIds.size == 1 } }
        val result = base.collection("results").document(original[0]).get(Source.SERVER).awaitResult()
        assertEquals("applied", result.getString("status"))
        val revision = result.getLong("revisions.public")
        // Actual immutable request already exists. Replay its exact original operation/body.
        base.collection("requests").document(original[0]).get(Source.SERVER).awaitResult().let { request ->
            val wire = requireNotNull(request.data)
            assertEquals(original[0], wire["operationId"])
            assertEquals(body.getString("editedAtMillis"), wire["editedAtMillis"])
        }
        // Recreate only the lost local acknowledgment, retaining the exact durable
        // queue row. The uploader must reuse the existing request/result, not reseed stock.
        val db = Shop.openDatabase(context, name)
        try { db.dao().enqueueLiveSync(queued) } finally { db.close() }
        drainAll()
        assertEquals(revision, base.collection("results").document(original[0]).get(Source.SERVER).awaitResult().getLong("revisions.public"))
        assertEquals("4", readAdmin("$root/stockOperations/${original[0]}").getJSONObject("fields").getJSONObject("quantity").getString("integerValue"))
        assertEquals(4L, receiver.snapshot().products.single { it.id == created }.quantity)
    } }

    @Test fun olderOfflineSetSurvivesReopenThenLosesToNewerConsoleSetWithoutRestamping() = runBlocking { fixture {
        val (_, model, location) = localGraph()
        select(model, location)
        remote.firestore.disableNetwork().awaitResult()
        source.writeCatalog(session.member.uid) { editProduct(product.id, product.title, product.categoryId, product.description, modelIds = emptySet()) }
        val original = rows().single()
        Shop.open(context, name).use { reopened -> assertTrue(reopened.snapshot().products.single().modelIds.isEmpty()) }
        assertEquals(original, rows().single())
        val fields = JSONObject(readAdmin("$root/liveGenerations/${session.epoch}/publicRecords/products-${product.id}")
            .getJSONObject("fields").let { encoded ->
                // The fixture only needs a complete public product; retain all accepted typed fields.
                JSONObject(requireNotNull(headFieldsFromAdmin(encoded)))
            }.toString())
        fields.put("fitments", JSONArray(listOf(model))).put("locations", JSONArray())
        // A real later event with a changed set is required: first change to empty,
        // then back to the selected member; equal body writes are intentionally no-ops.
        fields.put("fitments", JSONArray())
        console("products-${product.id}", fields)
        fields.put("fitments", JSONArray(listOf(model)))
        console("products-${product.id}", fields)
        remote.firestore.enableNetwork().awaitResult()
        await("newer console accepted before old request upload") { head("products-${product.id}").getString("stamps.fitments.editedAtMillis")!!.toLong() > JSONObject(original[1]).getString("editedAtMillis").toLong() }
        drainAll()
        assertEquals("superseded", base.collection("results").document(original[0]).get(Source.SERVER).awaitResult().getString("status"))
        await("both Rooms converge to exact newer sets") { listOf(source, receiver).all { it.snapshot().products.single().let { p -> p.modelIds == setOf(model) && p.locationIds.isEmpty() } } }
        val submitted = base.collection("requests").document(original[0]).get(Source.SERVER).awaitResult()
        assertEquals(JSONObject(original[1]).getString("editedAtMillis"), submitted.getString("editedAtMillis"))
        assertEquals(JSONObject(original[1]).getString("counter"), submitted.getString("counter"))
    } }

    private fun headFieldsFromAdmin(fields: JSONObject): Map<String, Any?> = fields.keys().asSequence().associateWith { decodeAdmin(fields.getJSONObject(it)) }
    private fun decodeAdmin(v: JSONObject): Any? = when {
        v.has("nullValue") -> JSONObject.NULL
        v.has("stringValue") -> v.getString("stringValue")
        v.has("booleanValue") -> v.getBoolean("booleanValue")
        v.has("integerValue") -> v.getString("integerValue").toLong()
        v.has("mapValue") -> JSONObject(headFieldsFromAdmin(v.getJSONObject("mapValue").optJSONObject("fields") ?: JSONObject()))
        v.has("arrayValue") -> v.getJSONObject("arrayValue").optJSONArray("values").let { a -> JSONArray(if (a == null) emptyList<Any>() else (0 until a.length()).map { decodeAdmin(a.getJSONObject(it)) }) }
        else -> error("Unsupported Admin fixture value")
    }

    private suspend fun readAdmin(url: String): JSONObject = withContext(Dispatchers.IO) {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            c.setRequestProperty("Authorization", "Bearer owner")
            c.connectTimeout = 5_000; c.readTimeout = 5_000
            assertEquals(200, c.responseCode)
            JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    }
    private suspend fun request(url: String, body: JSONObject?) = withContext(Dispatchers.IO) {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            c.requestMethod = if (body == null) "DELETE" else "PATCH"
            c.setRequestProperty("Authorization", "Bearer owner"); c.setRequestProperty("Content-Type", "application/json")
            c.connectTimeout = 5_000; c.readTimeout = 5_000
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(JSONObject().put("fields", fields(body)).toString().toByteArray(Charsets.UTF_8)) } }
            assertEquals("Synthetic console operation must commit", 200, c.responseCode)
        } finally { c.disconnect() }
    }
    private fun fields(json: JSONObject): JSONObject = JSONObject().apply { json.keys().forEach { put(it, value(json.get(it))) } }
    private fun value(v: Any): JSONObject = when (v) {
        JSONObject.NULL -> JSONObject().put("nullValue", JSONObject.NULL)
        is String -> JSONObject().put("stringValue", v)
        is Boolean -> JSONObject().put("booleanValue", v)
        is Int, is Long -> JSONObject().put("integerValue", v.toString())
        is JSONArray -> JSONObject().put("arrayValue", JSONObject().put("values", JSONArray((0 until v.length()).map { value(v.get(it)) })))
        is JSONObject -> JSONObject().put("mapValue", JSONObject().put("fields", fields(v)))
        else -> error("Unsupported fixture value")
    }
}
