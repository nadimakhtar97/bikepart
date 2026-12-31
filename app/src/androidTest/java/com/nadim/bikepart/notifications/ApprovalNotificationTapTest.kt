package com.nadim.bikepart.notifications

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ApprovalNotificationTapTest {
    private val scope = PrimaryCheckoutScope("demo-bikepart-ci", "synthetic-shop",
        "12345678-1234-1234-1234-123456789abc", "abcdef12-1234-1234-1234-abcdef123456", 1)
    private val install = "a".repeat(64)
    private val hint = ApprovalNotificationHint("abcdef12-1234-1234-1234-abcdef123456", 2, "11111111-1111-1111-1111-111111111111")
    private val now = 1_000_000L

    @Test fun notificationIntentContainsOnlyOpaqueFieldsAndRejectsUnknownExtras() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = ApprovalNotificationTap.intent(context, hint)
        assertEquals(hint, ApprovalNotificationTap.parse(intent))
        assertNull(ApprovalNotificationTap.parse(Intent(intent).putExtra("privateDetails", "bad")))
        assertNull(ApprovalNotificationTap.parse(Intent(intent).setAction("unexpected")))
        assertNull(ApprovalNotificationTap.parse(Intent(intent).putExtra("eventId", 9)))
    }

    @Test fun onlyCurrentBindingAndAuthorizedCurrentDetailCanResolveTap() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.noBackupFilesDir, "approval-tap-test-${UUID.randomUUID()}")
        try {
            val store = ApprovalNotificationRegistrationStore(file)
            val saved = ApprovalNotificationRegistrationRecord("owner", scope, install, "b".repeat(64), hint.bindingId, now + 100)
            store.replace(saved)
            var calls = 0
            var current = true
            suspend fun resolve(actor: String, expectedScope: PrimaryCheckoutScope = scope, remote: VerifiedApprovalNotificationTarget?) =
                ApprovalNotificationTap.resolve(hint, store, actor, install, expectedScope, { now }, { current }) { id ->
                    calls++; assertEquals(hint.requestId, id); remote
                }
            val target = VerifiedApprovalNotificationTarget(scope, hint.requestId, 3)
            assertNull(resolve("admin", remote = target))
            assertNull(resolve("owner", expectedScope = scope.copy(checkoutFence = 2), remote = target))
            assertEquals(0, calls)
            assertNull(resolve("owner", remote = null))
            assertNull(resolve("owner", remote = target.copy(revision = 1)))
            assertNull(resolve("owner", remote = target.copy(requestId = UUID.randomUUID().toString())))
            assertNull(resolve("owner", remote = target.copy(scope = scope.copy(checkoutFence = 2))))
            assertEquals(hint.requestId, resolve("owner", remote = target))
            val stale = ApprovalNotificationTap.resolve(hint, store, "owner", install, scope, { now }, { current }) {
                current = false; target
            }
            assertNull(stale)
            current = true
            val cleared = ApprovalNotificationTap.resolve(hint, store, "owner", install, scope, { now }, { current }) {
                store.clear(); target
            }
            assertNull(cleared)
        } finally { file.delete() }
    }
}
