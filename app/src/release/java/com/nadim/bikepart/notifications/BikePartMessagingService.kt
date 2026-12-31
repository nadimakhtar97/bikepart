package com.nadim.bikepart.notifications

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.nadim.bikepart.MainActivity
import com.nadim.bikepart.R

class BikePartMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        if (FcmTokenRegistrar.hostedApprovalEnabled()) {
            FcmTokenRegistrar.noteApprovalToken(token)
            return
        }
        if (com.nadim.bikepart.BuildConfig.BUILD_TYPE != "release") return
        val uid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: return
        FcmTokenRegistrar.registerToken(uid, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] == ApprovalNotificationHint.TYPE) {
            // Source-only until the approved approval runtime is enabled. No
            // provider payload can activate a disabled build or grant access.
            if (!FcmTokenRegistrar.hostedApprovalEnabled()) return
            val auth = com.google.firebase.auth.FirebaseAuth.getInstance()
            val actor = auth.currentUser?.uid ?: return
            val install = runCatching { com.nadim.bikepart.sync.PrimaryCheckoutDeviceKeyStore(APPROVAL_NOTIFICATION_KEY_ALIAS)
                .existing()?.publicIdentity?.installationId }.getOrNull() ?: return
            ApprovalNotificationDelivery(ApprovalNotificationRegistrationStore.forPhone(this),
                show = { ApprovalSystemNotifications.show(this, it) }).receive(message.data,
                actor, install, ApprovalSystemNotifications.allowed(this), { auth.currentUser?.uid == actor })
            return
        }
        if (com.nadim.bikepart.BuildConfig.BUILD_TYPE != "release" || message.data["type"] != "PENDING_MEMBER_REVIEW") return
        FcmTokenRegistrar.ensureChannel(this)
        val pendingUid = message.data["pendingUid"].orEmpty()
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_PENDING_UID, pendingUid)
        }
        val pendingIntent = PendingIntent.getActivity(
            this, pendingUid.hashCode(), openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, FcmTokenRegistrar.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bikepart)
            .setContentTitle(getString(R.string.member_alert_title))
            .setContentText(message.notification?.body ?: getString(R.string.member_alert_body_default))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            NotificationManagerCompat.from(this).notify(pendingUid.hashCode(), notification)
        }
    }

    companion object { const val EXTRA_PENDING_UID = FcmTokenRegistrar.EXTRA_PENDING_UID }
}
