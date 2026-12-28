package com.nadim.bikepart.sync

import android.util.Base64
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.MAX_MANAGED_PHOTO_BYTES
import com.nadim.bikepart.shop.PhotoReference
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class ManagedPhotoScope(val projectId: String, val shopId: String, val datasetId: String, val epoch: String) {
    init {
        require(projectId.matches(Regex("[A-Za-z0-9_-]{1,128}")) && shopId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        stableUuid(datasetId)
        stableUuid(epoch)
    }
    fun json() = JSONObject().put("projectId", projectId).put("shopId", shopId).put("datasetId", datasetId).put("epoch", epoch)
}
internal data class ManagedPhotoHead(val productId: String, val operationId: String, val revision: Long, val photos: List<PhotoReference>)
internal data class ManagedPhotoPageEntry(val revision: Long, val productId: String, val head: ManagedPhotoHead?)
internal data class ManagedPhotoPage(val targetRevision: Long, val throughRevision: Long, val changes: List<ManagedPhotoPageEntry>)
internal data class ManagedPhotoOutcome(val status: String, val revision: Long)
internal data class ManagedPhotoAccount(val accountKey: String, val primary: Boolean, val enabled: Boolean)
internal data class ManagedPhotoEnrollment(val attemptId: String, val serverClientId: String)
internal class ManagedPhotoFailure(val reason: String) : IOException(reason)

internal fun interface ManagedPhotoTransport {
    suspend fun call(method: String, data: JSONObject): Any?
}

private fun stableUuid(id: String) { require(UUID.fromString(id).toString() == id) }
private fun JSONObject.exact(vararg fields: String) { require(keys().asSequence().toSet() == fields.toSet()) }
private fun JSONObject.integer(key: String): Long {
    val value = get(key)
    require(value is Int || value is Long)
    return (value as Number).toLong().also { require(it in 0..9_007_199_254_740_991L) }
}
private fun PhotoReference.managedJson(): JSONObject {
    require(sizeBytes <= MAX_MANAGED_PHOTO_BYTES)
    return JSONObject().put("sha256", sha256).put("sizeBytes", sizeBytes)
}
private fun JSONObject.managedReference(): PhotoReference {
    exact("sha256", "sizeBytes")
    return PhotoReference(getString("sha256"), integer("sizeBytes")).also { require(it.sizeBytes <= MAX_MANAGED_PHOTO_BYTES) }
}
private fun JSONArray.references(): List<PhotoReference> {
    require(length() <= 20)
    return List(length()) { getJSONObject(it).managedReference() }.also { entries -> require(entries.map { it.sha256 }.distinct().size == entries.size) }
}
private fun JSONObject.managedHead(): ManagedPhotoHead {
    exact("productId", "operationId", "revision", "photos")
    val productId = getString("productId").also(::stableUuid)
    val operationId = getString("operationId").also(::stableUuid)
    return ManagedPhotoHead(productId, operationId, integer("revision").also { require(it > 0) }, getJSONArray("photos").references())
}

/** Provider-independent Android wire boundary. Only hash/size and current
 * product identity cross the app/server boundary. Verify bytes before allowing
 * the caller to publish to local immutable cache.
 */
internal class ManagedPhotoClient(private val scope: ManagedPhotoScope, private val transport: ManagedPhotoTransport) {
    private fun request(productId: String): JSONObject = JSONObject().put("scope", scope.json()).put("productId", productId.also(::stableUuid))

    suspend fun mode(): String {
        val result = transport.call("Mode", JSONObject().put("scope", scope.json())) as? JSONObject ?: error("invalid-photo-result")
        result.exact("mode")
        return result.getString("mode").also { require(it in setOf("legacy", "managed", "blocked")) }
    }

    suspend fun listAccounts(): List<ManagedPhotoAccount> {
        val result = transport.call("ListAccounts", JSONObject().put("scope", scope.json())) as? JSONObject ?: error("invalid-photo-result")
        result.exact("accounts")
        val rows = result.getJSONArray("accounts")
        require(rows.length() <= 5)
        val accounts = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            row.exact("accountKey", "primary", "enabled")
            ManagedPhotoAccount(row.getString("accountKey").also(::stableUuid), row.getBoolean("primary"), row.getBoolean("enabled"))
                .also { require(it.primary == (index == 0)) }
        }
        require(accounts.map { it.accountKey }.distinct().size == accounts.size)
        return accounts
    }

    suspend fun beginEnrollment(accountKey: String?): ManagedPhotoEnrollment {
        accountKey?.let(::stableUuid)
        val result = transport.call("BeginEnrollment", JSONObject().put("scope", scope.json()).put("accountKey", accountKey ?: JSONObject.NULL)) as? JSONObject ?: error("invalid-photo-result")
        result.exact("attemptId", "serverClientId")
        return ManagedPhotoEnrollment(result.getString("attemptId").also(::stableUuid), result.getString("serverClientId")
            .also { require(it.matches(Regex("[A-Za-z0-9_-]{10,200}\\.apps\\.googleusercontent\\.com"))) })
    }

    suspend fun finishEnrollment(attemptId: String, code: String): String {
        stableUuid(attemptId)
        require(code.length in 1..8192 && code.none(Char::isWhitespace))
        val result = transport.call("FinishEnrollment", JSONObject().put("scope", scope.json()).put("attemptId", attemptId).put("code", code)) as? JSONObject ?: error("invalid-photo-result")
        result.exact("status", "accountKey")
        require(result.getString("status") == "connected")
        return result.getString("accountKey").also(::stableUuid)
    }

    suspend fun upload(productId: String, operationId: String, reference: PhotoReference, bytes: ByteArray) {
        require(reference.sizeBytes == bytes.size.toLong() && LocalBackup.hash(bytes) == reference.sha256)
        val data = request(productId).put("operationId", operationId.also(::stableUuid))
            .put("reference", reference.managedJson()).put("bytesBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
        val response = transport.call("Upload", data) as? JSONObject ?: error("invalid-photo-result")
        response.exact("reference")
        require(response.getJSONObject("reference").managedReference() == reference)
    }

    suspend fun publish(productId: String, operationId: String, editedAtMillis: Long, counter: Long,
        references: List<PhotoReference>): ManagedPhotoOutcome {
        require(editedAtMillis >= 0 && counter >= 0 && references.size <= 20 && references.map { it.sha256 }.distinct().size == references.size)
        val data = request(productId).put("operationId", operationId.also(::stableUuid))
            .put("editedAtMillis", editedAtMillis.toString()).put("counter", counter.toString())
            .put("photos", JSONArray().apply { references.forEach { put(it.managedJson()) } })
        val result = transport.call("Publish", data) as? JSONObject ?: error("invalid-photo-result")
        result.exact("status", "revision")
        val status = result.getString("status").also { require(it == "applied" || it == "superseded") }
        return ManagedPhotoOutcome(status, result.integer("revision").also { require(it > 0) })
    }

    suspend fun readHead(productId: String): ManagedPhotoHead? {
        val value = transport.call("ReadHead", request(productId))
        if (value == null || value == JSONObject.NULL) return null
        return (value as? JSONObject ?: error("invalid-photo-result")).managedHead().also { require(it.productId == productId) }
    }

    suspend fun readChanges(afterRevision: Long, limit: Int = 50): ManagedPhotoPage {
        require(afterRevision >= 0 && limit in 1..50)
        val result = transport.call("ReadChanges", JSONObject().put("scope", scope.json()).put("afterRevision", afterRevision).put("limit", limit))
            as? JSONObject ?: error("invalid-photo-result")
        result.exact("targetRevision", "throughRevision", "changes")
        val target = result.integer("targetRevision")
        val through = result.integer("throughRevision")
        val changes = result.getJSONArray("changes")
        require(through in afterRevision..target && through - afterRevision <= limit && changes.length().toLong() == through - afterRevision)
        val entries = List(changes.length()) { index ->
            val change = changes.getJSONObject(index)
            change.exact("revision", "productId", "head")
            val revision = change.integer("revision").also { require(it == afterRevision + index + 1) }
            val id = change.getString("productId").also(::stableUuid)
            val head = if (change.isNull("head")) null else change.getJSONObject("head").managedHead()
            require(head == null || (head.productId == id && head.revision in revision..target))
            ManagedPhotoPageEntry(revision, id, head)
        }
        return ManagedPhotoPage(target, through, entries)
    }

    suspend fun readBlob(productId: String, reference: PhotoReference): ByteArray {
        val response = transport.call("ReadBlob", request(productId).put("reference", reference.managedJson()))
            as? JSONObject ?: error("invalid-photo-result")
        response.exact("reference", "bytesBase64")
        require(response.getJSONObject("reference").managedReference() == reference)
        val text = response.getString("bytesBase64")
        require(text.length <= 4 * ((reference.sizeBytes.toInt() + 2) / 3))
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        require(Base64.encodeToString(bytes, Base64.NO_WRAP) == text && bytes.size.toLong() == reference.sizeBytes && LocalBackup.hash(bytes) == reference.sha256)
        return bytes
    }
}

/** Explicit Debug-only loopback transport for the separate local callable
 * harness. No production URL/fallback. A future rollout must provide a trusted
 * environment-specific endpoint and verify the active managed marker.
 */
internal class ManagedPhotoEmulatorTransport(auth: FirebaseAuth, actorUid: String,
    projectId: String, port: Int) : ManagedPhotoTransport by ManagedPhotoHttpTransport(auth, actorUid,
    emulatorManagedPhotoBase(projectId, port))

private fun emulatorManagedPhotoBase(projectId: String, port: Int): String {
    require(BuildConfig.DEBUG && BuildConfig.BUILD_TYPE == "debug" && projectId == "demo-bikepart-permissions" && port in 1..65535)
    return "http://127.0.0.1:$port/$projectId/asia-south2/managedPhoto"
}

/** Explicit opt-in Connected Staging only, still requires separately approved
 * backend deployment/activation. No arbitrary URL, Debug-to-hosted fallback
 * or Release network change.
 */
internal class ManagedPhotoStagingTransport(auth: FirebaseAuth, actorUid: String, projectId: String) :
    ManagedPhotoTransport by ManagedPhotoHttpTransport(auth, actorUid, stagingManagedPhotoBase(projectId))

private fun stagingManagedPhotoBase(projectId: String): String {
    require(BuildConfig.CONNECTED_STAGING && BuildConfig.MANAGED_PHOTO_SYNC && projectId == "bikepart-staging-97")
    return "https://asia-south2-bikepart-staging-97.cloudfunctions.net/managedPhoto"
}

private class ManagedPhotoHttpTransport(private val auth: FirebaseAuth, private val actorUid: String,
    private val base: String) : ManagedPhotoTransport {
    override suspend fun call(method: String, data: JSONObject): Any? = withContext(Dispatchers.IO) {
        require(method in setOf("Mode", "ListAccounts", "BeginEnrollment", "FinishEnrollment", "Upload", "Publish", "ReadHead", "ReadChanges", "ReadBlob"))
        val actor = auth.currentUser?.takeIf { it.uid == actorUid } ?: throw ManagedPhotoFailure("denied")
        val token = actor.getIdToken(false).awaitResult().token ?: throw ManagedPhotoFailure("denied")
        if (auth.currentUser !== actor) throw ManagedPhotoFailure("session-changed")
        val payload = JSONObject().put("data", data).toString().encodeToByteArray()
        require(payload.size <= 1_000_000)
        val connection = URL(base + method).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            val input = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = input?.use { it.readNBytes(1_000_001) } ?: throw ManagedPhotoFailure("retry")
            if (bytes.size > 1_000_000) throw ManagedPhotoFailure("verification-failed")
            if (auth.currentUser !== actor) throw ManagedPhotoFailure("session-changed")
            val response = JSONObject(bytes.decodeToString())
            if (status !in 200..299) {
                val reason = response.optJSONObject("error")?.optString("message")
                throw ManagedPhotoFailure(reason?.takeIf { it in setOf("denied", "session-changed", "invalid-photo",
                    "verification-failed", "reconnect-required", "identity-reuse", "capacity-exhausted", "retry") } ?: "retry")
            }
            response.exact("result")
            response.get("result").takeUnless { it == JSONObject.NULL }
        } finally {
            connection.disconnect()
        }
    }
}
