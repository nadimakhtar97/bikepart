package com.nadim.bikepart.sync

import android.content.Context
import androidx.core.content.edit
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.ListenerRegistration
import com.nadim.bikepart.shop.ShopSnapshot

internal data class ShopMember(
    val uid: String,
    val active: Boolean,
    val role: ShopRole,
    val permissions: Set<ShopPermission>,
    val displayName: String? = null,
    val phone: String? = null,
    val email: String? = null,
) {
    fun membership() = if (active && role != ShopRole.PendingApproval) ShopMembership(uid, role, permissions) else null
}

internal data class ShopAccess(
    val uid: String? = null,
    val membership: ShopMembership? = null,
    val status: Status = Status.Checking,
    val pendingMember: ShopMember? = null,
) {
    enum class Status { Checking, Verified, Offline, Missing, Failed }
}

internal fun ShopSnapshot.visibleTo(membership: ShopMembership?): ShopSnapshot? {
    if (membership == null) return null
    if (membership.role == ShopRole.PendingApproval) return null
    val admin = membership.role == ShopRole.Admin
    val visibleProducts = if (managedPhotoMode && (!admin || managedPhotoEditorUid != membership.uid)) {
        products.map { product ->
            val refs = managedPhotoAccepted[product.id].orEmpty()
            product.copy(photo = refs.firstOrNull(), additionalPhotos = refs.drop(1))
        }
    } else products
    if (admin) return copy(products = visibleProducts, managedPhotoPendingCount = managedPhotoPendingCount.takeIf { managedPhotoEditorUid == membership.uid } ?: 0)
    return copy(
        products = visibleProducts.map { it.copy(buyingPriceRupees = 0,
            photo = it.photo.takeIf { managedPhotoMode }, additionalPhotos = if (managedPhotoMode) it.additionalPhotos else emptyList()) },
        managedPhotoEditorUid = null,
        managedPhotoAccepted = emptyMap(),
        managedPhotoPendingCount = 0,
        openings = openings.mapValues { (_, opening) -> opening.copy(buyingPriceRupees = 0) },
        templates = templates.map { it.copy(catalog = it.catalog.copy(photo = null)) },
        carts = if (membership.allows(ShopPermission.Checkout)) carts else emptyList(),
    )
}

internal interface ShopAccessSubscription : AutoCloseable {
    fun refresh()
}

/** Firestore cache events and local writes cannot establish an offline grant. */
internal class ShopAccessObserver(
    context: Context,
    private val auth: FirebaseAuth,
    private val sharedShop: SharedShop,
    private val onAccess: (ShopAccess) -> Unit,
) : ShopAccessSubscription {
    private val cache = context.getSharedPreferences(OFFLINE_MEMBERSHIPS, Context.MODE_PRIVATE)
    private var uid: String? = null
    private var registration: ListenerRegistration? = null
    private var generation = 0
    private val authListener = FirebaseAuth.AuthStateListener { source ->
        val account = source.currentUser?.uid
        if (uid != account || registration == null) observe(account)
    }

    init {
        auth.addAuthStateListener(authListener)
    }

    override fun refresh() = observe(auth.currentUser?.uid)

    private fun observe(account: String?) {
        registration?.remove()
        registration = null
        val attempt = ++generation
        uid = account
        if (account == null) {
            onAccess(ShopAccess(status = ShopAccess.Status.Missing))
            return
        }
        val cached = readCached(account)
        onAccess(ShopAccess(account, cached, if (cached == null) ShopAccess.Status.Checking else ShopAccess.Status.Offline))
        registration = sharedShop.membershipDocument(account).addSnapshotListener(MetadataChanges.INCLUDE) { document, error ->
            if (attempt != generation || auth.currentUser?.uid != account) return@addSnapshotListener
            if (error != null) {
                val denied = error.code in setOf(
                    FirebaseFirestoreException.Code.PERMISSION_DENIED, FirebaseFirestoreException.Code.UNAUTHENTICATED,
                )
                if (denied) store(account, null)
                val offline = if (denied) null else readCached(account)
                onAccess(ShopAccess(account, offline, if (offline == null) ShopAccess.Status.Failed else ShopAccess.Status.Offline))
            } else if (document != null && !document.metadata.isFromCache && !document.metadata.hasPendingWrites()) {
                val member = sharedShop.member(document)
                val membership = member?.membership()
                val pending = member?.takeIf { it.role == ShopRole.PendingApproval }
                store(account, membership)
                onAccess(
                    ShopAccess(
                        uid = account,
                        membership = membership,
                        status = when {
                            membership != null || pending != null -> ShopAccess.Status.Verified
                            else -> ShopAccess.Status.Missing
                        },
                        pendingMember = pending,
                    )
                )
            } else if (document?.metadata?.isFromCache == true) {
                val membership = readCached(account)
                onAccess(ShopAccess(account, membership, if (membership == null) ShopAccess.Status.Failed else ShopAccess.Status.Offline))
            }
        }
    }

    private fun readCached(account: String): ShopMembership? {
        val entries = cache.getStringSet(account, null) ?: return null
        val role = ShopRole.entries.singleOrNull { "role:${it.name}" in entries }?.takeIf { it != ShopRole.PendingApproval } ?: return null
        val grants = ShopPermission.entries.filterTo(mutableSetOf()) { it.wireName in entries }
        return ShopMembership(account, role, grants)
    }

    private fun store(account: String, membership: ShopMembership?) {
        cache.edit {
            if (membership == null) remove(account)
            else putStringSet(account, membership.permissions.map { it.wireName }.toSet() + "role:${membership.role.name}")
        }
    }

    override fun close() {
        generation++
        registration?.remove()
        auth.removeAuthStateListener(authListener)
    }

    companion object {
        private const val OFFLINE_MEMBERSHIPS = "bikepart_verified_memberships"
    }
}
