package com.nadim.bikepart.sync

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import org.json.JSONObject

/** Retain one exact, account-bound pending-applicant create intent before a
 * network request. Private no-backup storage contains no shop scope and is
 * never authorization evidence. An uncertain acknowledgement or process death
 * must retry the same request ID and normalized reason, not create a new one. */
internal class PendingShopAccessSubmissionStore(private val root: File) {
    private fun file(actorUid: String): AtomicFile {
        require(actorUid.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val key = MessageDigest.getInstance("SHA-256")
            .digest("bikepart-shop-access-intent-v1:$actorUid".encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return AtomicFile(File(root, "$key.json"))
    }

    fun read(actorUid: String): PendingShopAccessIntent? = synchronized(lock) {
        val atomic = file(actorUid)
        val stream = try { atomic.openRead() } catch (missing: FileNotFoundException) {
            if (atomic.baseFile.exists()) throw missing
            return@synchronized null
        }
        val data = stream.use {
            check(it.channel.size() in 1..8192) { "shop-access-intent-invalid" }
            JSONObject(it.readBytes().decodeToString())
        }
        check(data.keys().asSequence().toSet() == setOf("schemaVersion", "actorUid", "requestId", "reason") &&
            data.get("schemaVersion") == 1 && data.get("actorUid") == actorUid &&
            data.get("requestId") is String && data.get("reason") is String) { "shop-access-intent-invalid" }
        val intent = PendingShopAccessIntent(data.getString("requestId"), data.getString("reason"))
        check(intent == intent.normalized()) { "shop-access-intent-invalid" }
        intent
    }

    fun retain(actorUid: String, candidate: PendingShopAccessIntent): PendingShopAccessIntent = synchronized(lock) {
        val normalized = candidate.normalized()
        val existing = read(actorUid)
        if (existing != null) {
            check(existing.reason == normalized.reason) { "shop-access-intent-changed" }
            return@synchronized existing
        }
        check(root.isDirectory || root.mkdirs())
        val atomic = file(actorUid)
        val bytes = JSONObject().put("schemaVersion", 1).put("actorUid", actorUid)
            .put("requestId", normalized.requestId).put("reason", normalized.reason).toString().encodeToByteArray()
        check(bytes.size <= 8192)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
        check(read(actorUid) == normalized) { "shop-access-intent-not-retained" }
        normalized
    }

    /** Only call after the authenticated server returns that exact request. */
    fun confirm(actorUid: String, confirmed: PendingShopAccessIntent) = synchronized(lock) {
        if (read(actorUid) == confirmed.normalized()) file(actorUid).delete()
    }

    companion object { private val lock = Any() }
}
