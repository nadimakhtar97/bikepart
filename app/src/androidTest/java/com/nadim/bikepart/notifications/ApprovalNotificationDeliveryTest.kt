package com.nadim.bikepart.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ApprovalNotificationDeliveryTest {
    private val scope = PrimaryCheckoutScope("demo-bikepart-ci", "synthetic-shop",
        "12345678-1234-1234-1234-123456789abc", "abcdef12-1234-1234-1234-abcdef123456", 1)
    private val install = "a".repeat(64)
    private val binding = "11111111-1111-1111-1111-111111111111"
    private val hint = ApprovalNotificationHint("abcdef12-1234-1234-1234-abcdef123456", 2, binding)
    private val now = 1_000_000L

    @Test fun denialStillWakesInboxAndWrongAccountDuplicatesOrLateChangesNeverPost() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.noBackupFilesDir, "approval-delivery-test-${UUID.randomUUID()}")
        try {
            val store = ApprovalNotificationRegistrationStore(file)
            store.replace(ApprovalNotificationRegistrationRecord("owner", scope, install, "b".repeat(64), binding, now + 100))
            var woke = 0; var posted = 0; var current = true
            val delivery = ApprovalNotificationDelivery(store, { now }, { woke++; if (it.revision == 4L) current = false }, { posted++ })
            fun receive(h: ApprovalNotificationHint, actor: String = "owner", allowed: Boolean = true) =
                delivery.receive(h.data(), actor, install, allowed, { current })
            assertFalse(receive(hint, "admin"))
            assertFalse(delivery.receive(hint.data() + ("name" to "private"), "owner", install, true, { true }))
            assertTrue(receive(hint, allowed = false))
            assertEquals(1, woke); assertEquals(0, posted)
            assertFalse(receive(hint))
            assertTrue(receive(hint.copy(revision = 3)))
            assertEquals(2, woke); assertEquals(1, posted)
            assertTrue(receive(hint.copy(revision = 4)))
            assertEquals(3, woke); assertEquals(1, posted)
            assertFalse(receive(hint.copy(revision = 5)))
        } finally { file.delete() }
    }

    @Test fun actualAndroidNotificationIsGenericPrivateAndHasAnOpaqueTap() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)!!
        try {
            assertTrue(ApprovalSystemNotifications.show(context, hint))
            // NotificationManager enqueues delivery asynchronously. Wait for
            // the actual posted record rather than assuming synchronous IPC.
            val found = kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeout(5_000) {
                    var match = manager.activeNotifications.singleOrNull { it.tag == hint.eventId && it.id == ApprovalSystemNotifications.ID }
                    while (match == null) {
                        kotlinx.coroutines.delay(50)
                        match = manager.activeNotifications.singleOrNull { it.tag == hint.eventId && it.id == ApprovalSystemNotifications.ID }
                    }
                    requireNotNull(match)
                }
            }
            val notification = found.notification
            assertEquals(context.getString(R.string.approval_notification_title), notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(context.getString(R.string.approval_notification_body), notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertEquals(Notification.VISIBILITY_SECRET, notification.visibility)
            assertNotNull(notification.contentIntent)
            assertFalse(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(binding))
        } finally { manager.cancel(hint.eventId, ApprovalSystemNotifications.ID) }
    }
}
