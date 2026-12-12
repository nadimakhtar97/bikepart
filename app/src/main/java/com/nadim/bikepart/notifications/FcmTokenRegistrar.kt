package com.nadim.bikepart.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging

internal object FcmTokenRegistrar {
    const val CHANNEL_ID = "member_alerts"
    // Must match SharedShop.SHOP_ID; duplicated here because the FCM service
    // must work without holding the Hilt graph.
    private const val SHOP_ID = "bikepart-shop"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Member approvals", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "New member sign-ups waiting for an admin to assign a shop role" }
            )
        }
    }

    fun register(context: Context) {
        ensureChannel(context)
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return@addOnCompleteListener
            val token = task.result ?: return@addOnCompleteListener
            registerToken(uid, token)
        }
    }

    fun registerToken(uid: String, token: String) {
        FirebaseFirestore.getInstance()
            .collection("shops").document(SHOP_ID)
            .collection("members").document(uid)
            .collection("devices").document(token)
            .set(mapOf("updatedAt" to FieldValue.serverTimestamp()))
    }
}
