package com.nadim.bikepart

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class Schema25LegacyTableDropTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val name = "schema25-drop-test.db"

    private val DROPPED = setOf(
        "catalog_sync_outbox", "catalog_confirmed_prices",
        "catalog_confirmed_aliases", "catalog_mutations",
        "catalog_receive_checkpoint", "catalog_stock_confirmations",
    )
    private val KEPT = listOf("live_record_versions", "products", "balances")
    private val product = "11111111-1111-4111-8111-111111111111"
    private val category = "22222222-2222-4222-8222-222222222222"

    @Test fun migrationFrom24DropsLegacyTables() = runBlocking {
        context.deleteDatabase(name)
        seedSchema24()

        val seeded = Shop.open(context, name).use { shop ->
            shop.snapshot().products.associate { it.id to it.quantity }
        }

        val db = Shop.openDatabase(context, name)
        val evidence = try { db.dao().liveRecordVersions() } finally { db.close() }
        assertTrue("v2 evidence must survive the drop", evidence.isNotEmpty())

        val tables = SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            raw.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(0)) }
            }
        }
        assertEquals("dropped tables", emptySet<String>(), tables intersect DROPPED)
        assertTrue("kept tables", tables.containsAll(KEPT))

        val reopened = Shop.open(context, name).use { shop ->
            shop.snapshot().products.associate { it.id to it.quantity }
        }
        assertEquals("stock untouched", seeded, reopened)
    }

    /** Genuine schema-24 fixture built from the checked-in export, so RED and GREEN share one input. */
    private fun seedSchema24() {
        val schema = context.assets
            .open("com.nadim.bikepart.shop.ShopDatabase/24.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        context.getDatabasePath(name).parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: org.json.JSONArray()
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("INSERT INTO shop_state(id,datasetId,revision,appearance) VALUES(1,'${UUID.randomUUID()}',7,'System')")
            db.execSQL("INSERT INTO categories(id,name,normalizedName,position) VALUES('$category','Hardware','hardware',0)")
            db.execSQL("INSERT INTO products(id,sku,title,categoryId,description,priceRupees) VALUES('$product','BP-${product.uppercase()}','Synthetic nut','$category','',5)")
            db.execSQL("INSERT INTO balances VALUES('$product',3)")
            db.execSQL("INSERT INTO opening_stock(productId,quantity,recordedAt) VALUES('$product',3,1)")
            db.execSQL("INSERT INTO live_record_versions VALUES('public','products-$product','{}','{}',0,1)")
            db.version = 24
        }
    }
}
