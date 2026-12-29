package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DailyDraftTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val midnight = Instant.parse("2028-02-29T18:30:00Z").toEpochMilli()

    private suspend fun withDatabase(name: String, block: suspend (ShopDatabase) -> Unit) {
        val db = Shop.openDatabase(context, name)
        try { block(db) } finally { db.close() }
    }

    @Test fun freshBaselineOpensAllTablesAndSaleDraftUsesDailyWriter() = runBlocking {
        val name = "fresh-schema-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val first = shop.createSaleDraft()
                shop.discardCart(first, 0)
                val second = shop.createSaleDraft()
                assertEquals(1L, shop.snapshot().carts.single().displayNumber)
                shop.saveCart(second, 0, "Customer", emptyMap())
                withDatabase(name) { db ->
                    val sqlite = db.openHelper.writableDatabase
                    assertEquals(1, sqlite.version)
                    assertEquals(1L, db.dao().draftNumber(second)?.ordinal)
                    val tables = sqlite.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table')").use { c ->
                        buildSet { while (c.moveToNext()) add(c.getString(0)) }
                    }
                    assertEquals(LocalBackup.businessTables + LocalBackup.deviceTables, tables)
                    sqlite.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                    sqlite.query("PRAGMA integrity_check").use { assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0)) }
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun oldInstalledDatabaseCannotSilentlyDowngradeOrEraseRecords() = runBlocking {
        val name = "old-schema-${UUID.randomUUID()}.db"
        val source = Shop.openDatabase(context, name)
        try {
            source.openHelper.writableDatabase.execSQL("INSERT INTO shop_state(id,datasetId,revision,appearance) VALUES(1,'synthetic-marker',0,'System')")
        } finally { source.close() }
        try {
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
                // Simulate an installed v28 database with the identical table layout.
                db.version = 28
            }
            val incompatible = Shop.openDatabase(context, name)
            try {
                assertTrue("Opening an unreleased old installation must fail", runCatching { incompatible.openHelper.writableDatabase }.isFailure)
            } finally { incompatible.close() }
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
                assertEquals(28, db.version)
                db.rawQuery("SELECT datasetId FROM shop_state", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("synthetic-marker", cursor.getString(0))
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun previewRestartRolloverAndReceipt() = runBlocking {
        val name = "daily-${UUID.randomUUID()}.db"
        try {
            val kept = Shop.open(context, name).use { shop ->
                shop.withCartActor("cashier") {
                    val empty = createDailyDraft(midnight - 1)
                    discardCart(empty, 0)
                    withDatabase(name) { assertTrue(it.dao().liveSyncOutbox().isEmpty()) }
                    val first = createDailyDraft(midnight - 1)
                    assertNotEquals(empty, first)
                    assertEquals(2L, snapshot().carts.single().number)
                    assertEquals(1L, snapshot().carts.single().displayNumber)
                    saveCart(first, 0, "", emptyMap(), customerPhone = "123")
                    withDatabase(name) { assertEquals("create", it.dao().liveSyncOutbox().single().kind) }
                    val next = createDailyDraft(midnight - 1)
                    saveCart(next, 0, "Customer", emptyMap())
                    discardCart(next, 1)
                    first
                }
            }
            Shop.open(context, name).use { shop ->
                val today = shop.createDailyDraft(midnight)
                val yesterday = shop.createDailyDraft(midnight - 1)
                val carts = shop.snapshot().carts.associateBy { it.id }
                assertEquals(1L, carts.getValue(today).displayNumber)
                assertEquals(3L, carts.getValue(yesterday).displayNumber)
                assertEquals(1L, carts.getValue(kept).displayNumber)
                val item = shop.createProduct("Pad", shop.snapshot().categories.first().id, "", "5", "20")
                shop.saveCart(kept, 1, "", mapOf(item to "1"))
                val sale = shop.checkout(kept, 2, "20")
                assertEquals(2L, sale.cartNumber)
                assertEquals(1L, sale.displayNumber)
                assertEquals(sale, shop.checkout(kept, 2, "20"))
                assertEquals(4L, shop.snapshot().products.single().quantity)
                withDatabase(name) { db ->
                    val filter = SalesFilter(ZoneId.of("Asia/Kolkata"), query = "Draft 1", cartPrefix = "Draft ")
                    assertEquals(1L, SalesHistoryQuery(db.dao(), filter).read(null, null).matchCount)
                    assertEquals(0L, SalesHistoryQuery(db.dao(), filter.copy(query = "Draft 2")).read(null, null).matchCount)
                }
                val backup = shop.captureLocalBackup()
                shop.validateLocalRestore(backup.file).use { restored ->
                    assertEquals(3L, restored.snapshot.carts.single { it.id == yesterday }.displayNumber)
                    withDatabase(java.io.File(restored.directory, "shop.db").absolutePath) {
                        assertEquals(1L, it.dao().draftNumber(kept)?.ordinal)
                    }
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun concurrentSavesAndOfflineRetryKeepOriginalIds() = runBlocking {
        val name = "daily-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val item = shop.createProduct("Bolt", shop.snapshot().categories.first().id, "", "4", "10")
                val legacy = shop.createCart()
                val a = shop.createDailyDraft(midnight)
                val b = shop.createDailyDraft(midnight)
                val saveA = async { shop.saveCart(a, 0, "", mapOf(item to "1")) }
                val saveB = async { shop.saveCart(b, 0, "B", emptyMap()) }
                saveA.await()
                saveB.await()
                val rows = shop.snapshot().carts.associateBy { it.id }
                assertNull(rows.getValue(legacy).displayDay)
                assertEquals(setOf(1L, 2L), setOf(rows.getValue(a).displayNumber, rows.getValue(b).displayNumber))
                val (scope, device) = bindSyntheticPrimary(shop, context, name)
                val cashier = com.nadim.bikepart.sync.ShopMembership("cashier", com.nadim.bikepart.sync.ShopRole.Owner, emptySet())
                val sale = shop.checkoutAsPrimary(scope, device, cashier, a, 1, "10") { true }
                assertEquals(sale, shop.checkoutAsPrimary(scope, device, cashier, a, 1, "10") { true })
                val payload = JSONObject(shop.pendingPrimaryLedger().single { it.operationId == sale.id }.payload)
                assertEquals(a, payload.getString("cartId"))
                assertEquals(rows.getValue(a).number, payload.getLong("cartNumber"))
                assertEquals(rows.getValue(a).displayNumber, readDraftNumber(payload, a)?.ordinal)
                assertEquals(3L, shop.snapshot().products.single().quantity)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun receiptExtensionIsOptionalAndVersioned() {
        val row = DraftNumberRow("sale", "phone", "2028-02-29", 3)
        val payload = JSONObject().put("originDeviceId", row.origin)
        assertNull(readDraftNumber(payload, row.cartId))
        val label = row.receiptLabel()
        payload.put("draftDisplay", label)
        assertEquals(row, readDraftNumber(payload, row.cartId))
        label.put("version", 2)
        assertNull(readDraftNumber(payload, row.cartId))
        label.put("version", 1).put("ordinal", "0")
        assertNull(readDraftNumber(payload, row.cartId))
    }
}
