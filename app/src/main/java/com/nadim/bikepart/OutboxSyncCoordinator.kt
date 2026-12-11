package com.nadim.bikepart

import com.google.firebase.firestore.FirebaseFirestoreException
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.sync.CATALOG_PERMISSION_REVOKED
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.StockOutboxDrain
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.hasRemoteCatalogConflict
import com.nadim.bikepart.sync.isStockDrainCandidate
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
        fun current() = actor.isCurrent() && repository.isCurrent(shop) && sessionCurrent()
        if (!current()) return@withDrainLock false
        try {
            repository.withRemoteSubmissions(shop, ::current) {
                val datasetId = shop.datasetId()
                if (datasetId.isBlank() || !current()) return@withRemoteSubmissions false
                val stock = session.stockOutboxRemote()?.takeIf {
                    shop.stockSyncOutbox().any { it.isStockDrainCandidate(actor.uid, datasetId) }
                }
                // Explicit enrollment holds legacy editable work; never send an operation by both protocols.
                val marker = try {
                    session.liveMarker(datasetId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                val legacyWritersBlocked = marker?.legacyWritersBlocked == true
                val enrolled = session.hasLiveProductEnrollment(shop, actor.uid)
                val enrollment = shop.liveProductEnrollment(actor.uid)
                val liveRemote = session.liveProductOutboxRemote()
                val needsEnrollment = !enrolled && marker != null && liveRemote != null
                val live = if (enrolled) enrollment?.let { liveRemote } else null
                val catalog = shop.catalogMutations().filter {
                    !enrolled && !legacyWritersBlocked &&
                    it.actorUid == actor.uid &&
                        (it.conflict == null || it.conflict == CATALOG_PERMISSION_REVOKED || it.hasRemoteCatalogConflict())
                }
                val photos = session.privateProductPhotoSync()
                val photoPending = photos != null && shop.photoSyncRows(datasetId).values.any {
                    it.pendingId != null && it.actorUid == actor.uid && it.conflictVersion == null
                }
                if ((stock == null && catalog.isEmpty() && live == null && !photoPending && !needsEnrollment) || !current()) {
                    return@withRemoteSubmissions false
                }
                suspend fun verify(): ShopMembership? = session.verifyOutboxMembership(actor.uid).also {
                    check(it == null || it.uid == actor.uid)
                }
                suspend fun markCatalogRevoked() {
                    shop.markCatalogMutationConflicts(shop.catalogMutations().filter { it.actorUid == actor.uid && it.conflict == null }
                        .associate { it.operationId to CATALOG_PERMISSION_REVOKED }, ::current)
                }

                val membership = verify()
                if (!current()) return@withRemoteSubmissions false
                val enrollmentRetry = if (needsEnrollment && membership != null) retryable(::current) {
                    liveRemote?.enrollActiveSession(shop, membership, ::current) == null
                } else false
                val enrolledNow = if (live == null) shop.liveProductEnrollment(actor.uid) else enrollment
                val liveRetry = enrolledNow != null && membership != null && retryable(::current) {
                    liveRemote?.run(shop, LiveSyncSession(datasetId, enrolledNow.epoch, membership), ::current) == true
                }
                val catalogRetry = if (catalog.isEmpty()) false else retryable(::current) {
                    if (membership?.allows(ShopPermission.EditProducts) != true) {
                        markCatalogRevoked()
                        false
                    } else {
                        shop.retryCatalogMutations(actor.uid, CATALOG_PERMISSION_REVOKED, ::current)
                        try {
                            session.roomCatalogSync()?.drain(shop, datasetId, membership, ::current, ::verify) == true
                        } catch (error: FirebaseFirestoreException) {
                            if (error.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw error
                            if (current() && verify()?.allows(ShopPermission.EditProducts) != true) markCatalogRevoked()
                            false
                        }
                    }
                }
                val stockRetry = stock != null && current() && retryable(::current) {
                    StockOutboxDrain(stock, ::verify).run(shop, actor.uid, datasetId, membership,
                        shop.observeCatalogReady().first(), ::current)
                }
                val photoAdmin = membership?.takeIf { it.role == ShopRole.Admin }
                val photoRetry = if (photoPending && photoAdmin != null) retryable(::current) {
                    photos?.drainPending(shop, photoAdmin, ::current) == true
                } else false
                enrollmentRetry || liveRetry || catalogRetry || stockRetry || photoRetry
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

    private suspend fun retryable(current: () -> Boolean, drain: suspend () -> Boolean): Boolean =
        try {
            drain()
        } catch (error: FirebaseFirestoreException) {
            current() && error.isRetryableOutboxError()
        }
}
