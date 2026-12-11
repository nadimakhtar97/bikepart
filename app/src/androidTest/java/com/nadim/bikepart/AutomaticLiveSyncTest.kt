package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Local durability tracer: deliberately no remote catalog/checkpoint in this fixture. */
class AutomaticLiveSyncTest {
    @Test fun productBeforeFirstPublicationHasDurableIntent() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "automatic-local-${UUID.randomUUID()}.db"
        try {
            val product = Shop.open(context, name).use { shop ->
                shop.writeCatalog("synthetic-admin") {
                    createProduct("Synthetic brake pad", snapshot().categories.first().id, "", "0", "80")
                }.also { id -> assertEquals(id, shop.snapshot().products.single().id) }
            }
            Shop.open(context, name).use { shop ->
                assertEquals(product, shop.snapshot().products.single().id)
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    val hasOutbox = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='live_sync_outbox'", null)
                        .use { it.moveToFirst() }
                    val count = if (!hasOutbox) 0L else db.rawQuery("SELECT COUNT(*) FROM live_sync_outbox WHERE actorUid = ?", arrayOf("synthetic-admin"))
                        .use { it.moveToFirst(); it.getLong(0) }
                    assertTrue("Business row survived reopen but its durable live intent is absent", count > 0)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
