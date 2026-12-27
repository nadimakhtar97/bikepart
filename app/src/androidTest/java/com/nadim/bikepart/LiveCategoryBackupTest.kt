package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Current-format category tombstone and backup coverage. */
class LiveCategoryBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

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
                val allEvidence = try {
                    // Persistence fixture, not a test of the parent-owned delete command.
                    source.openHelper.writableDatabase.execSQL("UPDATE categories SET deleted=1 WHERE id=?", arrayOf(category))
                    source.dao().putLiveRecordVersion(evidence)
                    source.dao().insertLiveSyncEnrollment(LiveSyncEnrollmentRow(shop.snapshot().datasetId, "synthetic-actor", "shops/synthetic", "epoch", "installation", 123))
                    source.dao().liveRecordVersions().also { versions ->
                        assertTrue(evidence in versions)
                        assertTrue(versions.any { it.recordKey == "carts-$completed" && it.tombstone })
                    }
                } finally { source.close() }
                val before = shop.snapshot()
                val capture = shop.captureLocalBackup()
                ZipFile(capture.file).use { zip ->
                    for (entry in listOf("manifest.json", "schema.json")) {
                        val metadata = JSONObject(zip.getInputStream(zip.getEntry(entry)).bufferedReader().use { it.readText() })
                        assertEquals("Current captures must not be labelled as an older schema", 1, metadata.getInt("roomVersion"))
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
                        assertEquals(allEvidence, staged.dao().liveRecordVersions())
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
}
