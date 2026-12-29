package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import com.nadim.bikepart.sync.SecondaryStockSummary

/** Device-bound stock intent/claim. Exact payload and scope survive a lost
 * response or restart; no portable backup can transfer this authority. */
@Entity(tableName = "secondary_stock_requests", indices = [Index("direction", "state"), Index("productId", "direction", "state")])
internal data class SecondaryStockRequestRow(
    @PrimaryKey val requestId: String,
    val kind: String,
    val productId: String,
    val direction: String,
    val projectId: String,
    val shopId: String,
    val datasetId: String,
    val liveEpoch: String,
    val checkoutFence: Long,
    val authorityEpoch: Long,
    val installationId: String,
    val actorUid: String,
    val requesterUid: String,
    val originInstallationId: String,
    val payload: String,
    val payloadSha256: String,
    val state: String,
    val rejectionReason: String? = null,
    val confirmationSha256: String? = null,
    val confirmationSequence: Long? = null,
    // Original request hash remains the stable signed identity. Only a
    // mediated private arrival has a distinct redacted execution hash.
    val executionPayloadSha256: String? = null,
    // Original local form fingerprint; never sent to or retained by the executor.
    val localInputSha256: String? = null,
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
    fun summary() = SecondaryStockSummary(requestId, kind,
        if (state in setOf("unsent", "submit-pending")) "pending" else state,
        authorityEpoch, payloadSha256, rejectionReason)
}
