package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import com.nadim.bikepart.sync.LiveClockState
import com.nadim.bikepart.sync.ManagedPhotoHead
import com.nadim.bikepart.sync.ManagedPhotoScope
import com.nadim.bikepart.sync.issueLiveEditStamp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Installation-local managed mode proof and independent photo checkpoint.
 * Never imported from portable backup or used to rebind another generation.
 */
@Entity(tableName = "managed_photo_state")
internal data class ManagedPhotoStateRow(
    @PrimaryKey val id: Int = 1,
    val projectId: String,
    val shopId: String,
    val datasetId: String,
    val epoch: String,
    val appliedRevision: Long = 0,
    val editorUid: String? = null,
    val cacheRevision: Long = 0,
    val metadataReady: Boolean = false,
) {
    fun matches(scope: ManagedPhotoScope) = projectId == scope.projectId && shopId == scope.shopId &&
        datasetId == scope.datasetId && epoch == scope.epoch
}

@Entity(tableName = "managed_photo_pending", foreignKeys = [ForeignKey(
    entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.CASCADE,
)])
internal data class ManagedPhotoPendingRow(
    @PrimaryKey val productId: String,
    val datasetId: String,
    val epoch: String,
    val actorUid: String,
    val operationId: String,
    val editedAtMillis: Long,
    val counter: Long,
    val referencesJson: String,
) {
    val references: List<PhotoReference> get() = readManagedReferences(referencesJson)
    /** Stable provider-independent upload request identity, separate from head edit. */
    fun uploadId(reference: PhotoReference): String {
        require(reference in references)
        return UUID.nameUUIDFromBytes("managed-photo-upload-v1:$operationId:${reference.sha256}".toByteArray(Charsets.UTF_8)).toString()
    }
}

@Entity(tableName = "managed_photo_accepted", foreignKeys = [ForeignKey(
    entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.CASCADE,
)])
internal data class ManagedPhotoAcceptedRow(
    @PrimaryKey val productId: String,
    val operationId: String,
    val revision: Long,
    val referencesJson: String,
) {
    fun head() = ManagedPhotoHead(productId, operationId, revision, readManagedReferences(referencesJson))
}

internal fun managedReferencesJson(references: List<PhotoReference>): String {
    require(references.size <= MAX_PRODUCT_PHOTOS && references.map { it.sha256 }.distinct().size == references.size)
    return JSONArray().apply {
        references.forEach {
            require(it.sizeBytes <= MAX_MANAGED_PHOTO_BYTES)
            put(JSONObject().put("sha256", it.sha256).put("sizeBytes", it.sizeBytes))
        }
    }.toString()
}

private fun readManagedReferences(json: String): List<PhotoReference> {
    val array = JSONArray(json)
    require(array.length() <= MAX_PRODUCT_PHOTOS)
    val result = List(array.length()) { index ->
        val value = array.getJSONObject(index)
        require(value.keys().asSequence().toSet() == setOf("sha256", "sizeBytes"))
        val size = value.get("sizeBytes")
        require(size is Int || size is Long)
        PhotoReference(value.getString("sha256"), (size as Number).toLong()).also { require(it.sizeBytes <= MAX_MANAGED_PHOTO_BYTES) }
    }
    require(result.map { it.sha256 }.distinct().size == result.size)
    return result
}

/** Called in the same transaction as the local product/photo edit. Capture
 * the ordered references and recorded edit stamp now, not after upload.
 */
internal suspend fun ShopDao.queueManagedPhotoChange(id: String, actorUid: String, state: ManagedPhotoStateRow) {
    require(actorUid.isNotBlank() && actorUid == state.editorUid && datasetId() == state.datasetId)
    val references = photosForProduct(id).map { PhotoReference(it.sha256, it.sizeBytes) }
    val operationId = UUID.randomUUID().toString()
    initializeLiveSyncClock(LiveSyncClockRow(deviceId = UUID.randomUUID().toString()))
    val clock = requireNotNull(liveSyncClock())
    val (stamp, nextClock) = issueLiveEditStamp(LiveClockState(clock.lastIssuedMillis, clock.counter, clock.serverTimeOffsetMillis),
        System.currentTimeMillis(), actorUid, operationId)
    putLiveSyncClock(clock.copy(lastIssuedMillis = nextClock.lastIssuedMillis, counter = nextClock.counter))
    putManagedPhotoPending(ManagedPhotoPendingRow(id, state.datasetId, state.epoch, actorUid, operationId,
        stamp.editedAtMillis, stamp.counter, managedReferencesJson(references)))
}
