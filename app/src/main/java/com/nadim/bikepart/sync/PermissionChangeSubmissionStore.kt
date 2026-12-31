package com.nadim.bikepart.sync

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** One immutable own-request command per verified actor and live scope. The
 * private no-backup record is retry evidence, never permission evidence. */
internal data class PermissionChangeIntent(val requestId: String, val permissionIds: Set<ShopPermission>, val reason: String) {
    fun normalized(): PermissionChangeIntent {
        require(requestId.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
        require(permissionIds.isNotEmpty() && permissionIds.all { p -> PermissionRegistry.permissions.any { it.id == p.wireName && it.requestable && "admin" in it.grantedBy } })
        return copy(reason = normalizePermissionChangeReason(reason))
    }
}
internal class PermissionChangeSubmissionStore(private val root: File) {
    private fun binding(actorUid: String, scope: PrimaryCheckoutScope): String {
        require(actorUid.matches(Regex("[A-Za-z0-9_-]{1,128}"))); scope.validate()
        return JSONObject().put("actorUid", actorUid).put("scope", scope.json()).toString()
    }
    private fun file(binding: String): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256").digest("bikepart-permission-change-v1:$binding".encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return AtomicFile(File(root, "$key.json"))
    }
    fun read(actorUid: String, scope: PrimaryCheckoutScope): PermissionChangeIntent? = synchronized(lock) {
        val binding = binding(actorUid, scope)
        val atomic = file(binding)
        val stream = try { atomic.openRead() } catch (missing: FileNotFoundException) {
            if (atomic.baseFile.exists()) throw missing
            return@synchronized null
        }
        val data = stream.use { check(it.channel.size() in 1..8192); JSONObject(it.readBytes().decodeToString()) }
        check(data.keys().asSequence().toSet() == setOf("schemaVersion", "binding", "requestId", "permissionIds", "reason") &&
            data.get("schemaVersion") == 1 && data.get("binding") == binding && data.get("reason") is String && data.get("requestId") is String)
        val array = data.getJSONArray("permissionIds")
        val ids = List(array.length()) { index -> ShopPermission.entries.single { it.wireName == array.get(index) } }
        check(ids.map { it.wireName } == ids.map { it.wireName }.distinct().sorted())
        val intent = PermissionChangeIntent(data.getString("requestId"), ids.toSet(), data.getString("reason"))
        check(intent == intent.normalized()); intent
    }
    fun retain(actorUid: String, scope: PrimaryCheckoutScope, candidate: PermissionChangeIntent): PermissionChangeIntent = synchronized(lock) {
        val normalized = candidate.normalized()
        val existing = read(actorUid, scope)
        if (existing != null) {
            check(existing.permissionIds == normalized.permissionIds && existing.reason == normalized.reason)
            return@synchronized existing
        }
        check(root.isDirectory || root.mkdirs())
        val binding = binding(actorUid, scope)
        val atomic = file(binding)
        val bytes = JSONObject().put("schemaVersion",1).put("binding",binding).put("requestId",normalized.requestId)
            .put("permissionIds",JSONArray(normalized.permissionIds.map { it.wireName }.sorted())).put("reason",normalized.reason).toString().encodeToByteArray()
        check(bytes.size <= 8192)
        val out = atomic.startWrite()
        try { out.write(bytes); atomic.finishWrite(out) } catch (error: Throwable) { atomic.failWrite(out); throw error }
        check(read(actorUid, scope) == normalized); normalized
    }
    fun confirm(actorUid: String, scope: PrimaryCheckoutScope, intent: PermissionChangeIntent) = synchronized(lock) {
        if (read(actorUid, scope) == intent.normalized()) file(binding(actorUid, scope)).delete()
    }
    companion object { private val lock = Any() }
}
