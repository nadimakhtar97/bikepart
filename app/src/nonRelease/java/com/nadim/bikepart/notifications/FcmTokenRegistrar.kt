package com.nadim.bikepart.notifications

import android.content.Context

/** Test APKs deliberately have no Firebase Messaging SDK or notification service. */
internal object FcmTokenRegistrar {
    const val EXTRA_PENDING_UID = "pendingUid"
    val approvalToken: kotlinx.coroutines.flow.StateFlow<String?> = kotlinx.coroutines.flow.MutableStateFlow(null)
    fun refreshApprovalToken() = Unit

    fun register(@Suppress("UNUSED_PARAMETER") context: Context) = Unit
}
