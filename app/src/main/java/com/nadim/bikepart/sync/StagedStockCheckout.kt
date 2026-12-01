package com.nadim.bikepart.sync

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.StockSyncOutboxRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONObject
import java.util.UUID

internal data class StockResult(val balance: Long, val revision: Long,
    val allocationDesignationId: String?, val allocatedQuantity: Long?)

internal sealed interface SaleUploadResult {
    data class Confirmed(val saleLines: Map<String, Map<String, Any>>, val payload: String) : SaleUploadResult
    data class Conflict(val reason: String) : SaleUploadResult
}

internal class CheckoutStockHeld : IllegalStateException("Stock is held by a pending checkout")

internal enum class StagedCheckoutBoundary { HoldStaged, ReceiptCommitted }

/** Each product has one verified hold. The receipt and commit marker publish the whole sale together. */
internal class StagedStockCheckout(
    shop: DocumentReference,
    private val boundary: suspend (StagedCheckoutBoundary) -> Unit = {},
) {
    private val firestore = shop.firestore
    private val balances = shop.collection("stockBalances")
    private val attempts = shop.collection("stockCheckoutAttempts")
    private val sales = shop.collection("sales")

    fun observePendingAttempts() = callbackFlow<Map<String, String>> {
        val registration = attempts.whereEqualTo("state", "pending").addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null) close(error)
            else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                trySend(snapshot.documents.associate { it.id to requireNotNull(it.getString("attemptId")) })
            }
        }
        awaitClose { registration.remove() }
    }.distinctUntilChanged()

    suspend fun upload(row: StockSyncOutboxRow, online: Boolean): SaleUploadResult {
        val payload = JSONObject(row.payload)
        val designation = payload.optString("designationId")
        val lines = payload.getJSONArray("lines")
        val requested = buildMap {
            for (index in 0 until lines.length()) {
                val line = lines.getJSONObject(index)
                val quantity = line.getLong("quantity")
                require(quantity > 0 && put(line.getString("productId"), quantity) == null)
            }
        }
        require(requested.isNotEmpty())
        val saleId = row.operationId
        val attemptRef = attempts.document(saleId)
        val saleRef = sales.document(saleId)
        val fingerprint = LocalBackup.hash(row.payload.toByteArray(Charsets.UTF_8))

        while (true) {
            val start = firestore.runTransaction { transaction ->
                val sale = transaction.get(saleRef)
                if (sale.exists()) return@runTransaction Start.Committed(sale)
                val current = transaction.get(attemptRef)
                if (current.exists()) {
                    require(current.getString("actorUid") == row.actorUid &&
                        current.getString("datasetId") == row.datasetId)
                    if (current.getString("state") == "pending") {
                        val id = requireNotNull(current.getString("attemptId"))
                        if (current.getString("fingerprint") == fingerprint && !expired(current)) {
                            return@runTransaction Start.Pending(id)
                        }
                        transaction.update(attemptRef, "state", "canceled")
                        return@runTransaction Start.Restart
                    }
                    check(current.getString("state") == "canceled")
                }
                val attemptId = UUID.randomUUID().toString()
                transaction.set(attemptRef, mapOf(
                    "actorUid" to row.actorUid, "datasetId" to row.datasetId, "saleId" to saleId,
                    "attemptId" to attemptId, "fingerprint" to fingerprint, "designationId" to designation,
                    "requested" to requested, "lines" to emptyMap<String, Any>(), "lastProductId" to "",
                    "state" to "pending", "startedAt" to FieldValue.serverTimestamp(),
                ))
                Start.Pending(attemptId)
            }.awaitResult()
            when (start) {
                is Start.Committed -> return readConfirmed(start.document, row, online)
                Start.Restart -> continue
                is Start.Pending -> {
                    return finish(row, start.id, requested, designation, attemptRef, saleRef, online)
                }
            }
        }
    }

    private suspend fun finish(row: StockSyncOutboxRow, attemptId: String, requested: Map<String, Long>,
        designation: String, attemptRef: DocumentReference, saleRef: DocumentReference, online: Boolean): SaleUploadResult {
        try {
            for ((productId, quantity) in requested.toSortedMap()) {
                stage(row.datasetId, attemptId, productId, quantity, designation, attemptRef)
                boundary(StagedCheckoutBoundary.HoldStaged)
            }
        } catch (error: CheckoutStockHeld) {
            cancel(attemptRef, attemptId, requested.keys)
            if (!online) throw error
            return SaleUploadResult.Conflict("stock-held")
        } catch (error: CheckoutRejected) {
            cancel(attemptRef, attemptId, requested.keys)
            return SaleUploadResult.Conflict(error.reason)
        }

        val latest = firestore.runTransaction { transaction ->
            val committed = transaction.get(saleRef)
            if (committed.exists()) return@runTransaction committed
            val attempt = transaction.get(attemptRef)
            check(attempt.getString("attemptId") == attemptId && attempt.getString("state") == "pending")
            val lines = requireNotNull(attempt.get("lines"))
            transaction.update(attemptRef, "state", "committed")
            transaction.set(saleRef, mapOf(
                "actorUid" to row.actorUid, "datasetId" to row.datasetId, "operationId" to row.operationId,
                "payloadJson" to row.payload, "stockLines" to lines, "outcome" to "confirmed",
                "saleId" to row.operationId, "primaryProductId" to requested.keys.first(),
            ))
            null
        }.awaitResult() ?: saleRef.get(Source.SERVER).awaitResult()
        val confirmed = readConfirmed(latest, row, online)
        if (confirmed is SaleUploadResult.Confirmed) boundary(StagedCheckoutBoundary.ReceiptCommitted)
        cleanUp(requested.keys)
        return confirmed
    }

    private suspend fun stage(datasetId: String, attemptId: String, productId: String, quantity: Long,
        designation: String, attemptRef: DocumentReference) {
        val balanceRef = balances.document(productId)
        while (true) {
            val staged = firestore.runTransaction { transaction ->
                val attempt = transaction.get(attemptRef)
                val head = transaction.get(balanceRef)
                if (attempt.getString("state") == "committed" && attempt.getString("attemptId") == attemptId) {
                    return@runTransaction true
                }
                check(attempt.getString("attemptId") == attemptId && attempt.getString("state") == "pending")
                if (attempt.get(FieldPath.of("lines", productId)) != null) return@runTransaction true
                if (!head.exists()) throw CheckoutRejected("missing-stock-head")
                if (head.get("checkoutHold") != null) return@runTransaction false
                if (head.getString("datasetId") != datasetId) throw CheckoutRejected("different-dataset")
                val onHand = requireNotNull(head.getLong("onHand"))
                val allocated = requireNotNull(head.getLong("allocatedQuantity"))
                val previousDesignation = requireNotNull(head.getString("allocationDesignationId"))
                val reservedAfter = if (designation.isEmpty()) {
                    if (onHand - allocated < quantity) throw CheckoutRejected("insufficient-unallocated-stock")
                    allocated
                } else {
                    if (designation != previousDesignation) throw CheckoutRejected("allocation-designation-changed")
                    if (allocated < quantity) throw CheckoutRejected("allocation-exhausted")
                    allocated - quantity
                }
                val line = mapOf(
                    "quantity" to quantity, "beforeBalance" to onHand, "resultBalance" to onHand - quantity,
                    "resultRevision" to Math.addExact(requireNotNull(head.getLong("revision")), 1),
                    "allocatedBefore" to allocated, "allocatedAfter" to reservedAfter,
                    "allocationDesignationAfter" to previousDesignation.takeIf { reservedAfter > 0 }.orEmpty(),
                )
                transaction.update(attemptRef, FieldPath.of("lines", productId), line,
                    FieldPath.of("lastProductId"), productId)
                transaction.update(balanceRef, "checkoutHold",
                    mapOf("saleId" to attemptRef.id, "attemptId" to attemptId, "line" to line))
                true
            }.awaitResult()
            if (staged) return
            if (!settleHead(productId)) throw CheckoutStockHeld()
        }
    }

    private suspend fun cancel(reference: DocumentReference, attemptId: String, productIds: Set<String>) {
        firestore.runTransaction { transaction ->
            val attempt = transaction.get(reference)
            if (attempt.getString("state") == "pending" && attempt.getString("attemptId") == attemptId) {
                transaction.update(reference, "state", "canceled")
            }
        }.awaitResult()
        cleanUp(productIds)
    }

    private suspend fun cleanUp(productIds: Set<String>) {
        for (productId in productIds) {
            try {
                settleHead(productId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: com.google.firebase.firestore.FirebaseFirestoreException) {
                // Readers use the commit marker and the next writer can materialize the hold.
            }
        }
    }

    /** Returns false while the product is held by a pending checkout. */
    suspend fun settleHead(productId: String): Boolean {
        val reference = balances.document(productId)
        val result = firestore.runTransaction { transaction ->
            val head = transaction.get(reference)
            val hold = head.checkoutHold() ?: return@runTransaction Settlement.Done
            val attemptRef = attempts.document(hold.saleId)
            val attempt = transaction.get(attemptRef)
            if (hold.belongsTo(attempt, productId)) {
                when (attempt.getString("state")) {
                    "pending" -> {
                        if (!expired(attempt)) return@runTransaction Settlement.Held
                        transaction.update(attemptRef, "state", "canceled")
                        return@runTransaction Settlement.Canceled
                    }
                    "committed" -> {
                        val stock = hold.line.stockResult()
                        transaction.update(reference, mapOf(
                            "onHand" to stock.balance, "revision" to stock.revision, "operationId" to hold.saleId,
                            "allocatedQuantity" to requireNotNull(stock.allocatedQuantity),
                            "allocationDesignationId" to requireNotNull(stock.allocationDesignationId),
                            "checkoutHold" to FieldValue.delete(),
                        ))
                        return@runTransaction Settlement.Done
                    }
                }
            }
            transaction.update(reference, "checkoutHold", FieldValue.delete())
            Settlement.Done
        }.awaitResult()
        return when (result) {
            Settlement.Held -> false
            Settlement.Done -> true
            Settlement.Canceled -> settleHead(productId)
        }
    }

    suspend fun readCommittedHolds(documents: List<DocumentSnapshot>, pending: Map<String, String>):
        Map<String, Pair<String, StockResult>> {
        val holds = documents.mapNotNull { document ->
            val hold = document.checkoutHold() ?: return@mapNotNull null
            if (pending[hold.saleId] == hold.attemptId) null else document.id to hold
        }
        val markers = holds.map { (_, hold) -> hold.saleId }.distinct()
            .associateWith { attempts.document(it).get(Source.SERVER).awaitResult() }
        return holds.mapNotNull { (productId, hold) ->
            val attempt = markers.getValue(hold.saleId)
            if (attempt.getString("state") == "committed" && hold.belongsTo(attempt, productId)) {
                productId to (hold.saleId to hold.line.stockResult())
            } else null
        }.toMap()
    }

    private fun readConfirmed(sale: DocumentSnapshot, row: StockSyncOutboxRow, online: Boolean): SaleUploadResult {
        val payload = sale.getString("payloadJson")
        if (sale.getString("actorUid") != row.actorUid || sale.getString("datasetId") != row.datasetId ||
            sale.getString("saleId") != row.operationId || sale.getString("operationId") != row.operationId ||
            sale.getString("outcome") != "confirmed" || payload == null || (!online && payload != row.payload)
        ) return SaleUploadResult.Conflict("invalid-receipt")
        val fields = sale.get("stockLines") as? Map<*, *> ?: return SaleUploadResult.Conflict("invalid-receipt")
        val lines = fields.entries.associate { (id, line) -> (id as String) to lineFields(line) }
        require(lines.isNotEmpty())
        return SaleUploadResult.Confirmed(lines, payload)
    }

    private fun DocumentSnapshot.checkoutHold(): Hold? {
        val body = get("checkoutHold") as? Map<*, *> ?: return null
        return Hold(body["saleId"] as String, body["attemptId"] as String, lineFields(body["line"]))
    }

    private fun lineFields(line: Any?): Map<String, Any> = (line as Map<*, *>).entries.associate { (field, value) ->
        (field as String) to requireNotNull(value)
    }

    private fun Map<String, Any>.stockResult() = StockResult(
        (getValue("resultBalance") as Number).toLong(), (getValue("resultRevision") as Number).toLong(),
        this["allocationDesignationAfter"] as? String,
        (this["allocatedAfter"] as? Number)?.toLong()?.takeIf { containsKey("allocationDesignationAfter") },
    )

    private fun expired(attempt: DocumentSnapshot): Boolean {
        val startedAt = attempt.getTimestamp("startedAt") ?: return false
        return Timestamp.now().seconds - startedAt.seconds > HOLD_SECONDS
    }

    private data class Hold(val saleId: String, val attemptId: String, val line: Map<String, Any>) {
        fun belongsTo(attempt: DocumentSnapshot, productId: String): Boolean =
            attempt.getString("attemptId") == attemptId && attempt.get(FieldPath.of("lines", productId)) == line
    }

    private sealed interface Start {
        data class Committed(val document: DocumentSnapshot) : Start
        data class Pending(val id: String) : Start
        data object Restart : Start
    }

    private enum class Settlement { Held, Done, Canceled }
    private class CheckoutRejected(val reason: String) : IllegalStateException(reason)

    private companion object {
        const val HOLD_SECONDS = 10 * 60L
    }
}
