package com.nadim.bikepart.notifications

import android.content.Context
import android.content.Intent
import com.nadim.bikepart.MainActivity
import com.nadim.bikepart.sync.PrimaryCheckoutScope

internal const val APPROVAL_NOTIFICATION_KEY_ALIAS = "bikepart-approval-notification-binding-v1"
internal data class VerifiedApprovalNotificationTarget(val scope: PrimaryCheckoutScope, val requestId: String, val revision: Long)

/** Accept only opaque intent hints. An intent can be forged by another app;
 * it is not a capability. The current verified binding and authenticated
 * server detail must still match before any request is opened. */
internal object ApprovalNotificationTap {
    private const val ACTION = "com.nadim.bikepart.APPROVAL_HUB_CHANGED"
    private val keys = setOf("type", "eventId", "bindingId")

    fun intent(context: Context, hint: ApprovalNotificationHint): Intent = Intent(context, MainActivity::class.java).apply {
        require(ApprovalNotificationHint.parse(hint.data()) == hint)
        action = ACTION
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        for ((key, value) in hint.data()) putExtra(key, value)
    }

    fun parse(intent: Intent?): ApprovalNotificationHint? = try {
        if (intent?.action != ACTION || intent.extras?.keySet() != keys) null
        else ApprovalNotificationHint.parse(keys.associateWith { intent.getStringExtra(it) ?: "" })
    } catch (_: Exception) { null }

    suspend fun resolve(hint: ApprovalNotificationHint, store: ApprovalNotificationRegistrationStore,
        actorUid: String, installationId: String, scope: PrimaryCheckoutScope, now: () -> Long,
        current: () -> Boolean, lookup: suspend (String) -> VerifiedApprovalNotificationTarget?): String? {
        fun matches() = current() && store.read()?.let {
            it.scope == scope && it.matches(hint, actorUid, installationId, now())
        } == true
        if (!matches()) return null
        val target = lookup(hint.requestId) ?: return null
        if (target.scope != scope || target.requestId != hint.requestId || target.revision < hint.revision || !matches()) return null
        return target.requestId
    }
}
