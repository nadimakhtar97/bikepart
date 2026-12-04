package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.ConfirmedStockUpdate
import com.nadim.bikepart.shop.ONLINE_CHECKOUT_ATTEMPT
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.SaleStockNotReady
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.StockSyncOutboxRow
import com.nadim.bikepart.shop.affectedProducts
import com.nadim.bikepart.shop.checkoutProductIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import org.json.JSONObject

internal data class OfflineSaleReview(
    val saleId: String,
    val actorUid: String,
    val datasetId: String,
    val payloadJson: String,
)

internal data class StockSyncAdminState(
    val activeDesignationId: String? = null,
    val offlineSaleReviews: List<OfflineSaleReview> = emptyList(),
)

/** Shares stock movements while Room remains the UI's source of truth. */
internal class StockSync(
    private val shopDocument: DocumentReference,
    private val auth: FirebaseAuth,
    private val stagedCheckout: StagedStockCheckout = StagedStockCheckout(shopDocument),
    private val offlineDevice: OfflineCheckoutDevice? = null,
) {
    private val balances = shopDocument.collection("stockBalances")
    private val operations = shopDocument.collection("stockOperations")
    private val sales = shopDocument.collection("sales")
    private val offlineReviews = shopDocument.collection("offlineSaleReviews")
    private val offlineDesignation = shopDocument.collection("offlineCheckout").document("current")

    /** Reassign the shared offline allowance only after the Admin confirms any previous phone was reconciled. */
    suspend fun assignOfflineAllocation(datasetId: String, designationId: String,
        quantities: Map<String, Long>, confirmReplacement: Boolean = false) {
        require(designationId.matches(Regex("[0-9a-f]{64}")) && quantities.values.all { it >= 0 })
        val uid = auth.currentUser?.uid ?: error("Sign in as an Admin to allocate offline stock")
        require(offlineReviews.whereEqualTo("state", "pending").limit(1).get(Source.SERVER).awaitResult().isEmpty) {
            "Review offline sales before changing the allocation"
        }
        val documents = balances.get(Source.SERVER).awaitResult().documents
        require(documents.isNotEmpty() && documents.size <= MAX_BALANCES_PER_ALLOCATION)
        require(quantities.keys.all { id -> documents.any { it.id == id } })
        for (document in documents) {
            if (document.get("checkoutHold") != null && !stagedCheckout.settleHead(document.id)) {
                throw CheckoutStockHeld()
            }
        }
        val references = documents.associate { it.id to balances.document(it.id) }
        val designationReference = shopDocument.collection("offlineCheckout").document("current")
        shopDocument.firestore.runShopTransaction { transaction ->
            check(auth.currentUser?.uid == uid) { "Account changed while allocating stock" }
            val activeDataset = transaction.get(shopDocument.collection("roomCatalog").document("active")).getString("datasetId")
            require(activeDataset == datasetId) { "The shared catalog changed. Refresh and try again." }
            val active = transaction.get(offlineDesignation)
            require(active.getString("designationId").isNullOrBlank()
                || active.getString("designationId") == designationId
            ) { "Retire the lost phone designation before assigning a replacement" }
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
            transaction.set(designationReference, mapOf(
                "datasetId" to datasetId,
                "designationId" to designationId,
            ))
            for ((productId, reference) in references) {
                val head = heads.getValue(productId)
                require(head.exists() && head.getString("datasetId") == datasetId) { "Stock head is missing for $productId" }
                if (head.get("checkoutHold") != null) throw CheckoutStockHeld()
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

    suspend fun submitRevokedOfflineSales(shop: Shop, actorUid: String,
        sessionCurrent: () -> Boolean = { true }) {
        if (auth.currentUser?.uid != actorUid || !sessionCurrent()) return
        for (row in shop.stockSyncOutbox().filter { it.kind == "sale" && it.actorUid == actorUid }) {
            if (row.conflict == "awaiting-admin-review") continue
            val submitted = try {
                stagedCheckout.submitOfflineSaleForReview(row, offlineDevice)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (submitted && sessionCurrent()) {
                shop.markStockSyncConflict(row.operationId, "awaiting-admin-review", -1)
            }
        }
    }

    suspend fun retireOfflineCheckout(datasetId: String, reconciliationConfirmed: Boolean) {
        require(reconciliationConfirmed) { "Reconcile offline receipts and physical stock before retiring the phone" }
        val uid = auth.currentUser?.uid ?: error("Sign in as an Admin to retire the offline phone")
        require(offlineReviews.whereEqualTo("state", "pending").limit(1).get(Source.SERVER).awaitResult().isEmpty) {
            "Review pending offline sales before retiring this phone"
        }
        shopDocument.firestore.runShopTransaction { transaction ->
            check(auth.currentUser?.uid == uid) { "Account changed while retiring the offline phone" }
            val activeDataset = transaction.get(shopDocument.collection("roomCatalog").document("active")).getString("datasetId")
            require(activeDataset == datasetId) { "The shared catalog changed. Refresh and try again." }
            val current = transaction.get(offlineDesignation)
            require(current.getString("datasetId") == datasetId && !current.getString("designationId").isNullOrBlank()) {
                "There is no active offline phone to retire"
            }
            transaction.update(offlineDesignation, mapOf(
                "designationId" to "",
                "retiredBy" to uid,
                "retiredAt" to FieldValue.serverTimestamp(),
            ))
        }.awaitResult()
    }

    fun observeAdminState() = callbackFlow {
        var designationId: String? = null
        var pendingReviews = emptyList<OfflineSaleReview>()
        fun publish() { trySend(StockSyncAdminState(designationId, pendingReviews)) }
        val designationListener = offlineDesignation.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null) close(error)
            else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                designationId = snapshot.getString("designationId").orEmpty()
                publish()
            }
        }
        val reviewListener = offlineReviews.whereEqualTo("state", "pending")
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) close(error)
                else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                    pendingReviews = snapshot.documents.mapNotNull { document ->
                        val actor = document.getString("actorUid") ?: return@mapNotNull null
                        val dataset = document.getString("datasetId") ?: return@mapNotNull null
                        val payload = document.getString("payloadJson") ?: return@mapNotNull null
                        OfflineSaleReview(document.id, actor, dataset, payload)
                    }
                    publish()
                }
            }
        awaitClose { designationListener.remove(); reviewListener.remove() }
    }

    suspend fun reconcileOfflineSale(shop: Shop, saleId: String, reviewerUid: String,
        sessionCurrent: () -> Boolean = { true }) {
        check(auth.currentUser?.uid == reviewerUid && sessionCurrent()) { "Admin session changed during reconciliation" }
        val review = offlineReviews.document(saleId).get(Source.SERVER).awaitResult()
        check(review.exists() && review.getString("state") == "pending") { "Offline sale is no longer awaiting review" }
        val datasetId = requireNotNull(review.getString("datasetId"))
        check(datasetId == shop.snapshot().datasetId) { "The offline sale belongs to another shop dataset" }
        val actorUid = requireNotNull(review.getString("actorUid"))
        val payload = requireNotNull(review.getString("payloadJson"))
        val salePayload = JSONObject(payload)
        check(salePayload.getString("saleId") == saleId) { "Offline receipt identity does not match" }
        val productIds = checkoutProductIds(salePayload)
        val firstProduct = productIds.firstOrNull() ?: error("The offline sale has no product lines")
        val row = StockSyncOutboxRow(
            operationId = saleId,
            productId = firstProduct,
            actorUid = actorUid,
            datasetId = datasetId,
            kind = "sale",
            payload = payload,
            revision = 0,
        )
        when (val result = stagedCheckout.upload(row, online = false,
            reconciliationId = saleId, reviewerUid = reviewerUid)) {
            is SaleUploadResult.Conflict -> error("The sale could not be reconciled: ${result.reason}")
            is SaleUploadResult.Confirmed -> {
                check(sessionCurrent()) { "Admin session changed during reconciliation" }
                check(shop.applyConfirmedSale(datasetId, result.payload, result.saleLines,
                    sessionCurrent, settleStock = true, acknowledgeQueuedSale = true)) {
                    "The sale was recorded, but Room is still waiting for the confirmed stock"
                }
            }
        }
    }

    suspend fun run(shop: Shop, membership: ShopMembership, sessionCurrent: () -> Boolean = { true }) {
        shop.observeCatalogReady().first { it }
        val datasetId = shop.snapshot().datasetId
        if (datasetId.isBlank() || !authorized(membership.uid, sessionCurrent)) return
        coroutineScope {
            launch { receive(shop, datasetId, membership.uid, sessionCurrent) }
            if (membership.allows(ShopPermission.ReadSales) || membership.allows(ShopPermission.Checkout)) {
                launch { receiveSales(shop, membership, datasetId, sessionCurrent) }
            }
            if (membership.role == ShopRole.Admin) launch { receiveOperations(shop, datasetId, sessionCurrent) }
            launch { drain(shop, membership.uid, datasetId, sessionCurrent) }
        }
    }

    private suspend fun drain(shop: Shop, uid: String, datasetId: String, sessionCurrent: () -> Boolean) {
        shop.observeStockSyncOutbox().retryWhen { error, _ -> retry(error) }.collectLatest { rows ->
            val activeRows = rows.filter { it.datasetId == datasetId }
            do {
                var retryPending = false
                val blockedProducts = mutableSetOf<String>()
                for (row in activeRows) {
                    if (!authorized(uid, sessionCurrent)) return@collectLatest
                    val affectedProducts = row.affectedProducts()
                    if (row.kind == ONLINE_CHECKOUT_ATTEMPT || row.conflict != null ||
                        affectedProducts.any { it in blockedProducts }
                    ) {
                        blockedProducts += affectedProducts
                        continue
                    }
                    if (row.actorUid != uid) {
                        blockedProducts += affectedProducts
                        continue
                    }
                    try {
                        if (row.kind == "sale") {
                            when (val result = retryAfterPermissionRace { stagedCheckout.upload(row, online = false, offlineDevice = offlineDevice) }) {
                                is SaleUploadResult.Confirmed -> {
                                    val applied = shop.applyConfirmedSale(datasetId, result.payload, result.saleLines,
                                        sessionCurrent, settleStock = true, acknowledgeQueuedSale = true)
                                    if (!applied) {
                                        retryPending = true
                                        blockedProducts += affectedProducts
                                    }
                                }
                                is SaleUploadResult.Conflict -> {
                                    shop.markStockSyncConflict(row.operationId, result.reason, -1)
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
                    } catch (_: CheckoutStockHeld) {
                        retryPending = true
                        blockedProducts += affectedProducts
                    } catch (_: SaleStockNotReady) {
                        retryPending = true
                        blockedProducts += affectedProducts
                    } catch (error: FirebaseFirestoreException) {
                        if (error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                            val payload = runCatching { JSONObject(row.payload) }.getOrNull()
                            val reviewSubmitted = row.kind == "sale" && !payload?.optString("designationId").isNullOrBlank()
                                && runCatching { stagedCheckout.submitOfflineSaleForReview(row, offlineDevice) }.getOrDefault(false)
                            shop.markStockSyncConflict(row.operationId,
                                if (reviewSubmitted) "awaiting-admin-review" else "permission-revoked", -1)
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
            .combine(stagedCheckout.observePendingAttempts().retryWhen { error, _ -> retry(error) }) { documents, pending ->
                documents to pending
            }
            .combine(shop.observeStockSyncOutbox()) { reading, _ -> reading }
            .combine(shop.snapshots.map { snapshot -> snapshot.products.map { it.id }.toSet() }.distinctUntilChanged()) { reading, _ ->
                reading
            }
            .collectLatest { (documents, pending) ->
                val current = { authorized(uid, sessionCurrent) }
                if (!current()) return@collectLatest
                try {
                    val groups = stagedCheckout.readCommittedCheckouts(documents, pending)
                        .filter { it.firstOrNull()?.datasetId == datasetId }
                    val stockHeads = documents.mapNotNull(::readBalance)
                        .filter { it.datasetId == datasetId }.associateBy { it.productId }
                    val stagedProducts = groups.flatten().mapTo(mutableSetOf()) { it.productId }
                    shop.applyConfirmedStockUpdates(stockHeads.values.filter { it.productId !in stagedProducts }, current)
                    for (group in groups) {
                        val latest = group.map { line ->
                            stockHeads[line.productId]?.takeIf { it.revision >= line.revision } ?: line
                        }
                        try {
                            shop.applyConfirmedStockUpdates(latest, current, atomic = true)
                        } catch (_: SaleStockNotReady) {
                            // Keep this sale together until its Room products and stock are ready.
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Leave unapplicable stock for the next server snapshot.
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
                        settleStock = onlineCheckout || remote.stockLines.values.all { it.containsKey("allocationDesignationAfter") },
                        acknowledgeQueuedSale = true)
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
        return shopDocument.firestore.runShopTransaction { transaction ->
            if (transaction.get(reference).exists()) return@runShopTransaction true
            val catalog = transaction.get(active)
            if (catalog.getString("datasetId") != datasetId) return@runShopTransaction false
            val generation = catalog.getString("generation") ?: return@runShopTransaction false
            val product = transaction.get(shopDocument.collection("roomCatalogEdits").document(generation)
                .collection("records").document("products-$productId"))
            val opening = product.getLong("row.quantity") ?: return@runShopTransaction false
            if (product.getBoolean("row.archived") != false) return@runShopTransaction false
            transaction.set(reference, mapOf("datasetId" to datasetId, "onHand" to opening,
                "revision" to 0L, "operationId" to "", "allocationDesignationId" to "", "allocatedQuantity" to 0L))
            true
        }.awaitResult()
    }

    private suspend fun upload(row: StockSyncOutboxRow): UploadResult = try {
        uploadMovement(row)
    } catch (held: CheckoutStockHeld) {
        if (!stagedCheckout.settleHead(row.productId)) throw held
        uploadMovement(row)
    }

    private suspend fun uploadMovement(row: StockSyncOutboxRow): UploadResult {
        val balanceRef = balances.document(row.productId)
        val receiptRef = operations.document(row.operationId)
        val payload = JSONObject(row.payload)
        return balanceRef.firestore.runShopTransaction { transaction ->
            val saved = transaction.get(receiptRef)
            val current = transaction.get(balanceRef)
            if (saved.exists()) {
                if (saved.getString("actorUid") != row.actorUid || saved.getString("datasetId") != row.datasetId ||
                    saved.getString("productId") != row.productId || saved.getString("kind") != row.kind ||
                    saved.getString("payloadJson") != row.payload
                ) return@runShopTransaction UploadResult.Conflict("operation-id-reused", balance(current, payload))
                val outcome = saved.getString("outcome")
                val latestBalance = balance(current, payload)
                val latestRevision = current.getLong("revision") ?: 0
                if (outcome == "conflict") return@runShopTransaction UploadResult.Conflict(
                    saved.getString("conflict") ?: "stock-changed", latestBalance,
                )
                return@runShopTransaction UploadResult.Confirmed(latestBalance, latestRevision)
            }

            if (!current.exists()) return@runShopTransaction UploadResult.Conflict("missing-stock-head", -1)
            if (current.get("checkoutHold") != null) throw CheckoutStockHeld()
            if (current.getString("datasetId") != row.datasetId) return@runShopTransaction UploadResult.Conflict("different-dataset", -1)
            val currentBalance = current.getLong("onHand") ?: return@runShopTransaction UploadResult.Conflict("invalid-stock-head", -1)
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
                    "allocatedQuantity" to allocatedQuantity))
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
            val first = retryAfterPermissionRace { stagedCheckout.upload(draft, online = true, offlineDevice = offlineDevice) }
            val result = if (first is SaleUploadResult.Conflict && first.reason == "missing-stock-head" &&
                checkoutProductIds(JSONObject(draft.payload)).all { initializeStockHead(datasetId, it) }
            ) retryAfterPermissionRace { stagedCheckout.upload(draft, online = true, offlineDevice = offlineDevice) } else first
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



    private fun readSale(document: DocumentSnapshot): RemoteSale? {
        if (!document.exists() || document.getString("outcome") != "confirmed") return null
        val payload = document.checkoutReceiptPayload() ?: return null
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
                if (item is Number || (name == "allocationDesignationAfter" && item is String)) name to item
                else null
            }.toMap()
            if (normalized.keys.containsAll(setOf("quantity", "beforeBalance", "resultBalance", "resultRevision"))) {
                id to normalized
            } else null
        }.toMap()
    }

    private fun balance(document: DocumentSnapshot, payload: JSONObject): Long =
        document.getLong("onHand") ?: payload.optLong("before", -1)

    private fun readBalance(document: DocumentSnapshot): ConfirmedStockUpdate? {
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
        return ConfirmedStockUpdate(dataset, document.id, quantity, revision, operationId, designationId, allocated)
    }

    private fun authorized(uid: String, sessionCurrent: () -> Boolean) =
        auth.currentUser?.uid == uid && sessionCurrent()

    private suspend fun retry(error: Throwable): Boolean {
        if (error !is FirebaseFirestoreException) return false
        delay(RETRY_DELAY)
        return true
    }

    private data class RemoteSale(val datasetId: String, val payload: String, val stockLines: Map<String, Map<String, Any>>)
    private data class RemoteOperation(val datasetId: String, val actorUid: String, val kind: String,
        val productId: String, val payloadJson: String, val beforeBalance: Long, val resultBalance: Long)

    private sealed interface UploadResult {
        data class Confirmed(val balance: Long, val revision: Long) : UploadResult
        data class Conflict(val reason: String, val balance: Long) : UploadResult
    }

    private companion object {
        const val RETRY_DELAY = 15_000L
        const val MAX_BALANCES_PER_ALLOCATION = 450
    }
}
