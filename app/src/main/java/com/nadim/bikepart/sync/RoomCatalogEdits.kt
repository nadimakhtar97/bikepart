package com.nadim.bikepart.sync

import android.util.Log
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.CatalogMutation
import com.nadim.bikepart.shop.CatalogRecordEdit
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.shop.decodeCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Each generation has a revisioned overlay. A transaction publishes all rows of one catalog edit. */
internal class RoomCatalogEdits(
    remoteShop: DocumentReference,
    generation: String,
    private val seed: ConfirmedCatalog,
) {
    private val head = remoteShop.collection("roomCatalogEdits").document(generation)
    private val records = head.collection("records")
    private val receipts = head.collection("receipts")
    private var confirmed = CatalogState(0, RoomCatalogWire.rows(seed))

    suspend fun run(shop: Shop, member: ShopMembership, sessionCurrent: () -> Boolean): Unit = coroutineScope {
        val changes = Channel<Unit>(Channel.CONFLATED)
        val listener = head.addSnapshotListener(MetadataChanges.INCLUDE) { observed, error ->
            if (error != null) changes.close(error)
            else if (observed != null && !observed.metadata.isFromCache && !observed.metadata.hasPendingWrites()) {
                changes.trySend(Unit)
            }
        }
        launch { shop.observeCatalogMutations().collect { changes.trySend(Unit) } }
        try {
            for (signal in changes) {
                while (sessionCurrent()) {
                    try {
                        if (synchronize(shop, member, sessionCurrent)) break
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (replaced: ShopReplaced) {
                        throw replaced
                    } catch (failure: FirebaseFirestoreException) {
                        if (failure.code != FirebaseFirestoreException.Code.UNAVAILABLE) {
                            Log.w("RoomCatalogEdits", "Catalog server rejected synchronization", failure)
                        }
                    } catch (failure: Exception) {
                        Log.w("RoomCatalogEdits", "Catalog changes could not be applied in Room", failure)
                    }
                    delay(RETRY_DELAY)
                }
            }
        } finally {
            listener.remove()
            changes.cancel()
        }
    }

    private suspend fun synchronize(shop: Shop, member: ShopMembership, sessionCurrent: () -> Boolean): Boolean {
        val revision = head.get(Source.SERVER).awaitResult().getLong("revision") ?: 0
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
                val eligible = mutation.actorUid == member.uid && mutation.conflict == null && sessionCurrent()
                if (!eligible || edits.any { it.key in heldKeys || it.dependencies().any(heldKeys::contains) }) {
                    heldKeys += keys
                    continue
                }
                val proposal = propose(mutation, edits, shop)
                val result = try {
                    commit(mutation, proposal, sessionCurrent)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: FirebaseFirestoreException) {
                    null
                }
                when {
                    result == null -> {
                        heldKeys += keys
                        retry = true
                    }
                    result.conflict != null -> {
                        conflicts[mutation.operationId] = result.conflict
                        heldKeys += keys
                    }
                    result.revision > confirmed.revision && !result.created -> {
                        heldKeys += keys
                        retry = true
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
                completed, conflicts, sessionCurrent)
        }
        return !retry
    }

    private fun propose(mutation: CatalogMutation, edits: List<CatalogRecordEdit>, shop: Shop): Proposal {
        val rows = mutableMapOf<String, Map<String, Any?>>()
        for (edit in edits) {
            val current = confirmed.rows[edit.key]
            if (edit.before == null && edit.key.startsWith("products-")) {
                val proposed = decodeCatalog(edit.after["details"] as String)
                val duplicate = confirmed.rows.any { (key, row) ->
                    key != edit.key && key.startsWith("products-") && row["archived"] == false &&
                        decodeCatalog(row["details"] as String).let { existing ->
                            existing.categoryId == proposed.categoryId &&
                                LookupNames.key(existing.title) == LookupNames.key(proposed.title)
                        }
                }
                if (duplicate) return Proposal(conflict = "possible duplicate product")
            }
            val row = edit.merge(current, mutation.operationId)
                ?: return Proposal(conflict = "concurrent change to ${edit.key}")
            rows[edit.key] = row
        }
        return try {
            shop.validateSyncCatalog(RoomCatalogWire.assemble(seed, confirmed.rows + rows))
            Proposal(rows)
        } catch (_: IllegalArgumentException) {
            Proposal(conflict = "catalog relationships changed")
        } catch (_: NoSuchElementException) {
            Proposal(conflict = "catalog dependency is missing")
        }
    }

    private suspend fun commit(
        mutation: CatalogMutation,
        proposal: Proposal,
        sessionCurrent: () -> Boolean,
    ): Receipt? {
        val reference = receipts.document(mutation.operationId)
        val fingerprint = LocalBackup.hash(mutation.changes.toByteArray(Charsets.UTF_8))
        return head.firestore.runTransaction { transaction ->
            if (!sessionCurrent()) return@runTransaction null
            val existing = transaction.get(reference)
            if (existing.exists()) {
                require(existing.getString("actorUid") == mutation.actorUid && existing.getString("fingerprint") == fingerprint)
                return@runTransaction Receipt(requireNotNull(existing.getLong("revision")), existing.getString("conflict"), false)
            }
            val revision = transaction.get(head).getLong("revision") ?: 0
            if (revision != confirmed.revision) return@runTransaction null
            val next = if (proposal.conflict == null) Math.addExact(revision, 1) else revision
            val receipt = mutableMapOf<String, Any?>(
                "actorUid" to mutation.actorUid, "datasetId" to seed.datasetId,
                "revision" to next, "fingerprint" to fingerprint,
            )
            if (proposal.conflict == null) {
                receipt["recordKeys"] = proposal.rows.keys.toList()
                transaction.set(head, mapOf("revision" to next, "operationId" to mutation.operationId))
                for ((key, row) in proposal.rows) {
                    transaction.set(records.document(key), mapOf("revision" to next, "row" to row))
                }
            } else {
                receipt["conflict"] = proposal.conflict
                receipt["changes"] = mutation.changes
                receipt["current"] = JSONObject(mutation.edits().mapNotNull { edit ->
                    confirmed.rows[edit.key]?.let { edit.key to it }
                }.toMap()).toString()
            }
            transaction.set(reference, receipt)
            Receipt(next, proposal.conflict, true)
        }.awaitResult()
    }

    private data class CatalogState(val revision: Long, val rows: Map<String, Map<String, Any?>>)
    private data class Proposal(val rows: Map<String, Map<String, Any?>> = emptyMap(), val conflict: String? = null)
    private data class Receipt(val revision: Long, val conflict: String?, val created: Boolean)

    private companion object {
        const val RETRY_DELAY = 2_000L
    }
}

private fun CatalogRecordEdit.merge(current: Map<String, Any?>?, operationId: String): Map<String, Any?>? {
    if (before == null) {
        if (current != null) return null
        return if (key.startsWith("products-")) after + mapOf("priceVersion" to 1L, "priceOperationId" to operationId)
        else after
    }
    if (current == null) return null
    val merged = current.toMutableMap()
    for ((key, value) in fields()) {
        if (key == "details") {
            val base = JSONObject(before[key] as String).toCatalogMap()
            val proposed = JSONObject(value as String).toCatalogMap()
            val confirmed = JSONObject(current[key] as String).toCatalogMap()
            val details = confirmed.toMutableMap()
            for ((field, next) in proposed) {
                if (next == base[field]) continue
                if (confirmed[field] != base[field] && confirmed[field] != next) return null
                details[field] = next
            }
            merged[key] = JSONObject(details).toString()
        } else {
            if (current[key] != before[key] && current[key] != value) return null
            merged[key] = value
        }
    }
    if (merged["price"] != current["price"]) {
        merged["priceVersion"] = Math.addExact(current["priceVersion"] as Long, 1)
        merged["priceOperationId"] = operationId
    }
    return merged
}
