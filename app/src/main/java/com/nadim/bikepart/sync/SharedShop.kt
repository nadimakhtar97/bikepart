package com.nadim.bikepart.sync

import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.ShopSnapshot
import javax.inject.Inject
import javax.inject.Singleton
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

@Singleton
internal class SharedShop @Inject constructor(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
) {
    companion object {
        private const val SHOP_ID = "bikepart-shop"
        private const val IMPORT_BATCH_SIZE = 8
        const val PAGE_SIZE = 50L
    }

    fun shop() = firestore.collection("shops").document(SHOP_ID)

    fun membershipDocument(uid: String) = shop().collection("members").document(uid)

    fun memberships() = shop().collection("members").get(Source.SERVER)

    suspend fun updateMembership(actorUid: String, current: ShopMember, updated: ShopMember) {
        require(current.uid != actorUid && updated.uid == current.uid &&
            (updated.role == current.role || current.role == ShopRole.PendingApproval))
        check(auth.currentUser?.uid == actorUid)
        val target = membershipDocument(current.uid)
        firestore.runShopTransaction { transaction ->
            check(auth.currentUser?.uid == actorUid)
            check(member(transaction.get(target)) == current)
            transaction.update(target, mapOf(
                "active" to updated.active,
                "role" to updated.role.wireName,
                "permissions" to updated.permissions.map { it.wireName },
            ))
        }.awaitResult()
    }

    suspend fun submitPendingProfile(uid: String, displayName: String, phone: String, email: String) {
        require(uid.isNotBlank() && displayName.isNotBlank() && phone.isNotBlank() && email.isNotBlank())
        check(auth.currentUser?.uid == uid)
        val target = membershipDocument(uid)
        firestore.runShopTransaction { transaction ->
            check(auth.currentUser?.uid == uid)
            check(!transaction.get(target).exists()) { "Member profile already exists" }
            transaction.set(target, mapOf(
                "active" to false,
                "role" to ShopRole.PendingApproval.wireName,
                "permissions" to emptyList<String>(),
                "displayName" to displayName,
                "phone" to phone,
                "email" to email,
                "createdAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
            ))
        }.awaitResult()
    }

    fun member(document: DocumentSnapshot): ShopMember? {
        val active = document.get("active") as? Boolean ?: return null
        val role = ShopRole.entries.firstOrNull { it.wireName == document.get("role") } ?: return null
        val names = document.get("permissions") as? List<*> ?: return null
        val grants = ShopPermission.entries.filterTo(mutableSetOf()) { it.wireName in names }
        return ShopMember(
            uid = document.id,
            active = active,
            role = role,
            permissions = grants,
            // `as? String` (not getString, which throws) keeps a malformed profile field
            // from breaking an otherwise valid legacy member document.
            displayName = document.get("displayName") as? String,
            phone = document.get("phone") as? String,
            email = document.get("email") as? String,
        )
    }

    fun cutoverDocument() = shop().collection("roomCatalog").document("cutover")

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

        check(auth.currentUser?.uid == uid)
        val finished = firestore.runShopTransaction { transaction ->
            val existing = transaction.get(marker)
            if (existing.exists()) {
                if (existing.getBoolean("complete") == true) return@runShopTransaction true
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
            check(auth.currentUser?.uid == uid)
            firestore.runShopTransaction { transaction ->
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
        check(auth.currentUser?.uid == uid)
        firestore.runShopTransaction { transaction ->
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

internal suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        when {
            task.isCanceled -> continuation.cancel()
            task.isSuccessful -> continuation.resume(task.result)
            else -> continuation.resumeWithException(checkNotNull(task.exception))
        }
    }
}
