package com.nadim.bikepart.sync

import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.ShopSnapshot
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Each catalog document contains only fields readable by every active shop member. */
internal data class SharedProduct(
    val title: String,
    val sku: String,
    val priceRupees: Long,
    val onHand: Long,
    val locationNames: List<String>,
)

internal object SharedShop {
    private const val SHOP_ID = "bikepart-shop"
    private const val IMPORT_BATCH_SIZE = 8
    const val PAGE_SIZE = 50L

    private fun shop() = FirebaseFirestore.getInstance().collection("shops").document(SHOP_ID)

    fun getMembership(uid: String) = shop().collection("members").document(uid).get(Source.SERVER)

    fun getCatalogImport() = catalogImport().get(Source.SERVER)

    private fun catalogImport() = shop().collection("imports").document("initialCatalog")

    fun initialCatalog(snapshot: ShopSnapshot): Map<String, SharedProduct> {
        val locations = snapshot.locations.associate { it.id to it.name }
        return snapshot.products.filterNot { it.archived }.sortedBy { it.id }.associate { product ->
            product.id to SharedProduct(
                product.title,
                product.sku,
                product.priceRupees,
                product.quantity,
                product.locationIds.mapNotNull(locations::get).sorted(),
            )
        }
    }

    suspend fun publishInitialCatalog(uid: String, snapshot: ShopSnapshot, progress: (Int) -> Unit) {
        val products = initialCatalog(snapshot)
        require(products.isNotEmpty())
        val signature = JSONArray()
        products.forEach { (id, product) -> signature.put(JSONArray().put(id).put(product.title)
            .put(product.sku).put(product.priceRupees).put(product.onHand).put(JSONArray(product.locationNames))) }
        val fingerprint = LocalBackup.hash(signature.toString().toByteArray(Charsets.UTF_8))
        val marker = catalogImport()
        val catalog = shop().collection("catalog")
        val store = FirebaseFirestore.getInstance()

        check(FirebaseAuth.getInstance().currentUser?.uid == uid)
        val finished = store.runTransaction { transaction ->
            val existing = transaction.get(marker)
            if (existing.exists()) {
                if (existing.getBoolean("complete") == true) return@runTransaction true
                requireMatchingImport(existing, snapshot.datasetId, fingerprint)
            } else {
                transaction.set(marker, mapOf(
                    "datasetId" to snapshot.datasetId,
                    "fingerprint" to fingerprint,
                    "complete" to false,
                ))
            }
            false
        }.awaitResult()
        if (finished) return

        var saved = 0
        for (page in products.entries.chunked(IMPORT_BATCH_SIZE)) {
            check(FirebaseAuth.getInstance().currentUser?.uid == uid)
            store.runTransaction { transaction ->
                val existing = transaction.get(marker)
                if (existing.getBoolean("complete") != true) {
                    requireMatchingImport(existing, snapshot.datasetId, fingerprint)
                    val records = page.map { (id, product) -> transaction.get(catalog.document(id)) to product }
                    for ((record, product) in records) {
                        if (record.exists()) {
                            if (product(record) != product) throw CatalogImportConflict()
                        } else {
                            transaction.set(record.reference, mapOf(
                                "title" to product.title, "sku" to product.sku, "priceRupees" to product.priceRupees,
                                "onHand" to product.onHand, "locationNames" to product.locationNames,
                            ))
                        }
                    }
                }
            }.awaitResult()
            saved += page.size
            progress(saved)
        }
        check(FirebaseAuth.getInstance().currentUser?.uid == uid)
        store.runTransaction { transaction ->
            val existing = transaction.get(marker)
            if (existing.getBoolean("complete") != true) {
                requireMatchingImport(existing, snapshot.datasetId, fingerprint)
                transaction.update(marker, "complete", true)
            }
        }.awaitResult()
    }

    private fun requireMatchingImport(document: DocumentSnapshot, datasetId: String, fingerprint: String) {
        if (document.getString("datasetId") != datasetId || document.getString("fingerprint") != fingerprint) {
            throw CatalogImportConflict()
        }
    }

    fun activeRole(document: DocumentSnapshot?): ShopRole? {
        if (document?.get("active") != true) return null
        return when (document.get("role")) {
            "admin" -> ShopRole.Admin
            "owner" -> ShopRole.Owner
            "staff" -> ShopRole.Staff
            else -> null
        }
    }

    fun catalogQuery(after: String?) = shop().collection("catalog")
        .orderBy(FieldPath.documentId())
        .let { query -> if (after == null) query else query.startAfter(after) }
        .limit(PAGE_SIZE)

    fun product(document: DocumentSnapshot): SharedProduct {
        val title = document.get("title") as? String
        val sku = document.get("sku") as? String
        val price = document.get("priceRupees") as? Long
        val stock = document.get("onHand") as? Long
        val locations = document.get("locationNames") as? List<*>
        require(!title.isNullOrBlank() && !sku.isNullOrBlank() && price != null && price >= 0 &&
            stock != null && stock >= 0 && locations != null && locations.all { it is String })
        return SharedProduct(title, sku, price, stock, locations.filterIsInstance<String>())
    }
}

internal class CatalogImportConflict : IllegalStateException()

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        when {
            task.isCanceled -> continuation.cancel()
            task.isSuccessful -> continuation.resume(task.result)
            else -> continuation.resumeWithException(checkNotNull(task.exception))
        }
    }
}
