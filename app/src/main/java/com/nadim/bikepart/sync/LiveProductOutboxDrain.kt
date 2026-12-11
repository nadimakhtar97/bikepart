package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.shop.readLiveProductCapture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/** Explicitly enrolled scalar edits only. No dataset adoption, independent worker, or financial writes. */
internal class LiveProductOutboxDrain(private val remoteShop: DocumentReference, private val auth: FirebaseAuth,
    private val pageFetched: suspend () -> Unit = {},
    private val privatePhotoBlobs: (suspend (Shop, LiveSyncSession, List<LiveRecord>, () -> Boolean) -> PhotoBlobCache)? = null,
) {
    suspend fun enrollExistingProductEdits(shop: Shop, session: LiveSyncSession, sessionCurrent: () -> Boolean): Boolean =
        withAuthorityGuard(session, sessionCurrent) { current -> enrollVerified(shop, session, current) }

    /** Resolves the server-verified active session and binds local held intents through the existing CAS path. */
    suspend fun enrollActiveSession(shop: Shop, member: ShopMembership, sessionCurrent: () -> Boolean): LiveSyncSession? {
        if (!sessionCurrent()) return null
        val datasetId = shop.datasetId()
        if (datasetId.isBlank()) return null
        val session = ActiveShopProtocol(remoteShop, auth).currentSession(datasetId, member, sessionCurrent) ?: return null
        return session.takeIf { enrollExistingProductEdits(shop, it, sessionCurrent) }
    }

    private suspend fun enrollVerified(shop: Shop, session: LiveSyncSession, sessionCurrent: () -> Boolean): Boolean {
        fun current() = sessionCurrent() && auth.currentUser?.uid == session.member.uid
        if (!session.member.allows(ShopPermission.EditProducts) || !current()) return false
        val protocol = ActiveShopProtocol(remoteShop, auth)
        if (!protocol.verify(session, ::current) || !catchUp(shop, session, ::current) ||
            !protocol.verify(session, ::current)) return false
        return shop.enrollLiveProductEdits(remoteShop.path, session, ::current)
    }
    /** True requests recovery/backoff; no independent worker or mutex is created here. */
    suspend fun run(shop: Shop, session: LiveSyncSession, sessionCurrent: () -> Boolean): Boolean =
        withAuthorityGuard(session, sessionCurrent) { current -> drainVerified(shop, session, current) }

    private suspend fun drainVerified(shop: Shop, session: LiveSyncSession, sessionCurrent: () -> Boolean): Boolean {
        fun current() = sessionCurrent() && auth.currentUser?.uid == session.member.uid
        if (!current()) return false
        val enrollment = shop.liveProductEnrollment(session) ?: return false
        if (enrollment.shopPath != remoteShop.path || enrollment.epoch != session.epoch) return false
        return shop.withRemoteSubmissions({ if (!current()) throw CancellationException("Live outbox session changed") }) {
            val protocol = ActiveShopProtocol(remoteShop, auth)
            if (!session.member.allows(ShopPermission.EditProducts) || !protocol.verify(session, ::current)) return@withRemoteSubmissions false
            val base = remoteShop.collection("liveGenerations").document(session.epoch)
            var retry = false
            for (row in shop.liveProductOutbox(session).filter { it.state in setOf("pending", "awaiting-result", "rejected-awaiting-apply") }) {
                if (!current()) return@withRemoteSubmissions retry
                require(row.deviceId == enrollment.deviceId) { "intent-device-mismatch" }
                val body = readLiveProductCapture(row).body.put("epoch", session.epoch)
                val payload = canonicalLiveJson(body)
                require(payload.toByteArray(Charsets.UTF_8).size <= 100 * 1024) { "request-byte-budget" }
                val digest = LocalBackup.hash(payload.toByteArray(Charsets.UTF_8))
                val request = base.collection("requests").document(row.operationId)
                if (!protocol.verify(session, ::current)) return@withRemoteSubmissions false
                remoteShop.firestore.runTransaction { transaction ->
                    check(current()) { "Live request session changed" }
                    val existing = transaction.get(request)
                    if (existing.exists()) {
                        require(canonicalLiveJson(JSONObject(requireNotNull(existing.data))) == payload) { "request-identity-reuse" }
                    } else transaction.set(request, body.toCatalogMap())
                }.awaitResult()
                val submitted = request.get(Source.SERVER).awaitResult()
                require(submitted.liveServerConfirmed() && canonicalLiveJson(JSONObject(requireNotNull(submitted.data))) == payload) { "request-readback-mismatch" }
                if (!current()) return@withRemoteSubmissions false
                if (row.state != "rejected-awaiting-apply") shop.markLiveProductState(row, "awaiting-result", null, ::current)
                val result = base.collection("results").document(row.operationId).get(Source.SERVER).awaitResult()
                if (!result.exists()) { retry = true; continue }
                require(result.liveServerConfirmed()) { "unconfirmed-live-result" }
                val outcome = JSONObject(requireNotNull(result.data))
                outcome.liveShape(setOf("operationId", "actorUid", "requestDigest", "status"),
                    setOf("code", "superseded", "revisions", "dependencies", "reconciliationStatus"))
                require(outcome.get("operationId") == row.operationId && outcome.get("actorUid") == row.actorUid &&
                    outcome.get("requestDigest") == digest) { "result-identity-mismatch" }
                when (outcome.getString("status")) {
                    "applied", "superseded" -> {
                        val revisions = outcome.optJSONObject("revisions") ?: JSONObject()
                        revisions.liveShape(emptySet(), setOf("public", "private"))
                        fun revision(audience: String): Long = if (!revisions.has(audience)) 0L else {
                            val raw = revisions.get(audience)
                            require(raw is Int || raw is Long) { "invalid-result-revision" }
                            (raw as Number).toLong().also { require(it in 1..9_007_199_254_740_991L) }
                        }
                        val publicRevision = revision("public")
                        val privateRevision = revision("private")
                        require(outcome.getString("status") != "applied" || publicRevision > 0 || privateRevision > 0) { "missing-result-revision" }
                        if (publicRevision > 0 && !catchUp(shop, session, ::current, publicRevision, "public") ||
                            privateRevision > 0 && (!session.member.role.equals(ShopRole.Admin) || !catchUp(shop, session, ::current, privateRevision, "private")) ||
                            !protocol.verify(session, ::current)) { retry = true; continue }
                        if (!shop.acknowledgeLiveProduct(row, remoteShop.path, session, publicRevision, ::current)) retry = true
                    }
                    "waiting-dependency", "waiting-console-deletion" -> retry = true
                    "rejected" -> {
                        // Persist verified terminal evidence without reprojecting stale
                        // heads. Complete incoming commits can now exclude this overlay
                        // atomically, while worker recovery still observes the operation.
                        val code = outcome.optString("code").takeIf { it.matches(Regex("[a-z0-9-]{1,128}")) } ?: "server-rejected"
                        shop.markLiveProductState(row, "rejected-awaiting-apply", code, ::current)
                        if (!catchUp(shop, session, ::current) || !protocol.verify(session, ::current)) { retry = true; continue }
                        shop.rejectLiveProduct(row, code, session, ::current)
                    }
                    else -> throw IllegalArgumentException("unknown-live-result")
                }
            }
            retry || shop.liveProductOutbox(session).any { it.state in setOf("pending", "awaiting-result", "rejected-awaiting-apply") }
        }
    }

    private suspend fun withAuthorityGuard(session: LiveSyncSession, sessionCurrent: () -> Boolean,
        block: suspend (() -> Boolean) -> Boolean): Boolean {
        val valid = AtomicBoolean(true)
        fun current() = valid.get() && sessionCurrent() && auth.currentUser?.uid == session.member.uid
        if (!current()) return false
        val protocol = ActiveShopProtocol(remoteShop, auth)
        val registrations = mutableListOf<ListenerRegistration>()
        val account = FirebaseAuth.AuthStateListener { if (it.currentUser?.uid != session.member.uid) valid.set(false) }
        try {
            auth.addAuthStateListener(account)
            registrations += remoteShop.collection("sync").document("live").addSnapshotListener(MetadataChanges.INCLUDE) { marker, error ->
                if (error != null || marker != null && !marker.metadata.isFromCache && !marker.metadata.hasPendingWrites() &&
                    !protocol.markerMatches(marker, session)) valid.set(false)
            }
            registrations += remoteShop.collection("members").document(session.member.uid).addSnapshotListener(MetadataChanges.INCLUDE) { member, error ->
                if (error != null || member != null && !member.metadata.isFromCache && !member.metadata.hasPendingWrites() &&
                    !protocol.membershipMatches(member, session)) valid.set(false)
            }
            return block(::current)
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (current()) throw cancelled
            return false
        } finally {
            valid.set(false)
            registrations.forEach { it.remove() }
            auth.removeAuthStateListener(account)
        }
    }

    private suspend fun catchUp(shop: Shop, session: LiveSyncSession, current: () -> Boolean, minimum: Long = 0,
        audience: String = "public"): Boolean {
        if (audience == "private" && session.member.role != ShopRole.Admin) return false
        val protocol = ActiveShopProtocol(remoteShop, auth)
        val base = remoteShop.collection("liveGenerations").document(session.epoch)
        val head = base.collection("head").document(audience).get(Source.SERVER).awaitResult()
        if (head.metadata.isFromCache || head.metadata.hasPendingWrites() || !current()) return false
        val target = if (head.exists()) {
            val raw = head.get("revision")
            require(raw is Long && raw in 1..9_007_199_254_740_991L) { "invalid-live-head" }
            raw
        } else 0L
        if (target < minimum) return false
        var cursor = shop.liveSyncAppliedRevision(session, audience) ?: return false
        while (cursor < target && current()) {
            val batch = base.collection("${audience}Commits").whereGreaterThan("revision", cursor)
                .whereLessThanOrEqualTo("revision", target).orderBy("revision").limit(50).get(Source.SERVER).awaitResult()
            if (batch.metadata.isFromCache || batch.metadata.hasPendingWrites() || batch.isEmpty || !current()) return false
            pageFetched()
            if (!protocol.verify(session, current)) return false
            for (document in batch.documents) {
                val payload = JSONObject(requireNotNull(document.data)).toString()
                val commit = LiveRecordWire.read(payload)
                require(commit.revision == document.id.toLongOrNull() && commit.datasetId == session.datasetId &&
                    commit.epoch == session.epoch && commit.audience == audience) { "commit-path-mismatch" }
                if (audience == "private" && commit.records.any { it.recordKey.startsWith("productPhotos-") }) {
                    when (privatePhotoBlobs?.invoke(shop, session, commit.records, current)) {
                        PhotoBlobCache.Retry, PhotoBlobCache.Denied -> return false
                        PhotoBlobCache.Cached, null -> Unit
                    }
                }
                shop.stageLiveCommit(payload, session, current)
            }
            val applied = shop.liveSyncAppliedRevision(session, audience) ?: return false
            if (applied <= cursor) return false
            cursor = applied
        }
        return current() && cursor >= target
    }
}

internal fun JSONObject.toCatalogMap(): Map<String, Any?> =
    keys().asSequence().associateWith { key -> get(key).catalogValue() }

private fun Any?.catalogValue(): Any? = when {
    this == null || this == JSONObject.NULL -> null
    this is JSONObject -> toCatalogMap()
    this is JSONArray -> List(length()) { index -> get(index).catalogValue() }
    this is Int -> toLong()
    else -> this
}
