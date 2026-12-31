package com.nadim.bikepart.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.nadim.bikepart.R
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Wake signals never carry request details. The route independently fetches
 * its own current authorized records even when OS notifications are denied. */
internal object ApprovalNotificationWake {
    private val events = MutableSharedFlow<ApprovalNotificationHint>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val hints = events.asSharedFlow()
    fun signal(hint: ApprovalNotificationHint) { events.tryEmit(hint) }
}

internal class ApprovalNotificationDelivery(
    private val store: ApprovalNotificationRegistrationStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val wake: (ApprovalNotificationHint) -> Unit = ApprovalNotificationWake::signal,
    private val show: (ApprovalNotificationHint) -> Unit,
) {
    /** A valid new hint can refresh the inbox even without notification permission.
     * Wrong account/install, duplicate and expired hints are dropped locally. */
    fun receive(data: Map<String, String>, actorUid: String?, installationId: String?, mayPost: Boolean,
        current: () -> Boolean): Boolean = try {
        val hint = ApprovalNotificationHint.parse(data)
        if (hint == null || !current() || !store.consume(hint, actorUid, installationId, now())) false
        else {
            fun stillCurrent() = current() && store.matches(hint, actorUid, installationId, now())
            if (stillCurrent()) wake(hint)
            if (mayPost && stillCurrent()) show(hint)
            true
        }
    } catch (_: Exception) { false }
}

internal object ApprovalSystemNotifications {
    const val CHANNEL_ID = "approval_hub"
    const val ID = 1

    fun cancelAll(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications.filter { it.notification.channelId == CHANNEL_ID }.forEach { manager.cancel(it.tag, it.id) }
    }

    fun allowed(context: Context): Boolean = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** Generic text only, unique immutable tap; the receiving Activity still
     * rechecks the private binding and fetches authorized server detail. */
    fun show(context: Context, hint: ApprovalNotificationHint): Boolean {
        if (!allowed(context) || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID,
            context.getString(R.string.approval_notification_channel), NotificationManager.IMPORTANCE_DEFAULT))
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val intent = ApprovalNotificationTap.intent(context, hint).apply {
            // Extras do not participate in PendingIntent identity. Distinguish
            // every opaque binding/event without a lossy hash-code identifier.
            data = Uri.parse("bikepart-approval://${hint.bindingId}/${hint.eventId}")
        }
        val pending = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bikepart)
            .setContentTitle(context.getString(R.string.approval_notification_title))
            .setContentText(context.getString(R.string.approval_notification_body))
            .setContentIntent(pending).setAutoCancel(true).setLocalOnly(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET).build()
        return try { manager.notify(hint.eventId, ID, notification); true } catch (_: SecurityException) { false }
    }
}
