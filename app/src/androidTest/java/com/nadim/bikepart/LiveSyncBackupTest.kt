package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Current restore never converts accepted evidence into outgoing edits. */
class LiveSyncBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val newTables = setOf("live_sync_outbox", "live_record_versions", "live_sync_inbox", "live_sync_checkpoints", "live_sync_clock", "live_sync_errors")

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
}
