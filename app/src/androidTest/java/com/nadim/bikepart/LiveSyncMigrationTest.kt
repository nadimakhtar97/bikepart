package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Fixtures are created from the exact checked-in source schema, never a downgraded current DB. */
class LiveSyncMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val category = "00000000-0000-0000-0000-000000000001"
    private val product = "00000000-0000-0000-0000-000000000002"
    private val cart = "00000000-0000-0000-0000-000000000003"
    private val sale = "00000000-0000-0000-0000-000000000004"
    private val dataset = "00000000-0000-0000-0000-000000000005"
    private val newTables = setOf("live_sync_outbox", "live_record_versions", "live_sync_inbox", "live_sync_checkpoints", "live_sync_clock", "live_sync_errors")

    @Test fun schema20UpgradeRetainsAllBusinessRows() = runBlocking {
        fixture(20) { database ->
            val db = database.openHelper.writableDatabase
            assertEquals("Nut", database.dao().product(product)?.title)
            assertEquals(3L, database.dao().balances().single().quantity)
            assertEquals(cart, database.dao().carts().single().id)
            assertEquals(sale, database.dao().sales().single().id)
            assertEquals(1, database.dao().saleLines().size)
            assertEquals(1, database.dao().productPhotos().size)
            assertEquals(1, database.dao().corrections().size)
            val tables = db.query("SELECT name FROM sqlite_master WHERE type='table'").use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            assertTrue("All six additive tables must exist", tables.containsAll(newTables))
            assertFalse("legacy catalog tables must be dropped", tables.any { it in setOf("catalog_sync_outbox", "catalog_confirmed_prices", "catalog_confirmed_aliases", "catalog_mutations") })
        }
    }

    @Test fun migrationAddsDeletedFlagWithoutArchivingOrChangingStock() = runBlocking {
        fixture(20) { database ->
            assertTrue(database.openHelper.writableDatabase.query("PRAGMA table_info(products)").use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }.contains("deleted")
            })
            database.openHelper.writableDatabase.query("SELECT deleted, archived FROM products").use {
                assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)); assertEquals(0, it.getInt(1))
            }
            assertEquals(3L, database.dao().balances().single().quantity)
        }
    }

    @Test fun twoOriginsCanRetainCartOneWithoutIdentityRewrite() = runBlocking {
        fixture(20) { database ->
            val db = database.openHelper.writableDatabase
            val origin = db.query("SELECT originDeviceId FROM carts").use { assertTrue(it.moveToFirst()); it.getString(0) }
            assertTrue(origin.isNotBlank() && origin != "unknown")
            db.execSQL("INSERT INTO carts (id,number,customer,editVersion,originDeviceId,originLabel) VALUES ('remote-cart',1,'',0,'other-installation','Phone 2')")
            assertEquals(setOf(cart, "remote-cart"), database.dao().carts().map { it.id }.toSet())
            db.query("SELECT originDeviceId FROM sales").use { assertTrue(it.moveToFirst()); assertEquals(origin, it.getString(0)) }
        }
    }

    @Test fun restoredVersionEvidenceCannotBecomeANewEdit() = runBlocking {
        assertTrue("Accepted versions must be portable", "live_record_versions" in LocalBackup.businessTables)
        assertTrue((newTables - "live_record_versions").all { it in LocalBackup.deviceTables })
        val name = "live-restore-${UUID.randomUUID()}.db"
        val root = java.io.File(context.cacheDir, name).apply { mkdirs() }
        try {
            Shop.open(context, name).use { shop ->
                val id = shop.createProduct("Nut", shop.snapshot().categories.first().id, "", "3", "5")
                val db = Shop.openDatabase(context, name)
                val version = LiveRecordVersionRow("public", "products-$id", "{\"title\":\"Nut\"}", "{}", true, 7)
                try {
                    db.dao().putLiveRecordVersion(version)
                    db.openHelper.writableDatabase.execSQL("UPDATE products SET deleted = 1 WHERE id = ?", arrayOf(id))
                    db.dao().putLiveSyncClock(LiveSyncClockRow(deviceId = "source-installation", lastIssuedMillis = 123))
                    db.dao().enqueueLiveSync(LiveSyncOutboxRow("source-intent", null, null, null, "source-installation", "edit", 123, 0, "{}", "digest"))
                    db.dao().insertLiveSyncInbox(LiveSyncInboxRow("epoch", "public", 8, "chunk", "{}", "{}"))
                    db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow("epoch", "public", 7))
                    db.dao().putLiveSyncError(LiveSyncErrorRow("source-error", "public", null, null, "offline", "pending", 123))
                } finally { db.close() }
                val capture = shop.captureLocalBackup()
                assertEquals(setOf(version.recordKey), LocalBackup.read(context, capture.file).tables.getValue("live_record_versions").records.map { it.getValue("recordKey") }.toSet())
                shop.validateLocalRestore(capture.file).use { restored ->
                    assertTrue(restored.snapshot.products.single().deleted)
                    val staged = Shop.openDatabase(context, java.io.File(restored.directory, "shop.db").absolutePath)
                    try {
                        assertEquals(listOf(version), staged.dao().liveRecordVersions())
                        assertTrue(staged.dao().liveSyncOutbox().isEmpty())
                        assertTrue(staged.dao().liveSyncInbox().isEmpty())
                        assertNull(staged.dao().liveSyncClock())
                        for (table in newTables - "live_record_versions") staged.openHelper.writableDatabase.query("SELECT COUNT(*) FROM $table").use {
                            assertTrue(it.moveToFirst()); assertEquals(table, 0, it.getInt(0))
                        }
                    } finally { staged.close() }
                }
            }
        } finally { context.deleteDatabase(name); root.deleteRecursively() }
    }

    @Test fun upgradeEverySupportedSchemaAndRestoreKeepsIdentities() = runBlocking {
        for (version in (1..7).toList() + (17..27).toList()) {
            val archive = java.io.File(context.cacheDir, "source-$version-${UUID.randomUUID()}.zip")
            try {
            fixture(version, source = { db, schema -> historicalCapture(db, schema, archive) }) { database ->
                assertEquals("schema $version", product, database.dao().products().single().id)
                assertEquals(dataset, database.dao().state()?.datasetId)
                assertEquals(if (version >= 27) "+1 202 555 0100" else "", database.dao().carts().single().customerPhone)
                assertEquals(if (version >= 27) "+1 202 555 0101" else "", database.dao().sales().single().customerPhone)
                assertEquals(cart, database.dao().carts().single().id)
                assertEquals(sale, database.dao().sales().single().id)
                val db = database.openHelper.writableDatabase
                db.query("PRAGMA foreign_key_check").use { assertFalse("schema $version", it.moveToFirst()) }
                db.query("PRAGMA integrity_check").use { assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0)) }
                RestoreValidation.prepare(context, archive, context.cacheDir).use { restored ->
                    assertEquals(dataset, restored.snapshot.datasetId)
                    assertEquals(product, restored.snapshot.products.single().id)
                    assertEquals(cart, restored.snapshot.carts.single().id)
                    assertEquals(if (version >= 27) "+1 202 555 0100" else "", restored.snapshot.carts.single().customerPhone)
                    assertEquals(if (version >= 27) "+1 202 555 0101" else "", restored.history.sales.single().customerPhone)
                    assertEquals(sale, restored.history.sales.single().id)
                    assertEquals(3L, restored.snapshot.products.single().quantity)
                }
            }
            } finally { archive.delete() }
        }
    }

    /** Portable archive assembled from the actual source-version SQLite tables and trusted identity. */
    private fun historicalCapture(db: android.database.sqlite.SQLiteDatabase, trusted: JSONObject, target: java.io.File) {
        val metadata = org.json.JSONArray()
        val entries = linkedMapOf<String, ByteArray>()
        val entities = trusted.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val name = entities.getJSONObject(i).getString("tableName")
            if (name in LocalBackup.deviceTables) continue
            val columns = org.json.JSONArray()
            db.rawQuery("PRAGMA table_info(`$name`)", null).use { cursor -> while (cursor.moveToNext()) {
                columns.put(JSONObject().put("name", cursor.getString(1)).put("type", cursor.getString(2))
                    .put("notNull", cursor.getInt(3)).put("default", cursor.getString(4) ?: JSONObject.NULL).put("primaryKey", cursor.getInt(5)))
            } }
            val keys = org.json.JSONArray()
            db.rawQuery("PRAGMA foreign_key_list(`$name`)", null).use { cursor -> while (cursor.moveToNext()) {
                keys.put(JSONObject().put("table", cursor.getString(2)).put("from", cursor.getString(3)).put("to", cursor.getString(4)))
            } }
            val rows = db.rawQuery("SELECT * FROM `$name`", null).use { cursor -> buildList {
                add(cursor.columnNames.toList())
                while (cursor.moveToNext()) add(cursor.columnNames.indices.map { if (cursor.isNull(it)) null else cursor.getString(it) })
            } }
            entries["tables/$name.csv"] = LocalBackup.csv(rows)
            metadata.put(JSONObject().put("name", name).put("columns", columns).put("foreignKeys", keys).put("rowCount", rows.size - 1))
        }
        val schema = JSONObject().put("roomVersion", db.version).put("roomIdentity", trusted.getString("identityHash"))
            .put("tables", metadata).put("sqliteSchema", org.json.JSONArray())
        entries["schema.json"] = schema.toString().toByteArray()
        val bytes = byteArrayOf(1)
        val hash = LocalBackup.hash(bytes)
        entries["blobs/$hash"] = bytes
        val files = org.json.JSONArray()
        entries.forEach { (path, value) -> files.put(JSONObject().put("path", path).put("size", value.size).put("sha256", LocalBackup.hash(value))) }
        val manifest = JSONObject().put("exportVersion", 1).put("roomVersion", db.version)
            .put("captureId", UUID.randomUUID().toString()).put("datasetId", dataset).put("revision", "10")
            .put("capturedAt", "1").put("complete", true).put("encoding", "UTF-8").put("tables", metadata)
            .put("files", files).put("dependencies", org.json.JSONArray().put(JSONObject().put("sha256", hash).put("size", 1)))
        entries["manifest.json"] = manifest.toString().toByteArray()
        java.util.zip.ZipOutputStream(target.outputStream()).use { zip -> entries.forEach { (path, value) ->
            zip.putNextEntry(java.util.zip.ZipEntry(path)); zip.write(value); zip.closeEntry()
        } }
    }

    private suspend fun fixture(version: Int, source: (android.database.sqlite.SQLiteDatabase, JSONObject) -> Unit = { _, _ -> }, test: suspend (ShopDatabase) -> Unit) {
        val name = "live-migration-$version-${UUID.randomUUID()}.db"
        try {
            val schema = context.assets.open("com.nadim.bikepart.shop.ShopDatabase/$version.json").bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = entity.optJSONArray("indices") ?: org.json.JSONArray()
                    for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                db.execSQL("INSERT INTO shop_state(id,datasetId,revision,appearance) VALUES(1,'$dataset',10,'System')")
                db.execSQL("INSERT INTO categories(id,name,normalizedName,position) VALUES('$category','Hardware','hardware',0)")
                db.execSQL("INSERT INTO products(id,sku,title,categoryId,description,priceRupees) VALUES('$product','BP-${product.uppercase()}','Nut','$category','',5)")
                db.execSQL("INSERT INTO balances VALUES('$product',3)")
                db.execSQL("INSERT INTO opening_stock(productId,quantity,recordedAt) VALUES('$product',5,1)")
                db.execSQL("INSERT INTO carts(id,number,customer,editVersion) VALUES('$cart',1,'Synthetic',1)")
                db.execSQL("INSERT INTO cart_lines VALUES('$cart','$product',1,5)")
                db.execSQL("INSERT INTO cart_sequence VALUES(1,2)")
                db.execSQL("INSERT INTO sales(id,cartId,cartNumber,customer,recordedAt,revision,totalRupees,cashRupees,changeRupees) VALUES('$sale','$sale',2,'Synthetic',2,2,5,5,0)")
                db.execSQL("INSERT INTO sale_lines VALUES('$sale','$product','BP-${product.uppercase()}','Nut','Hardware','','',1,5,5,4,-1)")
                db.execSQL("INSERT INTO stock_corrections VALUES('correction','$product','PhysicalCount',3,'Synthetic count',4,3,-1,3,3)")
                db.execSQL("INSERT INTO product_photos VALUES('$product','${LocalBackup.hash(byteArrayOf(1))}',1,0)")
                if (version >= 21) {
                    db.execSQL("UPDATE carts SET originDeviceId = 'fixture', originLabel = 'This phone'")
                    db.execSQL("UPDATE sales SET originDeviceId = 'fixture', originLabel = 'This phone'")
                }
                if (version >= 27) {
                    db.execSQL("UPDATE carts SET customerPhone = '+1 202 555 0100'")
                    db.execSQL("UPDATE sales SET customerPhone = '+1 202 555 0101'")
                }
                if (version in 2..23 && version != 17) db.execSQL("INSERT INTO catalog_sync_outbox(operationId,productId,revision,beforeJson,afterJson) VALUES('legacy','$product',4,NULL,'{}')")
                db.version = version
                source(db, schema)
            }
            val database = Shop.openDatabase(context, name)
            try { test(database) } finally { database.close() }
        } finally { context.deleteDatabase(name) }
    }
}
