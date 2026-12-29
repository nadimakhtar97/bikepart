package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.Shop
import kotlinx.coroutines.CancellationException

/** Evidence for the isolated setup database only. It supplies no local
 * primary grant, and cannot be reconstructed from a portable backup. */
internal data class PrimarySetupProof(
    val scope: PrimaryCheckoutScope,
    val status: PrimaryAuthorityStatus,
    val audience: String,
)

/** Fresh follower uses authoritative stock independently of its history
 * permissions. Each page commits together with its durable Room cursor. */
internal class PrimaryFreshSetupProjection(
    private val client: PrimaryCheckoutClient,
    private val member: ShopMembership,
) {
    private val scope = client.scope
    init { require(client.actorUid == member.uid && member.role != ShopRole.PendingApproval) }

    private fun checkCurrent(current: () -> Boolean) {
        if (!current()) throw CancellationException("Fresh setup session changed")
    }

    suspend fun downloadStock(staged: Shop, initial: PrimaryAuthorityStatus, current: () -> Boolean): Long {
        checkCurrent(current)
        check(initial.state == "active" || initial.state == "preparing" && requireNotNull(initial.authorityEpoch) > 1L)
        val epoch = requireNotNull(initial.authorityEpoch)
        var expected = requireNotNull(initial.lastConfirmedSequence)
        var progress = staged.primaryStockSnapshotProgress(scope, epoch)
        while (progress?.finished != true) {
            checkCurrent(current)
            val page = client.stockSnapshotPage(epoch, progress?.snapshotSequence, progress?.lastProductId, 200)
            check(page.lastConfirmedSequence >= expected)
            expected = page.lastConfirmedSequence
            progress = staged.applyPrimaryStockSnapshotPage(page, current)
        }
        var cursor = staged.primaryProjectionSequence(scope, epoch)
        // A saved finished snapshot may be already ahead of the original
        // status read. Never regress an accepted cursor.
        expected = maxOf(expected, cursor)
        while (cursor < expected) {
            checkCurrent(current)
            val page = client.projectionPage(epoch, cursor, 20)
            check(page.lastConfirmedSequence >= expected && page.nextSequence > cursor)
            expected = page.lastConfirmedSequence
            cursor = staged.applyPrimaryProjectionPage(page, current)
        }
        staged.requirePrimarySetupStock(scope, epoch, cursor)
        return cursor
    }

    suspend fun stageIdentity(publicRevision: Long, privateRevision: Long, current: () -> Boolean): PrimarySetupStageIdentity {
        checkCurrent(current)
        val status = client.status()
        checkCurrent(current)
        return PrimarySetupStageIdentity(scope, status.state, status.authorityEpoch, status.primaryInstallationId,
            primaryHistoryAudience(member), publicRevision, privateRevision)
    }

    suspend fun load(staged: Shop, expected: PrimarySetupStageIdentity? = null, current: () -> Boolean): PrimarySetupProof {
        checkCurrent(current)
        val initial = client.status()
        val audience = primaryHistoryAudience(member)
        check(expected == null || expected.matches(scope, initial, audience)) { "primary-setup-identity-changed" }
        if (initial.state == "unconfigured" || initial.state == "preparing" && initial.authorityEpoch == 1L) {
            // A fresh empty shop may enroll its first primary. Existing
            // stock or nonzero confirmed sequence requires recovery, never
            // empty activation or guessed stock.
            check(initial.lastConfirmedSequence == null || initial.lastConfirmedSequence == 0L)
            staged.requireEmptyPrimarySetup(scope)
            return PrimarySetupProof(scope, initial, audience).also { recheck(staged, it, current) }
        }
        check(initial.state == "active" || initial.state == "preparing" && requireNotNull(initial.authorityEpoch) > 1L)
        val epoch = requireNotNull(initial.authorityEpoch)
        val sequence = downloadStock(staged, initial, current)
        staged.requirePrimarySetupAudience(scope, epoch, member)
        var history = staged.primaryHistorySequence(scope, epoch, member)
        check(history <= sequence)
        while (history < sequence) {
            checkCurrent(current)
            val page = client.historyPage(epoch, history, if (history == 0L) null else audience,
                minOf(20L, sequence - history).toInt())
            check(page.lastConfirmedSequence >= sequence && page.nextSequence > history && page.nextSequence <= sequence)
            history = staged.applyPrimaryHistoryPage(page, member, current)
        }
        val proof = PrimarySetupProof(scope, initial.copy(lastConfirmedSequence = sequence), audience)
        recheck(staged, proof, current)
        return proof
    }

    /** Call again at the actual journal boundary, in addition to the
     * caller's membership/catalog/target recheck. No stale epoch activation. */
    suspend fun recheck(staged: Shop, proof: PrimarySetupProof, current: () -> Boolean) {
        checkCurrent(current)
        check(proof.scope == scope && proof.audience == primaryHistoryAudience(member))
        check(client.status() == proof.status)
        checkCurrent(current)
        when {
            proof.status.state == "unconfigured" || proof.status.state == "preparing" && proof.status.authorityEpoch == 1L -> staged.requireEmptyPrimarySetup(scope)
            proof.status.state == "active" || proof.status.state == "preparing" && requireNotNull(proof.status.authorityEpoch) > 1L -> {
                val epoch = requireNotNull(proof.status.authorityEpoch)
                val sequence = requireNotNull(proof.status.lastConfirmedSequence)
                staged.requirePrimarySetupAudience(scope, epoch, member)
                staged.requirePrimarySetupStock(scope, epoch, sequence)
                check(staged.primaryHistorySequence(scope, epoch, member) == sequence)
            }
            else -> error("setup-authority-not-ready")
        }
        checkCurrent(current)
    }
}
