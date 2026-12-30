package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nadim.bikepart.sync.PrimaryCheckoutScope

/** Device-local grant accepted from the verified server. Never restored from a backup.
 * Keep the high-water marks even after acknowledgement; they cannot be reset by retry.
 */
@Entity(tableName = "primary_local_authority")
internal data class PrimaryLocalAuthorityRow(
    @PrimaryKey val id: Int = 1,
    val projectId: String,
    val shopId: String,
    val datasetId: String,
    val liveEpoch: String,
    val checkoutFence: Long,
    val authorityEpoch: Long,
    val installationId: String,
    val lastLocalSequence: Long = 0,
    val lastConfirmedSequence: Long = 0,
    val blocked: Boolean = false,
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
}

/** Immutable signed publication, with the acknowledgement marked separately.
 * Retain operation identity and original cashier even when the pending queue drains.
 * The journal is device-local and is not a portable checkout grant.
 */
@Entity(tableName = "primary_stock_ledger", indices = [Index(value = ["authorityEpoch", "sequence"], unique = true)])
internal data class PrimaryStockLedgerRow(
    @PrimaryKey val operationId: String,
    val authorityEpoch: Long,
    val sequence: Long,
    val datasetId: String,
    val liveEpoch: String,
    val checkoutFence: Long,
    val installationId: String,
    val actorUid: String,
    val kind: String,
    val payload: String,
    val payloadSha256: String,
    val signature: String,
    val acknowledged: Boolean = false,
)
