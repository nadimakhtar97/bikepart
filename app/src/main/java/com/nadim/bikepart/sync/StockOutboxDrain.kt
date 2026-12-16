package com.nadim.bikepart.sync

import com.nadim.bikepart.BuildConfig
import timber.log.Timber
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.nadim.bikepart.shop.ONLINE_CHECKOUT_ATTEMPT
import com.nadim.bikepart.shop.SaleStockNotReady
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.StockSyncOutboxRow
import com.nadim.bikepart.shop.affectedProducts
import kotlinx.coroutines.CancellationException
import org.json.JSONException

/** Online checkout can only be read from a stock drain. */
internal interface StockOutboxRemote {
    suspend fun readConfirmedOnlineSale(row: StockSyncOutboxRow): SaleUploadResult.Confirmed?
    suspend fun uploadOfflineSale(row: StockSyncOutboxRow): SaleUploadResult
    suspend fun uploadStockMovement(row: StockSyncOutboxRow): MovementUploadResult
    suspend fun submitOfflineSaleForReview(row: StockSyncOutboxRow): Boolean
}

internal sealed interface MovementUploadResult {
    data class Confirmed(val balance: Long, val revision: Long) : MovementUploadResult
    data class Conflict(val reason: String, val balance: Long) : MovementUploadResult
    data object WaitingForStock : MovementUploadResult
}

internal fun FirebaseFirestoreException.isRetryableOutboxError(): Boolean = when (code) {
    Code.ABORTED, Code.CANCELLED, Code.DEADLINE_EXCEEDED, Code.INTERNAL,
    Code.RESOURCE_EXHAUSTED, Code.UNAVAILABLE, Code.UNKNOWN -> true
    else -> false
}

internal const val STOCK_PERMISSION_REVOKED = "permission-revoked"

internal val StockSyncOutboxRow.requiredStockPermission: ShopPermission?
    get() = when (kind) {
        "sale" -> ShopPermission.Checkout
        "arrival" -> ShopPermission.ReceiveStock
        "correction" -> ShopPermission.CorrectStock
        else -> null
    }

internal fun StockSyncOutboxRow.isStockDrainCandidate(uid: String, datasetId: String): Boolean =
    this.datasetId == datasetId && actorUid == uid &&
        (conflict == null || conflict == STOCK_PERMISSION_REVOKED && requiredStockPermission != null)

internal fun StockSyncOutboxRow.canResumeAfterStockGrant(membership: ShopMembership?): Boolean =
    conflict == STOCK_PERMISSION_REVOKED && membership != null && membership.uid == actorUid &&
        requiredStockPermission?.let(membership::allows) == true

