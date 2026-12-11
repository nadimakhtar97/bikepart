package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.CatalogReceiveCheckpoint
import com.nadim.bikepart.shop.Shop
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L1: catalog writes must be v2-only.
 *
 * A shipped v1 install keeps a `catalog_receive_checkpoint` row, seeded here so the former
 * legacy-write trigger is present in the fixture; schema 24 drops `catalog_mutations` entirely.
 * A fresh database's live intent is unbound (`awaiting-enrollment`, null epoch), which is why the
 * assertion reads `observeHeldLiveProductIntents()`: `observeLiveProductOutbox()` only reports
 * intents that already carry an enrolled epoch.
 */
class CatalogWriteNoLegacyMutationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun editingAProductQueuesLiveIntentAndNoLegacyMutation() = runBlocking {
        val name = "catalog-write-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { }
            val db = Shop.openDatabase(context, name)
            try {
                db.dao().putCatalogCheckpoint(CatalogReceiveCheckpoint(sequence = 1))
            } finally {
                db.close()
            }
            Shop.open(context, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                shop.writeCatalog("synthetic-admin") {
                    val id = createProduct("Bolt", category, "", "12", "80")
                    setSellingPrice(id, "85")
                }
                val legacyTable = Shop.openDatabase(context, name).let { db ->
                    try {
                        db.openHelper.writableDatabase.query("SELECT name FROM sqlite_master WHERE type='table' AND name='catalog_mutations'").use { it.moveToFirst() }
                    } finally { db.close() }
                }
                assertFalse("legacy catalog_mutations table must be dropped", legacyTable)
                assertTrue("live intent queued", shop.observeHeldLiveProductIntents().first() > 0)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
