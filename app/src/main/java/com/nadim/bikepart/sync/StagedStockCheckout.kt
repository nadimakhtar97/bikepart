package com.nadim.bikepart.sync

import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.ConfirmedStockUpdate
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.StockSyncOutboxRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private data class StockResult(val balance: Long, val revision: Long,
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
    private val proofs = shop.collection("stockCheckoutProofs")
    private val reviews = shop.collection("offlineSaleReviews")
    private val sales = shop.collection("sales")
    private val live = shop.collection("sync").document("live")

    fun observePendingAttempts() = callbackFlow<Map<String, String>> {
        val registration = attempts.whereEqualTo("state", "pending").addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null) close(error)
            else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                trySend(snapshot.documents.associate { it.id to requireNotNull(it.getString("attemptId")) })
            }
        }
        awaitClose { registration.remove() }
    }.distinctUntilChanged()

    suspend fun submitOfflineSaleForReview(row: StockSyncOutboxRow,
        offlineDevice: OfflineCheckoutDevice?): Boolean {
        val payload = JSONObject(row.payload)
        val designation = payload.optString("designationId")
        if (designation.isBlank() || offlineDevice?.designationId != designation) return false
        val saleId = row.operationId
        val fingerprint = LocalBackup.hash(row.payload.toByteArray(Charsets.UTF_8))
        val reviewRef = reviews.document(saleId)
        val proofRef = proofs.document(saleId)
        return firestore.runShopTransaction { transaction ->
            val existing = transaction.get(reviewRef)
            if (existing.exists()) {
                check(existing.getString("actorUid") == row.actorUid
                    && existing.getString("datasetId") == row.datasetId
                    && existing.getString("fingerprint") == fingerprint
                    && existing.getString("state") == "pending")
                return@runShopTransaction true
            }
            val attemptId = UUID.randomUUID().toString()
            transaction.set(reviewRef, mapOf(
                "actorUid" to row.actorUid,
                "datasetId" to row.datasetId,
                "saleId" to saleId,
                "attemptId" to attemptId,
                "fingerprint" to fingerprint,
                "designationId" to designation,
                "payloadJson" to row.payload,
                "state" to "pending",
            ))
            transaction.set(proofRef, mapOf(
                "actorUid" to row.actorUid,
                "attemptId" to attemptId,
                "secret" to offlineDevice.secret,
            ))
            true
        }.awaitResult()
    }

    suspend fun upload(row: StockSyncOutboxRow, online: Boolean,
        offlineDevice: OfflineCheckoutDevice? = null, reconciliationId: String? = null,
        reviewerUid: String? = null): SaleUploadResult {
        val payload = JSONObject(row.payload)
        val designation = payload.optString("designationId")
        val originDeviceId = payload.optString("originDeviceId")
        val deviceId = payload.optString("deviceId")
        val lines = payload.getJSONArray("lines")
        val requested = buildMap {
            for (index in 0 until lines.length()) {
                val line = lines.getJSONObject(index)
                val quantity = line.getLong("quantity")
                val receipt = listOf("sku", "title", "category", "description", "fitment")
                    .associateWith<String, Any> { line.getString(it) } +
                    ("quotedPriceRupees" to line.getLong("quotedPriceRupees"))
                require(quantity > 0 && put(line.getString("productId"), CheckoutLine(quantity, receipt)) == null)
            }
        }
        require(requested.isNotEmpty())
        val saleId = row.operationId
        val attemptRef = attempts.document(saleId)
        val proofRef = proofs.document(saleId)
        val saleRef = sales.document(saleId)
        val reviewRef = reviews.document(saleId)
        val fingerprint = LocalBackup.hash(row.payload.toByteArray(Charsets.UTF_8))
        require(reconciliationId == null || (reconciliationId == saleId && !reviewerUid.isNullOrBlank()))

        while (true) {
            val start = firestore.runShopTransaction { transaction ->
                val sale = transaction.get(saleRef)
                if (sale.exists()) return@runShopTransaction Start.Committed(sale)
                val fence = if (online && designation.isEmpty())
                    readLiveCheckoutFence(transaction.get(live).data, row.datasetId) else null
                val review = if (reconciliationId != null) transaction.get(reviewRef) else null
                if (review != null) {
                    check(review.getString("state") == "pending"
                        && review.getString("actorUid") == row.actorUid
                        && review.getString("datasetId") == row.datasetId
                        && review.getString("fingerprint") == fingerprint
                        && review.getString("designationId") == designation)
                }
                val current = transaction.get(attemptRef)
                if (current.exists()) {
                    require(current.getString("actorUid") == row.actorUid &&
                        current.getString("datasetId") == row.datasetId)
                    if (current.getString("state") == "pending") {
                        val id = requireNotNull(current.getString("attemptId"))
                        if (online && designation.isEmpty() && !current.matchesFence(fence)) {
                            transaction.update(attemptRef, "state", "canceled")
                            return@runShopTransaction Start.Invalidated((current.get("requested") as Map<*, *>).keys.map { it as String }.toSet())
                        }
                        if (current.getString("fingerprint") == fingerprint) {
                            if (reconciliationId != null && current.getString("reconciliationId") != reconciliationId) {
                                // A verified review has its own installation proof and
                                // attempt identity. Retire the original pending attempt;
                                // never adopt its stale proof or mutate it into a review.
                                // Rules independently validate the matching Admin review.
                                transaction.update(attemptRef, "state", "canceled")
                                return@runShopTransaction Start.Restart
                            }
                            if (reconciliationId == null && designation.isNotEmpty()
                                && offlineDevice?.designationId != designation
                            ) return@runShopTransaction Start.DeviceUnavailable
                            return@runShopTransaction Start.Pending(id)
                        }
                        transaction.update(attemptRef, "state", "canceled")
                        return@runShopTransaction Start.Restart
                    }
                    check(current.getString("state") in setOf("canceled", "expired"))
                }
                if (reconciliationId == null && designation.isNotEmpty()
                    && offlineDevice?.designationId != designation
                ) return@runShopTransaction Start.DeviceUnavailable
                val attemptId = review?.getString("attemptId") ?: UUID.randomUUID().toString()
                transaction.set(attemptRef, mapOf(
                    "actorUid" to row.actorUid, "datasetId" to row.datasetId, "saleId" to saleId,
                    "attemptId" to attemptId, "fingerprint" to fingerprint, "designationId" to designation,
                    "originDeviceId" to originDeviceId, "deviceId" to deviceId,
                    "reconciliationId" to reconciliationId.orEmpty(),
                    "requested" to requested.mapValues { it.value.quantity }, "lines" to emptyMap<String, Any>(),
                    "lastProductId" to "", "totalRupees" to 0L,
                    "state" to "pending", "startedAt" to FieldValue.serverTimestamp(),
                ) + (fence?.let { mapOf("lifecycleEpoch" to it.epoch, "lifecycleFence" to it.revision) } ?: emptyMap()))
                if (designation.isNotEmpty() && reconciliationId == null) {
                    transaction.set(proofRef, mapOf(
                        "actorUid" to row.actorUid,
                        "attemptId" to attemptId,
                        "secret" to requireNotNull(offlineDevice).secret,
                    ))
                }
                Start.Pending(attemptId)
            }.awaitResult()
            when (start) {
                is Start.Committed -> {
                    val confirmed = readConfirmed(start.document, row, online)
                    if (confirmed is SaleUploadResult.Confirmed) cleanUp(requested.keys)
                    return confirmed
                }
                Start.Restart -> continue
                Start.DeviceUnavailable -> return SaleUploadResult.Conflict("offline-device-unavailable")
                is Start.Invalidated -> {
                    cleanUp(start.products)
                    return SaleUploadResult.Conflict("product-lifecycle-changed")
                }
                is Start.Pending -> {
                    try {
                        return finish(row, start.id, requested, designation, attemptRef, saleRef, online,
                            reconciliationId, reviewerUid)
                    } catch (error: CheckoutRejected) {
                        cancel(attemptRef, start.id, requested.keys)
                        val committed = saleRef.get(Source.SERVER).awaitResult()
                        return if (committed.exists()) readConfirmed(committed, row, online)
                            else SaleUploadResult.Conflict(error.reason)
                    } catch (error: FirebaseFirestoreException) {
                        if (error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED && online && designation.isEmpty() &&
                            pendingFenceChanged(attemptRef, row.datasetId)) {
                            cancel(attemptRef, start.id, requested.keys)
                            val committed = saleRef.get(Source.SERVER).awaitResult()
                            return if (committed.exists()) readConfirmed(committed, row, online)
                                else SaleUploadResult.Conflict("product-lifecycle-changed")
                        }
                        if (error.code != FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                            !expireIfDue(attemptRef, start.id)
                        ) throw error
                    }
                }
            }
        }
    }

    private suspend fun finish(row: StockSyncOutboxRow, attemptId: String, requested: Map<String, CheckoutLine>,
        designation: String, attemptRef: DocumentReference, saleRef: DocumentReference, online: Boolean,
        reconciliationId: String?, reviewerUid: String?): SaleUploadResult {
        try {
            for ((productId, line) in requested.toSortedMap()) {
                stage(row.datasetId, attemptId, productId, line, designation, attemptRef)
                boundary(StagedCheckoutBoundary.HoldStaged)
            }
        } catch (error: CheckoutStockHeld) {
            cancel(attemptRef, attemptId, requested.keys)
            if (!online) throw error
            return SaleUploadResult.Conflict("stock-held")
        }

        val latest = firestore.runShopTransaction { transaction ->
            val committed = transaction.get(saleRef)
            if (committed.exists()) return@runShopTransaction committed
            val attempt = transaction.get(attemptRef)
            val review = if (reconciliationId != null) transaction.get(reviews.document(reconciliationId)) else null
            check(attempt.getString("attemptId") == attemptId && attempt.getString("state") == "pending")
            if (online && designation.isEmpty() &&
                !attempt.matchesFence(readLiveCheckoutFence(transaction.get(live).data, row.datasetId))) {
                throw CheckoutRejected("product-lifecycle-changed")
            }
            if (review != null) check(review.getString("state") == "pending"
                && review.getString("fingerprint") == attempt.getString("fingerprint"))
            val lines = requireNotNull(attempt.get("lines"))
            val payload = JSONObject(row.payload)
            val total = requireNotNull(attempt.getLong("totalRupees"))
            check(total == payload.getLong("totalRupees"))
            val cash = payload.getLong("cashRupees")
            val receipt = mutableMapOf<String, Any>(
                "cartId" to payload.getString("cartId"), "cartNumber" to payload.getLong("cartNumber"),
                "customer" to payload.getString("customer"), "recordedAt" to payload.getLong("recordedAt"),
                "cashRupees" to cash, "totalRupees" to total, "changeRupees" to Math.subtractExact(cash, total),
            )
            if (payload.has("customerPhone")) receipt["customerPhone"] = payload.getString("customerPhone")
            transaction.update(attemptRef, "state", "committed")
            transaction.set(saleRef, mapOf(
                "actorUid" to row.actorUid, "datasetId" to row.datasetId, "operationId" to row.operationId,
                "payloadJson" to row.payload, "stockLines" to lines, "outcome" to "confirmed",
                "saleId" to row.operationId, "primaryProductId" to requested.keys.first(), "receipt" to receipt,
            ))
            if (review != null) transaction.update(requireNotNull(reconciliationId).let(reviews::document), mapOf(
                "state" to "confirmed", "reviewedBy" to requireNotNull(reviewerUid),
            ))
            null
        }.awaitResult() ?: saleRef.get(Source.SERVER).awaitResult()
        val confirmed = readConfirmed(latest, row, online)
        if (confirmed is SaleUploadResult.Confirmed) boundary(StagedCheckoutBoundary.ReceiptCommitted)
        cleanUp(requested.keys)
        return confirmed
    }

    private suspend fun stage(datasetId: String, attemptId: String, productId: String, checkout: CheckoutLine,
        designation: String, attemptRef: DocumentReference) {
        val quantity = checkout.quantity
        val balanceRef = balances.document(productId)
        while (true) {
            val staged = firestore.runShopTransaction { transaction ->
                val attempt = transaction.get(attemptRef)
                val head = transaction.get(balanceRef)
                if (attempt.getString("state") == "committed" && attempt.getString("attemptId") == attemptId) {
                    return@runShopTransaction true
                }
                check(attempt.getString("attemptId") == attemptId && attempt.getString("state") == "pending")
                if (designation.isEmpty() && !attempt.matchesFence(readLiveCheckoutFence(transaction.get(live).data, datasetId))) {
                    throw CheckoutRejected("product-lifecycle-changed")
                }
                if (attempt.get(FieldPath.of("lines", productId)) != null) return@runShopTransaction true
                if (!head.exists()) throw CheckoutRejected("missing-stock-head")
                if (head.get("checkoutHold") != null) return@runShopTransaction false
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
                    "receipt" to checkout.receipt,
                )
                val quotedPrice = checkout.receipt.getValue("quotedPriceRupees") as Long
                val total = Math.addExact(requireNotNull(attempt.getLong("totalRupees")),
                    Math.multiplyExact(quantity, quotedPrice))
                transaction.update(attemptRef, FieldPath.of("lines", productId), line,
                    FieldPath.of("lastProductId"), productId, FieldPath.of("totalRupees"), total)
                transaction.update(balanceRef, "checkoutHold",
                    mapOf("saleId" to attemptRef.id, "attemptId" to attemptId, "line" to line))
                true
            }.awaitResult()
            if (staged) return
            if (!settleHead(productId)) throw CheckoutStockHeld()
        }
    }

    private fun DocumentSnapshot.matchesFence(fence: LiveCheckoutFence?): Boolean =
        if (fence == null) !contains("lifecycleEpoch") && !contains("lifecycleFence") else fence.matches(data)

    private suspend fun pendingFenceChanged(reference: DocumentReference, datasetId: String): Boolean =
        firestore.runShopTransaction { transaction ->
            val attempt = transaction.get(reference)
            val marker = transaction.get(live)
            attempt.getString("state") == "pending" && !attempt.matchesFence(readLiveCheckoutFence(marker.data, datasetId))
        }.awaitResult()

    private suspend fun cancel(reference: DocumentReference, attemptId: String, productIds: Set<String>) {
        firestore.runShopTransaction { transaction ->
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
            } catch (_: FirebaseFirestoreException) {
                // Readers use the commit marker and the next writer can materialize the hold.
            }
        }
    }

    /** Returns false while the product is held by a pending checkout. */
    suspend fun settleHead(productId: String): Boolean {
        val reference = balances.document(productId)
        val result = firestore.runShopTransaction { transaction ->
            val head = transaction.get(reference)
            val hold = head.checkoutHold() ?: return@runShopTransaction Settlement.Done
            val attemptRef = attempts.document(hold.saleId)
            val attempt = transaction.get(attemptRef)
            if (hold.belongsTo(attempt, productId)) {
                when (attempt.getString("state")) {
                    "pending" -> return@runShopTransaction Settlement.Held(hold.saleId, hold.attemptId)
                    "committed" -> {
                        val stock = hold.line.stockResult()
                        transaction.update(reference, mapOf(
                            "onHand" to stock.balance, "revision" to stock.revision, "operationId" to hold.saleId,
                            "allocatedQuantity" to requireNotNull(stock.allocatedQuantity),
                            "allocationDesignationId" to requireNotNull(stock.allocationDesignationId),
                            "checkoutHold" to FieldValue.delete(),
                        ))
                        return@runShopTransaction Settlement.Done
                    }
                }
            }
            transaction.update(reference, "checkoutHold", FieldValue.delete())
            Settlement.Done
        }.awaitResult()
        return when (result) {
            is Settlement.Held ->
                expireIfDue(attempts.document(result.saleId), result.attemptId) && settleHead(productId)
            Settlement.Done -> true
        }
    }

    suspend fun readCommittedCheckouts(documents: List<DocumentSnapshot>, pending: Map<String, String>):
        List<List<ConfirmedStockUpdate>> {
        val holds = documents.mapNotNull { document ->
            val hold = document.checkoutHold() ?: return@mapNotNull null
            if (pending[hold.saleId] == hold.attemptId) null else document.id to hold
        }.groupBy { (_, hold) -> hold.saleId }
        return holds.mapNotNull { (saleId, observedHolds) ->
            val attempt = attempts.document(saleId).get(Source.SERVER).awaitResult()
            if (attempt.getString("state") != "committed" ||
                observedHolds.none { (id, hold) -> hold.belongsTo(attempt, id) }
            ) return@mapNotNull null
            val dataset = requireNotNull(attempt.getString("datasetId"))
            val lines = attempt.get("lines") as Map<*, *>
            lines.map { (id, line) ->
                val stock = lineFields(line).stockResult()
                ConfirmedStockUpdate(dataset, id as String, stock.balance, stock.revision, saleId,
                    stock.allocationDesignationId, stock.allocatedQuantity)
            }
        }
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
        val receipt = sale.checkoutReceiptPayload() ?: return SaleUploadResult.Conflict("invalid-receipt")
        return SaleUploadResult.Confirmed(lines, receipt)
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

    private suspend fun expireIfDue(reference: DocumentReference, attemptId: String): Boolean {
        return try {
            firestore.runShopTransaction { transaction ->
                val attempt = transaction.get(reference)
                if (attempt.getString("state") != "pending" || attempt.getString("attemptId") != attemptId) {
                    return@runShopTransaction false
                }
                transaction.update(reference, "state", "expired")
                true
            }.awaitResult()
        } catch (error: FirebaseFirestoreException) {
            if (error.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw error
            // A readable pending marker can still be in its server-enforced hold period.
            reference.get(Source.SERVER).awaitResult()
            false
        }
    }

    private data class CheckoutLine(val quantity: Long, val receipt: Map<String, Any>)

    private data class Hold(val saleId: String, val attemptId: String, val line: Map<String, Any>) {
        fun belongsTo(attempt: DocumentSnapshot, productId: String): Boolean =
            attempt.getString("attemptId") == attemptId && attempt.get(FieldPath.of("lines", productId)) == line
    }

    private sealed interface Start {
        data class Committed(val document: DocumentSnapshot) : Start
        data class Pending(val id: String) : Start
        data class Invalidated(val products: Set<String>) : Start
        data object Restart : Start
        data object DeviceUnavailable : Start
    }

    private sealed interface Settlement {
        data class Held(val saleId: String, val attemptId: String) : Settlement
        data object Done : Settlement
    }

    private class CheckoutRejected(val reason: String) : IllegalStateException(reason)
}

/** Decode the verified receipt fields. Older receipts retain their existing Room wire format. */
internal fun DocumentSnapshot.checkoutReceiptPayload(): String? {
    val receipt = get("receipt") as? Map<*, *> ?: return getString("payloadJson")
    val saleId = getString("saleId") ?: return null
    val lines = get("stockLines") as? Map<*, *> ?: return null
    val payload = JSONObject().put("saleId", saleId)
    receipt.forEach { (key, value) -> payload.put(key as String, value) }
    val products = JSONArray()
    for ((id, value) in lines) {
        val line = value as? Map<*, *> ?: return null
        val details = line["receipt"] as? Map<*, *> ?: return null
        val product = JSONObject().put("productId", id as String).put("quantity", line["quantity"])
        details.forEach { (key, field) -> product.put(key as String, field) }
        products.put(product)
    }
    return payload.put("lines", products).toString()
}
