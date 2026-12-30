package com.nadim.bikepart.sync

import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code

internal fun FirebaseFirestoreException.isRetryableOutboxError(): Boolean = when (code) {
    Code.ABORTED, Code.CANCELLED, Code.DEADLINE_EXCEEDED, Code.INTERNAL,
    Code.RESOURCE_EXHAUSTED, Code.UNAVAILABLE, Code.UNKNOWN -> true
    else -> false
}
