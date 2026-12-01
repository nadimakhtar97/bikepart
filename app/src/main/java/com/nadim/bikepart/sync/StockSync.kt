package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.ONLINE_CHECKOUT_ATTEMPT
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.StockSyncOutboxRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Shares stock movements while Room remains the UI's source of truth. */
internal class StockSync(
    private val shopDocument: DocumentReference = SharedShop.shop(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
) {
    private val balances = shopDocument.collection("stockBalances")
    private val operations = shopDocument.collection("stockOperations")
    private val sales = shopDocument.collection("sales")

    /** Reassign the shared offline allowance only after the Admin confirms any previous phone was reconciled. */
    suspend fun assignOfflineAllocation(datasetId: String, designationId: String,
        quantities: Map<String, Long>, confirmReplacement: Boolean = false) {
        require(designationId.isNotBlank() && quantities.values.all { it >= 0 })
        val uid = auth.currentUser?.uid ?: error("Sign in as an Admin to allocate offline stock")
        val documents = balances.get(Source.SERVER).awaitResult().documents
        require(documents.isNotEmpty() && documents.size <= MAX_BALANCES_PER_ALLOCATION)
        require(quantities.keys.all { id -> documents.any { it.id == id } })
        val references = documents.associate { it.id to balances.document(it.id) }
        shopDocument.firestore.runTransaction { transaction ->
            check(auth.currentUser?.uid == uid) { "Account changed while allocating stock" }
            val activeDataset = transaction.get(shopDocument.collection("roomCatalog").document("active")).getString("datasetId")
            require(activeDataset == datasetId) { "The shared catalog changed. Refresh and try again." }
            val heads = references.mapValues { (_, reference) -> transaction.get(reference) }
            val previousDesignations = heads.values.mapNotNull { snapshot ->
                val oldDesignation = snapshot.getString("allocationDesignationId")
                val oldQuantity = snapshot.getLong("allocatedQuantity") ?: 0L
                oldDesignation?.takeIf { it.isNotBlank() && oldQuantity > 0 }
            }.toSet()
            val reducesHeldStock = heads.any { (productId, head) ->
                (head.getLong("allocatedQuantity") ?: 0L) > (quantities[productId] ?: 0L)
            }
            if ((previousDesignations.any { it != designationId } || reducesHeldStock) && !confirmReplacement) {
                error("Confirm reconciliation of held offline stock before changing its allocation")
            }
            for ((productId, reference) in references) {
                val head = heads.getValue(productId)
                require(head.exists() && head.getString("datasetId") == datasetId) { "Stock head is missing for $productId" }
                val onHand = head.getLong("onHand") ?: error("Stock head is invalid for $productId")
                val allocated = quantities[productId] ?: 0L
                require(allocated <= onHand) { "Allocation exceeds on-hand stock for $productId" }
                transaction.update(reference, mapOf(
                    "allocationDesignationId" to if (allocated == 0L) "" else designationId,
                    "allocatedQuantity" to allocated,
                ))
            }
        }.awaitResult()
    }

    suspend fun run(shop: Shop, membership: ShopMembership, sessionCurrent: () -> Boolean = { true }) {
        shop.observeCatalogReady().first { it }
        val datasetId = shop.snapshot().datasetId
        if (datasetId.isBlank() || !authorized(membership.uid, sessionCurrent)) return
        coroutineScope {
            launch { receive(shop, datasetId, membership.uid, sessionCurrent) }
            launch { receiveSales(shop, membership, datasetId, sessionCurrent) }
            if (membership.role == ShopRole.Admin) launch { receiveOperations(shop, datasetId, sessionCurrent) }
            launch { drain(shop, membership.uid, datasetId, sessionCurrent) }
        }
    }

    private suspend fun drain(shop: Shop, uid: String, datasetId: String, sessionCurrent: () -> Boolean) {
        shop.observeStockSyncOutbox().retryWhen { error, _ -> retry(error) }.collectLatest { rows ->
            val activeRows = rows.filter { it.datasetId == datasetId && it.kind != ONLINE_CHECKOUT_ATTEMPT }
            do {
                var retryPending = false
                val blockedProducts = mutableSetOf<String>()
                for (row in activeRows) {
                    if (!authorized(uid, sessionCurrent)) return@collectLatest
                    val affectedProducts = if (row.kind == "sale") saleProductIds(row.payload) else setOf(row.productId)
                    if (affectedProducts.any { it in blockedProducts }) continue
                    if (row.conflict != null) {
                        blockedProducts += affectedProducts
                        continue
                    }
                    if (row.actorUid != uid) {
                        blockedProducts += affectedProducts
                        continue
                    }
                    try {
                        if (row.kind == "sale") {
                            when (val result = retryAfterPermissionRace { uploadSale(row) }) {
                                is SaleUploadResult.Confirmed -> {
                                    var applied = shop.applyConfirmedSale(datasetId, row.payload, result.saleLines, sessionCurrent)
                                    for ((productId, stock) in result.balances) {
                                        if (!shop.applyConfirmedStock(datasetId, productId, stock.balance, stock.revision,
                                                row.operationId, stock.allocationDesignationId, stock.allocatedQuantity,
                                                sessionCurrent)) { applied = false; break }
                                    }
                                    if (applied) {
                                        shop.acknowledgeStockSync(row.operationId)
                                        shop.acknowledgeOfflineSale(row.operationId)
                                    }
                                    else {
                                        retryPending = true
                                        blockedProducts += affectedProducts
                                    }
                                }
                                is SaleUploadResult.Conflict -> {
                                    shop.markStockSyncConflict(row.operationId, result.reason,
                                        result.balances.values.minOfOrNull { it.balance } ?: -1)
                                    blockedProducts += affectedProducts
                                }
                            }
                        } else {
                            when (val result = retryAfterPermissionRace { upload(row) }) {
                                is UploadResult.Confirmed -> {
                                    if (shop.applyConfirmedStock(datasetId, row.productId, result.balance, result.revision,
                                            row.operationId, sessionCurrent = sessionCurrent)) {
                                        shop.acknowledgeStockSync(row.operationId)
                                    } else {
                                        retryPending = true
                                        blockedProducts += affectedProducts
                                    }
                                }
                                is UploadResult.Conflict -> {
                                    if (result.reason == "missing-stock-head") {
                                        initializeStockHead(datasetId, row.productId)
                                        retryPending = true
                                    } else shop.markStockSyncConflict(row.operationId, result.reason, result.balance)
                                    blockedProducts += affectedProducts
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: FirebaseFirestoreException) {
                        if (error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                            shop.markStockSyncConflict(row.operationId, "permission-revoked", -1)
                        } else retryPending = true
                        blockedProducts += affectedProducts
                    } catch (_: Exception) {
                        shop.markStockSyncConflict(row.operationId, "invalid-local-operation", -1)
                        blockedProducts += affectedProducts
                    }
                }
                if (retryPending) delay(RETRY_DELAY)
            } while (retryPending)
        }
    }

    private fun saleProductIds(payloadJson: String): Set<String> = runCatching {
        val lines = JSONObject(payloadJson).getJSONArray("lines")
        buildSet { for (index in 0 until lines.length()) add(lines.getJSONObject(index).getString("productId")) }
    }.getOrDefault(emptySet())

    private suspend fun receive(shop: Shop, datasetId: String, uid: String, sessionCurrent: () -> Boolean) {
        callbackFlow {
            val listener = balances.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) close(error)
                else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                    trySend(snapshot.documents)
                }
            }
            awaitClose { listener.remove() }
        }.retryWhen { error, _ -> retry(error) }
            .combine(shop.observeStockSyncOutbox()) { documents, _ -> documents }
            .collectLatest { documents ->
            for (document in documents) {
                if (!authorized(uid, sessionCurrent)) return@collectLatest
                val stock = runCatching { readBalance(document) }.getOrNull() ?: continue
                if (stock.datasetId != datasetId) continue
                try {
                    shop.applyConfirmedStock(datasetId, document.id, stock.quantity, stock.revision,
                        stock.operationId, allocationDesignationId = stock.allocationDesignationId,
                        allocatedQuantity = stock.allocatedQuantity, sessionCurrent = sessionCurrent)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Leave malformed or temporarily unapplicable rows for the next server snapshot.
                }
            }
        }
    }

    private suspend fun receiveSales(shop: Shop, membership: ShopMembership, datasetId: String,
        sessionCurrent: () -> Boolean) {
        val query = if (membership.allows(ShopPermission.ReadSales)) sales
            else sales.whereEqualTo("actorUid", membership.uid)
        callbackFlow {
            val listener = query.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) close(error)
                else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                    trySend(snapshot.documents)
                }
            }
            awaitClose { listener.remove() }
        }.retryWhen { error, _ -> retry(error) }
            .combine(shop.observeStockSyncOutbox()) { documents, _ -> documents }
            .collectLatest { documents ->
            for (document in documents) {
                if (!authorized(membership.uid, sessionCurrent)) return@collectLatest
                val remote = runCatching { readSale(document) }.getOrNull() ?: continue
                if (remote.datasetId != datasetId) continue
                try {
                    val onlineCheckout = JSONObject(remote.payload).optString("designationId").isEmpty()
                    shop.applyConfirmedSale(datasetId, remote.payload, remote.stockLines, sessionCurrent,
                        settleStock = onlineCheckout)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Keep this document eligible for retry on the next server snapshot.
                }
            }
        }
    }

    private suspend fun receiveOperations(shop: Shop, datasetId: String, sessionCurrent: () -> Boolean) {
        callbackFlow {
            val listener = operations.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) close(error)
                else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                    trySend(snapshot.documents)
                }
            }
            awaitClose { listener.remove() }
        }.retryWhen { error, _ -> retry(error) }.collectLatest { documents ->
            for (document in documents) {
                if (!sessionCurrent()) return@collectLatest
                val operation = runCatching { readOperation(document) }.getOrNull() ?: continue
                if (operation.datasetId != datasetId) continue
                try {
                    shop.applyConfirmedStockOperation(datasetId, document.id, operation.actorUid,
                        operation.kind, operation.productId, operation.payloadJson, operation.beforeBalance,
                        operation.resultBalance, sessionCurrent)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Wait for the next server snapshot when the local catalog is not ready for this row.
                }
            }
        }
    }

    /** Products added after the initial seed get a head from their confirmed opening stock. */
    private suspend fun initializeStockHead(datasetId: String, productId: String): Boolean {
        val reference = balances.document(productId)
        val active = shopDocument.collection("roomCatalog").document("active")
        return shopDocument.firestore.runTransaction { transaction ->
            if (transaction.get(reference).exists()) return@runTransaction true
            val catalog = transaction.get(active)
            if (catalog.getString("datasetId") != datasetId) return@runTransaction false
            val generation = catalog.getString("generation") ?: return@runTransaction false
            val product = transaction.get(shopDocument.collection("roomCatalogEdits").document(generation)
                .collection("records").document("products-$productId"))
            val opening = product.getLong("row.quantity") ?: return@runTransaction false
            if (product.getBoolean("row.archived") != false) return@runTransaction false
            transaction.set(reference, mapOf("datasetId" to datasetId, "onHand" to opening,
                "revision" to 0L, "operationId" to "", "allocationDesignationId" to "", "allocatedQuantity" to 0L))
            true
        }.awaitResult()
    }

    private suspend fun upload(row: StockSyncOutboxRow): UploadResult {
        val balanceRef = balances.document(row.productId)
        val receiptRef = operations.document(row.operationId)
        val payload = JSONObject(row.payload)
        return balanceRef.firestore.runTransaction { transaction ->
            val saved = transaction.get(receiptRef)
            val current = transaction.get(balanceRef)
            if (saved.exists()) {
                if (saved.getString("actorUid") != row.actorUid || saved.getString("datasetId") != row.datasetId ||
                    saved.getString("productId") != row.productId || saved.getString("kind") != row.kind ||
                    saved.getString("payloadJson") != row.payload
                ) return@runTransaction UploadResult.Conflict("operation-id-reused", balance(current, payload))
                val outcome = saved.getString("outcome")
                val latestBalance = balance(current, payload)
                val latestRevision = current.getLong("revision") ?: 0
                if (outcome == "conflict") return@runTransaction UploadResult.Conflict(
                    saved.getString("conflict") ?: "stock-changed", latestBalance,
                )
                return@runTransaction UploadResult.Confirmed(latestBalance, latestRevision)
            }

            if (!current.exists()) return@runTransaction UploadResult.Conflict("missing-stock-head", -1)
            if (current.getString("datasetId") != row.datasetId) return@runTransaction UploadResult.Conflict("different-dataset", -1)
            val currentBalance = current.getLong("onHand") ?: return@runTransaction UploadResult.Conflict("invalid-stock-head", -1)
            val allocationDesignationId = current.getString("allocationDesignationId") ?: ""
            val allocatedQuantity = current.getLong("allocatedQuantity") ?: 0L
            val before = payload.getLong("before")
            var next: Long? = null
            val conflict = when (row.kind) {
                "arrival" -> runCatching { Math.addExact(currentBalance, payload.getLong("quantity")) }
                    .onSuccess { next = it }.exceptionOrNull()?.let { "quantity-overflow" }
                "correction" -> {
                    val kind = payload.getString("kind")
                    val amount = payload.getLong("quantity")
                    when {
                        kind == "PhysicalCount" && before != currentBalance -> "stock-count-changed"
                        kind == "PhysicalCount" && amount < allocatedQuantity -> "stock-below-offline-allocation"
                        kind == "PhysicalCount" -> { next = amount; null }
                        currentBalance < amount -> "insufficient-stock"
                        currentBalance - amount < allocatedQuantity -> "stock-below-offline-allocation"
                        else -> { next = currentBalance - amount; null }
                    }
                }
                "sale" -> {
                    val amount = payload.getLong("quantity")
                    val designation = payload.optString("designationId")
                    when {
                        designation.isNotEmpty() && designation != allocationDesignationId -> "allocation-designation-changed"
                        designation.isNotEmpty() && allocatedQuantity < amount -> "allocation-exhausted"
                        designation.isEmpty() && currentBalance - allocatedQuantity < amount -> "insufficient-unallocated-stock"
                        else -> { next = currentBalance - amount; null }
                    }
                }
                else -> "unknown-operation"
            }
            val resultingBalance = next ?: currentBalance
            val revision = Math.addExact(current.getLong("revision") ?: 0L, if (conflict == null) 1L else 0L)
            val receipt = mapOf(
                "actorUid" to row.actorUid, "datasetId" to row.datasetId, "productId" to row.productId,
                "kind" to row.kind, "payloadJson" to row.payload, "operationId" to row.operationId,
                "quantity" to payload.getLong("quantity"), "expectedBefore" to before,
                "beforeBalance" to currentBalance,
                "correctionKind" to payload.optString("kind", ""),
                "reason" to payload.optString("reason", ""),
                "saleId" to payload.optString("saleId", ""),
                "designationId" to payload.optString("designationId", ""),
                "outcome" to if (conflict == null) "confirmed" else "conflict",
                "conflict" to (conflict ?: ""), "resultBalance" to resultingBalance,
                "resultRevision" to revision,
            )
            if (conflict == null) {
                transaction.update(balanceRef, mapOf("onHand" to resultingBalance,
                    "revision" to revision, "operationId" to row.operationId,
                    "allocationDesignationId" to allocationDesignationId,
                    "allocatedQuantity" to if (row.kind == "sale" && payload.optString("designationId").isNotEmpty())
                        allocatedQuantity - payload.getLong("quantity") else allocatedQuantity))
            }
            transaction.set(receiptRef, receipt)
            if (conflict == null) UploadResult.Confirmed(resultingBalance, revision)
            else UploadResult.Conflict(conflict, currentBalance)
        }.awaitResult()
    }

    suspend fun checkoutOnline(shop: Shop, cartId: String, expectedVersion: Long, cash: String,
        actorUid: String, sessionCurrent: () -> Boolean): Sale {
        check(authorized(actorUid, sessionCurrent))
        val existingDocument = sales.document(cartId).get(Source.SERVER).awaitResult()
        val existing = readSale(existingDocument)
        check(!existingDocument.exists() || (existing != null && existingDocument.getString("actorUid") == actorUid))
        val datasetId = shop.snapshot().datasetId
        val remote = if (existing != null) {
            existing
        } else {
            val draft = shop.prepareOnlineCheckout(cartId, expectedVersion, cash, actorUid)
            check(authorized(actorUid, sessionCurrent))
            val first = retryAfterPermissionRace { uploadSale(draft, onlineCheckout = true) }
            val result = if (first is SaleUploadResult.Conflict && first.reason == "missing-stock-head" &&
                saleProductIds(draft.payload).all { initializeStockHead(datasetId, it) }
            ) retryAfterPermissionRace { uploadSale(draft, onlineCheckout = true) } else first
            when (result) {
                is SaleUploadResult.Confirmed -> RemoteSale(draft.datasetId, result.payload, result.saleLines)
                is SaleUploadResult.Conflict -> {
                    shop.acknowledgeStockSync(draft.operationId)
                    error("Stock changed before checkout. Review the cart and try again.")
                }
            }
        }
        check(remote.datasetId == datasetId)
        check(authorized(actorUid, sessionCurrent))
        check(shop.applyConfirmedSale(datasetId, remote.payload, remote.stockLines, sessionCurrent, settleStock = true))
        return checkNotNull(shop.receipt(cartId))
    }

    private suspend fun <T> retryAfterPermissionRace(upload: suspend () -> T): T {
        return try {
            upload()
        } catch (error: FirebaseFirestoreException) {
            if (error.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw error
            // Re-read the current stock and operation receipt after a competing commit.
            upload()
        }
    }

    private suspend fun uploadSale(row: StockSyncOutboxRow, onlineCheckout: Boolean = false): SaleUploadResult {
        val payload = JSONObject(row.payload)
        val designationId = payload.optString("designationId")
        val lines = payload.getJSONArray("lines")
        val lineInputs = buildList {
            for (index in 0 until lines.length()) {
                val item = lines.getJSONObject(index)
                add(SaleLineInput(item.getString("productId"), item.getLong("quantity")))
            }
        }.also { require(it.isNotEmpty() && it.map(SaleLineInput::productId).toSet().size == it.size) }
        val references = lineInputs.associate { it.productId to balances.document(it.productId) }
        val receiptRef = operations.document(row.operationId)
        val saleRef = sales.document(row.operationId)
        return receiptRef.firestore.runTransaction { transaction ->
            val saved = transaction.get(receiptRef)
            val savedSale = transaction.get(saleRef)
            val snapshots = references.mapValues { (_, ref) -> transaction.get(ref) }
            if (saved.exists()) {
                if (saved.getString("actorUid") != row.actorUid || saved.getString("datasetId") != row.datasetId ||
                    saved.getString("kind") != "sale" ||
                    (!onlineCheckout && saved.getString("payloadJson") != row.payload)
                ) return@runTransaction SaleUploadResult.Conflict("operation-id-reused", emptyMap())
                if (onlineCheckout && saved.getString("outcome") == "confirmed") {
                    val committed = readSale(savedSale)
                        ?: return@runTransaction SaleUploadResult.Conflict("invalid-receipt", emptyMap())
                    return@runTransaction SaleUploadResult.Confirmed(emptyMap(), committed.stockLines, committed.payload)
                }
                val result = lineInputs.mapNotNull { line ->
                    val stock = snapshots[line.productId]
                    val quantity = stock?.getLong("onHand")
                    val revision = stock?.getLong("revision")
                    if (quantity != null && revision != null) line.productId to StockResult(quantity, revision,
                        stock.getString("allocationDesignationId") ?: "", stock.getLong("allocatedQuantity") ?: 0L) else null
                }.toMap()
                if (saved.getString("outcome") == "conflict") {
                    return@runTransaction SaleUploadResult.Conflict(saved.getString("conflict") ?: "stock-changed", result)
                }
                val existingLines = readStockLines(savedSale.get("stockLines"))
                if (!savedSale.exists() || existingLines.size != lineInputs.size || result.size != lineInputs.size) {
                    return@runTransaction SaleUploadResult.Conflict("invalid-receipt", result)
                }
                return@runTransaction SaleUploadResult.Confirmed(result, existingLines,
                    requireNotNull(savedSale.getString("payloadJson")))
            }
            if (savedSale.exists()) return@runTransaction SaleUploadResult.Conflict("sale-receipt-without-operation", emptyMap())

            val heads = mutableMapOf<String, StockResult>()
            var conflict: String? = null
            for (line in lineInputs) {
                val document = snapshots.getValue(line.productId)
                if (!document.exists() || document.getString("datasetId") != row.datasetId) {
                    conflict = "missing-stock-head"
                    break
                }
                val quantity = document.getLong("onHand") ?: run { conflict = "invalid-stock-head"; break }
                val revision = document.getLong("revision") ?: run { conflict = "invalid-stock-head"; break }
                val allocationId = document.getString("allocationDesignationId") ?: ""
                val allocated = document.getLong("allocatedQuantity") ?: 0L
                heads[line.productId] = StockResult(quantity, revision, allocationId, allocated)
                when {
                    designationId.isNotEmpty() && designationId != allocationId -> conflict = "allocation-designation-changed"
                    designationId.isNotEmpty() && allocated < line.quantity -> conflict = "allocation-exhausted"
                    designationId.isEmpty() && quantity - allocated < line.quantity -> conflict = "insufficient-unallocated-stock"
                }
            }
            if (onlineCheckout && conflict != null) {
                return@runTransaction SaleUploadResult.Conflict(requireNotNull(conflict), heads)
            }
            val finalLines = lineInputs.associate { line ->
                val current = heads[line.productId]
                val before = current?.balance ?: 0L
                val after = if (conflict == null) before - line.quantity else before
                line.productId to mapOf("quantity" to line.quantity, "beforeBalance" to before,
                    "resultBalance" to after, "resultRevision" to (current?.revision ?: 0L) + if (conflict == null) 1L else 0L,
                    "allocatedBefore" to (current?.allocatedQuantity ?: 0L),
                    "allocatedAfter" to if (conflict == null && designationId.isNotEmpty())
                        (current?.allocatedQuantity ?: 0L) - line.quantity else (current?.allocatedQuantity ?: 0L))
            }
            val results = heads.mapValues { (productId, current) ->
                val line = lineInputs.single { it.productId == productId }
                StockResult(if (conflict == null) current.balance - line.quantity else current.balance,
                    current.revision + if (conflict == null) 1 else 0,
                    if (conflict == null && designationId.isNotEmpty() && current.allocatedQuantity == line.quantity)
                        "" else current.allocationDesignationId,
                    if (conflict == null && designationId.isNotEmpty()) current.allocatedQuantity - line.quantity
                    else current.allocatedQuantity)
            }
            val sale = JSONObject(row.payload)
            val receipt = mapOf(
                "actorUid" to row.actorUid, "datasetId" to row.datasetId, "kind" to "sale",
                "operationId" to row.operationId, "payloadJson" to row.payload,
                "designationId" to designationId,
                "outcome" to if (conflict == null) "confirmed" else "conflict",
                "conflict" to (conflict ?: ""), "lines" to finalLines,
                "saleId" to sale.getString("saleId"), "recordedAt" to sale.getLong("recordedAt"),
            )
            if (conflict == null) {
                for ((productId, result) in results) {
                    val reference = references.getValue(productId)
                    transaction.update(reference, mapOf("onHand" to result.balance,
                        "revision" to result.revision, "operationId" to row.operationId,
                        "allocationDesignationId" to result.allocationDesignationId,
                        "allocatedQuantity" to result.allocatedQuantity))
                }
                transaction.set(saleRef, mapOf("actorUid" to row.actorUid, "datasetId" to row.datasetId,
                    "operationId" to row.operationId, "payloadJson" to row.payload,
                    "stockLines" to finalLines, "outcome" to "confirmed",
                    "saleId" to sale.getString("saleId"), "primaryProductId" to lineInputs.first().productId))
            }
            transaction.set(receiptRef, receipt)
            if (conflict == null) SaleUploadResult.Confirmed(results, finalLines, row.payload)
            else SaleUploadResult.Conflict(requireNotNull(conflict), results)
        }.awaitResult()
    }

    private fun readSale(document: DocumentSnapshot): RemoteSale? {
        if (!document.exists() || document.getString("outcome") != "confirmed") return null
        val payload = document.getString("payloadJson") ?: return null
        val datasetId = document.getString("datasetId") ?: return null
        if (JSONObject(payload).optString("saleId") != document.id ||
            document.getString("operationId") != document.id
        ) return null
        val lines = readStockLines(document.get("stockLines"))
        if (lines.isEmpty()) return null
        return RemoteSale(datasetId, payload, lines)
    }

    private fun readOperation(document: DocumentSnapshot): RemoteOperation? {
        if (!document.exists() || document.getString("outcome") != "confirmed") return null
        val kind = document.getString("kind")?.takeIf { it in setOf("arrival", "correction") } ?: return null
        val payload = document.getString("payloadJson") ?: return null
        val productId = document.getString("productId") ?: return null
        val actorUid = document.getString("actorUid") ?: return null
        val datasetId = document.getString("datasetId") ?: return null
        val before = document.getLong("beforeBalance")?.takeIf { it >= 0 } ?: return null
        val after = document.getLong("resultBalance")?.takeIf { it >= 0 } ?: return null
        return RemoteOperation(datasetId, actorUid, kind, productId, payload, before, after)
    }

    private fun readStockLines(value: Any?): Map<String, Map<String, Any>> {
        val raw = value as? Map<*, *> ?: return emptyMap()
        return raw.mapNotNull { (productId, fields) ->
            val id = productId as? String ?: return@mapNotNull null
            val map = fields as? Map<*, *> ?: return@mapNotNull null
            val normalized = map.entries.mapNotNull { (key, item) ->
                val name = key as? String ?: return@mapNotNull null
                if (item !is Number) return@mapNotNull null
                name to item
            }.toMap()
            if (normalized.keys.containsAll(setOf("quantity", "beforeBalance", "resultBalance", "resultRevision"))) {
                id to normalized
            } else null
        }.toMap()
    }

    private fun balance(document: DocumentSnapshot, payload: JSONObject): Long =
        document.getLong("onHand") ?: payload.optLong("before", -1)

    private fun readBalance(document: DocumentSnapshot): RemoteStock? {
        if (!document.exists()) return null
        val dataset = document.getString("datasetId") ?: return null
        val quantity = document.getLong("onHand")?.takeIf { it >= 0 } ?: return null
        val revision = document.getLong("revision")?.takeIf { it >= 0 } ?: return null
        val operationId = document.getString("operationId") ?: return null
        val designationId = document.getString("allocationDesignationId")
        val allocated = document.getLong("allocatedQuantity")
        if ((designationId == null) != (allocated == null) || (allocated != null && (allocated < 0 || allocated > quantity)) ||
            (allocated != null && allocated > 0 && designationId.isNullOrBlank())
        ) return null
        return RemoteStock(dataset, quantity, revision, operationId, designationId, allocated)
    }

    private fun authorized(uid: String, sessionCurrent: () -> Boolean) =
        auth.currentUser?.uid == uid && sessionCurrent()

    private suspend fun retry(error: Throwable): Boolean {
        if (error !is FirebaseFirestoreException) return false
        delay(RETRY_DELAY)
        return true
    }

    private data class RemoteStock(val datasetId: String, val quantity: Long, val revision: Long,
        val operationId: String, val allocationDesignationId: String?, val allocatedQuantity: Long?)
    private data class RemoteSale(val datasetId: String, val payload: String, val stockLines: Map<String, Map<String, Any>>)
    private data class RemoteOperation(val datasetId: String, val actorUid: String, val kind: String,
        val productId: String, val payloadJson: String, val beforeBalance: Long, val resultBalance: Long)
    private data class SaleLineInput(val productId: String, val quantity: Long)
    private data class StockResult(val balance: Long, val revision: Long,
        val allocationDesignationId: String = "", val allocatedQuantity: Long = 0)
    private sealed interface SaleUploadResult {
        data class Confirmed(val balances: Map<String, StockResult>, val saleLines: Map<String, Map<String, Any>>,
            val payload: String) : SaleUploadResult
        data class Conflict(val reason: String, val balances: Map<String, StockResult>) : SaleUploadResult
    }
    private sealed interface UploadResult {
        data class Confirmed(val balance: Long, val revision: Long) : UploadResult
        data class Conflict(val reason: String, val balance: Long) : UploadResult
    }

    private companion object {
        const val RETRY_DELAY = 15_000L
        const val MAX_BALANCES_PER_ALLOCATION = 450
    }
}
