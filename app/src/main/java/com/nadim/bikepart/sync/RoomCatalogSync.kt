package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.CatalogCutoverReceipt
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.shop.requireStableId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import timber.log.Timber

/**
 * Applies the trusted seed for a shop before uploading or receiving live edits.
 * Shops without an active generation continue to use their existing local catalog.
 */
internal class RoomCatalogSync(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
    private val adoptPristineDataset: Boolean = false,
) {
    private val active = remoteShop.collection("roomCatalog").document("active")

    private data class ReviewSession(
        val edits: RoomCatalogEdits,
        val shop: Shop,
        val member: ShopMembership,
        val isCurrent: () -> Boolean,
    )

    private data class PreparedCatalog(val manifest: Manifest, val seed: ConfirmedCatalog, val edits: RoomCatalogEdits)

    private var preparedCatalog: PreparedCatalog? = null
    private var reviewSession: ReviewSession? = null
    private val _status = MutableStateFlow(CatalogSyncStatus())
    val status = _status.asStateFlow()

    suspend fun resolve(
        review: CatalogConflictReview,
        decision: CatalogDecision,
        verifiedMember: ShopMembership? = null,
        sessionCurrent: () -> Boolean = { true },
    ): Boolean {
        val running = reviewSession ?: return false
        val member = verifiedMember ?: running.member
        if (member.uid != running.member.uid) return false
        val resolved = running.edits.resolve(running.shop, member, review, decision) {
            running.isCurrent() && sessionCurrent()
        }
        if (resolved && reviewSession === running && running.isCurrent()) {
            val status = _status.value
            _status.value = status.copy(reviews = status.reviews?.filter { it.operationId != review.operationId })
        }
        return resolved
    }

    suspend fun listen(
        shop: Shop,
        member: ShopMembership,
        withSyncLock: suspend (suspend () -> Unit) -> Unit = { it() },
        onReceived: suspend (() -> Boolean) -> Boolean = { true },
        sessionCurrent: () -> Boolean,
    ) {
        fun authorized() = sessionCurrent() && auth.currentUser?.uid == member.uid
        publications().retryWhen { failure, _ ->
            if (!failure.isRetryable() || !authorized()) return@retryWhen false
            delay(2_000)
            true
        }.collectLatest { observed ->
            if (!authorized()) return@collectLatest
            try {
                val manifest = Manifest.read(observed)
                var prepared: RoomCatalogEdits? = null
                withSyncLock { prepared = prepare(shop, manifest, ::authorized) }
                val edits = prepared ?: return@collectLatest
                val session = ReviewSession(edits, shop, member, ::authorized)
                reviewSession = session
                try {
                    edits.run(shop, member, ::authorized) {
                        var received = false
                        withSyncLock {
                            if (authorized()) {
                                received = edits.synchronize(shop, member, ::authorized, upload = false) { reviews, lastSync ->
                                    _status.value = CatalogSyncStatus(
                                        member.uid, manifest.datasetId, reviews,
                                        lastSync ?: shop.lastSuccessfulCatalogSync(manifest.datasetId),
                                    )
                                }
                            }
                        }
                        received && onReceived(::authorized)
                    }
                } finally {
                    if (reviewSession === session) {
                        reviewSession = null
                        _status.value = CatalogSyncStatus()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (replaced: ShopReplaced) {
                throw replaced
            } catch (failure: Exception) {
                Timber.w("Could not apply confirmed catalog download (%s)", failure.javaClass.simpleName)
            }
        }
    }

    /** True means a later pass is needed to finish uploading eligible mutations. */
    suspend fun drain(
        shop: Shop,
        datasetId: String,
        member: ShopMembership,
        current: () -> Boolean,
        refreshMembership: (suspend () -> ShopMembership?)? = null,
    ): Boolean {
        fun authorized() = current() && auth.currentUser?.uid == member.uid
        if (!authorized() || !member.allows(ShopPermission.EditProducts)) return false
        val manifest = serverManifest() ?: return false
        if (manifest.datasetId != datasetId || !authorized()) return false
        val edits = prepare(shop, manifest, ::authorized) ?: return authorized()
        return !edits.synchronize(shop, member, ::authorized, upload = true, refreshMembership = refreshMembership)
    }

    private suspend fun serverManifest(): Manifest? {
        val document = active.get(Source.SERVER).awaitResult()
        if (!document.isServerConfirmed()) {
            throw FirebaseFirestoreException("Server catalog is unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        return document.takeIf { it.exists() }?.let(Manifest::read)
    }

    private suspend fun prepare(shop: Shop, manifest: Manifest, authorized: () -> Boolean): RoomCatalogEdits? {
        if (!authorized()) return null
        val prepared = preparedCatalog?.takeIf { it.manifest == manifest } ?: run {
            val payload = withContext(Dispatchers.IO) { download(manifest) }
            val catalog = withContext(Dispatchers.Default) {
                RoomCatalogWire.decode(payload, manifest.datasetId, manifest.sequence)
            }
            if (!authorized() || serverManifest() != manifest || !authorized()) return null
            PreparedCatalog(manifest, catalog, RoomCatalogEdits(remoteShop, manifest.generation, catalog))
                .also { preparedCatalog = it }
        }
        if (shop.appliedCatalogSequence(manifest.datasetId) != manifest.sequence) {
            val cutover = cutoverReceipt(manifest)
            if (!shop.applyConfirmedCatalog(prepared.seed, adoptPristineDataset, cutover = cutover, sessionCurrent = authorized)) {
                return null
            }
        }
        return prepared.edits
    }

    private suspend fun cutoverReceipt(manifest: Manifest): CatalogCutoverReceipt? {
        val receipt = remoteShop.collection("roomCatalog").document("cutover").get(Source.SERVER).awaitResult()
        if (!receipt.exists() || receipt.getString("generation") != manifest.generation ||
            receipt.getString("phase") !in setOf("activated", "retired")
        ) return null
        val datasetId = requireNotNull(receipt.getString("secondaryDatasetId")).also(::requireStableId)
        val revision = requireNotNull(receipt.getString("secondaryRevision")?.toLongOrNull())
        return CatalogCutoverReceipt(datasetId, revision)
    }

    private fun publications() = callbackFlow {
        val listener = active.addSnapshotListener(MetadataChanges.INCLUDE) { document, failure ->
            if (failure != null) close(failure)
            else if (document != null && document.exists() && document.isServerConfirmed()) trySend(document)
        }
        awaitClose { listener.remove() }
    }

    private suspend fun download(manifest: Manifest): ByteArray {
        val pages = remoteShop.collection("roomCatalogGenerations").document(manifest.generation).collection("pages")
        val bytes = ByteArrayOutputStream()
        repeat(manifest.pageCount) { index ->
            val page = pages.document(index.toString()).get(Source.SERVER).awaitResult()
            require(page.exists() && page.isServerConfirmed() && page.data?.keys == setOf("payload")) { "Incomplete catalog generation" }
            val payload = requireNotNull(page.getBlob("payload")).toBytes()
            require(payload.isNotEmpty() && payload.size <= MAX_PAGE_BYTES && bytes.size() + payload.size <= manifest.size)
            bytes.write(payload)
        }
        return bytes.toByteArray().also {
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { byte -> "%02x".format(byte) }
            require(it.size == manifest.size && fingerprint == manifest.sha256) { "Catalog fingerprint does not match" }
        }
    }

    private data class Manifest(val datasetId: String, val generation: String, val sequence: Long,
        val pageCount: Int, val size: Int, val sha256: String,
    ) {
        companion object {
            fun read(document: DocumentSnapshot): Manifest {
                val fields = requireNotNull(document.data)
                require(fields.keys == setOf("wireVersion", "datasetId", "generation", "sequence", "pageCount", "size", "sha256"))
                require(fields["wireVersion"] == RoomCatalogWire.VERSION)
                val dataset = fields["datasetId"] as String
                val generation = fields["generation"] as String
                requireStableId(dataset)
                requireStableId(generation)
                val sequence = fields["sequence"] as Long
                val pages = fields["pageCount"] as Long
                val size = fields["size"] as Long
                val digest = fields["sha256"] as String
                require(sequence > 0 && size in 1..MAX_BYTES && pages in 1..minOf(size, MAX_PAGES) &&
                    size <= pages * MAX_PAGE_BYTES && digest.matches(Regex("[0-9a-f]{64}")))
                return Manifest(dataset, generation, sequence, pages.toInt(), size.toInt(), digest)
            }
        }
    }

    companion object {
        private const val MAX_PAGE_BYTES = 512 * 1024
        private const val MAX_PAGES = 2_048L
        private const val MAX_BYTES = 64L * 1024 * 1024
    }
}

private fun DocumentSnapshot.isServerConfirmed() = !metadata.isFromCache && !metadata.hasPendingWrites()


private fun Throwable.isRetryable() = this is FirebaseFirestoreException && code in setOf(
    FirebaseFirestoreException.Code.ABORTED,
    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
    FirebaseFirestoreException.Code.INTERNAL,
    FirebaseFirestoreException.Code.UNAVAILABLE,
    FirebaseFirestoreException.Code.UNKNOWN,
)
