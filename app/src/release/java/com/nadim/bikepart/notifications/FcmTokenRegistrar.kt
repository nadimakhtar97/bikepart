package com.nadim.bikepart.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import com.nadim.bikepart.R
import timber.log.Timber

internal object FcmTokenRegistrar {
    const val EXTRA_PENDING_UID = "pendingUid"
    private val _approvalToken = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val approvalToken: kotlinx.coroutines.flow.StateFlow<String?> get() = _approvalToken

    internal fun hostedApprovalEnabled(): Boolean = runCatching {
        com.nadim.bikepart.sync.approvalRuntimeConfiguration(FirebaseAuth.getInstance().app).hostedNotificationsEnabled
    }.getOrDefault(false)

    fun noteApprovalToken(token: String) { if (hostedApprovalEnabled()) _approvalToken.value = token }

    /** Called only from a verified, enabled Approval Hub workspace. */
    fun refreshApprovalToken() {
        if (!hostedApprovalEnabled()) return
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (task.isSuccessful) task.result?.let(::noteApprovalToken)
        }
    }
    const val CHANNEL_ID = "member_alerts"
    // Must match SharedShop.SHOP_ID; duplicated here because the FCM service
    // must work without holding the Hilt graph.
    private const val SHOP_ID = "bikepart-shop"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.member_alert_channel_name),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply { description = context.getString(R.string.member_alert_channel_description) },
            )
        }
    }

    fun register(context: Context) {
        // Existing Release legacy notification path only. Opted-in Staging
        // uses signed Approval binding, never its old raw Firestore token write.
        if (com.nadim.bikepart.BuildConfig.BUILD_TYPE != "release") return
        ensureChannel(context)
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!task.isSuccessful) return@addOnCompleteListener
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return@addOnCompleteListener
            val token = task.result ?: return@addOnCompleteListener
            registerToken(uid, token)
        }
    }

    fun registerToken(uid: String, token: String) {
        if (com.nadim.bikepart.BuildConfig.BUILD_TYPE != "release") return
        FirebaseFirestore.getInstance()
            .collection("shops").document(SHOP_ID)
            .collection("members").document(uid)
            .collection("devices").document(token)
            .set(mapOf("updatedAt" to FieldValue.serverTimestamp()))
            .addOnFailureListener { error ->
                Timber.w(error, "Could not register FCM token")
            }
    }
}
