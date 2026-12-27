package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Current database enrollment durability, state binding and backup exclusion. */
class LiveOutboundStateTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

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

    @Test fun currentBackupRestoresWithoutEnrollmentAuthority() = runBlocking {
        val name = "enrollment-backup-${UUID.randomUUID()}.db"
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
        } finally { context.deleteDatabase(name) }
    }
}
