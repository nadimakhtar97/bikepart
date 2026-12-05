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
import kotlinx.coroutines.channels.awaitClose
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

internal fun privatePhotoAuthorization(email: String) = com.google.android.gms.auth.api.identity.AuthorizationRequest.builder()
    .setAccount(android.accounts.Account(email, "com.google"))
    .setRequestedScopes(listOf(com.google.android.gms.common.api.Scope("https://www.googleapis.com/auth/drive.file")))
    .build()

internal enum class ProductPhotoSyncStatus { Connect, Ready, Syncing, Retry, Conflict }

internal class PrivateProductPhotoSync(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
    private val driveFor: suspend (String, () -> Boolean) -> PrivatePhotoDrive?,
    private val retryDelayMillis: Long = 30_000,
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
        shop.snapshots.map { it.datasetId }.distinctUntilChanged().collectLatest { datasetId ->
            settingsChanges(settings(datasetId), member.uid).collectLatest { folder ->
                if (folder == null) status(ProductPhotoSyncStatus.Connect)
                else {
                    val products = settings(datasetId).collection("products")
                    combine(shop.snapshots, photoChanges(products), retries()) { snapshot, remote, _ -> snapshot to remote }
                        .conflate().collect { (snapshot, remote) ->
                            if (active() && snapshot.datasetId == datasetId) {
                                synchronize(shop, member.uid, datasetId, folder, products, snapshot.products.mapTo(mutableSetOf()) { it.id },
                                    remote, ::active, status)
                            }
                        }
                }
            }
        }
    }

    private suspend fun synchronize(shop: Shop, uid: String, datasetId: String, folder: String,
        products: CollectionReference, knownProducts: Set<String>, remote: Map<String, PublishedPhotos>,
        active: () -> Boolean, status: (ProductPhotoSyncStatus) -> Unit,
    ) {
        val rows = shop.photoSyncRows(datasetId)
        val outbound = rows.values.filter { it.pendingId != null && it.actorUid == uid && it.conflictVersion == null }
        val inbound = remote.values.filter {
            it.productId in knownProducts && rows[it.productId]?.pendingId == null && it.version > (rows[it.productId]?.version ?: 0)
        }
        val hasConflict = rows.values.any { it.actorUid == uid && it.conflictVersion != null }
        if (outbound.isEmpty() && inbound.isEmpty()) {
            if (active()) status(if (hasConflict) ProductPhotoSyncStatus.Conflict else ProductPhotoSyncStatus.Ready)
            return
        }
        status(ProductPhotoSyncStatus.Syncing)
        try {
            val drive = driveFor(uid, active)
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
                val edit = shop.pendingProductPhotos(datasetId, row.productId, uid) ?: continue
                val observedVersion = remote[row.productId]?.version ?: 0
                failed = !attempt { publish(shop, datasetId, products.document(row.productId), observedVersion,
                    folder, transfers, drive, edit, active) } || failed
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
        active: () -> Boolean,
    ) {
        val change = edit.change
        val operationId = requireNotNull(change.pendingId)
        val receipt = requireNotNull(document.parent.parent).collection("receipts").document(operationId)
        suspend fun settle(result: PublishedVersion) = shop.settleProductPhotos(document.id, operationId, result.version, result.conflict, active)
        if (observedVersion < change.version) return
        if (observedVersion > change.version) {
            // A prior commit may have succeeded before the client lost its response.
            val previous = receipt.get(Source.SERVER).awaitResult()
            settle(if (previous.exists()) PublishedVersion(previous.receiptVersion(document.id)) else
                PublishedVersion(observedVersion, conflict = true))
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
        settle(result)
    }

    private fun settings(datasetId: String): DocumentReference {
        requireStableId(datasetId)
        return remoteShop.collection("photoSync").document(datasetId)
    }

    private fun authorized(member: ShopMembership, sessionCurrent: () -> Boolean) =
        member.role == ShopRole.Admin && sessionCurrent() && auth.currentUser?.uid == member.uid

    private fun settingsChanges(document: DocumentReference, uid: String) = callbackFlow {
        val registration = document.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null) close(error)
            else if (snapshot != null && snapshot.confirmed()) {
                try { trySend(if (snapshot.exists()) folderId(snapshot, uid) else null) }
                catch (failure: Exception) { close(failure) }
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
    require(snapshot.confirmed() && snapshot.getString("ownerUid") == uid)
    return requireNotNull(snapshot.getString("folderId")).also(::requireDriveId)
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
