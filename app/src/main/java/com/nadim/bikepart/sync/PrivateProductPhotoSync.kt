package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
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

internal enum class ProductPhotoSyncStatus { Connect, Ready, Syncing, Retry, Conflict, AccountMismatch, StorageFull }

internal enum class PhotoBlobCache { Cached, Retry, Denied }

internal class PrivatePhotoAccountMismatch :
    Exception("Product photos belong to a different Google account.")

internal class PrivateProductPhotoSync(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
    private val driveFor: suspend (String, String, () -> Boolean) -> PrivatePhotoDrive?,
    private val retryDelayMillis: Long = 30_000,
    private val liveMarker: suspend (String) -> LiveMarker? = { null },
    private val stagingPhotoSync: Boolean = false,
) {
    suspend fun connect(datasetId: String, member: ShopMembership, drive: PrivatePhotoDrive, sessionCurrent: () -> Boolean) {
        check(authorized(member, sessionCurrent))
        if (stagingPhotoSync) check(v2Active(datasetId)) { "Staging live dataset must be verified" }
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
                                if (datasetId !in resuming) {
                                    resuming[datasetId] = launch { resume(datasetId, member, ::active, status) }
                                }
                            }
                            SettingsState.ForeignAccount -> {
                                resuming.remove(datasetId)?.cancel()
                                status(ProductPhotoSyncStatus.AccountMismatch)
                            }
                            is SettingsState.Owned -> {
                                val folder = settingsState.folder
                                combine(shop.snapshots, retries()) { snapshot, _ -> snapshot }
                                    .conflate().collect { snapshot ->
                                        if (active() && snapshot.datasetId == datasetId)
                                            synchronize(shop, member, datasetId, folder, ::active, status)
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
            driveFor(member.uid, datasetId, ::active)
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
        if (!v2Active(datasetId)) {
            status(ProductPhotoSyncStatus.Retry)
            return true
        }
        val settings = settings(datasetId)
        val folder = try {
            val snapshot = settings.get(Source.SERVER).awaitResult()
            if (!snapshot.exists()) {
                status(ProductPhotoSyncStatus.Connect)
                return false
            }
            folderId(snapshot, member.uid)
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
            failed = !attempt {
                publishPrivateHead(shop, datasetId, row.productId, folder, transfers, drive, edit, member, ::active)
            } || failed
            if (!active()) break
        }
        if (active()) status(if (failed) ProductPhotoSyncStatus.Retry else ProductPhotoSyncStatus.Ready)
        return failed
    }

    internal suspend fun cacheInboundHeads(shop: Shop, member: ShopMembership, records: List<LiveRecord>,
        sessionCurrent: () -> Boolean,
    ): PhotoBlobCache = cacheHeads(shop, member, records, sessionCurrent) {}

    /** Connected Staging setup runs before normal private listeners can access Room.
     * Only missing silent consent is actionable as an authorization prompt. */
    internal suspend fun cacheSetupHeads(shop: Shop, session: LiveSyncSession, records: List<LiveRecord>,
        sessionCurrent: () -> Boolean,
    ): SetupFailure? {
        if (!stagingPhotoSync || !authorized(session.member, sessionCurrent) ||
            shop.datasetId() != session.datasetId ||
            !ActiveShopProtocol(remoteShop, auth).verify(session, sessionCurrent) || !sessionCurrent()) {
            return SetupFailure.SessionChanged
        }
        var consentNeeded = false
        return when (cacheHeads(shop, session.member, records, sessionCurrent) { consentNeeded = true }) {
            PhotoBlobCache.Cached -> if (sessionCurrent()) null else SetupFailure.SessionChanged
            PhotoBlobCache.Denied -> SetupFailure.NoShopAccess
            PhotoBlobCache.Retry -> if (consentNeeded && sessionCurrent()) SetupFailure.PhotoConsentRequired
                else SetupFailure.LoadFailed
        }
    }

    private suspend fun cacheHeads(shop: Shop, member: ShopMembership, records: List<LiveRecord>,
        sessionCurrent: () -> Boolean, onConsentNeeded: () -> Unit,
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

        val datasetId = shop.datasetId()
        val settings = try {
            settings(datasetId).get(Source.SERVER).awaitResult()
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
            driveFor(member.uid, datasetId, ::active)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (replaced: ShopReplaced) {
            throw replaced
        } catch (_: PrivatePhotoAccountMismatch) {
            return PhotoBlobCache.Denied
        } catch (_: Exception) {
            return PhotoBlobCache.Retry
        } ?: run {
            if (active()) onConsentNeeded()
            return PhotoBlobCache.Retry
        }
        return try {
            drive.verifyPrivatePhotoFolder(folder)
            val transfers = DriveProductPhotos(shop, drive)
            for (photo in expected) {
                if (stagingPhotoSync && !active()) return PhotoBlobCache.Denied
                if (shop.readPhoto(photo.reference) == null) transfers.cache(folder, photo)
            }
            if (!stagingPhotoSync || active()) PhotoBlobCache.Cached else PhotoBlobCache.Denied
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
            val drive = driveFor(member.uid, datasetId, active) ?: return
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
        active: () -> Boolean, status: (ProductPhotoSyncStatus) -> Unit,
    ) {
        val rows = shop.photoSyncRows(datasetId)
        val outbound = rows.values.filter { it.pendingId != null && it.actorUid == member.uid && it.conflictVersion == null }
        val hasConflict = rows.values.any { it.actorUid == member.uid && it.conflictVersion != null }
        if (outbound.isEmpty()) {
            if (stagingPhotoSync) {
                // A receiving-only second phone may have no local pending edits, but still
                // needs consent for the private folder before the inbound listener can catch up.
                try {
                    if (!active() || !v2Active(datasetId)) {
                        if (active()) status(ProductPhotoSyncStatus.Retry)
                        return
                    }
                    val drive = driveFor(member.uid, datasetId, active)
                    if (!active()) return
                    if (drive == null) {
                        status(ProductPhotoSyncStatus.Connect)
                        return
                    }
                    drive.verifyPrivatePhotoFolder(folder)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (replaced: ShopReplaced) { throw replaced }
                catch (_: PrivatePhotoAccountMismatch) {
                    if (active()) status(ProductPhotoSyncStatus.AccountMismatch)
                    return
                }
                catch (_: Exception) {
                    if (active()) status(ProductPhotoSyncStatus.Retry)
                    return
                }
            }
            if (active()) status(if (hasConflict) ProductPhotoSyncStatus.Conflict else ProductPhotoSyncStatus.Ready)
            return
        }
        if (!v2Active(datasetId)) {
            if (active()) status(ProductPhotoSyncStatus.Retry)
            return
        }
        status(ProductPhotoSyncStatus.Syncing)
        try {
            val drive = driveFor(member.uid, datasetId, active)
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
                failed = !attempt {
                    publishPrivateHead(shop, datasetId, row.productId, folder, transfers, drive, edit, member, active)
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

    private suspend fun publishPrivateHead(shop: Shop, datasetId: String, productId: String,
        folder: String, transfers: DriveProductPhotos, drive: PrivatePhotoDrive, edit: PendingProductPhotos,
        member: ShopMembership, active: () -> Boolean,
    ) {
        val change = edit.change
        val operationId = requireNotNull(change.pendingId)
        if (!active()) return
        val photos = edit.references.map { reference ->
            val upload = change.upload(reference) ?: PhotoUpload(drive.newId().also(::requireDriveId)).also {
                if (!shop.recordPhotoUpload(productId, operationId, reference, it, active)) return
            }
            val photo = DrivePhoto(upload.fileId, reference)
            transfers.upload(folder, photo, upload.session) { session, _ ->
                if (!shop.recordPhotoUpload(productId, operationId, reference, upload.copy(session = session), active)) {
                    throw IOException("The product photo changed during upload.")
                }
            }
            photo
        }
        if (!active() || shop.pendingProductPhotos(datasetId, productId, requireNotNull(change.actorUid))?.change?.pendingId != operationId) return
        val version = change.version + 1
        if (shop.publishProductPhotosHead(datasetId, productId, operationId, version, photos, member, active)) {
            shop.settleProductPhotos(productId, operationId, version, conflict = false, active)
        }
    }

    private fun settings(datasetId: String): DocumentReference {
        requireStableId(datasetId)
        return remoteShop.collection("photoSync").document(datasetId)
    }

    private fun authorized(member: ShopMembership, sessionCurrent: () -> Boolean) =
        member.role == ShopRole.Admin && sessionCurrent() && auth.currentUser?.uid == member.uid

    /**
     * The v2 private head is the only photo protocol left. A marker read failure must fail closed:
     * never fall back to the deleted legacy `photoSync/{datasetId}/products|receipts` writer.
     */
    private suspend fun v2Active(datasetId: String): Boolean = try {
        liveMarker(datasetId) != null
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

private fun DocumentSnapshot.confirmed() = !metadata.isFromCache && !metadata.hasPendingWrites()

private suspend fun attempt(action: suspend () -> Unit): Boolean = try { action(); true }
catch (cancelled: CancellationException) { throw cancelled }
catch (replaced: ShopReplaced) { throw replaced }
catch (_: Exception) { false }
