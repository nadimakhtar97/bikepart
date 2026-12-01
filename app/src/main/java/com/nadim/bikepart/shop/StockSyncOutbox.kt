package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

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
)

/** Last accepted Firestore revision per product; prevents a late response from rolling Room backward. */
@Entity(tableName = "stock_sync_heads")
internal data class StockSyncHead(
    @PrimaryKey val productId: String,
    val datasetId: String,
    val remoteRevision: Long,
)
