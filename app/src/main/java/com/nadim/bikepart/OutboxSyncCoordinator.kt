package com.nadim.bikepart

import com.google.firebase.firestore.FirebaseFirestoreException
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.sync.StockOutboxDrain
import com.nadim.bikepart.sync.isRetryableOutboxError
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class OutboxActor(val uid: String, val isCurrent: () -> Boolean)

/** Serializes the foreground and background drain against the repository's current Room handle. */
@Singleton
internal class OutboxSyncCoordinator @Inject constructor(
    private val repository: ShopRepository,
    private val session: ShopSession,
) {
    private val mutex = Mutex()

    suspend fun <T> withDrainLock(block: suspend () -> T): T = mutex.withLock { block() }

    /** True means WorkManager should retry with backoff. */
    suspend fun drain(shop: Shop, sessionCurrent: () -> Boolean = { true }): Boolean = withDrainLock {
        val actor = session.outboxActor() ?: return@withDrainLock false
        val stock = session.stockOutboxRemote() ?: return@withDrainLock false
        fun current() = actor.isCurrent() && repository.isCurrent(shop) && sessionCurrent()
        if (!current()) return@withDrainLock false
        try {
            repository.withRemoteSubmissions(shop, ::current) {
                val datasetId = shop.snapshot().datasetId
                if (datasetId.isBlank() || shop.stockSyncOutbox().none {
                        it.datasetId == datasetId && it.actorUid == actor.uid &&
                            (it.conflict == null || it.kind == "sale" && it.conflict == "permission-revoked")
                    }
                ) return@withRemoteSubmissions false
                if (!current()) return@withRemoteSubmissions false
                val membership = session.verifyOutboxMembership(actor.uid)
                if (!current()) return@withRemoteSubmissions false
                check(membership == null || membership.uid == actor.uid)
                StockOutboxDrain(stock) { session.verifyOutboxMembership(actor.uid) }
                    .run(shop, actor.uid, datasetId, membership,
                    shop.observeCatalogReady().first(), ::current)
            }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (current()) throw cancelled
            false
        } catch (_: ShopReplaced) {
            true
        } catch (error: FirebaseFirestoreException) {
            current() && error.isRetryableOutboxError()
        }
    }
}
