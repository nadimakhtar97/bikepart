package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.requireStableId
import java.util.Locale

/** Read-only, authoritative verification. Never adopts a dataset or activates v2. */
internal class ActiveShopProtocol(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
) {
    suspend fun currentSession(
        datasetId: String,
        member: ShopMembership,
        sessionCurrent: () -> Boolean,
    ): LiveSyncSession? {
        if (!sessionCurrent() || auth.currentUser?.uid != member.uid) return null
        val marker = remoteShop.collection("sync").document("live").get(Source.SERVER).awaitResult()
        if (!sessionCurrent() || auth.currentUser?.uid != member.uid || !marker.liveServerConfirmed()) return null
        val epoch = runCatching { readLiveCheckoutFence(marker.data, datasetId)?.epoch }.getOrNull() ?: return null
        val session = LiveSyncSession(datasetId, epoch, member)
        return session.takeIf { verify(it, sessionCurrent) }
    }

    suspend fun verify(session: LiveSyncSession, sessionCurrent: () -> Boolean): Boolean {
        fun current() = sessionCurrent() && auth.currentUser?.uid == session.member.uid
        if (!validSession(session) || !current()) return false
        val allowed = try {
            // Honor the SDK's network-disabled state too: transaction RPCs alone can
            // bypass it. A normal SERVER read must succeed without cache/pending writes.
            val live = remoteShop.collection("sync").document("live")
            if (!markerMatches(live.get(Source.SERVER).awaitResult(), session) || !current()) return false
            // A read-only server transaction sees the marker and membership at one consistent point.
            // No cached grants or writes establish authorization here.
            remoteShop.firestore.runTransaction { transaction ->
                val marker = transaction.get(live)
                val member = transaction.get(remoteShop.collection("members").document(session.member.uid))
                markerMatches(marker, session) && membershipMatches(member, session)
            }.awaitResult()
        } catch (failure: FirebaseFirestoreException) {
            when (failure.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
                FirebaseFirestoreException.Code.UNAUTHENTICATED,
                FirebaseFirestoreException.Code.NOT_FOUND -> false
                else -> throw failure
            }
        }
        return allowed && current()
    }

    /** Read the public stock baseline under the exact active marker and membership. */
    suspend fun stockBaseline(session: LiveSyncSession, sessionCurrent: () -> Boolean): Long? =
        catalogBaseline(session, false, sessionCurrent)

    /** A verified empty first-primary shop needs no legacy migration digest.
     * The separate authority proof and exact stock coverage decide readiness. */
    suspend fun primarySetupCatalogBaseline(session: LiveSyncSession, current: () -> Boolean): Long? =
        catalogBaseline(session, true, current)

    private suspend fun catalogBaseline(session: LiveSyncSession, verifiedPrimary: Boolean,
        sessionCurrent: () -> Boolean): Long? {
        fun current() = sessionCurrent() && auth.currentUser?.uid == session.member.uid
        if (!validSession(session) || !current()) return null
        val baseline = remoteShop.firestore.runTransaction { transaction ->
            val marker = transaction.get(remoteShop.collection("sync").document("live"))
            val member = transaction.get(remoteShop.collection("members").document(session.member.uid))
            val head = transaction.get(remoteShop.collection("liveGenerations").document(session.epoch)
                .collection("head").document("public"))
            if (!markerMatches(marker, session) || !membershipMatches(member, session)) {
                return@runTransaction null
            }
            val revision = liveHeadRevision(head) ?: return@runTransaction null
            // A missing revision counter is valid for a verified migration that seeded
            // accepted catalog records without publishing any edit commits.
            if (revision == 0L && !verifiedPrimary && !(marker.getString("activationId")?.isNotBlank() == true &&
                    marker.getString("seedDigest") != null && marker.getString("parityDigest") != null)) {
                return@runTransaction null
            }
            revision
        }.awaitResult()
        return baseline.takeIf { current() }
    }

    internal fun markerMatches(document: DocumentSnapshot, session: LiveSyncSession): Boolean {
        if (!document.liveServerConfirmed()) return false
        val fields = document.data ?: return false
        return runCatching { readLiveCheckoutFence(fields, session.datasetId) }.getOrNull()
            ?.epoch == session.epoch
    }

    internal fun membershipMatches(document: DocumentSnapshot, session: LiveSyncSession): Boolean {
        if (!document.liveServerConfirmed() || document.id != session.member.uid) return false
        val fields = document.data ?: return false
        val permissions = fields["permissions"] as? List<*> ?: return false
        val granted = memberGrants(permissions)
        return fields["active"] == true && fields["role"] == session.member.role.name.lowercase(Locale.ROOT) &&
            granted != null && granted == session.member.permissions
    }

    private fun validSession(session: LiveSyncSession): Boolean = runCatching {
        requireStableId(session.datasetId)
        requireStableId(session.epoch)
        require(session.member.uid.isNotBlank() && '/' !in session.member.uid)
        require(remoteShop.parent.id == "shops" && remoteShop.path.split('/').size == 2)
    }.isSuccess
}

/**
 * Parses wire permission names the same way the membership readers do: unmatched names
 * (including legacy empty placeholders) grant nothing. Duplicate or non-string entries
 * make the document invalid.
 */
internal fun memberGrants(permissions: List<*>): Set<ShopPermission>? {
    if (permissions.any { it !is String }) return null
    if (permissions.distinct().size != permissions.size) return null
    return permissions.mapNotNull { name ->
        ShopPermission.entries.firstOrNull { it.wireName == name }
    }.toSet()
}

internal fun DocumentSnapshot.liveServerConfirmed() = exists() && !metadata.isFromCache && !metadata.hasPendingWrites()


internal fun liveHeadRevision(document: DocumentSnapshot): Long? {
    if (document.metadata.isFromCache || document.metadata.hasPendingWrites()) return null
    if (!document.exists()) return 0L
    val value = document.get("revision")
    require(value is Long && value in 1..9_007_199_254_740_991L) { "invalid-live-head" }
    return value
}
