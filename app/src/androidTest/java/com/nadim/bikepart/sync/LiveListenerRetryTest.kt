package com.nadim.bikepart.sync

import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import org.junit.Assert.assertEquals
import org.junit.Test

/** Use the real SDK: Firestore Code initializes Android SparseArray even for policy tests. */
class LiveListenerRetryTest {
    @Test fun transientFailuresKeepRetryingWithCappedBackoff() {
        for (code in listOf(Code.UNAVAILABLE, Code.DEADLINE_EXCEEDED, Code.ABORTED)) {
            val failure = FirebaseFirestoreException("Synthetic transient failure", code)
            assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L),
                (0..4).map { liveListenerRetryDelay(failure, it) })
            assertEquals(30_000L, liveListenerRetryDelay(failure, 5))
            assertEquals(30_000L, liveListenerRetryDelay(failure, Int.MAX_VALUE))
        }
    }

    @Test fun authorizationAndInvalidDataAreNotRetried() {
        for (code in listOf(Code.PERMISSION_DENIED, Code.UNAUTHENTICATED, Code.INVALID_ARGUMENT, Code.DATA_LOSS)) {
            org.junit.Assert.assertNull(liveListenerRetryDelay(FirebaseFirestoreException("Synthetic permanent failure", code), 0))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeFailureCountIsRejected() {
        liveListenerRetryDelay(FirebaseFirestoreException("Synthetic failure", Code.UNAVAILABLE), -1)
    }
}
