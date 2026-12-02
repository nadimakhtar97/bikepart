package com.nadim.bikepart.sync

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.CatalogCutoverReceipt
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

/**
 * Applies the trusted seed for a shop before uploading or receiving live edits.
 * Shops without an active generation continue to use their existing local catalog.
 */
internal class RoomCatalogSync(
    private val remoteShop: DocumentReference = SharedShop.shop(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val adoptPristineDataset: Boolean = false,
) {
    private val active = remoteShop.collection("roomCatalog").document("active")

    private data class ReviewSession(
        val edits: RoomCatalogEdits,
        val shop: Shop,
        val member: ShopMembership,
        val isCurrent: () -> Boolean,
    )

    private var reviewSession: ReviewSession? = null
    private val _status = MutableStateFlow(CatalogSyncStatus())
    val status = _status.asStateFlow()

    suspend fun resolve(review: CatalogConflictReview, decision: CatalogDecision): Boolean {
        val running = reviewSession ?: return false
        val resolved = running.edits.resolve(running.shop, running.member, review, decision, running.isCurrent)
        if (resolved && reviewSession === running && running.isCurrent()) {
            val status = _status.value
            _status.value = status.copy(reviews = status.reviews?.filter { it.operationId != review.operationId })
        }
        return resolved
    }

    suspend fun run(shop: Shop, member: ShopMembership, sessionCurrent: () -> Boolean) {
        fun authorized() = sessionCurrent() && auth.currentUser?.uid == member.uid
        publications().retryWhen { failure, _ ->
            if (!failure.isRetryable() || !authorized()) return@retryWhen false
            delay(2_000)
            true
        }.collectLatest { observed ->
            if (!authorized()) return@collectLatest
            try {
                val manifest = Manifest.read(observed)
                val payload = withContext(Dispatchers.IO) { download(manifest) }
                val catalog = withContext(Dispatchers.Default) {
                    RoomCatalogWire.decode(payload, manifest.datasetId, manifest.sequence)
                }
                val latest = active.get(Source.SERVER).awaitResult()
                if (latest.isServerConfirmed() && Manifest.read(latest) == manifest && authorized()) {
                    val cutover = cutoverReceipt(manifest)
                    if (shop.applyConfirmedCatalog(catalog, adoptPristineDataset, cutover = cutover, sessionCurrent = ::authorized) ||
                        shop.appliedCatalogSequence(catalog.datasetId) == manifest.sequence
                    ) {
                        val edits = RoomCatalogEdits(remoteShop, manifest.generation, catalog)
                        val session = ReviewSession(edits, shop, member, ::authorized)
                        reviewSession = session
                        try {
                            edits.run(shop, member, ::authorized) { reviews, lastSync ->
                                _status.value = CatalogSyncStatus(
                                    member.uid, catalog.datasetId, reviews,
                                    lastSync ?: shop.lastSuccessfulCatalogSync(catalog.datasetId),
                                )
                            }
                        } finally {
                            if (reviewSession === session) {
                                reviewSession = null
                                _status.value = CatalogSyncStatus()
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (replaced: ShopReplaced) {
                throw replaced
            } catch (failure: Exception) {
                Log.w("RoomCatalogSync", "The confirmed catalog download could not be applied", failure)
            }
        }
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
