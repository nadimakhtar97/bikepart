package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONObject
import java.util.UUID

@Entity(tableName = "product_photo_sync", foreignKeys = [ForeignKey(
    entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.CASCADE,
)])
internal data class ProductPhotoSyncRow(
    @PrimaryKey val productId: String,
    val version: Long = 0,
    val pendingId: String? = null,
    val actorUid: String? = null,
    val conflictVersion: Long? = null,
    val uploads: String = "{}",
) {
    fun upload(reference: PhotoReference): PhotoUpload? = JSONObject(uploads).optJSONObject(reference.sha256)?.let {
        PhotoUpload(it.getString("fileId"), it.optString("session").takeIf(String::isNotEmpty))
    }

    fun withUpload(reference: PhotoReference, upload: PhotoUpload): ProductPhotoSyncRow = copy(
        uploads = JSONObject(uploads).put(reference.sha256, JSONObject().put("fileId", upload.fileId)
            .put("session", upload.session)).toString(),
    )
}

internal data class PhotoUpload(val fileId: String, val session: String? = null)
internal data class PendingProductPhotos(val change: ProductPhotoSyncRow, val references: List<PhotoReference>)

internal suspend fun ShopDao.queueProductPhotos(id: String, actorUid: String) {
    val current = photoSyncRow(id) ?: ProductPhotoSyncRow(id)
    putPhotoSyncRow(current.copy(
        version = current.conflictVersion ?: current.version,
        pendingId = UUID.randomUUID().toString(), actorUid = actorUid, conflictVersion = null, uploads = "{}",
    ))
}

internal val PRODUCT_PHOTO_SYNC_MIGRATION = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE product_photo_sync (
            productId TEXT NOT NULL PRIMARY KEY, version INTEGER NOT NULL,
            pendingId TEXT, actorUid TEXT, conflictVersion INTEGER, uploads TEXT NOT NULL,
            FOREIGN KEY(productId) REFERENCES products(id) ON UPDATE NO ACTION ON DELETE CASCADE
        )""")
    }
}