internal class StockOutboxDrain(
    private val remote: StockOutboxRemote,
    private val refreshMembership: (suspend () -> ShopMembership?)? = null,
) {
    /**
     * Drain queued work in order. An unsettled row blocks later submissions for the same
     * products so they cannot overtake a missing change. Return true for transient failures
     * that warrant another run. A recorded conflict alone does not request a retry.
     */
    suspend fun run(
        shop: Shop,
        uid: String,
        datasetId: String,
        membership: ShopMembership?,
        catalogReady: Boolean,
        current: () -> Boolean,
    ): Boolean {
        val blockedProducts = mutableSetOf<String>()
        var settled = false
        var blocked = false
        var shouldRetry = false
        for (row in shop.stockSyncOutbox()) {
            ensureCurrent(current)
            if (row.datasetId != datasetId) continue
            val products = row.affectedProducts()
            val outcome = when {
                !row.isStockDrainCandidate(uid, datasetId) -> Outcome.Blocked
                row.canResumeAfterStockGrant(membership) -> {
                    shop.retryStockSync(row, STOCK_PERMISSION_REVOKED, current)
                    if (products.any { it in blockedProducts }) Outcome.Blocked
                    else submit(shop, row.copy(conflict = null, remoteBalance = null), requireNotNull(membership), catalogReady, current)
                }
                row.kind == "sale" && row.conflict == STOCK_PERMISSION_REVOKED -> revoke(shop, row, current)
                row.conflict != null -> Outcome.Blocked
                row.kind == ONLINE_CHECKOUT_ATTEMPT -> settleOnlineCheckout(shop, row, membership, current)
                membership == null -> revoke(shop, row, current)
                products.any { it in blockedProducts } -> Outcome.Blocked
                else -> submit(shop, row, membership, catalogReady, current)
            }
            if (outcome != Outcome.Settled) blockedProducts += products
            when (outcome) {
                Outcome.Retry -> shouldRetry = true
                Outcome.Settled -> settled = true
                Outcome.Blocked -> blocked = true
            }
        }
        if (BuildConfig.BUILD_TYPE == "debug") {
            val step = "at=StockOutboxDrain.run step=confirmation"
            if (settled) Timber.tag("BikePartSync").d("$step outcome=settled")
            if (blocked) Timber.tag("BikePartSync").d("$step outcome=blocked")
            if (shouldRetry) Timber.tag("BikePartSync").d("$step outcome=retry")
        }
        return shouldRetry
    }

    private suspend fun settleOnlineCheckout(
        shop: Shop,
        row: StockSyncOutboxRow,
        membership: ShopMembership?,
        current: () -> Boolean,
    ): Outcome {
        if (membership == null || !(membership.allows(ShopPermission.Checkout) ||
                membership.allows(ShopPermission.ReadSales))
        ) return Outcome.Blocked
        return try {
            val confirmed = remote.readConfirmedOnlineSale(row) ?: return Outcome.Blocked
            settleSale(shop, row, confirmed, current)
        } catch (error: FirebaseFirestoreException) {
            if (error.isRetryableOutboxError()) Outcome.Retry else Outcome.Blocked
        } catch (_: SaleStockNotReady) {
            Outcome.Retry
        }
    }

    private suspend fun submit(
        shop: Shop,
        row: StockSyncOutboxRow,
        membership: ShopMembership,
        catalogReady: Boolean,
        current: () -> Boolean,
    ): Outcome {
        val permission = row.requiredStockPermission
            ?: return conflict(shop, row, "invalid-local-operation", -1, current)
        if (!membership.allows(permission)) return revoke(shop, row, current)
        if (!catalogReady) return Outcome.Retry
        return try {
            if (row.kind == "sale") {
                when (val result = remote.uploadOfflineSale(row)) {
                    is SaleUploadResult.Confirmed -> settleSale(shop, row, result, current)
                    is SaleUploadResult.Conflict -> conflict(shop, row, result.reason, -1, current)
                }
            } else {
                when (val result = remote.uploadStockMovement(row)) {
                    is MovementUploadResult.Confirmed -> {
                        ensureCurrent(current)
                        if (shop.settleStockMovement(row, result.balance, result.revision, current)) Outcome.Settled
                        else Outcome.Retry
                    }
                    is MovementUploadResult.Conflict -> conflict(shop, row, result.reason, result.balance, current)
                    MovementUploadResult.WaitingForStock -> Outcome.Retry
                }
            }
        } catch (_: CheckoutStockHeld) {
            Outcome.Retry
        } catch (_: SaleStockNotReady) {
            Outcome.Retry
        } catch (error: FirebaseFirestoreException) {
            when {
                error.isRetryableOutboxError() -> Outcome.Retry
                error.code == Code.UNAUTHENTICATED -> Outcome.Blocked
                error.code == Code.PERMISSION_DENIED -> handleDenied(shop, row, permission, current)
                else -> conflict(shop, row, "invalid-remote-operation", -1, current)
            }
        } catch (_: JSONException) {
            conflict(shop, row, "invalid-local-operation", -1, current)
        } catch (_: IllegalArgumentException) {
            conflict(shop, row, "invalid-local-operation", -1, current)
        }
    }

    private suspend fun handleDenied(
        shop: Shop,
        row: StockSyncOutboxRow,
        permission: ShopPermission,
        current: () -> Boolean,
    ): Outcome {
        val verify = refreshMembership ?: return revoke(shop, row, current)
        ensureCurrent(current)
        val member = try {
            verify()
        } catch (error: FirebaseFirestoreException) {
            return if (error.isRetryableOutboxError()) Outcome.Retry else Outcome.Blocked
        }
        return if (member?.allows(permission) == true) {
            conflict(shop, row, "permission-denied", -1, current)
        } else revoke(shop, row, current)
    }

    private suspend fun revoke(shop: Shop, row: StockSyncOutboxRow, current: () -> Boolean): Outcome {
        ensureCurrent(current)
        val sent = if (row.kind == "sale") {
            try {
                remote.submitOfflineSaleForReview(row)
            } catch (error: FirebaseFirestoreException) {
                if (error.isRetryableOutboxError()) return Outcome.Retry
                if (error.code == Code.UNAUTHENTICATED) return Outcome.Blocked
                false
            } catch (_: JSONException) {
                false
            } catch (_: IllegalStateException) {
                false
            }
        } else false
        return conflict(shop, row, if (sent) "awaiting-admin-review" else STOCK_PERMISSION_REVOKED, -1, current)
    }

    private suspend fun settleSale(
        shop: Shop,
        row: StockSyncOutboxRow,
        confirmed: SaleUploadResult.Confirmed,
        current: () -> Boolean,
    ): Outcome {
        ensureCurrent(current)
        return if (shop.applyConfirmedSale(row.datasetId, confirmed.payload, confirmed.saleLines, current,
                settleStock = true, acknowledgeQueuedSale = true, confirmedActorUid = row.actorUid,
            )
        ) Outcome.Settled else Outcome.Retry
    }

    private suspend fun conflict(
        shop: Shop,
        row: StockSyncOutboxRow,
        reason: String,
        balance: Long,
        current: () -> Boolean,
    ): Outcome {
        ensureCurrent(current)
        if (row.conflict != reason || row.remoteBalance != balance) {
            shop.markStockSyncConflict(row.operationId, reason, balance, current)
        }
        return Outcome.Blocked
    }

    private fun ensureCurrent(current: () -> Boolean) {
        if (!current()) throw CancellationException("Stock sync session changed")
    }

    private enum class Outcome { Settled, Blocked, Retry }
}
