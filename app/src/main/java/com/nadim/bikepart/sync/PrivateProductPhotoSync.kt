package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.PendingProductPhotos
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.PhotoUpload
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.shop.requireStableId
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch

internal fun privatePhotoAuthorization(email: String) = com.google.android.gms.auth.api.identity.AuthorizationRequest.builder()
    .setAccount(android.accounts.Account(email, "com.google"))
    .setRequestedScopes(listOf(com.google.android.gms.common.api.Scope("https://www.googleapis.com/auth/drive.file")))
    .build()

internal enum class ProductPhotoSyncStatus { Connect, Ready, Syncing, Retry, Conflict, AccountMismatch }

internal enum class PhotoBlobCache { Cached, Retry, Denied }

internal class PrivatePhotoAccountMismatch :
    Exception("Product photos belong to a different Google account.")

internal class PrivateProductPhotoSync(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
    private val driveFor: suspend (String, () -> Boolean) -> PrivatePhotoDrive?,
    private val retryDelayMillis: Long = 30_000,
    private val liveMarker: suspend (String) -> LiveMarker? = { null },
) {
    suspend fun connect(datasetId: String, member: ShopMembership, drive: PrivatePhotoDrive, sessionCurrent: () -> Boolean) {
        check(authorized(member, sessionCurrent))
        val settings = settings(datasetId)
        val existing = settings.get(Source.SERVER).awaitResult()
        val folder = if (existing.exists()) folderId(existing, member.uid) else {
            val proposed = drive.newId().also(::requireDriveId)
            remoteShop.firestore.runShopTransaction { transaction ->
                check(authorized(member, sessionCurrent))
                val current = transaction.get(settings)
                if (current.exists()) folderId(current, member.uid) else {
                    transaction.set(settings, mapOf("folderId" to proposed, "ownerUid" to member.uid))
                    proposed
                }
            }.awaitResult()
        }
        check(authorized(member, sessionCurrent))
        drive.ensurePrivatePhotoFolder(folder)
    }

    suspend fun run(shop: Shop, member: ShopMembership, sessionCurrent: () -> Boolean,
        status: (ProductPhotoSyncStatus) -> Unit = {},
    ) {
        fun active() = authorized(member, sessionCurrent)
        if (!active()) return
        coroutineScope {
            val resuming = mutableMapOf<String, Job>()
            try {
                shop.snapshots.map { it.datasetId }.distinctUntilChanged().collectLatest { datasetId ->
                    settingsChanges(settings(datasetId), member.uid).collectLatest { settingsState ->
                        when (settingsState) {
                            SettingsState.Missing -> {
                                status(ProductPhotoSyncStatus.Connect)
                                if (legacyWritersBlocked(datasetId)) {
                                    resuming.remove(datasetId)?.cancel()
                                } else if (datasetId !in resuming) {
                                    resuming[datasetId] = launch { resume(datasetId, member, ::active, status) }
                                }
                            }
                            SettingsState.ForeignAccount -> {
                                resuming.remove(datasetId)?.cancel()
                                status(ProductPhotoSyncStatus.AccountMismatch)
                            }
                            is SettingsState.Owned -> {
                                val folder = settingsState.folder
                                val products = settings(datasetId).collection("products")
                                combine(shop.snapshots, photoChanges(products), retries()) { snapshot, remote, _ -> snapshot to remote }
                                    .conflate().collect { (snapshot, remote) ->
                                        if (active() && snapshot.datasetId == datasetId) {
                                            synchronize(shop, member, datasetId, folder, products, snapshot.products.mapTo(mutableSetOf()) { it.id },
                                                remote, ::active, status)
                                        }
                                    }
                            }
                        }
                    }
                }
            } finally {
                resuming.values.forEach { it.cancel() }
            }
        }
    }

    /** One bounded pass used by the background worker. Never launches consent UI. Returns true when WorkManager should retry. */
    suspend fun drainPending(shop: Shop, member: ShopMembership, sessionCurrent: () -> Boolean,
        status: (ProductPhotoSyncStatus) -> Unit = {},
    ): Boolean {
        fun active() = authorized(member, sessionCurrent)
        if (!active()) return false
        val datasetId = shop.datasetId()
        val outbound = shop.photoSyncRows(datasetId).values.filter {
            it.pendingId != null && it.actorUid == member.uid && it.conflictVersion == null
        }
        if (outbound.isEmpty()) return false
        val drive = try {
            driveFor(member.uid, ::active)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (replaced: ShopReplaced) {
            throw replaced
        } catch (_: Exception) {
            status(ProductPhotoSyncStatus.Retry)
            return false
        }
        if (!active()) return false
        if (drive == null) {
            status(ProductPhotoSyncStatus.Connect)
            return false
        }
        val blocked = legacyWritersBlocked(datasetId)
        val settings = settings(datasetId)
        val folder = try {
            val snapshot = settings.get(Source.SERVER).awaitResult()
            if (blocked) {
                if (!snapshot.exists()) {
                    status(ProductPhotoSyncStatus.Connect)
                    return false
                }
                folderId(snapshot, member.uid)
            } else if (snapshot.exists()) folderId(snapshot, member.uid) else {
                connect(datasetId, member, drive, ::active)
                folderId(settings.get(Source.SERVER).awaitResult(), member.uid)
            }
        } catch (_: PrivatePhotoAccountMismatch) {
            status(ProductPhotoSyncStatus.AccountMismatch)
            return false
        }
        if (!active()) return false
        drive.verifyPrivatePhotoFolder(folder)
        val transfers = DriveProductPhotos(shop, drive)
        var failed = false
        for (row in outbound) {
            val edit = shop.pendingProductPhotos(datasetId, row.productId, member.uid) ?: continue
            val document = settings.collection("products").document(row.productId)
            if (blocked) {
                failed = !attempt {
                    publishPrivateHead(shop, datasetId, document, folder, transfers, drive, edit, member, ::active)
                } || failed
            } else {
                val snapshot = document.get(Source.SERVER).awaitResult()
                val observedVersion = if (snapshot.exists()) requireNotNull(PublishedPhotos.read(snapshot)).version else 0
                failed = !attempt {
                    publish(shop, datasetId, document, observedVersion, folder, transfers, drive, edit, member, ::active)
                } || failed
            }
            if (!active()) break
        }
        if (active()) status(if (failed) ProductPhotoSyncStatus.Retry else ProductPhotoSyncStatus.Ready)
        return failed
    }

    internal suspend fun cacheInboundHeads(shop: Shop, member: ShopMembership, records: List<LiveRecord>,
        sessionCurrent: () -> Boolean,
    ): PhotoBlobCache {
        if (member.role != ShopRole.Admin || !sessionCurrent() || auth.currentUser?.uid != member.uid) return PhotoBlobCache.Denied
        val expected = runCatching {
            buildList {
                for (record in records.filter { it.recordKey.startsWith("productPhotos-") && !it.deleted }) {
                    val productId = record.recordKey.removePrefix("productPhotos-")
                    val fields = record.fields
                    require(fields.keys().asSequence().toSet() == setOf("productId", "operationId", "version", "photos")) {
                        "invalid-photo-head"
                    }
                    require(fields.getString("productId") == productId) { "invalid-product-id" }
                    val photos = fields.getJSONArray("photos")
                    require(photos.length() <= 20) { "invalid-photos" }
                    val fileIds = hashSetOf<String>()
                    val hashes = hashSetOf<String>()
                    for (index in 0 until photos.length()) {
                        val photo = photos.getJSONObject(index)
                        require(photo.keys().asSequence().toSet() == setOf("fileId", "sha256", "sizeBytes")) { "invalid-photos" }
                        val fileId = requireNotNull(photo.get("fileId") as? String) { "invalid-photo-file-id" }
                        require(fileId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "invalid-photo-file-id" }
                        val sha256 = requireNotNull(photo.get("sha256") as? String) { "invalid-photo-sha256" }
                        require(sha256.matches(Regex("[0-9a-f]{64}"))) { "invalid-photo-sha256" }
                        val sizeText = requireNotNull(photo.get("sizeBytes") as? String) { "invalid-photo-size" }
                        require(sizeText.matches(Regex("0|[1-9][0-9]*"))) { "invalid-photo-size" }
                        val sizeBytes = requireNotNull(sizeText.toLongOrNull()) { "invalid-photo-size" }
                        require(sizeBytes in 1..20_971_520L) { "invalid-photo-size" }
                        require(fileIds.add(fileId)) { "duplicate-photo-file-id" }
                        require(hashes.add(sha256)) { "duplicate-photo-sha256" }
                        add(DrivePhoto(fileId, PhotoReference(sha256, sizeBytes)))
                    }
                }
            }
        }.getOrNull() ?: return PhotoBlobCache.Retry
        if (expected.all { shop.readPhoto(it.reference) != null }) return PhotoBlobCache.Cached

        val settings = try {
            remoteShop.collection("photoSync").document(shop.datasetId()).get(Source.SERVER).awaitResult()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (replaced: ShopReplaced) {
            throw replaced
        } catch (denied: FirebaseFirestoreException) {
            if (denied.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) return PhotoBlobCache.Denied
            return PhotoBlobCache.Retry
        } catch (_: Exception) {
            return PhotoBlobCache.Retry
        }
        if (!settings.exists()) return PhotoBlobCache.Retry
        val folder = try {
            folderId(settings, member.uid)
        } catch (_: PrivatePhotoAccountMismatch) {
            return PhotoBlobCache.Denied
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (replaced: ShopReplaced) {
            throw replaced
        } catch (_: Exception) {
            return PhotoBlobCache.Retry
        }
        fun active() = member.role == ShopRole.Admin && sessionCurrent() && auth.currentUser?.uid == member.uid
        val drive = try {
            driveFor(member.uid, ::active)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (replaced: ShopReplaced) {
            throw replaced
        } catch (_: PrivatePhotoAccountMismatch) {
            return PhotoBlobCache.Denied
        } catch (_: Exception) {
            return PhotoBlobCache.Retry
        } ?: return PhotoBlobCache.Retry
        return try {
            drive.verifyPrivatePhotoFolder(folder)
            val transfers = DriveProductPhotos(shop, drive)
            for (photo in expected) if (shop.readPhoto(photo.reference) == null) transfers.cache(folder, photo)
            PhotoBlobCache.Cached
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (replaced: ShopReplaced) {
            throw replaced
        } catch (_: Exception) {
            PhotoBlobCache.Retry
        }
    }

    private suspend fun resume(datasetId: String, member: ShopMembership, active: () -> Boolean,
        status: (ProductPhotoSyncStatus) -> Unit,
    ) {
        try {
            val drive = driveFor(member.uid, active) ?: return
            if (!active()) return
            connect(datasetId, member, drive, active)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (replaced: ShopReplaced) {
            throw replaced
        } catch (mismatch: PrivatePhotoAccountMismatch) {
            if (active()) status(ProductPhotoSyncStatus.AccountMismatch)
        } catch (_: Exception) {
            if (active()) status(ProductPhotoSyncStatus.Retry)
        }
    }

    private suspend fun synchronize(shop: Shop, member: ShopMembership, datasetId: String, folder: String,
        products: CollectionReference, knownProducts: Set<String>, remote: Map<String, PublishedPhotos>,
        active: () -> Boolean, status: (ProductPhotoSyncStatus) -> Unit,
    ) {
        val rows = shop.photoSyncRows(datasetId)
        val outbound = rows.values.filter { it.pendingId != null && it.actorUid == member.uid && it.conflictVersion == null }
        val blocked = legacyWritersBlocked(datasetId)
        val inbound = remote.values.filter {
            !blocked && it.productId in knownProducts && rows[it.productId]?.pendingId == null &&
                it.version > (rows[it.productId]?.version ?: 0)
        }
        val hasConflict = rows.values.any { it.actorUid == member.uid && it.conflictVersion != null }
        if (outbound.isEmpty() && inbound.isEmpty()) {
            if (active()) status(if (hasConflict) ProductPhotoSyncStatus.Conflict else ProductPhotoSyncStatus.Ready)
            return
        }
        status(ProductPhotoSyncStatus.Syncing)
        try {
            val drive = driveFor(member.uid, active)
            if (!active()) return
            if (drive == null) {
                status(ProductPhotoSyncStatus.Connect)
                return
            }
            drive.verifyPrivatePhotoFolder(folder)
            val transfers = DriveProductPhotos(shop, drive)
            var failed = false
            for (row in outbound) {
                if (!active()) return
                val edit = shop.pendingProductPhotos(datasetId, row.productId, member.uid) ?: continue
                val document = products.document(row.productId)
                if (blocked) {
                    failed = !attempt {
                        publishPrivateHead(shop, datasetId, document, folder, transfers, drive, edit, member, active)
                    } || failed
                } else {
                    val observedVersion = remote[row.productId]?.version ?: 0
                    failed = !attempt { publish(shop, datasetId, document, observedVersion,
                        folder, transfers, drive, edit, member, active) } || failed
                }
            }
            for (publication in inbound) {
                if (!active()) return
                failed = !attempt {
                    for (photo in publication.photos) transfers.cache(folder, photo)
                    if (active() && PublishedPhotos.read(products.document(publication.productId).get(Source.SERVER).awaitResult()) == publication) {
                        shop.applyProductPhotos(datasetId, publication.productId, publication.version,
                            publication.photos.map { it.reference }, active)
                    }
                } || failed
            }
            if (active()) status(when {
                failed -> ProductPhotoSyncStatus.Retry
                hasConflict -> ProductPhotoSyncStatus.Conflict
                else -> ProductPhotoSyncStatus.Ready
            })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (replaced: ShopReplaced) { throw replaced }
        catch (_: Exception) { if (active()) status(ProductPhotoSyncStatus.Retry) }
    }

    private suspend fun publish(shop: Shop, datasetId: String, document: DocumentReference, observedVersion: Long,
        folder: String, transfers: DriveProductPhotos, drive: PrivatePhotoDrive, edit: PendingProductPhotos,
        member: ShopMembership, active: () -> Boolean,
    ) {
        val change = edit.change
        val operationId = requireNotNull(change.pendingId)
        val receipt = requireNotNull(document.parent.parent).collection("receipts").document(operationId)
        suspend fun settle(result: PublishedVersion) = shop.settleProductPhotos(document.id, operationId, result.version, result.conflict, active)
        suspend fun enqueue(result: PublishedVersion) {
            if (result.conflict) return
            val published = PublishedPhotos.read(document.get(Source.SERVER).awaitResult())
                ?: throw IOException("The published product photo manifest is missing.")
            if (published.operationId != operationId || published.version != result.version) {
                throw IOException("The published product photo manifest does not match the accepted head.")
            }
            shop.publishProductPhotosHead(datasetId, document.id, operationId, result.version, published.photos, member, active)
        }
        if (observedVersion < change.version) return
        if (observedVersion > change.version) {
            // A prior commit may have succeeded before the client lost its response.
            val previous = receipt.get(Source.SERVER).awaitResult()
            val result = if (previous.exists()) PublishedVersion(previous.receiptVersion(document.id)) else
                PublishedVersion(observedVersion, conflict = true)
            enqueue(result)
            settle(result)
            return
        }
        val photos = edit.references.map { reference ->
            val upload = change.upload(reference) ?: PhotoUpload(drive.newId().also(::requireDriveId)).also {
                if (!shop.recordPhotoUpload(document.id, operationId, reference, it, active)) return
            }
            val photo = DrivePhoto(upload.fileId, reference)
            transfers.upload(folder, photo, upload.session) { session, _ ->
                if (!shop.recordPhotoUpload(document.id, operationId, reference, upload.copy(session = session), active)) {
                    throw IOException("The product photo changed during upload.")
                }
            }
            photo
        }
        if (!active() || shop.pendingProductPhotos(datasetId, document.id, requireNotNull(change.actorUid))?.change?.pendingId != operationId) return
        val result = remoteShop.firestore.runShopTransaction { transaction ->
            check(active())
            val previous = transaction.get(receipt)
            if (previous.exists()) return@runShopTransaction PublishedVersion(previous.receiptVersion(document.id))
            val version = transaction.get(document).version()
            if (version != change.version) return@runShopTransaction PublishedVersion(version, conflict = true)
            val next = version + 1
            transaction.set(document, PublishedPhotos(document.id, operationId, next, photos).fields())
            transaction.set(receipt, mapOf("productId" to document.id, "version" to next))
            PublishedVersion(next)
        }.awaitResult()
        enqueue(result)
        settle(result)
    }

    private suspend fun publishPrivateHead(shop: Shop, datasetId: String, document: DocumentReference,
        folder: String, transfers: DriveProductPhotos, drive: PrivatePhotoDrive, edit: PendingProductPhotos,
        member: ShopMembership, active: () -> Boolean,
    ) {
        val change = edit.change
        val operationId = requireNotNull(change.pendingId)
        if (!active()) return
        val photos = edit.references.map { reference ->
            val upload = change.upload(reference) ?: PhotoUpload(drive.newId().also(::requireDriveId)).also {
                if (!shop.recordPhotoUpload(document.id, operationId, reference, it, active)) return
            }
            val photo = DrivePhoto(upload.fileId, reference)
            transfers.upload(folder, photo, upload.session) { session, _ ->
                if (!shop.recordPhotoUpload(document.id, operationId, reference, upload.copy(session = session), active)) {
                    throw IOException("The product photo changed during upload.")
                }
            }
            photo
        }
        if (!active() || shop.pendingProductPhotos(datasetId, document.id, requireNotNull(change.actorUid))?.change?.pendingId != operationId) return
        val version = change.version + 1
        if (shop.publishProductPhotosHead(datasetId, document.id, operationId, version, photos, member, active)) {
            shop.settleProductPhotos(document.id, operationId, version, conflict = false, active)
        }
    }

    private fun settings(datasetId: String): DocumentReference {
        requireStableId(datasetId)
        return remoteShop.collection("photoSync").document(datasetId)
    }

    private fun authorized(member: ShopMembership, sessionCurrent: () -> Boolean) =
        member.role == ShopRole.Admin && sessionCurrent() && auth.currentUser?.uid == member.uid

    private suspend fun legacyWritersBlocked(datasetId: String): Boolean = try {
        liveMarker(datasetId)?.legacyWritersBlocked == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private fun settingsChanges(document: DocumentReference, uid: String) = callbackFlow {
        val registration = document.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error is FirebaseFirestoreException && error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                trySend(SettingsState.ForeignAccount)
                close()
            } else if (error != null) close(error)
            else if (snapshot != null && snapshot.confirmed()) {
                try {
                    trySend(if (snapshot.exists()) SettingsState.Owned(folderId(snapshot, uid)) else SettingsState.Missing)
                } catch (_: PrivatePhotoAccountMismatch) {
                    trySend(SettingsState.ForeignAccount)
                } catch (failure: Exception) {
                    close(failure)
                }
            }
        }
        awaitClose { registration.remove() }
    }.retryListener().distinctUntilChanged()

    private fun photoChanges(collection: CollectionReference) = callbackFlow {
        val registration = collection.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null) close(error)
            else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                val verified = snapshot.documents.mapNotNull { runCatching { PublishedPhotos.read(it) }.getOrNull() }
                trySend(verified.associateBy { it.productId })
            }
        }
        awaitClose { registration.remove() }
    }.retryListener()

    private fun <T> Flow<T>.retryListener() = retryWhen { error, _ ->
        if (error !is FirebaseFirestoreException || error.code in setOf(FirebaseFirestoreException.Code.PERMISSION_DENIED,
                FirebaseFirestoreException.Code.UNAUTHENTICATED)) return@retryWhen false
        delay(retryDelayMillis)
        true
    }

    private fun retries() = flow {
        while (true) {
            emit(Unit)
            delay(retryDelayMillis)
        }
    }

    private data class PublishedVersion(val version: Long, val conflict: Boolean = false)
}

private fun folderId(snapshot: DocumentSnapshot, uid: String): String {
    require(snapshot.confirmed())
    val ownerUid = requireNotNull(snapshot.getString("ownerUid"))
    if (ownerUid != uid) throw PrivatePhotoAccountMismatch()
    return requireNotNull(snapshot.getString("folderId")).also(::requireDriveId)
}

private sealed interface SettingsState {
    object Missing : SettingsState
    data class Owned(val folder: String) : SettingsState
    object ForeignAccount : SettingsState
}

internal fun requireDriveId(id: String) {
    require(id.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
}

private fun DocumentSnapshot.receiptVersion(productId: String): Long {
    require(confirmed() && getString("productId") == productId)
    return requireNotNull(getLong("version")).also { require(it > 0) }
}

private fun DocumentSnapshot.confirmed() = !metadata.isFromCache && !metadata.hasPendingWrites()
private fun DocumentSnapshot.version() = if (exists()) requireNotNull(getLong("version")) else 0

private data class PublishedPhotos(val productId: String, val operationId: String, val version: Long, val photos: List<DrivePhoto>) {
    fun fields() = mapOf("operationId" to operationId, "version" to version, "photos" to photos.map {
        mapOf("fileId" to it.fileId, "sha256" to it.reference.sha256, "sizeBytes" to it.reference.sizeBytes)
    })

    companion object {
        fun read(snapshot: DocumentSnapshot): PublishedPhotos? {
            if (!snapshot.exists() || !snapshot.confirmed()) return null
            requireStableId(snapshot.id)
            val data = requireNotNull(snapshot.data)
            require(data.keys == setOf("operationId", "version", "photos"))
            val photos = (data.getValue("photos") as List<*>).map { value ->
                val fields = value as Map<*, *>
                require(fields.keys == setOf("fileId", "sha256", "sizeBytes"))
                DrivePhoto((fields["fileId"] as String).also(::requireDriveId), PhotoReference(fields["sha256"] as String, fields["sizeBytes"] as Long))
            }
            require(photos.map { it.reference }.distinct().size == photos.size && photos.map { it.fileId }.distinct().size == photos.size)
            return PublishedPhotos(snapshot.id, (data["operationId"] as String).also(::requireStableId),
                snapshot.version().also { require(it > 0) }, photos)
        }
    }
}

private suspend fun attempt(action: suspend () -> Unit): Boolean = try { action(); true }
catch (cancelled: CancellationException) { throw cancelled }
catch (replaced: ShopReplaced) { throw replaced }
catch (_: Exception) { false }
