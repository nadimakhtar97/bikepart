package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestoreException
import java.util.Locale

/** Resolves the one configured shop's active dataset for [member] (server-confirmed only). */
internal class VerifiedShopReader(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
) {
    /**
     * Read the active marker and membership in one server transaction so the dataset and
     * epoch belong to the same view as the member's role and permissions. Discard the result
     * if the signed-in user or session changed while the read was in flight.
     */
    suspend fun verifiedShop(member: ShopMembership, sessionCurrent: () -> Boolean): VerifiedShop? {
        fun current() = sessionCurrent() && auth.currentUser?.uid == member.uid
        if (!current()) return null
        val live = remoteShop.collection("sync").document("live")
        val memberRef = remoteShop.collection("members").document(member.uid)
        val verified = try {
            remoteShop.firestore.runTransaction { tx ->
                val marker = tx.get(live)
                val membership = tx.get(memberRef)
                if (!marker.liveServerConfirmed() || !membership.liveServerConfirmed()) return@runTransaction null
                val datasetId = marker.getString("datasetId") ?: return@runTransaction null
                val checked = runCatching { readLiveCheckoutFence(marker.data, datasetId) }.getOrNull()
                    ?: return@runTransaction null
                if (!ActiveShopProtocol(remoteShop, auth).membershipMatches(
                        membership, LiveSyncSession(datasetId, checked.epoch, member))) {
                    return@runTransaction null
                }
                VerifiedShop(datasetId, checked.epoch)
            }.awaitResult()
        } catch (e: FirebaseFirestoreException) {
            when (e.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
                FirebaseFirestoreException.Code.UNAUTHENTICATED,
                FirebaseFirestoreException.Code.NOT_FOUND -> null
                else -> throw e
            }
        }
        return verified.takeIf { current() }
    }
}

/**
 * Pure decision seam (JVM-testable): marker + membership field maps, as read inside
 * one server transaction, decide the verified shop. Mirrors
 * `ActiveShopProtocol.membershipMatches` field checks and
 * `readLiveCheckoutFence` marker validation exactly.
 */
internal fun verifiedShopFrom(
    marker: Map<String, Any>?,
    memberDoc: Map<String, Any>?,
    memberUid: String,
    member: ShopMembership,
): VerifiedShop? {
    if (marker == null || memberDoc == null) return null
    val datasetId = marker["datasetId"] as? String ?: return null
    val fence = runCatching { readLiveCheckoutFence(marker, datasetId) }.getOrNull() ?: return null
    val permissions = memberDoc["permissions"] as? List<*> ?: return null
    val granted = memberGrants(permissions) ?: return null
    val matches = memberDoc["active"] == true &&
        memberDoc["role"] == member.role.name.lowercase(Locale.ROOT) &&
        granted == member.permissions &&
        memberUid == member.uid
    return if (matches) VerifiedShop(datasetId, fence.epoch) else null
}
