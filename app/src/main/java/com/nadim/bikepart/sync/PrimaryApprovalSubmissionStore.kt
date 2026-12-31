package com.nadim.bikepart.sync

import android.util.AtomicFile
import com.nadim.bikepart.shop.canonicalLiveJson
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal data class OwnedPrimaryApprovalIntent(val actorUid: String, val request: PrimarySelectionApprovalRequest)

/** Private, non-backed-up, bounded exact intent. The ID and normalized bytes
 * commit before the first network submission. A lost acknowledgement or
 * process death can only retry those same bytes, not create another request. */
internal class PrimaryApprovalSubmissionStore(private val root: File) {
    private fun file(actorUid: String, scope: PrimaryCheckoutScope, installationId: String): AtomicFile {
        scope.validate()
        require(actorUid.matches(Regex("[A-Za-z0-9_-]{1,128}")) && installationId.matches(Regex("[a-f0-9]{64}")))
        val identity = JSONArray().put("bikepart-approval-intent-v1").put(actorUid).put(scope.projectId)
            .put(scope.shopId).put(scope.datasetId).put(scope.liveEpoch).put(scope.checkoutFence).put(installationId)
        val key = MessageDigest.getInstance("SHA-256").digest(canonicalLiveJson(identity).encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return AtomicFile(File(root, "$key.json"))
    }

    fun read(actorUid: String, scope: PrimaryCheckoutScope, installationId: String): PrimarySelectionApprovalRequest? = synchronized(lock) {
        val atomic = file(actorUid, scope, installationId)
        val stream = try { atomic.openRead() } catch (missing: FileNotFoundException) {
            if (atomic.baseFile.exists()) throw missing
            return@synchronized null
        }
        val data = stream.use {
            check(it.channel.size() in 1..8192) { "approval-intent-invalid" }
            JSONObject(it.readBytes().decodeToString())
        }
        check(data.keys().asSequence().toSet() == setOf("schemaVersion", "actorUid", "request") &&
            data.get("schemaVersion") == 1 && data.getString("actorUid") == actorUid) { "approval-intent-invalid" }
        parsePrimarySelectionApprovalRequest(data.getJSONObject("request")).also {
            check(it.scope == scope && it.installationId == installationId) { "approval-intent-invalid" }
        }
    }

    fun retain(actorUid: String, candidate: PrimarySelectionApprovalRequest): PrimarySelectionApprovalRequest = synchronized(lock) {
        val normalized = candidate.normalized()
        val existing = read(actorUid, normalized.scope, normalized.installationId)
        if (existing != null) {
            check(existing.copy(requestId = normalized.requestId) == normalized) { "approval-intent-changed" }
            return@synchronized existing
        }
        check(root.isDirectory || root.mkdirs())
        val atomic = file(actorUid, normalized.scope, normalized.installationId)
        val bytes = JSONObject().put("schemaVersion", 1).put("actorUid", actorUid).put("request", normalized.json()).toString().encodeToByteArray()
        check(bytes.size <= 8192)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
        check(read(actorUid, normalized.scope, normalized.installationId) == normalized) { "approval-intent-not-retained" }
        normalized
    }

    /** Only a matching confirmed full request may retire a retained intent. */
    fun confirm(actorUid: String, confirmed: PrimarySelectionApprovalRequest) = synchronized(lock) {
        if (read(actorUid, confirmed.scope, confirmed.installationId) == confirmed.normalized()) {
            file(actorUid, confirmed.scope, confirmed.installationId).delete()
        }
    }

    companion object { private val lock = Any() }
}
