package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.QuerySnapshot
import com.nadim.bikepart.shop.Shop
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/**
 * Bounded, read-only public-commit transport. Lifecycle owners must cancel listen
 * when their repository/storage generation changes. Not wired into startup yet.
 */
internal class LiveShopSync(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
    private val onActiveListenerRegistrationsChanged: (Int) -> Unit = {},
    private val privatePhotoBlobs: (suspend (Shop, LiveSyncSession, List<LiveRecord>, () -> Boolean) -> PhotoBlobCache)? = null,
    private val photoBlobRetryDelayMillis: Long = 1_000,
    private val listenerErrorCallbackForTest: (((FirebaseFirestoreException) -> Unit) -> Unit)? = null,
) {
    private val activeListenerRegistrations = AtomicInteger()
    suspend fun listen(shop: Shop, datasetId: String, member: ShopMembership, sessionCurrent: () -> Boolean) {
        val session = ActiveShopProtocol(remoteShop, auth).currentSession(datasetId, member, sessionCurrent) ?: return
        listen(shop, session, sessionCurrent)
    }

    suspend fun listen(shop: Shop, session: LiveSyncSession, sessionCurrent: () -> Boolean) {
        coroutineScope {
            launch { listenAudience(shop, session, sessionCurrent, "public") }
            if (session.member.role == ShopRole.Admin) launch { listenAudience(shop, session, sessionCurrent, "private") }
        }
    }

    private suspend fun listenAudience(shop: Shop, session: LiveSyncSession, sessionCurrent: () -> Boolean, audience: String) {
        val protocol = ActiveShopProtocol(remoteShop, auth)
        fun current() = sessionCurrent() && auth.currentUser?.uid == session.member.uid
        var failures = 0
        while (current()) {
            currentCoroutineContext().ensureActive()
            if (audience == "private" && session.member.role != ShopRole.Admin) return
            val cursor = shop.liveSyncAppliedRevision(session, audience) ?: return
            try {
                if (!protocol.verify(session, ::current)) return
                pages(session, audience, cursor, protocol, ::current).collect { page ->
                    failures = 0
                    if (!page.current() || !protocol.verify(session, page.current)) throw LiveSessionEnded()
                    for (document in page.snapshot.documents) {
                        if (!page.current()) throw LiveSessionEnded()
                        val payload = JSONObject(requireNotNull(document.data)).toString()
                        val commit = LiveRecordWire.read(payload)
                        require(document.id.toLongOrNull() == commit.revision && commit.audience == audience &&
                            commit.datasetId == session.datasetId && commit.epoch == session.epoch) { "commit-path-mismatch" }
                        if (audience == "private" && commit.records.any { it.recordKey.startsWith("productPhotos-") }) {
                            when (privatePhotoBlobs?.invoke(shop, session, commit.records, page.current)) {
                                PhotoBlobCache.Retry -> throw LivePhotoBlobRetry()
                                PhotoBlobCache.Denied -> throw LivePhotoBlobDenied()
                                PhotoBlobCache.Cached, null -> Unit
                            }
                        }
                        // No network work in this transaction. The synchronous guard is rechecked by Shop.
                        shop.stageLiveCommit(payload, session, page.current)
                    }
                    if (!page.current()) throw LiveSessionEnded()
                    val applied = shop.liveSyncAppliedRevision(session, audience) ?: throw LiveSessionEnded()
                    if (applied > cursor) {
                        if (audience == "public" && session.member.role == ShopRole.Admin &&
                            protocol.verify(session, page.current)) {
                            shop.retryDeferredPrivateCost(session, page.current)
                        }
                        throw LiveCursorAdvanced()
                    }
                }
                return
            } catch (_: LiveCursorAdvanced) {
                failures = 0 // Reopen after the durable cursor, rather than re-reading all history.
            } catch (_: LiveSessionEnded) {
                return
            } catch (_: LivePhotoBlobDenied) {
                return
            } catch (_: LivePhotoBlobRetry) {
                if (!current()) return
                delay(photoBlobRetryDelayMillis)
            } catch (failure: FirebaseFirestoreException) {
                if (!current()) return
                val wait = liveListenerRetryDelay(failure, failures) ?: throw failure
                failures++
                delay(wait)
            }
        }
    }

    private data class Page(val snapshot: QuerySnapshot, val current: () -> Boolean)
    private class LiveCursorAdvanced : RuntimeException()
    private class LiveSessionEnded : RuntimeException()
    private class LivePhotoBlobRetry : RuntimeException()
    private class LivePhotoBlobDenied : RuntimeException()

    private fun pages(session: LiveSyncSession, audience: String, cursor: Long, protocol: ActiveShopProtocol, sessionCurrent: () -> Boolean) =
        callbackFlow {
            val valid = AtomicBoolean(true)
            fun current() = valid.get() && sessionCurrent() && auth.currentUser?.uid == session.member.uid
            fun endSession() { valid.set(false); close() }
            val registrations = mutableListOf<ListenerRegistration>()
            fun register(registration: ListenerRegistration) {
                registrations += registration
                onActiveListenerRegistrationsChanged(activeListenerRegistrations.incrementAndGet())
            }
            val account = FirebaseAuth.AuthStateListener { if (it.currentUser?.uid != session.member.uid) endSession() }
            try {
                auth.addAuthStateListener(account)
                register(remoteShop.collection("sync").document("live")
                    .addSnapshotListener(MetadataChanges.INCLUDE) { marker, error ->
                        if (error != null) close(error)
                        else if (marker != null && !marker.metadata.isFromCache && !marker.metadata.hasPendingWrites() &&
                            !protocol.markerMatches(marker, session)) endSession()
                    })
                register(remoteShop.collection("members").document(session.member.uid)
                    .addSnapshotListener(MetadataChanges.INCLUDE) { member, error ->
                        if (error != null) close(error)
                        else if (member != null && !member.metadata.isFromCache && !member.metadata.hasPendingWrites() &&
                            !protocol.membershipMatches(member, session)) endSession()
                    })
                register(remoteShop.collection("liveGenerations").document(session.epoch)
                    .collection("${audience}Commits").whereGreaterThan("revision", cursor).orderBy("revision").limit(50)
                    .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                        if (error != null) close(error)
                        else if (!current()) endSession()
                        else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                            trySend(Page(snapshot, ::current))
                        }
                    })
                listenerErrorCallbackForTest?.invoke(::close)
                awaitClose { valid.set(false) }
            } finally {
                valid.set(false)
                registrations.forEach {
                    it.remove()
                    onActiveListenerRegistrationsChanged(activeListenerRegistrations.decrementAndGet())
                }
                auth.removeAuthStateListener(account)
            }
        }.buffer(Channel.CONFLATED) // Each snapshot contains the complete bounded page, not isolated deltas.
}

internal fun liveListenerRetryDelay(failure: FirebaseFirestoreException, consecutiveFailures: Int): Long? {
    require(consecutiveFailures >= 0)
    if (!failure.isRetryableOutboxError()) return null
    val exponent = consecutiveFailures.coerceAtMost(5)
    return minOf(1_000L shl exponent, 30_000L)
}
