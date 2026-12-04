package com.nadim.bikepart.sync

import com.google.android.gms.tasks.Task
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Transaction
import java.util.concurrent.Executor
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Tracks SDK completion independently of the lifetime of the coroutine awaiting each write. */
internal class FirestoreSubmissions {
    private val monitor = Any()
    private val activations = Mutex()
    private val pending = mutableSetOf<CompletableDeferred<Unit>>()
    private var paused = false

    suspend fun <T> withScope(checkActive: () -> Unit, retry: () -> Exception, block: suspend () -> T): T =
        withContext(SubmissionScope(this, checkActive, retry)) { block() }

    fun <T> submit(checkActive: () -> Unit, retry: () -> Exception, start: () -> Task<T>): Task<T> =
        synchronized(monitor) {
            checkActive()
            if (paused) throw retry()
            val task = start()
            val settled = CompletableDeferred<Unit>()
            pending += settled
            task.addOnCompleteListener(Executor { it.run() }) {
                synchronized(monitor) { pending.remove(settled) }
                settled.complete(Unit)
            }
            task
        }

    suspend fun <T> duringActivation(retry: () -> Exception, block: suspend () -> T): T =
        activations.withLock {
            val submitted = synchronized(monitor) {
                paused = true
                pending.toList()
            }
            try {
                if (withTimeoutOrNull(5_000) { submitted.joinAll() } == null) throw retry()
                block()
            } finally {
                synchronized(monitor) { paused = false }
            }
        }
}

private class SubmissionScope(
    val submissions: FirestoreSubmissions,
    val checkActive: () -> Unit,
    val retry: () -> Exception,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SubmissionScope>
}

internal suspend fun <T> submitTrackedFirestoreWrite(start: () -> Task<T>): Task<T> {
    val context = currentCoroutineContext()
    context.ensureActive()
    val scope = context[SubmissionScope] ?: return start()
    return scope.submissions.submit(scope.checkActive, scope.retry, start)
}

internal suspend fun <T> FirebaseFirestore.runShopTransaction(action: Transaction.Function<T>): Task<T> =
    submitTrackedFirestoreWrite { runTransaction(action) }
