package com.nadim.bikepart.sync

import android.util.Base64
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.MAX_MANAGED_PHOTO_BYTES
import com.nadim.bikepart.shop.PhotoReference
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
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
internal data class ManagedMoveAsset(val reference: PhotoReference, val locationRevision: Long, val state: String)
internal data class ManagedMoveJob(val jobId: String, val sourceAccountKey: String, val destinationAccountKey: String,
    val state: String, val assetCount: Int, val totalBytes: Long, val verifiedCount: Int, val conflictCount: Int,
    val pendingCount: Int, val blockedReason: String?, val nextAfterSha256: String?, val assets: List<ManagedMoveAsset>? = null)
internal data class ManagedMoveJobs(val jobs: List<ManagedMoveJob>, val nextAfterJobId: String?)
internal data class ManagedStoredAsset(val reference: PhotoReference, val locationRevision: Long)
internal data class ManagedStoredAssets(val assets: List<ManagedStoredAsset>, val nextAfterSha256: String?)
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

private fun JSONObject.optionalText(key: String): String? = if (isNull(key)) null else (get(key) as? String ?: error("invalid-photo-result"))
private val moveReasons = setOf("capacity-exhausted", "reconnect-required", "retry", "verification-failed", "session-changed", "identity-reuse")
private fun JSONObject.moveJob(includeAssets: Boolean): ManagedMoveJob {
    val fields = listOf("jobId", "sourceAccountKey", "destinationAccountKey", "state", "assetCount", "totalBytes", "verifiedCount",
        "conflictCount", "pendingCount", "blockedReason", "nextAfterSha256") + if (includeAssets) listOf("assets") else emptyList()
    exact(*fields.toTypedArray())
    val count = integer("assetCount").also { require(it <= 50) }.toInt()
    val verified = integer("verifiedCount").also { require(it <= count) }.toInt()
    val conflict = integer("conflictCount").also { require(it <= count) }.toInt()
    val pending = integer("pendingCount").also { require(it <= count) }.toInt()
    require(verified + conflict + pending == count)
    val total = integer("totalBytes").also { require(it <= count.toLong() * MAX_MANAGED_PHOTO_BYTES) }
    val source = getString("sourceAccountKey").also(::stableUuid)
    val destination = getString("destinationAccountKey").also(::stableUuid)
    require(source != destination)
    val state = getString("state").also { require(it in setOf("preview", "ready", "running", "paused", "blocked", "complete")) }
    val reason = optionalText("blockedReason")?.also { require(it in moveReasons) }
    val cursor = optionalText("nextAfterSha256")?.also { require(it.matches(Regex("[0-9a-f]{64}"))) }
    val assets = if (!includeAssets) null else getJSONArray("assets").let { rows ->
        require(rows.length() == count)
        List(count) { index ->
            val row = rows.getJSONObject(index); row.exact("reference", "locationRevision", "state")
            ManagedMoveAsset(row.getJSONObject("reference").managedReference(), row.integer("locationRevision").also { require(it > 0) },
                row.getString("state").also { require(it in setOf("pending", "verified", "conflict")) })
        }.also { list -> require(list.map { it.reference.sha256 }.distinct().size == count && list.sumOf { it.reference.sizeBytes } == total &&
            list.count { it.state == "verified" } == verified && list.count { it.state == "conflict" } == conflict) }
    }
    return ManagedMoveJob(getString("jobId").also(::stableUuid), source, destination, state, count, total, verified, conflict, pending, reason, cursor, assets)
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

    suspend fun previewMove(sourceAccountKey: String, destinationAccountKey: String, operationId: String, afterSha256: String? = null): ManagedMoveJob {
        stableUuid(sourceAccountKey); stableUuid(destinationAccountKey); stableUuid(operationId); require(sourceAccountKey != destinationAccountKey)
        afterSha256?.let { require(it.matches(Regex("[0-9a-f]{64}"))) }
        val response = transport.call("PreviewMove", JSONObject().put("scope", scope.json()).put("sourceAccountKey", sourceAccountKey)
            .put("destinationAccountKey", destinationAccountKey).put("operationId", operationId).put("afterSha256", afterSha256 ?: JSONObject.NULL).put("limit", 50)) as? JSONObject ?: error("invalid-photo-result")
        return response.moveJob(true).also { require(it.jobId == operationId && it.sourceAccountKey == sourceAccountKey && it.destinationAccountKey == destinationAccountKey) }
    }
    suspend fun listMoveJobs(afterJobId: String? = null): ManagedMoveJobs {
        afterJobId?.let(::stableUuid)
        val response = transport.call("ListMoveJobs", JSONObject().put("scope", scope.json()).put("afterJobId", afterJobId ?: JSONObject.NULL).put("limit", 50)) as? JSONObject ?: error("invalid-photo-result")
        response.exact("jobs", "nextAfterJobId")
        val rows = response.getJSONArray("jobs"); require(rows.length() <= 50)
        val jobs = List(rows.length()) { rows.getJSONObject(it).moveJob(false) }
        require(jobs.map { it.jobId }.distinct().size == jobs.size)
        return ManagedMoveJobs(jobs, response.optionalText("nextAfterJobId")?.also(::stableUuid))
    }
    suspend fun readMove(jobId: String): ManagedMoveJob = moveCommand("ReadMove", jobId, true)
    suspend fun confirmMove(jobId: String, selectedSha256: List<String>): ManagedMoveJob {
        require(selectedSha256.size in 1..50 && selectedSha256.distinct().size == selectedSha256.size && selectedSha256.all { it.matches(Regex("[0-9a-f]{64}")) })
        return moveCommand("ConfirmMove", jobId, true, selectedSha256)
    }
    suspend fun runMove(jobId: String): ManagedMoveJob = moveCommand("RunMove", jobId, false)
    suspend fun pauseMove(jobId: String): ManagedMoveJob = moveCommand("PauseMove", jobId, false)
    suspend fun resumeMove(jobId: String): ManagedMoveJob = moveCommand("ResumeMove", jobId, false)
    private suspend fun moveCommand(method: String, jobId: String, includeAssets: Boolean, selected: List<String>? = null): ManagedMoveJob {
        stableUuid(jobId)
        val data = JSONObject().put("scope", scope.json()).put("jobId", jobId)
        if (selected != null) data.put("selectedSha256", JSONArray(selected))
        val result = transport.call(method, data) as? JSONObject ?: error("invalid-photo-result")
        return result.moveJob(includeAssets).also { require(it.jobId == jobId) }
    }
    suspend fun listAssets(accountKey: String, afterSha256: String? = null): ManagedStoredAssets {
        stableUuid(accountKey); afterSha256?.let { require(it.matches(Regex("[0-9a-f]{64}"))) }
        val result = transport.call("ListAssets", JSONObject().put("scope", scope.json()).put("accountKey", accountKey)
            .put("afterSha256", afterSha256 ?: JSONObject.NULL).put("limit", 50)) as? JSONObject ?: error("invalid-photo-result")
        result.exact("assets", "nextAfterSha256")
        val rows = result.getJSONArray("assets"); require(rows.length() <= 50)
        val assets = List(rows.length()) { index ->
            val row = rows.getJSONObject(index); row.exact("reference", "locationRevision")
            ManagedStoredAsset(row.getJSONObject("reference").managedReference(), row.integer("locationRevision").also { require(it > 0) })
        }
        require(assets.map { it.reference.sha256 }.distinct().size == assets.size)
        return ManagedStoredAssets(assets, result.optionalText("nextAfterSha256")?.also { require(it.matches(Regex("[0-9a-f]{64}"))) })
    }
    suspend fun reconcileBytes(reference: PhotoReference, operationId: String, destinationAccountKey: String, expectedLocationRevision: Long, bytes: ByteArray): Long {
        stableUuid(operationId); stableUuid(destinationAccountKey); require(expectedLocationRevision > 0)
        require(reference.sizeBytes <= MAX_MANAGED_PHOTO_BYTES && reference.sizeBytes == bytes.size.toLong() && LocalBackup.hash(bytes) == reference.sha256)
        val result = transport.call("ReconcileBytes", JSONObject().put("scope", scope.json()).put("reference", reference.managedJson())
            .put("operationId", operationId).put("destinationAccountKey", destinationAccountKey).put("expectedLocationRevision", expectedLocationRevision)
            .put("bytesBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))) as? JSONObject ?: error("invalid-photo-result")
        result.exact("status", "reference", "locationRevision")
        require(result.getString("status") == "reconciled" && result.getJSONObject("reference").managedReference() == reference)
        return result.integer("locationRevision").also { require(it == expectedLocationRevision + 1) }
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

/** The server caps these operations at 540 seconds. Ordinary metadata and
 * chunks keep their short deadline. Pausing cancels the socket, not committed
 * server work; the next explicit resume reuses the same capture/offset. */
internal data class ManagedCallableDeadlines(val normalMs: Int = 30_000, val longMs: Int = 550_000) {
    init { require(normalMs in 1..30_000 && longMs in normalMs..550_000) }
}
private val managedCallableBase = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .build()
private const val MAX_CALLABLE_BYTES = 1_000_000

internal class ManagedPhotoHttpTransport(private val auth: FirebaseAuth, private val actorUid: String,
    private val base: String, private val allowedMethods: Set<String> = setOf("Mode", "ListAccounts", "BeginEnrollment", "FinishEnrollment", "PreviewMove", "ListMoveJobs", "ReadMove", "ConfirmMove", "RunMove", "PauseMove", "ResumeMove", "ListAssets", "ReconcileBytes", "Upload", "Publish", "ReadHead", "ReadChanges", "ReadBlob"),
    private val longMethods: Set<String> = emptySet(), deadlines: ManagedCallableDeadlines = ManagedCallableDeadlines()) : ManagedPhotoTransport {
    init { require(allowedMethods.containsAll(longMethods)) }
    private fun timed(ms: Int) = managedCallableBase.newBuilder()
        .readTimeout(ms.toLong(), TimeUnit.MILLISECONDS)
        .callTimeout(ms.toLong() + 15_000, TimeUnit.MILLISECONDS)
        .build()
    private val normalClient = timed(deadlines.normalMs)
    private val longClient = if (longMethods.isEmpty()) normalClient else timed(deadlines.longMs)

    override suspend fun call(method: String, data: JSONObject): Any? = withContext(Dispatchers.IO) {
        require(method in allowedMethods)
        val actor = auth.currentUser?.takeIf { it.uid == actorUid } ?: throw ManagedPhotoFailure("denied")
        val token = actor.getIdToken(false).awaitResult().token ?: throw ManagedPhotoFailure("denied")
        if (auth.currentUser !== actor) throw ManagedPhotoFailure("session-changed")
        val payload = JSONObject().put("data", data).toString().encodeToByteArray()
        require(payload.size <= MAX_CALLABLE_BYTES)
        val request = Request.Builder().url(base + method)
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody("application/json".toMediaType())).build()
        val call = (if (method in longMethods) longClient else normalClient).newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            val body = it.body ?: throw ManagedPhotoFailure("retry")
                            if (body.contentLength() > MAX_CALLABLE_BYTES) throw ManagedPhotoFailure("verification-failed")
                            val bytes = body.byteStream().readNBytes(MAX_CALLABLE_BYTES + 1)
                            if (bytes.size > MAX_CALLABLE_BYTES) throw ManagedPhotoFailure("verification-failed")
                            if (auth.currentUser !== actor) throw ManagedPhotoFailure("session-changed")
                            val json = JSONObject(bytes.decodeToString())
                            if (!it.isSuccessful) {
                                val reason = json.optJSONObject("error")?.optString("message")
                                throw ManagedPhotoFailure(reason?.takeIf { value -> value in setOf("denied", "session-changed", "invalid-photo",
                                    "verification-failed", "reconnect-required", "identity-reuse", "capacity-exhausted", "retry", "invalid-portable-backup", "backup-consent-required") } ?: "retry")
                            }
                            json.exact("result")
                            json.get("result").takeUnless { value -> value == JSONObject.NULL }
                        }
                        if (continuation.isActive) continuation.resume(result)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            })
        }
    }
}
