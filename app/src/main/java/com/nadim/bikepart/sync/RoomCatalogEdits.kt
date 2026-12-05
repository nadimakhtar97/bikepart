package com.nadim.bikepart.sync

import com.google.android.gms.tasks.Task
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import com.nadim.bikepart.shop.CatalogMutation
import com.nadim.bikepart.shop.CatalogRecordEdit
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID
import timber.log.Timber

/** Each generation has a revisioned overlay. A transaction publishes all rows of one catalog edit. */
internal class RoomCatalogEdits(
    remoteShop: DocumentReference,
    private val generation: String,
    private val seed: ConfirmedCatalog,
) {
    private val active = remoteShop.collection("roomCatalog").document("active")
    private val head = remoteShop.collection("roomCatalogEdits").document(generation)
    private val records = head.collection("records")
    private val receipts = head.collection("receipts")
    private var confirmed = CatalogState(0, RoomCatalogWire.rows(seed))

    suspend fun run(
        shop: Shop,
        member: ShopMembership,
        sessionCurrent: () -> Boolean,
        synchronize: suspend (RoomCatalogEdits) -> Boolean,
    ): Unit = coroutineScope {
        val changes = Channel<Unit>(Channel.CONFLATED)
        val listener = head.addSnapshotListener(MetadataChanges.INCLUDE) { observed, error ->
            if (error != null) changes.close(error)
            else if (observed != null && !observed.metadata.isFromCache && !observed.metadata.hasPendingWrites()) {
                changes.trySend(Unit)
            }
        }
        val reviews = if (member.role == ShopRole.Admin) {
            receipts.orderBy("conflict").addSnapshotListener { _, error ->
                if (error != null) changes.close(error)
                else changes.trySend(Unit)
            }
        } else null
        launch { shop.observeCatalogMutations().distinctUntilChanged().collect { changes.trySend(Unit) } }
        try {
            for (signal in changes) {
                while (sessionCurrent()) {
                    try {
                        if (synchronize(this@RoomCatalogEdits)) break
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (replaced: ShopReplaced) {
                        throw replaced
                    } catch (failure: FirebaseFirestoreException) {
                        if (failure.code != FirebaseFirestoreException.Code.UNAVAILABLE) {
                            Timber.w("Catalog server rejected synchronization (%s)", failure.code)
                        }
                    } catch (failure: Exception) {
                        Timber.w("Catalog changes could not be applied in Room (%s)", failure.javaClass.simpleName)
                    }
                    delay(RETRY_DELAY)
                }
            }
        } finally {
            reviews?.remove()
            listener.remove()
            changes.cancel()
        }
    }

    suspend fun synchronize(
        shop: Shop,
        member: ShopMembership,
        sessionCurrent: () -> Boolean,
        upload: Boolean,
        refreshMembership: (suspend () -> ShopMembership?)? = null,
        onSync: ((List<CatalogConflictReview>?, Long?) -> Unit)? = null,
    ): Boolean {
        val observed = head.get(Source.SERVER).awaitResult()
        if (observed.metadata.isFromCache || observed.metadata.hasPendingWrites()) return false
        val revision = observed.getLong("revision") ?: 0
        if (revision > confirmed.revision) {
            val updates = records.whereGreaterThan("revision", confirmed.revision).get(Source.SERVER).awaitResult()
            val latest = head.get(Source.SERVER).awaitResult().getLong("revision") ?: 0
            if (latest != revision || updates.metadata.isFromCache || updates.metadata.hasPendingWrites()) return false
            val rows = updates.documents.associate { document ->
                @Suppress("UNCHECKED_CAST")
                val row = document.get("row") as Map<String, Any?>
                document.id to row
            }
            val updated = CatalogState(revision, confirmed.rows + rows)
            shop.validateSyncCatalog(RoomCatalogWire.assemble(seed, updated.rows))
            confirmed = updated
        }

        if (!sessionCurrent()) return true
        val completed = mutableListOf<String>()
        val conflicts = mutableMapOf<String, String>()
        val heldKeys = mutableSetOf<String>()
        var retry = false
        if (member.allows(ShopPermission.EditProducts)) {
            for (mutation in shop.catalogMutations()) {
                val edits = mutation.edits()
                val keys = edits.map(CatalogRecordEdit::key).toSet()
                val canReadReceipt = mutation.actorUid == member.uid || member.role == ShopRole.Admin
                if (canReadReceipt && mutation.hasRemoteCatalogConflict() && sessionCurrent()) {
                    val resolved = receipts.document(mutation.operationId).get(Source.SERVER).awaitResult().receipt()
                    if (resolved?.decision != null && resolved.revision <= confirmed.revision) {
                        if (resolved.keptDuplicateLocally()) {
                            conflicts[mutation.operationId] = LOCAL_ONLY_DUPLICATE
                            heldKeys += keys
                        } else completed += mutation.operationId
                        continue
                    }
                }
                val eligible = upload && mutation.actorUid == member.uid && mutation.conflict == null && sessionCurrent()
                if (!eligible || edits.any { it.key in heldKeys || it.dependencies().any(heldKeys::contains) }) {
                    heldKeys += keys
                    continue
                }
                val proposal = propose(edits, mutation.operationId, shop)
                val result = try {
                    commit(mutation, proposal, sessionCurrent)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: FirebaseFirestoreException) {
                    heldKeys += keys
                    when {
                        error.isRetryableOutboxError() -> retry = true
                        error.code == Code.UNAUTHENTICATED -> return !retry
                        error.code == Code.PERMISSION_DENIED -> {
                            val verified = refreshMembership?.invoke()
                            if (!sessionCurrent()) return true
                            if (refreshMembership != null && verified?.allows(ShopPermission.EditProducts) != true) {
                                conflicts[mutation.operationId] = CATALOG_PERMISSION_REVOKED
                            } else {
                                val latest = active.get(Source.SERVER).awaitResult()
                                if (latest.metadata.isFromCache || latest.metadata.hasPendingWrites() ||
                                    latest.getString("generation") != generation
                                ) retry = true
                                else conflicts[mutation.operationId] = CATALOG_PERMISSION_DENIED
                            }
                        }
                        else -> throw error
                    }
                    continue
                }
                when {
                    result == null -> {
                        heldKeys += keys
                        retry = true
                    }
                    result.revision > confirmed.revision && !result.created -> {
                        heldKeys += keys
                        retry = true
                    }
                    result.keptDuplicateLocally() -> {
                        conflicts[mutation.operationId] = LOCAL_ONLY_DUPLICATE
                        heldKeys += keys
                    }
                    result.conflict != null && result.decision == null -> {
                        conflicts[mutation.operationId] = result.conflict
                        heldKeys += keys
                    }
                    else -> {
                        if (result.created) confirmed = CatalogState(result.revision, confirmed.rows + proposal.rows)
                        completed += mutation.operationId
                    }
                }
            }
        }

        if (sessionCurrent()) {
            shop.applyConfirmedCatalog(RoomCatalogWire.assemble(seed, confirmed.rows), false, confirmed.revision,
                completed, conflicts, sessionCurrent = sessionCurrent)
            val reviews = if (onSync != null && member.role == ShopRole.Admin) openReviews() else null
            if (sessionCurrent()) {
                val lastSync = if (retry) null else shop.recordSuccessfulCatalogSync(seed.datasetId)
                onSync?.invoke(reviews, lastSync)
            }
        }
        return !retry
    }

    private suspend fun openReviews(): List<CatalogConflictReview> {
        val state = confirmed
        val open = receipts.orderBy("conflict").get(Source.SERVER).awaitResult()
        return open.documents.mapNotNull { document ->
            if (document.contains("resolution")) return@mapNotNull null
            val mutation = requireNotNull(document.conflict())
            if (mutation.revision > state.revision) return@mapNotNull null
            val edits = mutation.edits()
            val reviewRows = edits.mapNotNull { edit -> state.rows[edit.key]?.let { edit.key to it } }.toMap()
            val duplicates = if (mutation.conflict == POSSIBLE_DUPLICATE) {
                val createdProducts = edits.filter { it.before == null && it.key.startsWith("products-") }
                val createdKeys = createdProducts.map(CatalogRecordEdit::key).toSet()
                val originals = JSONObject(requireNotNull(document.getString("current"))).toCatalogMap()
                val latest = createdProducts.flatMap { matchingProducts(it.key, it.after, state.rows) }
                (originals.keys.filter { it.startsWith("products-") && it !in createdKeys }
                    .mapNotNull { state.rows[it] } + latest.map { it.second }).distinct()
            } else emptyList()
            CatalogConflictReview(mutation, state.revision, reviewRows, duplicates)
        }
    }

    private fun propose(
        edits: List<CatalogRecordEdit>,
        operationId: String,
        shop: Shop,
        state: CatalogState = confirmed,
        reviewed: Boolean = false,
    ): Proposal {
        val rows = mutableMapOf<String, Map<String, Any?>>()
        for (edit in edits) {
            val current = state.rows[edit.key]
            if (!reviewed && edit.before == null && edit.key.startsWith("products-")) {
                val matches = matchingProducts(edit.key, edit.after, state.rows)
                if (matches.isNotEmpty()) {
                    return Proposal(conflict = POSSIBLE_DUPLICATE, candidates = matches.associate { (key, row) ->
                        key to mapOf("sku" to row["sku"])
                    })
                }
            }
            val row = edit.merge(current, operationId, reviewed)
                ?: return Proposal(conflict = "concurrent change to ${edit.key}")
            rows[edit.key] = row
        }
        return try {
            shop.validateSyncCatalog(RoomCatalogWire.assemble(seed, state.rows + rows))
            Proposal(rows)
        } catch (_: IllegalArgumentException) {
            Proposal(conflict = "catalog relationships changed")
        } catch (_: NoSuchElementException) {
            Proposal(conflict = "catalog dependency is missing")
        }
    }

    suspend fun resolve(
        shop: Shop,
        member: ShopMembership,
        review: CatalogConflictReview,
        decision: CatalogDecision,
        sessionCurrent: () -> Boolean,
    ): Boolean {
        if (member.role != ShopRole.Admin || !sessionCurrent()) return false
        val state = confirmed
        if (state.revision != review.revision) return false
        val operationId = UUID.randomUUID().toString()
        val proposal = if (decision == CatalogDecision.Confirmed) Proposal()
            else propose(review.mutation.edits(), operationId, shop, state, reviewed = true)
        if (proposal.conflict != null) return false
        val reviewRef = receipts.document(review.operationId)
        return head.firestore.runShopTransaction { transaction ->
            if (!sessionCurrent()) return@runShopTransaction false
            val existing = transaction.get(reviewRef)
            if (existing.contains("resolution") || existing.conflict() != review.mutation) return@runShopTransaction false
            val revision = transaction.get(head).getLong("revision") ?: 0
            if (revision != state.revision) return@runShopTransaction false
            val next = Math.addExact(revision, 1)
            transaction.publish(operationId, next, proposal.rows)
            transaction.set(receipts.document(operationId), mapOf(
                "actorUid" to member.uid, "datasetId" to seed.datasetId, "revision" to next,
                "fingerprint" to requireNotNull(existing.getString("fingerprint")),
                "recordKeys" to proposal.rows.keys.toList(), "resolves" to review.operationId,
            ))
            transaction.update(reviewRef, "resolution", mapOf(
                "actorUid" to member.uid, "operationId" to operationId, "revision" to next,
                "decision" to decision.wireName,
            ))
            true
        }.awaitCatalogWrite()
    }

    private fun DocumentSnapshot.conflict(): CatalogMutation? {
        val reason = getString("conflict") ?: return null
        return CatalogMutation(id, requireNotNull(getLong("revision")), requireNotNull(getString("actorUid")),
            requireNotNull(getString("changes")), reason)
    }

    private fun DocumentSnapshot.receipt(): Receipt? {
        if (!exists()) return null
        val resolution = getString("resolution.decision")
        return Receipt(
            getLong("resolution.revision") ?: requireNotNull(getLong("revision")),
            getString("conflict"), false, resolution,
        )
    }

    private fun Transaction.publish(operationId: String, revision: Long, rows: Map<String, Map<String, Any?>>) {
        set(head, mapOf("revision" to revision, "operationId" to operationId))
        for ((key, row) in rows) set(records.document(key), mapOf("revision" to revision, "row" to row))
    }

    private suspend fun commit(
        mutation: CatalogMutation,
        proposal: Proposal,
        sessionCurrent: () -> Boolean,
    ): Receipt? {
        val reference = receipts.document(mutation.operationId)
        val fingerprint = LocalBackup.hash(mutation.changes.toByteArray(Charsets.UTF_8))
        return head.firestore.runShopTransaction { transaction ->
            if (!sessionCurrent()) return@runShopTransaction null
            val existing = transaction.get(reference)
            if (existing.exists()) {
                require(existing.getString("actorUid") == mutation.actorUid &&
                    existing.getString("datasetId") == seed.datasetId &&
                    existing.getString("fingerprint") == fingerprint
                )
                return@runShopTransaction existing.receipt()
            }
            if (transaction.get(active).getString("generation") != generation) return@runShopTransaction null
            val revision = transaction.get(head).getLong("revision") ?: 0
            if (revision != confirmed.revision) return@runShopTransaction null
            val next = if (proposal.conflict == null) Math.addExact(revision, 1) else revision
            val receipt = mutableMapOf<String, Any?>(
                "actorUid" to mutation.actorUid, "datasetId" to seed.datasetId,
                "revision" to next, "fingerprint" to fingerprint,
            )
            if (proposal.conflict == null) {
                receipt["recordKeys"] = proposal.rows.keys.toList()
                transaction.publish(mutation.operationId, next, proposal.rows)
            } else {
                receipt["conflict"] = proposal.conflict
                receipt["changes"] = mutation.changes
                receipt["current"] = JSONObject(mutation.edits().mapNotNull { edit ->
                    confirmed.rows[edit.key]?.let { edit.key to it }
                }.toMap() + proposal.candidates).toString()
            }
            transaction.set(reference, receipt)
            Receipt(next, proposal.conflict, true)
        }.awaitCatalogWrite()
    }

    private data class CatalogState(val revision: Long, val rows: Map<String, Map<String, Any?>>)
    private data class Proposal(
        val rows: Map<String, Map<String, Any?>> = emptyMap(),
        val conflict: String? = null,
        val candidates: Map<String, Map<String, Any?>> = emptyMap(),
    )
    private data class Receipt(
        val revision: Long,
        val conflict: String?,
        val created: Boolean,
        val decision: String? = null,
    ) {
        fun keptDuplicateLocally() = conflict == POSSIBLE_DUPLICATE && decision == CatalogDecision.Confirmed.wireName
    }

    private companion object {
        const val RETRY_DELAY = 2_000L
    }
}

private suspend fun <T> Task<T>.awaitCatalogWrite(): T = try {
    awaitResult()
} catch (cancelled: CancellationException) {
    withContext(NonCancellable) { runCatching { awaitResult() } }
    throw cancelled
}

internal fun CatalogRecordEdit.merge(
    current: Map<String, Any?>?,
    operationId: String,
    reviewed: Boolean,
): Map<String, Any?>? {
    val incomingLww = (after["_lww"] as? Map<*, *>)?.mapNotNull { (k, v) ->
        val field = k as? String ?: return@mapNotNull null
        val stamp = com.nadim.bikepart.shop.LwwStamp.fromMap(v as? Map<*, *>) ?: return@mapNotNull null
        field to stamp
    }?.toMap().orEmpty()
    val currentLww = (current?.get("_lww") as? Map<*, *>)?.mapNotNull { (k, v) ->
        val field = k as? String ?: return@mapNotNull null
        val stamp = com.nadim.bikepart.shop.LwwStamp.fromMap(v as? Map<*, *>) ?: return@mapNotNull null
        field to stamp
    }?.toMap().orEmpty()

    if (before == null) {
        if (current != null) return null
        val base = if (key.startsWith("products-")) {
            (after - "_lww") + mapOf("priceVersion" to 1L, "priceOperationId" to operationId)
        } else {
            after - "_lww"
        }
        return if (incomingLww.isNotEmpty()) base + ("_lww" to incomingLww.mapValues { it.value.toMap() }) else base
    }
    if (current == null) return null
    val merged = current.toMutableMap()
    val mergedLww = currentLww.mapValues { it.value.toMap() }.toMutableMap()

    for ((fieldKey, value) in fields()) {
        if (fieldKey == "details") {
            val base = JSONObject(before[fieldKey] as String).toCatalogMap()
            val proposed = JSONObject(value as String).toCatalogMap()
            val confirmed = JSONObject(current[fieldKey] as String).toCatalogMap()
            val details = confirmed.toMutableMap()
            val changedDetailsKeys = (proposed.keys + base.keys).distinct()
            for (field in changedDetailsKeys) {
                val next = proposed[field]
                if (next == base[field]) continue
                if (confirmed[field] == next) {
                    incomingLww[field]?.let { stamp ->
                        if (stamp >= currentLww[field]) mergedLww[field] = stamp.toMap()
                    }
                    continue
                }
                if (!reviewed && confirmed[field] != base[field]) {
                    val incomingStamp = incomingLww[field]
                    val confirmedStamp = currentLww[field]
                    if (com.nadim.bikepart.shop.LwwCatalogFields.isProductDetailLwwField(field) && incomingStamp != null) {
                        if (confirmedStamp == null || incomingStamp > confirmedStamp) {
                            if (next == null) details.remove(field) else details[field] = next
                            mergedLww[field] = incomingStamp.toMap()
                        }
                        // else confirmedStamp wins deterministically: retain confirmed value without conflict
                        continue
                    }
                    return null
                }
                if (next == null) details.remove(field) else details[field] = next
                incomingLww[field]?.let { stamp ->
                    if (stamp >= currentLww[field]) mergedLww[field] = stamp.toMap()
                }
            }
            merged[fieldKey] = JSONObject(details).toString()
        } else {
            if (current[fieldKey] == value) {
                incomingLww[fieldKey]?.let { stamp ->
                    if (stamp >= currentLww[fieldKey]) mergedLww[fieldKey] = stamp.toMap()
                }
                continue
            }
            if (!reviewed && current[fieldKey] != before[fieldKey]) {
                val incomingStamp = incomingLww[fieldKey]
                val confirmedStamp = currentLww[fieldKey]
                val isLwwTopLevel = (key.startsWith("products-") && com.nadim.bikepart.shop.LwwCatalogFields.isProductTopLevelLwwField(fieldKey)) ||
                    (key.startsWith("suppliers-") && com.nadim.bikepart.shop.LwwCatalogFields.isSupplierLwwField(fieldKey))
                if (isLwwTopLevel && incomingStamp != null) {
                    if (confirmedStamp == null || incomingStamp > confirmedStamp) {
                        merged[fieldKey] = value
                        mergedLww[fieldKey] = incomingStamp.toMap()
                    }
                    // else confirmedStamp wins deterministically without conflict
                    continue
                }
                return null
            }
            merged[fieldKey] = value
            incomingLww[fieldKey]?.let { stamp ->
                if (stamp >= currentLww[fieldKey]) mergedLww[fieldKey] = stamp.toMap()
            }
        }
    }
    if (merged["price"] != current["price"]) {
        merged["priceVersion"] = Math.addExact(current["priceVersion"] as Long, 1)
        merged["priceOperationId"] = operationId
    }
    if (mergedLww.isNotEmpty()) merged["_lww"] = mergedLww
    return merged
}

private operator fun com.nadim.bikepart.shop.LwwStamp.compareTo(other: com.nadim.bikepart.shop.LwwStamp?): Int =
    if (other == null) 1 else this.compareTo(other)
