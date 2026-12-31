package com.nadim.bikepart.notifications

import android.content.Context
import android.util.AtomicFile
import com.nadim.bikepart.sync.NotificationBindingResult
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import com.nadim.bikepart.sync.notificationTokenHash
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_RECENT_HINTS = 256
private const val RENEW_BEFORE_MILLIS = 24L * 60 * 60 * 1000
private const val MAX_STORE_BYTES = 24_576
private val actorPattern = Regex("[A-Za-z0-9_-]{1,128}")
private val hashPattern = Regex("[a-f0-9]{64}")

internal data class ApprovalNotificationRegistrationRecord(
    val actorUid: String,
    val scope: PrimaryCheckoutScope,
    val installationId: String,
    val tokenHash: String,
    val bindingId: String,
    val expiresAt: Long,
    val seen: List<String> = emptyList(),
) {
    fun validate() {
        scope.validate()
        require(actorUid.matches(actorPattern) && installationId.matches(hashPattern) && tokenHash.matches(hashPattern))
        require(approvalNotificationUuid.matches(bindingId) && expiresAt > 0 && seen.size <= MAX_RECENT_HINTS && seen.distinct().size == seen.size)
        require(seen.all { event -> ApprovalNotificationHint.parse(mapOf("type" to ApprovalNotificationHint.TYPE,
            "eventId" to event, "bindingId" to bindingId)) != null })
    }

    fun matches(hint: ApprovalNotificationHint, actor: String?, installation: String?, now: Long): Boolean =
        actorUid == actor && installationId == installation && bindingId == hint.bindingId && now in 0 until expiresAt &&
            ApprovalNotificationHint.parse(hint.data()) == hint
}

/** Installation-only hint metadata, never a permission grant or raw FCM token.
 * The bounded recent event IDs survive process death. Corrupt records fail closed. */
internal class ApprovalNotificationRegistrationStore(private val path: File) {
    private val atomic get() = AtomicFile(path)

    fun read(): ApprovalNotificationRegistrationRecord? = synchronized(lock) {
        try {
            val json = atomic.openRead().use { input ->
                check(input.channel.size() in 1..MAX_STORE_BYTES.toLong()); JSONObject(input.readBytes().decodeToString())
            }
            require(json.keys().asSequence().toSet() == setOf("version", "actorUid", "projectId", "shopId", "datasetId",
                "liveEpoch", "checkoutFence", "installationId", "tokenHash", "bindingId", "expiresAt", "seen") && json.getInt("version") == 1)
            val events = json.getJSONArray("seen")
            require(events.length() <= MAX_RECENT_HINTS)
            ApprovalNotificationRegistrationRecord(json.getString("actorUid"), PrimaryCheckoutScope(json.getString("projectId"),
                json.getString("shopId"), json.getString("datasetId"), json.getString("liveEpoch"), json.getLong("checkoutFence")),
                json.getString("installationId"), json.getString("tokenHash"), json.getString("bindingId"),
                json.getLong("expiresAt"), List(events.length()) { events.getString(it) }).also { it.validate() }
        } catch (_: Exception) { null }
    }

    fun replace(record: ApprovalNotificationRegistrationRecord) = synchronized(lock) {
        record.validate()
        val s = record.scope
        val data = JSONObject().put("version", 1).put("actorUid", record.actorUid).put("projectId", s.projectId)
            .put("shopId", s.shopId).put("datasetId", s.datasetId).put("liveEpoch", s.liveEpoch).put("checkoutFence", s.checkoutFence)
            .put("installationId", record.installationId).put("tokenHash", record.tokenHash).put("bindingId", record.bindingId)
            .put("expiresAt", record.expiresAt).put("seen", JSONArray(record.seen)).toString().encodeToByteArray()
        check(data.size <= MAX_STORE_BYTES)
        val file = atomic
        val stream = file.startWrite()
        try { stream.write(data); file.finishWrite(stream) } catch (failure: Throwable) { file.failWrite(stream); throw failure }
        check(read() == record) { "notification-binding-not-retained" }
    }

    fun clear() = synchronized(lock) { atomic.delete() }

    /** Account switch/sign-out cannot remove a newly retained current actor. */
    fun clearForeign(currentActor: () -> String?): Boolean = synchronized(lock) {
        val saved = read() ?: return@synchronized false
        if (saved.actorUid == currentActor()) return@synchronized false
        atomic.delete(); true
    }

    /** A tap may open an already displayed event, but the route must independently
     * re-fetch authorized current detail. This method never consumes the event. */
    fun matches(hint: ApprovalNotificationHint, actor: String?, installation: String?, now: Long): Boolean =
        read()?.matches(hint, actor, installation, now) == true

    fun consume(hint: ApprovalNotificationHint, actor: String?, installation: String?, now: Long): Boolean = synchronized(lock) {
        val record = read()?.takeIf { it.matches(hint, actor, installation, now) } ?: return@synchronized false
        if (hint.eventId in record.seen) return@synchronized false
        replace(record.copy(seen = (record.seen + hint.eventId).takeLast(MAX_RECENT_HINTS)))
        true
    }

    companion object {
        private val lock = Any()
        fun forPhone(context: Context) = ApprovalNotificationRegistrationStore(File(context.noBackupFilesDir, "approval-notification-binding-v1.json"))
    }
}

/** Serializes registration and refreshes only the current actor, scope and
 * token. A new binding is published locally only after verified remote success;
 * failed or late responses leave the phone unable to accept hints. */
internal class ApprovalNotificationRegistration(private val store: ApprovalNotificationRegistrationStore,
    private val now: () -> Long = System::currentTimeMillis) {
    private val mutex = Mutex()

    suspend fun ensure(actorUid: String, scope: PrimaryCheckoutScope, installationId: String, token: String,
        current: () -> Boolean, bind: suspend () -> NotificationBindingResult): ApprovalNotificationRegistrationRecord? = mutex.withLock {
        if (!current()) return@withLock null
        scope.validate(); require(actorUid.matches(actorPattern) && installationId.matches(hashPattern))
        val tokenHash = notificationTokenHash(token)
        val saved = store.read()
        if (saved != null && saved.actorUid == actorUid && saved.scope == scope && saved.installationId == installationId &&
            saved.tokenHash == tokenHash && saved.expiresAt - now() > RENEW_BEFORE_MILLIS) return@withLock saved.takeIf { current() }
        store.clear()
        val result = bind()
        if (!current()) return@withLock null
        val bindingId = requireNotNull(result.bindingId)
        val expiry = requireNotNull(result.expiresAt)
        require(result.installationId == installationId && expiry > now())
        val record = ApprovalNotificationRegistrationRecord(actorUid, scope, installationId, tokenHash, bindingId, expiry)
        if (!current()) return@withLock null
        store.replace(record)
        if (current()) record else { store.clear(); null }
    }
}
