package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PermissionChangeSubmissionStoreTest {
    @Test fun sameCommandSurvivesProcessBoundaryAndCannotCrossActorOrScope() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val root=File(context.noBackupFilesDir,"permission-store-test-${UUID.randomUUID()}")
        try {
            val scope=PrimaryCheckoutScope("demo-bikepart-ci","bikepart-shop",UUID.randomUUID().toString(),UUID.randomUUID().toString(),0)
            val command=PermissionChangeIntent(UUID.randomUUID().toString(),setOf(ShopPermission.ReadSales),"  Reports  ")
            val store=PermissionChangeSubmissionStore(root)
            val retained=store.retain("owner",scope,command)
            assertEquals("Reports",retained.reason)
            val reopened=PermissionChangeSubmissionStore(root)
            assertEquals(retained,reopened.read("owner",scope))
            assertEquals(retained,reopened.retain("owner",scope,command.copy(requestId=UUID.randomUUID().toString())))
            assertNull(reopened.read("staff",scope));assertNull(reopened.read("owner",scope.copy(liveEpoch=UUID.randomUUID().toString())))
            assertTrue(runCatching { reopened.retain("owner",scope,command.copy(permissionIds=setOf(ShopPermission.ReceiveStock))) }.isFailure)
            reopened.confirm("owner",scope,retained.copy(requestId=UUID.randomUUID().toString()))
            assertEquals(retained,reopened.read("owner",scope))
            reopened.confirm("owner",scope,retained)
            assertNull(reopened.read("owner",scope))
        } finally { root.deleteRecursively() }
    }
}
