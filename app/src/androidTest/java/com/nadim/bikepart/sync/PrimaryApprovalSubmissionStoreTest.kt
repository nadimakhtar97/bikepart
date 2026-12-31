package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class PrimaryApprovalSubmissionStoreTest {
    @Test fun durableIntentIsExactAcrossNewStoreAndIsolatedByAccountScopeAndDevice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.noBackupFilesDir, "approval-intent-test-${UUID.randomUUID()}")
        val scope = PrimaryCheckoutScope("demo-bikepart-ci", "shop", UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0)
        val request = PrimarySelectionApprovalRequest(UUID.randomUUID().toString(), scope, "a".repeat(64),
            "Synthetic phone", PrimarySelectionPrior("unconfigured", null, null), "Counter setup")
        try {
            val first = PrimaryApprovalSubmissionStore(root)
            assertEquals(request, first.retain("owner", request))
            val restarted = PrimaryApprovalSubmissionStore(root)
            assertEquals(request, restarted.read("owner", scope, request.installationId))
            assertEquals(request, restarted.retain("owner", request.copy(requestId = UUID.randomUUID().toString())))
            assertNull(restarted.read("different", scope, request.installationId))
            assertNull(restarted.read("owner", scope.copy(checkoutFence = 1), request.installationId))
            assertNull(restarted.read("owner", scope, "b".repeat(64)))
            assertTrue(runCatching { restarted.retain("owner", request.copy(reason = "Changed")) }.isFailure)
            restarted.confirm("owner", request.copy(requestId = UUID.randomUUID().toString()))
            assertEquals(request, restarted.read("owner", scope, request.installationId))
            restarted.confirm("owner", request)
            assertNull(restarted.read("owner", scope, request.installationId))
        } finally { root.deleteRecursively() }
    }
    @Test fun corruptIntentCannotBeOverwrittenWithAnotherRequest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.noBackupFilesDir, "approval-intent-corrupt-${UUID.randomUUID()}")
        val scope = PrimaryCheckoutScope("demo-bikepart-ci", "shop", UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0)
        val request = PrimarySelectionApprovalRequest(UUID.randomUUID().toString(), scope, "a".repeat(64),
            "Synthetic phone", PrimarySelectionPrior("unconfigured", null, null), "")
        try {
            val store = PrimaryApprovalSubmissionStore(root)
            store.retain("owner", request)
            val file = root.listFiles()!!.single { it.extension == "json" }
            file.writeText("invalid retained intent")
            assertTrue(runCatching { store.read("owner", scope, request.installationId) }.isFailure)
            assertTrue(runCatching { store.retain("owner", request.copy(requestId = UUID.randomUUID().toString())) }.isFailure)
            assertEquals("invalid retained intent", file.readText())
        } finally { root.deleteRecursively() }
    }

}
