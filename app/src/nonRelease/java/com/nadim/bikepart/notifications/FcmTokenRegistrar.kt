package com.nadim.bikepart.notifications

import android.content.Context

/** Test APKs deliberately have no Firebase Messaging SDK or notification service. */
internal object FcmTokenRegistrar {
    const val EXTRA_PENDING_UID = "pendingUid"

    fun register(@Suppress("UNUSED_PARAMETER") context: Context) = Unit
}
