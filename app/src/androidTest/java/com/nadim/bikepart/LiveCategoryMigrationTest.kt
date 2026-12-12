package com.nadim.bikepart

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Real installed schema 22, including its identity and indices; never a version relabel. */
class LiveCategoryMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val LEGACY_CATALOG_TABLES = setOf("catalog_sync_outbox", "catalog_confirmed_prices", "catalog_confirmed_aliases", "catalog_mutations")

    @Test fun schema22UpgradeAddsCategoryTombstoneWithoutChangingExistingRows() {
        val name = "category-migration-${UUID.randomUUID()}.db"
        try {
            val initial = Shop.openDatabase(context, name)
            try {
                val db = initial.openHelper.writableDatabase
                db.execSQL("INSERT INTO shop_state(id,datasetId,revision,appearance) VALUES(1,'dataset',10,'System')")
                db.execSQL("INSERT INTO categories(id,name,normalizedName,position) VALUES('category','Hardware','hardware',0)")
                db.execSQL("INSERT INTO products(id,sku,title,categoryId,description,priceRupees) VALUES('product','BP-PRODUCT','Nut','category','Synthetic',5)")
                db.execSQL("INSERT INTO balances VALUES('product',3)")
                db.execSQL("INSERT INTO opening_stock(productId,quantity,recordedAt) VALUES('product',5,101)")
                db.execSQL("INSERT INTO category_attributes(id,categoryId,name,normalizedName,type,required,unit,ownerKey) VALUES('attribute','category','Finish','finish','SingleChoice',0,'','category:category')")
                db.execSQL("INSERT INTO attribute_options(id,definitionId,name,normalizedName) VALUES('option','attribute','Silver','silver')")
                db.execSQL("INSERT INTO attribute_values(productId,definitionId,choiceIds) VALUES('product','attribute','[\"option\"]')")
                db.execSQL("INSERT INTO carts(id,number,customer,editVersion,originDeviceId,originLabel) VALUES('cart',1,'Synthetic',7,'installation','Phone')")
                db.execSQL("INSERT INTO cart_lines VALUES('cart','product',1,5)")
                db.execSQL("INSERT INTO cart_sequence VALUES(1,2)")
                db.execSQL("INSERT INTO sales(id,cartId,cartNumber,customer,recordedAt,revision,totalRupees,cashRupees,changeRupees,originDeviceId,originLabel) VALUES('sale','completed-cart',2,'Synthetic',102,2,5,5,0,'installation','Phone')")
                db.execSQL("INSERT INTO sale_lines VALUES('sale','product','BP-PRODUCT','Nut','Hardware','','',1,5,5,4,-1)")
                db.execSQL("INSERT INTO stock_corrections VALUES('correction','product','PhysicalCount',3,'Synthetic count',4,3,-1,103,3)")
                db.execSQL("INSERT INTO stock_arrivals(operationId,productId,quantity,unitCostRupees,previousBalance,resultingBalance,recordedAt,revision) VALUES('arrival','product',1,2,3,4,104,4)")
                db.execSQL("INSERT INTO stock_sync_outbox(operationId,productId,actorUid,datasetId,kind,payload,revision) VALUES('legacy-stock','product','actor','dataset','arrival','{}',5)")
                db.execSQL("INSERT INTO stock_sync_heads VALUES('product','dataset',6)")
                db.execSQL("INSERT INTO offline_allocations VALUES('product','designation',1)")
                db.execSQL("INSERT INTO offline_sale_queue VALUES('sale','designation','actor',2)")
                db.execSQL("INSERT INTO online_checkout_receipts VALUES('sale','actor')")
                db.execSQL("INSERT INTO live_sync_clock(id,deviceId,lastIssuedMillis,counter,serverTimeOffsetMillis,serverAnchorMillis) VALUES(1,'installation',123,4,5,120)")
                db.execSQL("INSERT INTO live_sync_outbox(operationId,datasetId,epoch,actorUid,deviceId,kind,editedAtMillis,counter,payloadJson,payloadDigest,state,errorCode) VALUES('held','dataset',NULL,'actor','installation','edit',123,4,'{\"title\":\"Nut\"}','digest','awaiting-enrollment','offline')")
                db.execSQL("INSERT INTO live_record_versions VALUES('public','categories-category','{}','{}',0,6)")
                db.execSQL("INSERT INTO live_sync_inbox VALUES('epoch','public',7,'chunk','{}','{}')")
                db.execSQL("INSERT INTO live_sync_checkpoints VALUES('epoch','public',6)")
                db.execSQL("INSERT INTO live_sync_errors VALUES('error','public','categories-category','held','offline','pending',123)")
                db.execSQL("INSERT INTO live_sync_enrollments VALUES('dataset','actor','shops/synthetic','epoch','installation',122)")
            } finally { initial.close() }

            // Copy actual historical columns into actual exported DDL, indices and Room identity.
            HistoricalSchemaFixture.reconstruct(context, name, 22)
            val columns = historicalColumns()
            val before = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                assertEquals(22, db.version)
                db.rawQuery("PRAGMA table_info(categories)", null).use { cursor ->
                    assertFalse("Fixture must really lack the new column", rows(cursor).any { it[1] == "deleted" })
                }
                columns.mapValues { (table, fields) ->
                    db.rawQuery(select(table, fields), null).use { rows(it) }
                }
            }
            // A nonempty business fixture must successfully reopen through the real application path.
            val upgraded = Shop.openDatabase(context, name)
            try {
                val db = upgraded.openHelper.writableDatabase
                for ((table, fields) in columns.filterKeys { it !in LEGACY_CATALOG_TABLES }) {
                    val after = db.query(select(table, fields)).use { rows(it) }
                    assertEquals("Migration changed installed rows in $table", counts(before.getValue(table)), counts(after))
                }
                db.query("SELECT p.id,c.id,l.productId,s.saleId FROM products p JOIN categories c ON c.id=p.categoryId JOIN cart_lines l ON l.productId=p.id JOIN sale_lines s ON s.productId=p.id").use { cursor ->
                    assertTrue("Existing product, category, cart and receipt must remain linked", cursor.moveToFirst())
                    assertEquals(listOf("product", "category", "product", "sale"), (0 until cursor.columnCount).map { cursor.getString(it) })
                    assertFalse(cursor.moveToNext())
                }
                db.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                db.query("PRAGMA integrity_check").use { assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0)) }
                val deleted = db.query("PRAGMA table_info(categories)").use { cursor ->
                    rows(cursor).singleOrNull { it[1] == "deleted" }
                }
                // Intended behavioral RED: valid schema 22 reopens but has no durable category marker.
                assertNotNull("Installed schema 22 must gain categories.deleted on upgrade", deleted)
                requireNotNull(deleted)
                assertEquals("INTEGER", deleted[2])
                assertEquals("1", deleted[3])
                assertEquals("0", deleted[4])
                assertEquals(24, db.version)
                val tables = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table')").use { cursor ->
                    buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }
                assertEquals("Only the category column is additive; the four legacy catalog tables are dropped", columns.keys - LEGACY_CATALOG_TABLES, tables)
                db.query("SELECT deleted FROM categories WHERE id='category'").use { cursor ->
                    assertTrue(cursor.moveToFirst()); assertEquals(0, cursor.getInt(0))
                }
                db.execSQL("UPDATE categories SET deleted=1 WHERE id='category'")
            } finally { upgraded.close() }

            val reopened = Shop.openDatabase(context, name)
            try {
                val db = reopened.openHelper.writableDatabase
                db.query("SELECT deleted FROM categories WHERE id='category'").use { cursor ->
                    assertTrue(cursor.moveToFirst()); assertEquals(1, cursor.getInt(0))
                }
                for ((table, fields) in columns.filterKeys { it !in LEGACY_CATALOG_TABLES }) {
                    val after = db.query(select(table, fields)).use { rows(it) }
                    assertEquals("Category tombstone must retain existing rows in $table", counts(before.getValue(table)), counts(after))
                }
                db.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }

    /** Post-change verification after the parent verified the migration tracer RED -> GREEN. */
    @Test fun currentPortableCaptureRetainsDeletedCategoryAndItsProductCartReceiptReferences() = runBlocking {
        val name = "category-portable-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val product = shop.createProduct("Synthetic nut", category, "", "5", "10")
                val completed = shop.createCart()
                val completedVersion = shop.saveCart(completed, 0, "Synthetic receipt", mapOf(product to "1"))
                shop.checkout(completed, completedVersion, "10")
                val cart = shop.createCart()
                shop.saveCart(cart, 0, "Synthetic draft", mapOf(product to "2"))
                val source = Shop.openDatabase(context, name)
                val evidence = LiveRecordVersionRow("public", "categories-$category", "{}", "{}", true, 7)
                try {
                    // Persistence fixture, not a test of the parent-owned delete command.
                    source.openHelper.writableDatabase.execSQL("UPDATE categories SET deleted=1 WHERE id=?", arrayOf(category))
                    source.dao().putLiveRecordVersion(evidence)
                    source.dao().insertLiveSyncEnrollment(LiveSyncEnrollmentRow(shop.snapshot().datasetId, "synthetic-actor", "shops/synthetic", "epoch", "installation", 123))
                } finally { source.close() }
                val before = shop.snapshot()
                val capture = shop.captureLocalBackup()
                ZipFile(capture.file).use { zip ->
                    for (entry in listOf("manifest.json", "schema.json")) {
                        val metadata = JSONObject(zip.getInputStream(zip.getEntry(entry)).bufferedReader().use { it.readText() })
                        assertEquals("Current captures must not be labelled as an older schema", 24, metadata.getInt("roomVersion"))
                    }
                }
                val contents = LocalBackup.read(context, capture.file)
                assertEquals("1", contents.tables.getValue("categories").records.single { it["id"] == category }["deleted"])
                assertTrue(contents.tables.keys.intersect(LocalBackup.deviceTables).isEmpty())
                shop.validateLocalRestore(capture.file).use { restored ->
                    assertEquals(before.datasetId, restored.snapshot.datasetId)
                    assertEquals(before.revision, restored.snapshot.revision)
                    assertTrue(restored.snapshot.categories.single { it.id == category }.deleted)
                    assertEquals(product, restored.snapshot.products.single().id)
                    assertEquals(4L, restored.snapshot.products.single().quantity)
                    assertEquals(cart, restored.snapshot.carts.single().id)
                    assertEquals(completed, restored.history.sales.single().cartId)
                    assertEquals(product, restored.history.saleLines.single().productId)
                    val staged = Shop.openDatabase(context, File(restored.directory, "shop.db").absolutePath)
                    try {
                        assertEquals(category, staged.dao().products().single().categoryId)
                        assertEquals(product, staged.dao().cartLines().single().productId)
                        assertEquals(listOf(evidence), staged.dao().liveRecordVersions())
                        for (table in LocalBackup.deviceTables) staged.openHelper.writableDatabase.query("SELECT COUNT(*) FROM `$table`").use {
                            assertTrue(it.moveToFirst()); assertEquals("Restoring must not recreate device authority: $table", 0, it.getInt(0))
                        }
                        staged.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                        staged.openHelper.writableDatabase.query("PRAGMA integrity_check").use { assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0)) }
                    } finally { staged.close() }
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    /** Post-change compatibility verification using actual source DDL and portable metadata. */
    @Test fun everySupportedHistoricalPortableSchemaDefaultsCategoryDeletionToFalse() = runBlocking {
        for (version in (1..7).toList() + (17..22).toList()) {
            val name = "category-source-$version-${UUID.randomUUID()}.db"
            val archive = File(context.cacheDir, "category-source-$version-${UUID.randomUUID()}.zip")
            try {
                lateinit var category: String
                lateinit var product: String
                lateinit var dataset: String
                lateinit var cart: String
                lateinit var completed: String
                var revision = 0L
                Shop.open(context, name).use { shop ->
                    category = shop.snapshot().categories.first().id
                    product = shop.createProduct("Synthetic nut", category, "", "5", "10")
                    completed = shop.createCart()
                    val editVersion = shop.saveCart(completed, 0, "Synthetic receipt", mapOf(product to "1"))
                    shop.checkout(completed, editVersion, "10")
                    cart = shop.createCart()
                    shop.saveCart(cart, 0, "Synthetic draft", mapOf(product to "2"))
                    dataset = shop.snapshot().datasetId
                    revision = shop.snapshot().revision
                }
                HistoricalSchemaFixture.reconstruct(context, name, version)
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    assertEquals(version, db.version)
                    db.rawQuery("PRAGMA table_info(categories)", null).use { cursor ->
                        assertFalse("Source $version must genuinely lack deleted", rows(cursor).any { it[1] == "deleted" })
                    }
                }
                HistoricalSchemaFixture.capture(context, name, archive, emptyMap())
                assertFalse("Historical category CSV must not be patched to current columns", "deleted" in LocalBackup.read(context, archive).tables.getValue("categories").columns)
                RestoreValidation.prepare(context, archive, context.cacheDir).use { restored ->
                    assertEquals("schema $version", dataset, restored.snapshot.datasetId)
                    assertEquals(revision, restored.snapshot.revision)
                    assertFalse("Absent source column must default false for schema $version", restored.snapshot.categories.single { it.id == category }.deleted)
                    assertEquals(product, restored.snapshot.products.single().id)
                    assertEquals(4L, restored.snapshot.products.single().quantity)
                    assertEquals(cart, restored.snapshot.carts.single().id)
                    assertEquals(completed, restored.history.sales.single().cartId)
                    assertEquals(product, restored.history.saleLines.single().productId)
                    val staged = Shop.openDatabase(context, File(restored.directory, "shop.db").absolutePath)
                    try {
                        assertEquals(24, staged.openHelper.writableDatabase.version)
                        assertFalse(staged.dao().categories().single { it.id == category }.deleted)
                        assertEquals(category, staged.dao().products().single().categoryId)
                        staged.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                        staged.openHelper.writableDatabase.query("PRAGMA integrity_check").use { assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0)) }
                    } finally { staged.close() }
                }
            } finally { context.deleteDatabase(name); archive.delete() }
        }
    }

    private fun historicalColumns(): Map<String, List<String>> = context.assets
        .open("com.nadim.bikepart.shop.ShopDatabase/22.json").bufferedReader().use { reader ->
            val entities = JSONObject(reader.readText()).getJSONObject("database").getJSONArray("entities")
            (0 until entities.length()).associate { index ->
                val entity = entities.getJSONObject(index)
                val fields = entity.getJSONArray("fields")
                entity.getString("tableName") to (0 until fields.length()).map { fields.getJSONObject(it).getString("columnName") }
            }
        }

    private fun select(table: String, fields: List<String>) =
        "SELECT ${fields.joinToString(",") { "`$it`" }} FROM `$table`"

    private fun rows(cursor: Cursor): List<List<String?>> = buildList {
        while (cursor.moveToNext()) add((0 until cursor.columnCount).map { if (cursor.isNull(it)) null else cursor.getString(it) })
    }

    private fun counts(rows: List<List<String?>>) = rows.groupingBy { it }.eachCount()
}
