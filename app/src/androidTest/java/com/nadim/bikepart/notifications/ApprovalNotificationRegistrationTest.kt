package com.nadim.bikepart.notifications

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.sync.NotificationBindingResult
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ApprovalNotificationRegistrationTest {
    private val scope = PrimaryCheckoutScope("demo-bikepart-ci", "synthetic-shop",
        "12345678-1234-1234-1234-123456789abc", "abcdef12-1234-1234-1234-abcdef123456", 1)
    private val install = "a".repeat(64)
    private val request = "abcdef12-1234-1234-1234-abcdef123456"
    private val first = "11111111-1111-1111-1111-111111111111"
    private val second = "22222222-2222-2222-2222-222222222222"
    private val now = 1_000_000L
    private val expiration = now + 30L * 86_400_000

    @Test fun rotatingTokenAndAccountInvalidatesHintsAndPersistsDedupAcrossRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.noBackupFilesDir, "approval-hint-test-${UUID.randomUUID()}")
        try {
            val store = ApprovalNotificationRegistrationStore(file)
            val controller = ApprovalNotificationRegistration(store) { now }
            var calls = 0
            suspend fun ensure(actor: String, token: String, result: String) = controller.ensure(actor, scope, install, token, { true }) {
                calls++; NotificationBindingResult(install, result, expiration)
            }
            assertEquals(first, ensure("owner", "token-A", first)?.bindingId)
            assertEquals(first, ensure("owner", "token-A", second)?.bindingId)
            assertEquals(1, calls)
            val old = ApprovalNotificationHint(request, 1, first)
            assertFalse(store.consume(old, "admin", install, now))
            assertFalse(store.consume(old, "owner", "b".repeat(64), now))
            assertTrue(store.consume(old, "owner", install, now))
            assertFalse(ApprovalNotificationRegistrationStore(file).consume(old, "owner", install, now))
            assertTrue(store.matches(old, "owner", install, now)) // tap is different from delivery dedup
            assertEquals(second, ensure("owner", "token-B", second)?.bindingId)
            assertFalse(store.matches(old, "owner", install, now))
            val next = ApprovalNotificationHint(request, 2, second)
            assertTrue(store.consume(next, "owner", install, now))
            assertFalse(store.consume(next, "owner", install, expiration))
            assertEquals(first, ensure("admin", "token-B", first)?.bindingId)
            assertFalse(store.matches(ApprovalNotificationHint(request, 3, first), "owner", install, now))
            assertTrue(store.matches(ApprovalNotificationHint(request, 3, first), "admin", install, now))
            // ViewModel cleanup uses the actual current account evaluated under
            // the store lock, not a stale sign-out event's captured UID.
            assertFalse(store.clearForeign { "admin" })
            assertTrue(store.clearForeign { null })
            assertFalse(ApprovalNotificationRegistrationStore(file).matches(ApprovalNotificationHint(request, 3, first), "admin", install, now))
            assertEquals(3, calls)
        } finally { file.delete() }
    }

    @Test fun aLateBindingResultAfterAccountOrScopeChangeCannotBeRetained() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.noBackupFilesDir, "approval-hint-test-${UUID.randomUUID()}")
        try {
            val store = ApprovalNotificationRegistrationStore(file)
            val controller = ApprovalNotificationRegistration(store) { now }
            var current = true
            val result = controller.ensure("owner", scope, install, "token-A", { current }) {
                current = false
                NotificationBindingResult(install, first, expiration)
            }
            assertNull(result)
            assertNull(store.read())
            assertFalse(store.matches(ApprovalNotificationHint(request, 1, first), "owner", install, now))
        } finally { file.delete() }
    }
}
