package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import com.nadim.bikepart.sync.SecondaryCheckoutSummary

/** Installation-local immutable request intent/claim and monotonic outcome.
 * Not portable authority; it must never be rebound to another actor or phone. */
@Entity(tableName = "secondary_checkout_requests", indices = [Index("cartId", "direction", "state"), Index("direction", "state")])
internal data class SecondaryCheckoutRequestRow(
    @PrimaryKey val requestId: String,
    val cartId: String,
    val direction: String,
    val projectId: String,
    val shopId: String,
    val datasetId: String,
    val liveEpoch: String,
    val checkoutFence: Long,
    val authorityEpoch: Long,
    val installationId: String,
    val actorUid: String,
    val cashierUid: String,
    val originInstallationId: String,
    val payload: String,
    val payloadSha256: String,
    val state: String,
    val rejectionReason: String? = null,
    val receiptSha256: String? = null,
    val receiptPayload: String? = null,
    val receiptProjectionJson: String? = null,
    val terminalProofJson: String? = null,
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
    fun summary() = SecondaryCheckoutSummary(requestId, cartId,
        if (state == "unsent" || state == "submit-pending") "pending" else state,
        authorityEpoch, payloadSha256, rejectionReason, receiptSha256)
}


/** Secondary-local accepted stock head, never portable authority. */
@Entity(tableName = "primary_stock_projection")
internal data class PrimaryStockProjectionRow(
    @PrimaryKey val productId: String, val projectId: String, val shopId: String,
    val datasetId: String, val liveEpoch: String, val checkoutFence: Long,
    val authorityEpoch: Long, val revision: Long, val onHand: Long, val operationId: String,
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
}


/** Installation-local high-water mark; only advances in the transaction
 * that applies the entire verified follower stock page. */
@Entity(tableName = "primary_stock_projection_cursor")
internal data class PrimaryStockProjectionCursorRow(
    @PrimaryKey val id: Int = 1, val projectId: String, val shopId: String,
    val datasetId: String, val liveEpoch: String, val checkoutFence: Long,
    val authorityEpoch: Long, val sequence: Long,
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
}


/** Installation-local fresh-follower snapshot progress. The incremental
 * cursor is established only once every product-ID page is applied. */
@Entity(tableName = "primary_stock_snapshot_progress")
internal data class PrimaryStockSnapshotProgressRow(
    @PrimaryKey val id: Int = 1, val projectId: String, val shopId: String,
    val datasetId: String, val liveEpoch: String, val checkoutFence: Long,
    val authorityEpoch: Long, val snapshotSequence: Long, val lastProductId: String?,
    val finished: Boolean,
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
}

/** Current audience-specific durable history progress, excluded from backup. */
@Entity(tableName = "primary_history_cursor")
internal data class PrimaryHistoryCursorRow(
    @PrimaryKey val id: Int = 1, val projectId: String, val shopId: String,
    val datasetId: String, val liveEpoch: String, val checkoutFence: Long,
    val authorityEpoch: Long, val audienceKey: String, val sequence: Long,
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
}
