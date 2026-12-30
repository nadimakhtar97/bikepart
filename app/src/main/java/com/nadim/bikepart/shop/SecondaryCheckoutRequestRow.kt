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
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
    fun summary() = SecondaryCheckoutSummary(requestId, cartId,
        if (state == "unsent" || state == "submit-pending") "pending" else state,
        authorityEpoch, payloadSha256, rejectionReason, receiptSha256)
}
