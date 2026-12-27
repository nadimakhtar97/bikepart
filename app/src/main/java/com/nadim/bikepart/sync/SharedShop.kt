package com.nadim.bikepart.sync

import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Singleton
internal class SharedShop @Inject constructor(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
) {
    companion object {
        private const val SHOP_ID = "bikepart-shop"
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

}

internal suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        when {
            task.isCanceled -> continuation.cancel()
            task.isSuccessful -> continuation.resume(task.result)
            else -> continuation.resumeWithException(checkNotNull(task.exception))
        }
    }
}
