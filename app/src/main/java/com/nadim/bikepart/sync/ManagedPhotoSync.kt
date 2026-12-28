package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.Shop
import kotlinx.coroutines.CancellationException
import timber.log.Timber

internal enum class ManagedPhotoMode { Legacy, Managed, Blocked }
internal enum class ManagedPhotoProgress { Ready, Syncing, Retry, Connect, CapacityFull, Blocked }

/** Bounded Room-first managed photo synchronization. The verified public
 * catalog and private financial streams remain independent. Pending edits
 * survive restart; missing binary content never advances an invalid manifest
 * or turns an explicit reference into an empty list.
 */
internal class ManagedPhotoSync(private val scope: ManagedPhotoScope, private val client: ManagedPhotoClient) {
    suspend fun prepare(shop: Shop, member: ShopMembership, current: () -> Boolean): ManagedPhotoMode {
        if (!current() || shop.datasetId() != scope.datasetId || member.role == ShopRole.PendingApproval) return ManagedPhotoMode.Blocked
        val local = shop.managedPhotoState()
        shop.confirmLegacyPhotoMode(false)
        return when (client.mode()) {
            "legacy" -> if (local == null && current()) {
                shop.confirmLegacyPhotoMode(true)
                ManagedPhotoMode.Legacy
            } else ManagedPhotoMode.Blocked
            "managed" -> if (current() && shop.enableManagedPhotoMode(scope, member, current)) ManagedPhotoMode.Managed else ManagedPhotoMode.Blocked
            else -> ManagedPhotoMode.Blocked
        }
    }

    /** Returns true for retryable unfinished work; never prompts for Google consent.
     * All selected local edits are already durable, each transfer has a stable id,
     * and a stale operation cannot settle a newer local edit.
     */
    suspend fun drain(shop: Shop, member: ShopMembership, current: () -> Boolean): Boolean {
        if (member.role != ShopRole.Admin || !current()) return false
        var retry = false
        for (pending in shop.managedPendingPhotos(scope, member).take(10)) {
            if (!current()) return false
            try {
                fun rowStillCurrent(row: com.nadim.bikepart.shop.ManagedPhotoPendingRow?) =
                    current() && row?.operationId == pending.operationId
                suspend fun pendingNow() = shop.managedPendingPhotos(scope, member).firstOrNull { it.productId == pending.productId }
                val accepted = shop.managedAcceptedPhotos(scope).firstOrNull { it.productId == pending.productId }
                var supersededLocally = false
                for (reference in pending.references) {
                    if (!rowStillCurrent(pendingNow())) { supersededLocally = true; break }
                    // Already accepted refs are registered; no need to re-upload
                    // an unchanged photo missing from a receiving device cache.
                    if (reference in accepted?.photos.orEmpty()) continue
                    val bytes = shop.readPhoto(reference) ?: throw ManagedPhotoFailure("verification-failed")
                    client.upload(pending.productId, pending.uploadId(reference), reference, bytes)
                }
                if (supersededLocally || !rowStillCurrent(pendingNow())) continue
                client.publish(pending.productId, pending.operationId, pending.editedAtMillis, pending.counter, pending.references)
                val head = client.readHead(pending.productId) ?: throw ManagedPhotoFailure("verification-failed")
                if (current()) shop.settleManagedPhoto(scope, member, pending.productId, pending.operationId, head, current)
                Timber.d("step=managed_photo_publication outcome=verified")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ManagedPhotoFailure) {
                if (failure.reason in setOf("reconnect-required", "capacity-exhausted")) throw failure
                retry = true
                Timber.w("step=managed_photo_publication outcome=retry reason=%s", failure.reason)
            } catch (_: Exception) {
                retry = true
                Timber.w("step=managed_photo_publication outcome=retry reason=unknown")
            }
        }
        return current() && (retry || shop.managedPendingPhotos(scope, member).isNotEmpty())
    }

