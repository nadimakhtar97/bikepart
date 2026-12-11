package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.DriveTransport
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.Shop
import java.io.IOException

internal data class DrivePhoto(val fileId: String, val reference: PhotoReference)

internal interface PrivatePhotoDrive : DriveTransport {
    suspend fun ensurePrivatePhotoFolder(id: String)
    suspend fun verifyPrivatePhotoFolder(id: String)
    suspend fun verifyPrivatePhotoFile(id: String, folderId: String)
}

internal class DriveProductPhotos(private val shop: Shop, private val drive: PrivatePhotoDrive) {
    suspend fun upload(
        folderId: String,
        photo: DrivePhoto,
        session: String?,
        checkpoint: suspend (String?, Long) -> Unit,
    ) {
        require(folderId.isNotBlank() && photo.fileId.isNotBlank())
        val bytes = shop.readPhoto(photo.reference) ?: throw IOException("The local product photo is missing.")
        val existing = drive.downloadPhoto(photo.fileId)
        if (existing == null) {
            drive.upload(photo.fileId, folderId, photo.reference.sha256, bytes, session, checkpoint)
        }
        drive.verifyPrivatePhotoFile(photo.fileId, folderId)
        val stored = existing ?: drive.downloadPhoto(photo.fileId) ?: throw IOException("The uploaded product photo is missing.")
        if (stored.size.toLong() != photo.reference.sizeBytes || LocalBackup.hash(stored) != photo.reference.sha256) {
            throw IOException("The Drive product photo failed verification.")
        }
    }

    suspend fun cache(folderId: String, photo: DrivePhoto) {
        drive.verifyPrivatePhotoFile(photo.fileId, folderId)
        if (shop.readPhoto(photo.reference) != null) return
        val bytes = drive.downloadPhoto(photo.fileId) ?: throw IOException("The Drive product photo is missing.")
        if (bytes.size.toLong() != photo.reference.sizeBytes || LocalBackup.hash(bytes) != photo.reference.sha256) {
            throw IOException("The Drive product photo failed verification.")
        }
        shop.cacheSyncedPhoto(photo.reference, bytes)
    }
}
