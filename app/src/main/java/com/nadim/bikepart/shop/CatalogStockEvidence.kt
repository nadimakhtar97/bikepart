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

/** A confirmed count establishes a baseline between locally recorded stock events. */
@Entity(tableName = "catalog_stock_confirmations", primaryKeys = ["productId", "revision"],
    foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"])])
internal data class CatalogStockConfirmation(val productId: String, val revision: Long, val quantity: Long)

internal fun requireStableId(id: String) {
    require(UUID.fromString(id).toString() == id) { "Invalid catalog identity" }
}