    /** Fetch bounded contiguous verified pages, then individually cache blobs.
     * The photo cursor and accepted metadata are committed independently from
     * bytes, so a missing provider object shows as unavailable/retry, not deletion.
     */
    suspend fun pull(shop: Shop, member: ShopMembership, current: () -> Boolean): Boolean {
        if (!current()) return false
        repeat(5) {
            val state = shop.managedPhotoState()?.takeIf { it.matches(scope) } ?: return true
            val page = client.readChanges(state.appliedRevision)
            if (!current()) return false
            if (!shop.applyManagedPhotoPage(scope, member, page, current)) return true
            if (page.throughRevision == page.targetRevision) return false
        }
        return true
    }

    suspend fun cache(shop: Shop, member: ShopMembership, current: () -> Boolean): Boolean {
        if (!current()) return false
        var remaining = 20
        var retry = false
        for (head in shop.managedAcceptedPhotos(scope)) for (reference in head.photos) {
            if (!current()) return false
            if (shop.readPhoto(reference) != null) continue
            if (remaining-- <= 0) return true
            try {
                val bytes = client.readBlob(head.productId, reference)
                if (!current()) return false
                if (!shop.cacheManagedPhoto(scope, reference, bytes, current)) return false
                Timber.d("step=managed_photo_cache outcome=verified")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ManagedPhotoFailure) {
                if (failure.reason in setOf("reconnect-required", "capacity-exhausted")) throw failure
                retry = true
                Timber.w("step=managed_photo_cache outcome=retry reason=%s", failure.reason)
            } catch (_: Exception) {
                retry = true
                Timber.w("step=managed_photo_cache outcome=retry reason=unknown")
            }
        }
        return retry
    }

    suspend fun runOnce(shop: Shop, member: ShopMembership, current: () -> Boolean,
        status: (ManagedPhotoProgress) -> Unit = {}): Boolean {
        if (!current()) return false
        return try {
            when (prepare(shop, member, current)) {
                ManagedPhotoMode.Legacy, ManagedPhotoMode.Blocked -> { status(ManagedPhotoProgress.Blocked); false }
                ManagedPhotoMode.Managed -> runPrepared(shop, member, current, status)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ManagedPhotoFailure) {
            if (current()) status(when (failure.reason) { "reconnect-required" -> ManagedPhotoProgress.Connect; "capacity-exhausted" -> ManagedPhotoProgress.CapacityFull; else -> ManagedPhotoProgress.Retry })
            true
        } catch (_: Exception) {
            if (current()) status(ManagedPhotoProgress.Retry)
            true
        }
    }

    /** Caller has just verified managed mode under the shared sync mutex. */
    suspend fun runPrepared(shop: Shop, member: ShopMembership, current: () -> Boolean,
        status: (ManagedPhotoProgress) -> Unit = {}): Boolean {
        if (!current()) return false
        status(ManagedPhotoProgress.Syncing)
        return try {
            val initial = pull(shop, member, current)
            var attention: ManagedPhotoProgress? = null
            val outbound = try { drain(shop, member, current) }
                catch (failure: ManagedPhotoFailure) {
                    attention = when (failure.reason) {
                        "reconnect-required" -> ManagedPhotoProgress.Connect
                        "capacity-exhausted" -> ManagedPhotoProgress.CapacityFull
                        else -> throw failure
                    }
                    true
                }
            // Upload quota/reconnect must not prevent receiving already accepted photos.
            val inbound = pull(shop, member, current)
            val missing = try { cache(shop, member, current) }
                catch (failure: ManagedPhotoFailure) {
                    if (failure.reason != "reconnect-required") throw failure
                    if (attention == null) attention = ManagedPhotoProgress.Connect
                    true
                }
            val retry = initial || outbound || inbound || missing
            if (current()) status(attention ?: if (retry) ManagedPhotoProgress.Retry else ManagedPhotoProgress.Ready)
            retry
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: ManagedPhotoFailure) {
            if (current()) status(when (failure.reason) { "reconnect-required" -> ManagedPhotoProgress.Connect; "capacity-exhausted" -> ManagedPhotoProgress.CapacityFull; else -> ManagedPhotoProgress.Retry })
            true
        } catch (_: Exception) {
            if (current()) status(ManagedPhotoProgress.Retry)
            true
        }
    }

}
