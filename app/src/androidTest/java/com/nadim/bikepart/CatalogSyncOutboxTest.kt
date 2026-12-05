package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.ConfirmedSellingPrice
import com.nadim.bikepart.shop.SellingPriceResolution
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID

class CatalogSyncOutboxTest {
    @Test fun sellingPriceEditsSurviveRestartAndAConflictRestoresTheConfirmedPrice() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "price-sync-${UUID.randomUUID()}.db"
        try {
            lateinit var productId: String
            lateinit var sku: String
            Shop.open(context, name).use { shop ->
                productId = shop.createProduct("Brake pad", shop.snapshot().categories.first().id, "", "4", "80")
                sku = shop.snapshot().products.single().sku
                shop.setSellingPrice(productId, "90", actorUid = "admin")
            }

            Shop.open(context, name).use { shop ->
                val edit = shop.observeSellingPriceEdits("admin").first().single()
                assertEquals(80L, edit.basePriceRupees)
                assertEquals(90L, shop.snapshot().products.single().priceRupees)
                assertTrue(shop.observeSellingPriceEdits("other-admin").first().isEmpty())
                val confirmed = ConfirmedSellingPrice(productId, sku, 110, version = 1, operationId = "other-phone")
                shop.applyConfirmedSellingPrice(confirmed)
                assertEquals(90L, shop.snapshot().products.single().priceRupees)

                shop.applyConfirmedSellingPrice(confirmed, SellingPriceResolution(edit.operationId, conflict = true))
                assertEquals(110L, shop.snapshot().products.single().priceRupees)
                assertTrue(shop.observeSellingPriceEdits("admin").first().isEmpty())
                assertEquals(90L, JSONObject(shop.pendingCatalogSync().last().afterJson).getLong("priceRupees"))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun catalogDependenciesAndProductsRollBackWhenTheSyncQueueCannotCommit() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "catalog-rollback-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                shop.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1), false)
                val before = shop.snapshot()
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
                    db.execSQL("""CREATE TRIGGER reject_catalog_mutation BEFORE INSERT ON catalog_mutations
                        BEGIN SELECT RAISE(ABORT, 'fail catalog mutation'); END""")
                }
                try {
                    shop.writeCatalog("admin") {
                        val location = createLocation("Bin 10")
                        createProduct("Spoke", before.categories.first().id, "", "5", "30",
                            locationIds = setOf(location))
                    }
                    fail("The product and its storage location committed without a catalog mutation")
                } catch (_: android.database.SQLException) {
                    assertEquals(before, shop.snapshot())
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun versionOneUpgradesAndProductUpdatesCommitWithTheirQueue() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "catalog-sync-${UUID.randomUUID()}.db"
        val path = context.getDatabasePath(name).path
        try {
            lateinit var productId: String
            lateinit var datasetId: String
            Shop.open(context, name).use { shop ->
                val initial = shop.snapshot()
                datasetId = initial.datasetId
                productId = shop.createProduct("Brake pad", initial.categories.first().id, "", "4", "80")
            }

            val versionOne = context.assets.open("com.nadim.bikepart.shop.ShopDatabase/1.json")
                .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            SQLiteDatabase.openDatabase(path, null, 0).use { db ->
                db.execSQL("DROP TABLE product_photo_sync")
                db.execSQL("DROP TABLE catalog_mutations")
                db.execSQL("DROP TABLE catalog_sync_outbox")
                db.execSQL("DROP TABLE catalog_confirmed_prices")
                db.execSQL("DROP TABLE catalog_receive_checkpoint")
                db.execSQL("DROP TABLE catalog_confirmed_aliases")
                db.execSQL("DROP TABLE catalog_stock_confirmations")
                db.execSQL("UPDATE room_master_table SET identity_hash = ? WHERE id = 42",
                    arrayOf(versionOne.getString("identityHash")))
                db.version = 1
            }

            Shop.open(context, name).use { shop ->
                val snapshot = shop.snapshot()
                assertEquals(datasetId, snapshot.datasetId)
                assertEquals(4L, snapshot.products.single().quantity)
                assertEquals(productId, snapshot.products.single().id)
                assertTrue(shop.pendingCatalogSync().isEmpty())

                shop.setSellingPrice(productId, "90")
                val edit = shop.pendingCatalogSync().single()
                assertEquals(80L, JSONObject(checkNotNull(edit.beforeJson)).getLong("priceRupees"))
                assertEquals(90L, JSONObject(edit.afterJson).getLong("priceRupees"))
                assertEquals(shop.snapshot().revision, edit.revision)

                SQLiteDatabase.openDatabase(path, null, 0).use { db ->
                    db.execSQL("""CREATE TRIGGER reject_catalog_queue BEFORE INSERT ON catalog_sync_outbox
                        BEGIN SELECT RAISE(ABORT, 'fail catalog queue'); END""")
                }
                try {
                    shop.setSellingPrice(productId, "110")
                    fail("The product write committed without a queue record")
                } catch (_: android.database.SQLException) {
                    assertEquals(90L, shop.snapshot().products.single().priceRupees)
                    assertEquals(listOf(edit), shop.pendingCatalogSync())
                } finally {
                    SQLiteDatabase.openDatabase(path, null, 0).use { it.execSQL("DROP TRIGGER reject_catalog_queue") }
                }

                val created = shop.createProduct("Nut", snapshot.categories.first().id, "", "5", "2")
                val entry = shop.pendingCatalogSync().last()
                assertEquals(created, entry.operationId)
                assertNull(entry.beforeJson)
                assertEquals(5L, JSONObject(entry.afterJson).getLong("openingStock"))
            }

            Shop.open(context, name).use { reopened ->
                assertEquals(2, reopened.pendingCatalogSync().size)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
