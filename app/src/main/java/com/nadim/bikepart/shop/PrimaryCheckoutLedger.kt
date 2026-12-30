package com.nadim.bikepart.shop

import androidx.room.ColumnInfo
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
    @ColumnInfo(defaultValue = "'active'") val drainState: String = "active",
    val sealedDrainId: String? = null,
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
}

/** Device-only evidence that this exact local database observed a prepared
 * activation challenge and verified its stock, catalog and audience before
 * requesting server activation. Never exported or restored from a backup. */
@Entity(tableName = "primary_activation_pending")
internal data class PrimaryActivationPendingRow(
    @PrimaryKey val id: Int = 1,
    val projectId: String, val shopId: String, val datasetId: String, val liveEpoch: String, val checkoutFence: Long,
    val authorityEpoch: Long, val installationId: String, val actorUid: String, val baselineSequence: Long,
    val publicRevision: Long, val privateRevision: Long, val audienceKey: String, val challengeId: String,
) {
    fun scope() = PrimaryCheckoutScope(projectId, shopId, datasetId, liveEpoch, checkoutFence)
}

/** Compare grants across a network round trip without confusing progress
 * on the same journal with a replacement installation or authority epoch. */
internal fun PrimaryLocalAuthorityRow?.sameGrantIdentity(other: PrimaryLocalAuthorityRow?): Boolean =
    if (this == null || other == null) this == null && other == null
    else scope() == other.scope() && authorityEpoch == other.authorityEpoch && installationId == other.installationId

/** Immutable signed publication, with the acknowledgement marked separately.
 * Retain operation identity and original cashier even when the pending queue drains.
 * The journal is device-local and is not a portable checkout grant.
 */
@Entity(tableName = "primary_stock_ledger", indices = [Index(value = ["authorityEpoch", "sequence"], unique = true), Index(value = ["kind", "productId", "sequence"])])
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
    val productId: String? = null,
    val localInputSha256: String? = null,
)

/** A local journal row is authoritative only for its bound installation and
 * epoch. Acknowledgement does not discard it before delayed heads arrive. */
internal fun PrimaryStockLedgerRow.checkedCatalog(authority: PrimaryLocalAuthorityRow): org.json.JSONObject {
    check(kind == "catalog-stock" && authorityEpoch == authority.authorityEpoch &&
        installationId == authority.installationId && datasetId == authority.datasetId &&
        liveEpoch == authority.liveEpoch && checkoutFence == authority.checkoutFence &&
        sequence in 1..authority.lastLocalSequence && LocalBackup.hash(payload.encodeToByteArray()) == payloadSha256)
    val body = org.json.JSONObject(payload)
    check(body.getString("kind") == kind && body.getString("actorUid") == actorUid &&
        body.getString("operationId") == operationId)
    val catalog = body.getJSONObject("catalog")
    check(catalog.getString("actorUid") == actorUid && catalog.getString("operationId") == operationId &&
        catalog.getString("datasetId") == datasetId && catalog.getString("epoch") == liveEpoch)
    val changes = catalog.getJSONArray("changes")
    check(changes.length() == 1 && changes.getJSONObject(0).getString("recordKey") == "products-$productId")
    return catalog
}
