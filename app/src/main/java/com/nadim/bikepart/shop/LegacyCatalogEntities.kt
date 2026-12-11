package com.nadim.bikepart.shop

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "catalog_receive_checkpoint")
internal data class CatalogReceiveCheckpoint(
    @PrimaryKey val id: Int = 1,
    val sequence: Long,
    @ColumnInfo(defaultValue = "0") val liveRevision: Long = 0,
)

@Entity(tableName = "catalog_confirmed_aliases", primaryKeys = ["namespace", "code"])
internal data class ConfirmedCatalogAlias(val namespace: String, val code: String, val kind: String, val targetId: String)

/** A confirmed count establishes a baseline between locally recorded stock events. */
@Entity(tableName = "catalog_stock_confirmations", primaryKeys = ["productId", "revision"],
    foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"])])
internal data class CatalogStockConfirmation(val productId: String, val revision: Long, val quantity: Long)

@Entity(tableName = "catalog_sync_outbox")
internal data class CatalogSyncRow(
    @PrimaryKey val operationId: String,
    val productId: String,
    val revision: Long,
    val beforeJson: String?,
    val afterJson: String,
    val priceActorUid: String? = null,
    val priceBaseRupees: Long? = null,
    val priceBaseOperationId: String? = null,
    val priceSyncState: String? = null,
)

@Entity(tableName = "catalog_confirmed_prices")
internal data class ConfirmedSellingPrice(
    @PrimaryKey val productId: String,
    val sku: String,
    val priceRupees: Long,
    val version: Long,
    val operationId: String,
)

@Entity(tableName = "catalog_mutations")
internal data class CatalogMutation(
    @PrimaryKey val operationId: String,
    val revision: Long,
    val actorUid: String,
    val changes: String,
    val conflict: String? = null,
)

internal fun requireStableId(id: String) {
    require(UUID.fromString(id).toString() == id) { "Invalid catalog identity" }
}
