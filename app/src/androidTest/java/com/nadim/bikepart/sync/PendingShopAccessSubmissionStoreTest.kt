package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class PendingShopAccessSubmissionStoreTest {
    @Test fun uncertainSubmissionRetainsExactIntentAcrossReopenAndAccountChange() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.noBackupFilesDir, "pending-shop-access-test-${UUID.randomUUID()}")
        val intent = PendingShopAccessIntent(UUID.randomUUID().toString(), "I need shop access")
        try {
            val first = PendingShopAccessSubmissionStore(root)
            assertEquals(intent, first.retain("applicant", intent))
            val reopened = PendingShopAccessSubmissionStore(root)
            assertEquals(intent, reopened.read("applicant"))
            assertEquals(intent, reopened.retain("applicant", intent.copy(requestId = UUID.randomUUID().toString())))
            assertNull(reopened.read("another-account"))
            assertTrue(runCatching { reopened.retain("applicant", intent.copy(reason = "Changed")) }.isFailure)
            reopened.confirm("applicant", intent.copy(requestId = UUID.randomUUID().toString()))
            assertEquals(intent, reopened.read("applicant"))
            reopened.confirm("another-account", intent)
            assertEquals(intent, reopened.read("applicant"))
            reopened.confirm("applicant", intent)
            assertNull(reopened.read("applicant"))
        } finally { root.deleteRecursively() }
    }

    @Test fun corruptIntentFailsClosedAndCannotBeReplaced() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.noBackupFilesDir, "pending-shop-corrupt-test-${UUID.randomUUID()}")
        val intent = PendingShopAccessIntent(UUID.randomUUID().toString(), "")
        try {
            val store = PendingShopAccessSubmissionStore(root)
            store.retain("applicant", intent)
            val file = root.listFiles()!!.single { it.extension == "json" }
            file.writeText("corrupt")
            assertTrue(runCatching { store.read("applicant") }.isFailure)
            assertTrue(runCatching { store.retain("applicant", intent.copy(requestId = UUID.randomUUID().toString())) }.isFailure)
            assertEquals("corrupt", file.readText())
        } finally { root.deleteRecursively() }
    }
}
