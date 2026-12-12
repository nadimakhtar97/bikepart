package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Installed schema 21 is reconstructed from its genuine export, not a version relabel. */
class LiveOutboundMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val LEGACY_CATALOG_TABLES = setOf("catalog_sync_outbox", "catalog_confirmed_prices", "catalog_confirmed_aliases", "catalog_mutations")

    @Test fun enrollmentIsDurableAndDuplicateApprovalCannotRebind() = runBlocking {
        val name = "enrollment-${UUID.randomUUID()}.db"
        val approval = LiveSyncEnrollmentRow("dataset", "actor", "shops/synthetic", "epoch", "installation", 123)
        try {
            val initial = Shop.openDatabase(context, name)
            try {
                val dao = initial.dao()
                assertNull(dao.liveSyncEnrollment("dataset", "actor"))
                dao.insertLiveSyncEnrollment(approval)
                var rejected = false
                try { dao.insertLiveSyncEnrollment(approval.copy(epoch = "other-epoch", deviceId = "other-phone")) }
                catch (_: android.database.sqlite.SQLiteConstraintException) { rejected = true }
                assertTrue("Duplicate approval must ABORT, not replace", rejected)
                assertEquals(approval, dao.liveSyncEnrollment("dataset", "actor"))
                dao.insertLiveSyncEnrollment(approval.copy(actorUid = "other-actor"))
                dao.insertLiveSyncEnrollment(approval.copy(datasetId = "other-dataset"))
            } finally { initial.close() }
            val reopened = Shop.openDatabase(context, name)
            try {
                assertEquals(approval, reopened.dao().liveSyncEnrollment("dataset", "actor"))
                assertNull(reopened.dao().liveSyncEnrollment("missing", "actor"))
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun bindingAndStateUpdatesCompareIdentityAndDigestWithoutRestamping() = runBlocking {
        val name = "bind-cas-${UUID.randomUUID()}.db"
        val held = LiveSyncOutboxRow("operation", "dataset", null, "actor", "installation", "edit", 123, 4,
            "{\"title\":\"Nut\"}", "digest", "awaiting-enrollment", "held-error")
        try {
            val database = Shop.openDatabase(context, name)
            try {
                val dao = database.dao()
                dao.enqueueLiveSync(held)
                assertNull(dao.liveSyncOperation("missing"))
                assertEquals(0, dao.bindLiveSync("missing", "actor", "dataset", "epoch", "digest"))
                assertEquals(0, dao.bindLiveSync("operation", "wrong-actor", "dataset", "epoch", "digest"))
                assertEquals(0, dao.bindLiveSync("operation", "actor", "wrong-dataset", "epoch", "digest"))
                assertEquals(0, dao.bindLiveSync("operation", "actor", "dataset", "epoch", "wrong-digest"))
                assertEquals(held, dao.liveSyncOperation("operation"))
                assertEquals(1, dao.bindLiveSync("operation", "actor", "dataset", "epoch", "digest"))
                val bound = held.copy(epoch = "epoch", state = "pending")
                assertEquals(bound, dao.liveSyncOperation("operation"))
                assertEquals(0, dao.bindLiveSync("operation", "actor", "dataset", "other-epoch", "digest"))
                // Each predicate independently matters, not merely an already-bound pending row.
                dao.enqueueLiveSync(held.copy(operationId = "wrong-state", state = "review"))
                dao.enqueueLiveSync(held.copy(operationId = "already-bound", epoch = "original-epoch"))
                assertEquals(0, dao.bindLiveSync("wrong-state", "actor", "dataset", "epoch", "digest"))
                assertEquals(0, dao.bindLiveSync("already-bound", "actor", "dataset", "epoch", "digest"))
                assertEquals(0, dao.markLiveSyncState("operation", "wrong-digest", "review", "denied"))
                assertEquals(0, dao.markLiveSyncState("missing", "digest", "review", "denied"))
                assertEquals(bound, dao.liveSyncOperation("operation"))
                assertEquals(1, dao.markLiveSyncState("operation", "digest", "review", "denied"))
                assertEquals(bound.copy(state = "review", errorCode = "denied"), dao.liveSyncOperation("operation"))
                assertEquals(1, dao.markLiveSyncState("operation", "digest", "pending", null))
                assertEquals(bound.copy(errorCode = null), dao.liveSyncOperation("operation"))
                assertEquals(0, dao.acknowledgeLiveSync("operation", "wrong-digest"))
                assertNotNull(dao.liveSyncOperation("operation"))
                assertEquals(1, dao.acknowledgeLiveSync("operation", "digest"))
                assertNull(dao.liveSyncOperation("operation"))
            } finally { database.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun currentAndHistorical21BackupsRestoreWithoutEnrollmentAuthority() = runBlocking {
        val name = "enrollment-backup-${UUID.randomUUID()}.db"
        val historical = File(context.cacheDir, "historical21-${UUID.randomUUID()}.zip")
        try {
            lateinit var dataset: String
            lateinit var product: String
            Shop.open(context, name).use { shop ->
                dataset = shop.snapshot().datasetId
                product = shop.createProduct("Nut", shop.snapshot().categories.first().id, "", "3", "5")
                val database = Shop.openDatabase(context, name)
                try {
                    database.dao().insertLiveSyncEnrollment(LiveSyncEnrollmentRow(dataset, "actor", "shops/synthetic", "epoch", "installation", 123))
                } finally { database.close() }
                val capture = shop.captureLocalBackup()
                val contents = LocalBackup.read(context, capture.file)
                assertFalse("live_sync_enrollments" in contents.tables)
                shop.validateLocalRestore(capture.file).use { restored ->
                    assertEquals(dataset, restored.snapshot.datasetId)
                    assertEquals(product, restored.snapshot.products.single().id)
                    val staged = Shop.openDatabase(context, File(restored.directory, "shop.db").absolutePath)
                    try { assertNull(staged.dao().liveSyncEnrollment(dataset, "actor")) }
                    finally { staged.close() }
                }
            }
            HistoricalSchemaFixture.reconstruct(context, name, 21)
            HistoricalSchemaFixture.capture(context, name, historical, emptyMap())
            RestoreValidation.prepare(context, historical, context.cacheDir).use { restored ->
                assertEquals(dataset, restored.snapshot.datasetId)
                assertEquals(product, restored.snapshot.products.single().id)
                assertEquals(3L, restored.snapshot.products.single().quantity)
                val staged = Shop.openDatabase(context, File(restored.directory, "shop.db").absolutePath)
                try {
                    assertEquals(24, staged.openHelper.writableDatabase.version)
                    assertNull(staged.dao().liveSyncEnrollment(dataset, "actor"))
                } finally { staged.close() }
            }
        } finally { context.deleteDatabase(name); historical.delete() }
    }

    @Test fun schema21UpgradeAddsEmptyEnrollmentWithoutChangingExistingRows() {
        val name = "outbound-migration-${UUID.randomUUID()}.db"
        try {
            // Use only existing APIs so the pre-implementation test compiles and fails behaviorally.
            val initial = Shop.openDatabase(context, name)
            try {
                val db = initial.openHelper.writableDatabase
                db.execSQL("INSERT INTO shop_state(id,datasetId,revision,appearance) VALUES(1,'dataset',10,'System')")
                db.execSQL("INSERT INTO categories(id,name,normalizedName,position) VALUES('category','Hardware','hardware',0)")
                db.execSQL("INSERT INTO products(id,sku,title,categoryId,description,priceRupees) VALUES('product','BP-PRODUCT','Nut','category','Synthetic',5)")
                db.execSQL("INSERT INTO balances VALUES('product',3)")
                db.execSQL("INSERT INTO opening_stock(productId,quantity,recordedAt) VALUES('product',5,1)")
                db.execSQL("INSERT INTO carts(id,number,customer,editVersion,originDeviceId,originLabel) VALUES('cart',1,'Synthetic',7,'installation','Phone')")
                db.execSQL("INSERT INTO cart_lines VALUES('cart','product',1,5)")
                db.execSQL("INSERT INTO cart_sequence VALUES(1,2)")
                db.execSQL("INSERT INTO sales(id,cartId,cartNumber,customer,recordedAt,revision,totalRupees,cashRupees,changeRupees,originDeviceId,originLabel) VALUES('sale','completed-cart',2,'Synthetic',2,2,5,5,0,'installation','Phone')")
                db.execSQL("INSERT INTO sale_lines VALUES('sale','product','BP-PRODUCT','Nut','Hardware','','',1,5,5,4,-1)")
                db.execSQL("INSERT INTO stock_corrections VALUES('correction','product','PhysicalCount',3,'Synthetic count',4,3,-1,3,3)")
                db.execSQL("INSERT INTO stock_sync_outbox(operationId,productId,actorUid,datasetId,kind,payload,revision) VALUES('legacy-stock','product','actor','dataset','arrival','{}',5)")
                db.execSQL("INSERT INTO stock_sync_heads VALUES('product','dataset',6)")
                db.execSQL("INSERT INTO live_sync_clock(id,deviceId,lastIssuedMillis,counter) VALUES(1,'installation',123,4)")
                db.execSQL("INSERT INTO live_sync_outbox(operationId,datasetId,epoch,actorUid,deviceId,kind,editedAtMillis,counter,payloadJson,payloadDigest,state,errorCode) VALUES('held','dataset',NULL,'actor','installation','edit',123,4,'{\"title\":\"Nut\"}','digest','awaiting-enrollment',NULL)")
                db.execSQL("INSERT INTO live_record_versions VALUES('public','products-product','{}','{}',0,6)")
                db.execSQL("INSERT INTO live_sync_inbox VALUES('epoch','public',7,'chunk','{}','{}')")
                db.execSQL("INSERT INTO live_sync_checkpoints VALUES('epoch','public',6)")
                db.execSQL("INSERT INTO live_sync_errors VALUES('error','public','products-product','held','offline','pending',123)")
            } finally { initial.close() }
            HistoricalSchemaFixture.reconstruct(context, name, 21)
            val columns = context.assets.open("com.nadim.bikepart.shop.ShopDatabase/21.json")
                .bufferedReader().use { reader ->
                    val entities = JSONObject(reader.readText()).getJSONObject("database").getJSONArray("entities")
                    (0 until entities.length()).associate { index ->
                        val entity = entities.getJSONObject(index)
                        val fields = entity.getJSONArray("fields")
                        entity.getString("tableName") to (0 until fields.length()).map { fields.getJSONObject(it).getString("columnName") }
                    }
                }
            val tables = columns.keys
            val before = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                assertEquals(21, db.version)
                tables.associateWith { table ->
                    db.rawQuery("SELECT ${columns.getValue(table).joinToString(",") { "`$it`" }} FROM `$table`", null).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) add(cursor.columnNames.indices.map { if (cursor.isNull(it)) null else cursor.getString(it) })
                        }
                    }
                }
            }
            val upgraded = Shop.openDatabase(context, name)
            try {
                val db = upgraded.openHelper.writableDatabase
                val actualTables = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table')").use { cursor ->
                    buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }
                // Intended RED: schema 21 opens successfully but lacks durable enrollment authority.
                assertTrue("Installed schema 21 must gain live_sync_enrollments on upgrade", "live_sync_enrollments" in actualTables)
                assertEquals(24, db.version)
                assertEquals((tables.toSet() + "live_sync_enrollments") - LEGACY_CATALOG_TABLES, actualTables)
                for (table in tables - LEGACY_CATALOG_TABLES) {
                    val after = db.query("SELECT ${columns.getValue(table).joinToString(",") { "`$it`" }} FROM `$table`").use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) add(cursor.columnNames.indices.map { if (cursor.isNull(it)) null else cursor.getString(it) })
                        }
                    }
                    assertEquals("Migration changed schema-21 rows in $table", before.getValue(table).groupingBy { it }.eachCount(), after.groupingBy { it }.eachCount())
                }
                db.query("SELECT COUNT(*) FROM live_sync_enrollments").use { cursor ->
                    assertTrue(cursor.moveToFirst()); assertEquals(0, cursor.getInt(0))
                }
                db.query("SELECT deleted FROM categories WHERE id='category'").use { cursor ->
                    assertTrue(cursor.moveToFirst()); assertEquals(0, cursor.getInt(0)); assertFalse(cursor.moveToNext())
                }
                db.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                db.query("PRAGMA integrity_check").use { assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0)) }
            } finally { upgraded.close() }
        } finally { context.deleteDatabase(name) }
    }
}
