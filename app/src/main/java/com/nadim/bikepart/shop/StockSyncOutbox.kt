package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.json.JSONObject

internal const val ONLINE_CHECKOUT_ATTEMPT = "online-checkout-attempt"

/** Durable, device-local journal for stock operations awaiting Firestore confirmation. */
@Entity(tableName = "stock_sync_outbox", indices = [Index(value = ["productId", "revision"])])
internal data class StockSyncOutboxRow(
    @PrimaryKey val operationId: String,
    val productId: String,
    val actorUid: String,
    val datasetId: String,
    val kind: String,
    val payload: String,
    val revision: Long,
    val conflict: String? = null,
    val remoteBalance: Long? = null,
    val customerAddress: String = "",
)

internal fun checkoutProductIds(payload: JSONObject): Set<String> {
    val lines = payload.getJSONArray("lines")
    return buildSet {
        for (index in 0 until lines.length()) add(lines.getJSONObject(index).getString("productId"))
    }
}

internal fun StockSyncOutboxRow.affectedProducts(): Set<String> {
    if (kind != "sale" && kind != ONLINE_CHECKOUT_ATTEMPT) return setOf(productId)
    return runCatching {
        val body = JSONObject(payload)
        val products = checkoutProductIds(body)
        val previous = body.optJSONArray("previousProductIds")
        products + List(previous?.length() ?: 0) { requireNotNull(previous).getString(it) }
    }.getOrDefault(emptySet())
}

internal data class ConfirmedStockUpdate(
    val datasetId: String,
    val productId: String,
    val quantity: Long,
    val revision: Long,
    val operationId: String,
    val allocationDesignationId: String?,
    val allocatedQuantity: Long?,
)

/** Last accepted Firestore revision per product; prevents a late response from rolling Room backward. */
@Entity(tableName = "stock_sync_heads")
internal data class StockSyncHead(
    @PrimaryKey val productId: String,
    val datasetId: String,
    val remoteRevision: Long,
)
