package com.nadim.bikepart.sync

import android.database.SQLException

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.nadim.bikepart.shop.ConfirmedSellingPrice
import com.nadim.bikepart.shop.SellingPriceEdit
import com.nadim.bikepart.shop.SellingPriceResolution
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopValidation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch

/** The marker enables sync for one shared Room dataset after explicit setup. */
internal class SellingPriceSync(
    private val shopDocument: DocumentReference,
    private val auth: FirebaseAuth,
) {
    private val catalog = shopDocument.collection("catalog")

    private companion object {
        const val RETRY_DELAY = 15_000L
    }

    suspend fun run(shop: Shop, membership: ShopMembership, sessionCurrent: () -> Boolean = { true }) {
        fun active() = sessionCurrent() && isSignedIn(membership.uid)
        if (!active()) return
        val datasetId = shop.snapshot().datasetId
        callbackFlow {
            val listener = shopDocument.collection("sync").document("sellingPrices").addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) close(error)
                else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                    trySend(snapshot.getString("datasetId"))
                }
            }
            awaitClose { listener.remove() }
        }.retryWhen { cause, _ -> retry(cause) }
            .map { it == datasetId }
            .distinctUntilChanged()
            .collectLatest { enabled ->
                if (enabled && active()) coroutineScope {
                    launch { receivePrices(shop, ::active) }
                    if (membership.allows(ShopPermission.EditProducts)) {
                        launch { drainEdits(shop, membership.uid, datasetId, ::active) }
                    }
                }
            }
    }

    private suspend fun receivePrices(shop: Shop, active: () -> Boolean) {
        confirmedSnapshots(catalog.whereGreaterThan("priceVersion", 0))
            .retryWhen { cause, _ -> retry(cause) }
            .collectLatest { documents ->
                var remaining = documents.mapNotNull(::confirmedPrice)
                while (remaining.isNotEmpty() && active()) {
                    remaining = remaining.filterNot { price -> apply(shop, price, active) }
                    if (remaining.isNotEmpty()) delay(RETRY_DELAY)
                }
            }
    }

    private fun confirmedSnapshots(query: Query) = callbackFlow {
        val listener = query.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null) close(error)
            else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
                trySend(snapshot.documents)
            }
        }
        awaitClose { listener.remove() }
    }

    private suspend fun drainEdits(shop: Shop, uid: String, datasetId: String, active: () -> Boolean) {
        shop.observeSellingPriceEdits(uid).distinctUntilChanged().collectLatest { edits ->
            while (edits.isNotEmpty() && active()) {
                val blockedProducts = mutableSetOf<String>()
                for (edit in edits) {
                    if (edit.productId in blockedProducts) continue
                    val result = try {
                        upload(uid, datasetId, edit, active)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: FirebaseFirestoreException) {
                        null
                    }
                    if (!active()) return@collectLatest
                    if (result == null || !apply(shop, result.first, active, result.second)) blockedProducts += edit.productId
                }
                delay(RETRY_DELAY)
            }
        }
    }

    private suspend fun apply(shop: Shop, price: ConfirmedSellingPrice, active: () -> Boolean, resolution: SellingPriceResolution? = null): Boolean =
        try {
            shop.applyConfirmedSellingPrice(price, resolution, active)
            true
        } catch (_: ShopValidation) {
            // A confirmed price must still keep local unfinished carts representable.
            false
        } catch (_: SQLException) {
            // The Room transaction rolled back. Keep the operation for retry.
            false
        }

    suspend fun upload(uid: String, datasetId: String, edit: SellingPriceEdit,
        sessionCurrent: () -> Boolean = { true },
    ): Pair<ConfirmedSellingPrice, SellingPriceResolution>? {
        val receipt = shopDocument.collection("priceEdits").document(edit.operationId)
        val product = catalog.document(edit.productId)
        return product.firestore.runShopTransaction { transaction ->
            if (!isSignedIn(uid) || !sessionCurrent()) return@runShopTransaction null
            val savedReceipt = transaction.get(receipt)
            val current = confirmedPrice(transaction.get(product)) ?: return@runShopTransaction null
            if (current.sku != edit.sku) return@runShopTransaction null

            val payload = mapOf(
                "actorUid" to uid, "datasetId" to datasetId, "productId" to edit.productId, "sku" to edit.sku,
                "basePriceRupees" to edit.basePriceRupees, "baseOperationId" to edit.baseOperationId,
                "priceRupees" to edit.priceRupees,
            )
            if (savedReceipt.exists()) {
                // The original response may have been lost. Reuse its outcome
                // and return the current product, including any subsequent edit.
                val outcome = savedReceipt.getString("outcome")
                if (savedReceipt.data?.filterKeys { it != "outcome" } != payload ||
                    outcome !in setOf("conflict", "confirmed")
                ) return@runShopTransaction null
                return@runShopTransaction current to SellingPriceResolution(edit.operationId, outcome == "conflict")
            }

            val conflict = edit.basePriceRupees != current.priceRupees || edit.baseOperationId != current.operationId
            val confirmed = if (conflict) current else current.copy(
                priceRupees = edit.priceRupees, version = Math.addExact(current.version, 1), operationId = edit.operationId,
            )
            transaction.set(receipt, payload + ("outcome" to if (conflict) "conflict" else "confirmed"))
            if (!conflict) transaction.update(product, mapOf(
                "priceRupees" to confirmed.priceRupees,
                "priceVersion" to confirmed.version,
                "priceOperationId" to confirmed.operationId,
            ))
            confirmed to SellingPriceResolution(edit.operationId, conflict)
        }.awaitResult()
    }

    private fun confirmedPrice(document: DocumentSnapshot): ConfirmedSellingPrice? {
        val sku = document.get("sku") as? String ?: return null
        val price = (document.get("priceRupees") as? Long)?.takeIf { it >= 0 } ?: return null
        val version = document.get("priceVersion") as? Long ?: 0L
        val operationId = document.get("priceOperationId") as? String ?: ""
        if (version < 0 || (version == 0L) != operationId.isEmpty()) return null
        return ConfirmedSellingPrice(document.id, sku, price, version, operationId)
    }

    private fun isSignedIn(uid: String) = auth.currentUser?.uid == uid

    private suspend fun retry(cause: Throwable): Boolean {
        if (cause !is FirebaseFirestoreException) return false
        delay(RETRY_DELAY)
        return true
    }
}
