package com.nadim.bikepart

import timber.log.Timber
import com.google.firebase.firestore.FirebaseFirestoreException
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.sync.setupReadReason
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.StockOutboxDrain
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.ManagedPhotoMode
import com.nadim.bikepart.sync.isStockDrainCandidate
import com.nadim.bikepart.sync.isRetryableOutboxError
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.nadim.bikepart.sync.PrimaryCheckoutDrain
import com.nadim.bikepart.sync.PrimaryCheckoutFailure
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
    private val managedPhotoMutex = Mutex()
    private val _primaryCheckoutStatus = MutableStateFlow<PrimaryCheckoutDrain?>(null)
    val primaryCheckoutStatus = _primaryCheckoutStatus.asStateFlow()

    fun resetPrimaryCheckoutStatus() { _primaryCheckoutStatus.value = null }

    suspend fun <T> withDrainLock(block: suspend () -> T): T = mutex.withLock { block() }
    suspend fun <T> withManagedPhotoLock(block: suspend () -> T): T = managedPhotoMutex.withLock { block() }

    /** True means WorkManager should retry with backoff. */
    suspend fun drain(shop: Shop, sessionCurrent: () -> Boolean = { true }): Boolean = withDrainLock {
        val actor = session.outboxActor() ?: return@withDrainLock false
        fun current() = actor.isCurrent() && repository.isCurrent(shop) && sessionCurrent()
        if (!current()) return@withDrainLock false
        try {
            repository.withRemoteSubmissions(shop, ::current) {
                val datasetId = shop.datasetId()
                if (datasetId.isBlank() || !current()) return@withRemoteSubmissions false
                val stock = if (session.primaryCheckoutEnabled || session.sharedCheckoutShop) null else session.stockOutboxRemote()?.takeIf {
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
                val needsPrimary = session.primaryCheckoutEnabled
                val enrolled = session.hasLiveProductEnrollment(shop, actor.uid)
                val enrollment = shop.liveProductEnrollment(actor.uid)
                val liveRemote = session.liveProductOutboxRemote()
                val needsEnrollment = !enrolled && marker != null && liveRemote != null
                val live = if (enrolled) enrollment?.let { liveRemote } else null
                val contacts = session.customerContactSync()?.takeIf {
                    shop.customerContactOutbox().any { !it.rejected && it.actorUid == actor.uid && it.datasetId == datasetId }
                }
                val photos = session.privateProductPhotoSync()
                val photoPending = photos != null && shop.photoSyncRows(datasetId).values.any {
                    it.pendingId != null && it.actorUid == actor.uid && it.conflictVersion == null
                }
                val managedPending = session.managedPhotosEnabled && shop.hasManagedPhotoPending(actor.uid, datasetId)
                if ((stock == null && live == null && !photoPending && !managedPending && !needsEnrollment && contacts == null && !needsPrimary) || !current()) {
                    return@withRemoteSubmissions false
                }
                suspend fun verify(): ShopMembership? = session.verifyOutboxMembership(actor.uid).also {
                    check(it == null || it.uid == actor.uid)
                }
                val membership = verify()
                if (!current()) return@withRemoteSubmissions false
                val enrollmentRetry = if (needsEnrollment && membership != null) retryable(::current) {
                    val pending = liveRemote?.enrollActiveSession(shop, membership, ::current) == null
                    val outcome = if (pending) "retry" else "enrolled"
                    Timber.d("step=enrollment outcome=$outcome")
                    pending
                } else false
                val enrolledNow = if (live == null) shop.liveProductEnrollment(actor.uid) else enrollment
                val liveRetry = enrolledNow != null && membership != null && retryable(::current) {
                    liveRemote?.run(shop, LiveSyncSession(datasetId, enrolledNow.epoch, membership), ::current) == true
                }
                val stockRetry = stock != null && current() && retryable(::current) {
                    val ready = membership != null && session.stockCatalogReady(shop, membership, ::current)
                    StockOutboxDrain(stock, ::verify).run(shop, actor.uid, datasetId, membership, ready, ::current)
                }
                val primaryRetry = if (needsPrimary && membership != null && current()) {
                    val runner = marker?.let { session.primaryCheckoutRunner(datasetId, it, membership, ::current) }
                    val outcome = try {
                        runner?.drainOnce(shop, ::current) ?: PrimaryCheckoutDrain("waiting", retry = true)
                    } catch (failure: PrimaryCheckoutFailure) {
                        PrimaryCheckoutDrain("waiting", retry = true, blockedReason = failure.reason)
                    } catch (_: IllegalStateException) {
                        // Catalog metadata may not have arrived yet. Do not
                        // advance any cursor on a partially applied page.
                        PrimaryCheckoutDrain("waiting", retry = true, blockedReason = "local-projection-waiting")
                    }
                    if (current()) _primaryCheckoutStatus.value = outcome
                    outcome.retry
                } else {
                    if (needsPrimary && current()) _primaryCheckoutStatus.value =
                        PrimaryCheckoutDrain("blocked", blockedReason = "permission-denied")
                    false
                }
                val photoAdmin = membership?.takeIf { it.role == ShopRole.Admin }
                val photoRetry = if ((photoPending || managedPending) && photoAdmin != null) retryable(::current) {
                    if (session.managedPhotosEnabled) withManagedPhotoLock {
                        try {
                            val sync = session.managedPhotoSync(datasetId, photoAdmin, ::current)
                            when (sync?.prepare(shop, photoAdmin, ::current)) {
                                ManagedPhotoMode.Managed -> sync.runPrepared(shop, photoAdmin, ::current)
                                ManagedPhotoMode.Legacy -> photoPending && photos?.drainPending(shop, photoAdmin, ::current) == true
                                else -> current()
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { current() }
                    } else if (shop.managedPhotoState() == null) photos?.drainPending(shop, photoAdmin, ::current) == true else false
                } else false
                if (liveRetry || photoRetry) {
                    val reason = if (liveRetry) "catalog" else "photo"
                    Timber.d("step=publication outcome=retry reason=$reason")
                }
                val contactRetry = contacts != null && membership?.allows(com.nadim.bikepart.sync.ShopPermission.Checkout) == true && current() &&
                    (marker == null || retryable(::current) {
                        contacts.drain(shop, LiveSyncSession(datasetId, marker.epoch, membership), ::current)
                    })
                enrollmentRetry || liveRetry || stockRetry || primaryRetry || photoRetry || contactRetry
            }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (current()) throw cancelled
            false
        } catch (_: ShopReplaced) {
            true
        } catch (error: FirebaseFirestoreException) {
            val retry = current() && error.isRetryableOutboxError()
            val reason = error.setupReadReason().code
            val step = "step=remote"
            if (retry) Timber.d("$step outcome=retry reason=$reason")
            else Timber.w("$step outcome=blocked reason=$reason")
            retry
        }
    }

    private suspend fun retryable(current: () -> Boolean, drain: suspend () -> Boolean): Boolean =
        try {
            drain()
        } catch (error: FirebaseFirestoreException) {
            val retry = current() && error.isRetryableOutboxError()
            val reason = error.setupReadReason().code
            val step = "step=remote"
            if (retry) Timber.d("$step outcome=retry reason=$reason")
            else Timber.w("$step outcome=blocked reason=$reason")
            retry
        }
}
