package com.nadim.bikepart.sync

import android.util.Base64
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.ManagedBusinessSnapshot
import com.nadim.bikepart.shop.MAX_PHOTO_BYTES
import com.nadim.bikepart.shop.PhotoReference
import java.util.UUID
import org.json.JSONObject

internal data class PortableBackupScope(val projectId: String, val shopId: String) {
    init { require(projectId.matches(Regex("[A-Za-z0-9_-]{1,128}")) && shopId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) }
    fun json() = JSONObject().put("projectId", projectId).put("shopId", shopId)
}
internal data class PortableBackupAccount(val accountKey: String, val enabled: Boolean)
internal data class PortableCaptureIdentity(val captureId: String, val revision: Long, val capturedAt: Long, val archiveVersion: Int,
    val roomVersion: Int, val roomIdentity: String) {
    fun json() = JSONObject().put("captureId", captureId).put("revision", revision.toString()).put("capturedAt", capturedAt.toString())
        .put("archiveVersion", archiveVersion).put("roomVersion", roomVersion).put("roomIdentity", roomIdentity)
}
internal data class PortableCompletedCapture(val source: ManagedPhotoScope, val capture: PortableCaptureIdentity,
    val snapshot: PortableBackupReference, val dependencyCount: Int, val planDigest: String)
internal data class PortableCapturePage(val captures: List<PortableCompletedCapture>, val nextCaptureId: String?)
internal data class PortablePendingCapture(val captureId: String, val source: ManagedPhotoScope, val accountKey: String, val state: String, val verifiedPins: Int, val totalPins: Int)
internal data class PortableUploadState(val status: String, val uploadId: String?, val nextOffset: Long)
internal data class PortableSnapshotStatus(val verifiedPins: Int, val totalPins: Int, val dependencyCount: Int)
internal data class PortableDependencyPage(val references: List<PhotoReference>, val nextIndex: Int?)
private fun uuid(value: String) = value.also { require(UUID.fromString(it).toString() == it) }
private fun hash(value: String) = value.also { require(it.matches(Regex("[0-9a-f]{64}"))) }
private fun JSONObject.exact(vararg fields: String) { require(keys().asSequence().toSet() == fields.toSet()) }
private fun JSONObject.number(key: String): Long = (get(key).takeIf { it is Int || it is Long } as? Number)?.toLong()?.also { require(it in 0..9_007_199_254_740_991L) } ?: error("invalid-backup-result")
private fun JSONObject.decimal(key: String): Long = getString(key).also { require(it.matches(Regex("0|[1-9][0-9]*"))) }.toLong()
private fun JSONObject.textOrNull(key: String): String? = if (isNull(key)) null else (get(key) as? String ?: error("invalid-backup-result"))
private fun PortableBackupReference.json() = JSONObject().put("sha256", sha256).put("sizeBytes", sizeBytes)
private fun JSONObject.reference(): PortableBackupReference { exact("sha256", "sizeBytes"); return PortableBackupReference(hash(getString("sha256")), number("sizeBytes")) }
private fun PhotoReference.portable() = PortableBackupReference(sha256, sizeBytes)
private fun PortableBackupReference.photo() = PhotoReference(sha256, sizeBytes.also { require(it <= MAX_PHOTO_BYTES) })
private fun JSONObject.captureIdentity(): PortableCaptureIdentity {
    exact("captureId", "revision", "capturedAt", "archiveVersion", "roomVersion", "roomIdentity")
    return PortableCaptureIdentity(uuid(getString("captureId")), decimal("revision"), decimal("capturedAt"), number("archiveVersion").also { require(it == 3L) }.toInt(),
        number("roomVersion").also { require(it == 1L) }.toInt(), getString("roomIdentity").also { require(it.matches(Regex("[0-9a-f]{32}"))) })
}
private fun JSONObject.sourceScope(expected: PortableBackupScope): ManagedPhotoScope {
    exact("projectId", "shopId", "datasetId", "epoch")
    return ManagedPhotoScope(getString("projectId"), getString("shopId"), getString("datasetId"), getString("epoch"))
        .also { require(it.projectId == expected.projectId && it.shopId == expected.shopId) }
}
private fun JSONObject.completed(expected: PortableBackupScope): PortableCompletedCapture {
    exact("source", "capture", "snapshot", "dependencyCount", "planDigest")
    return PortableCompletedCapture(getJSONObject("source").sourceScope(expected), getJSONObject("capture").captureIdentity(),
        getJSONObject("snapshot").reference(), number("dependencyCount").also { require(it <= 10_000) }.toInt(), hash(getString("planDigest")))
}
private val backupMethods = setOf("BeginEnrollment", "FinishEnrollment", "ListAccounts", "DisableAccount", "BeginCapture", "AppendChunk", "SealSnapshot", "ListDependencies", "BeginPhoto", "SealPhoto", "CompleteCapture", "CancelCapture", "ListPendingCaptures", "ListCompletedCaptures", "OpenRestore", "ListRestoreDependencies", "ReadRestoreChunk")
private val backupLongMethods = setOf("SealSnapshot", "SealPhoto", "CompleteCapture", "OpenRestore", "CancelCapture")
internal class PortableBackupStagingTransport(auth: FirebaseAuth, actorUid: String, projectId: String) :
    ManagedPhotoTransport by ManagedPhotoHttpTransport(auth, actorUid, portableStagingBase(projectId), backupMethods, backupLongMethods)
private fun portableStagingBase(projectId: String): String {
    require(BuildConfig.CONNECTED_STAGING && BuildConfig.MANAGED_PHOTO_SYNC && projectId == "bikepart-staging-97")
    return "https://asia-south2-bikepart-staging-97.cloudfunctions.net/portableBackup"
}
internal class PortableBackupEmulatorTransport(auth: FirebaseAuth, actorUid: String, projectId: String, port: Int) :
    ManagedPhotoTransport by ManagedPhotoHttpTransport(auth, actorUid, portableEmulatorBase(projectId, port), backupMethods, backupLongMethods)
private fun portableEmulatorBase(projectId: String, port: Int): String {
    require(BuildConfig.DEBUG && BuildConfig.BUILD_TYPE == "debug" && projectId == "demo-bikepart-permissions" && port in 1..65535)
    return "http://127.0.0.1:$port/$projectId/asia-south2/portableBackup"
}

/** Exact bounded provider-independent backup boundary. No provider account
 * identity, locator, OAuth access/refresh token, or provider session URL. */
internal class PortableBackupClient(private val scope: PortableBackupScope, private val transport: ManagedPhotoTransport) {
    private suspend fun call(method: String, data: JSONObject): JSONObject = transport.call(method, data) as? JSONObject ?: error("invalid-backup-result")
    suspend fun listAccounts(): List<PortableBackupAccount> {
        val result = call("ListAccounts", JSONObject().put("scope", scope.json())); result.exact("accounts")
        val rows = result.getJSONArray("accounts"); require(rows.length() <= 5)
        return List(rows.length()) { index -> val row = rows.getJSONObject(index); row.exact("accountKey", "enabled"); PortableBackupAccount(uuid(row.getString("accountKey")), row.getBoolean("enabled")) }
            .also { require(it.map { row -> row.accountKey }.distinct().size == it.size) }
    }
    suspend fun beginEnrollment(accountKey: String?): ManagedPhotoEnrollment {
        val result = call("BeginEnrollment", JSONObject().put("scope", scope.json()).put("accountKey", accountKey?.let(::uuid) ?: JSONObject.NULL))
        result.exact("attemptId", "serverClientId")
        return ManagedPhotoEnrollment(uuid(result.getString("attemptId")), result.getString("serverClientId").also { require(it.matches(Regex("[A-Za-z0-9_-]{10,200}\\.apps\\.googleusercontent\\.com"))) })
    }
    suspend fun finishEnrollment(attemptId: String, code: String): String {
        require(code.length in 1..8192 && code.none(Char::isWhitespace))
        val result = call("FinishEnrollment", JSONObject().put("scope", scope.json()).put("attemptId", uuid(attemptId)).put("code", code))
        result.exact("accountKey", "enabled"); require(result.get("enabled") == true)
        return uuid(result.getString("accountKey"))
    }
    private fun captureDescriptor(capture: ManagedBusinessSnapshot, accountKey: String): JSONObject {
        require(capture.scope.projectId == scope.projectId && capture.scope.shopId == scope.shopId)
        val identity = PortableCaptureIdentity(uuid(capture.captureId), capture.revision, capture.capturedAt, 3, capture.roomVersion, capture.roomIdentity)
        val ref = PortableBackupReference(capture.sha256, capture.sizeBytes)
        return JSONObject().put("source", capture.scope.json()).put("capture", identity.json()).put("accountKey", uuid(accountKey)).put("snapshot", ref.json())
    }
    suspend fun beginCapture(capture: ManagedBusinessSnapshot, accountKey: String): PortableUploadState {
        val ref = PortableBackupReference(capture.sha256, capture.sizeBytes)
        val result = call("BeginCapture", captureDescriptor(capture, accountKey))
        result.exact("captureId", "status", "uploadId", "nextOffset"); require(result.getString("captureId") == capture.captureId)
        return uploadState(result, ref, setOf("pending", "snapshot-verified", "complete"))
    }
    suspend fun beginPhoto(captureId: String, reference: PhotoReference): PortableUploadState {
        val result = call("BeginPhoto", JSONObject().put("captureId", uuid(captureId)).put("reference", reference.portable().json()))
        result.exact("status", "uploadId", "nextOffset")
        return uploadState(result, reference.portable(), setOf("pending", "verified"))
    }
    private fun uploadState(value: JSONObject, reference: PortableBackupReference, allowed: Set<String>): PortableUploadState {
        val status = value.getString("status").also { require(it in allowed) }; val id = value.textOrNull("uploadId")?.let(::uuid); val offset = value.number("nextOffset")
        require(offset in 0..reference.sizeBytes && (offset == reference.sizeBytes || offset % PORTABLE_BACKUP_CHUNK_BYTES == 0L))
        require(if (status == "pending") id != null else id == null && offset == reference.sizeBytes)
        return PortableUploadState(status, id, offset)
    }
    suspend fun append(captureId: String, uploadId: String, chunk: PortableBackupChunk): Long {
        require(chunk.offset >= 0 && chunk.offset % PORTABLE_BACKUP_CHUNK_BYTES == 0L && chunk.bytes.size in 1..PORTABLE_BACKUP_CHUNK_BYTES && LocalBackup.hash(chunk.bytes) == chunk.sha256)
        val result = call("AppendChunk", JSONObject().put("captureId", uuid(captureId)).put("uploadId", uuid(uploadId)).put("offset", chunk.offset)
            .put("chunkSha256", chunk.sha256).put("bytesBase64", Base64.encodeToString(chunk.bytes, Base64.NO_WRAP)))
        result.exact("nextOffset"); return result.number("nextOffset")
    }
    suspend fun sealSnapshot(captureId: String): PortableSnapshotStatus {
        val result = call("SealSnapshot", JSONObject().put("captureId", uuid(captureId)))
        result.exact("status", "captureId", "verifiedPins", "totalPins", "dependencyCount")
        require(result.getString("status") == "snapshot-verified" && result.getString("captureId") == captureId)
        val dependencies = result.number("dependencyCount").also { require(it <= 10_000) }.toInt()
        val total = result.number("totalPins").also { require(it == dependencies.toLong() + 1) }.toInt()
        return PortableSnapshotStatus(result.number("verifiedPins").also { require(it in 1..total.toLong()) }.toInt(), total, dependencies)
    }
    suspend fun dependencies(captureId: String, afterIndex: Int, accountKey: String? = null): PortableDependencyPage {
        require(afterIndex in 0..10_000)
        val data = JSONObject().put("captureId", uuid(captureId)).put("afterIndex", afterIndex).put("limit", 100)
        if (accountKey != null) data.put("accountKey", uuid(accountKey))
        val result = call(if (accountKey == null) "ListDependencies" else "ListRestoreDependencies", data)
        result.exact("references", "nextIndex"); val rows = result.getJSONArray("references"); require(rows.length() <= 100)
        val references = List(rows.length()) { rows.getJSONObject(it).reference().photo() }
        require(references.map { it.sha256 }.distinct().size == references.size)
        val next = if (result.isNull("nextIndex")) null else result.number("nextIndex").also { require(it == afterIndex.toLong() + references.size && references.isNotEmpty()) }.toInt()
        return PortableDependencyPage(references, next)
    }
    suspend fun sealPhoto(captureId: String, uploadId: String, reference: PhotoReference) {
        val result = call("SealPhoto", JSONObject().put("captureId", uuid(captureId)).put("uploadId", uuid(uploadId)))
        result.exact("status", "reference"); require(result.getString("status") == "verified" && result.getJSONObject("reference").reference().photo() == reference)
    }
    suspend fun completeCapture(captureId: String): String {
        val result = call("CompleteCapture", JSONObject().put("captureId", uuid(captureId)))
        result.exact("status", "captureId", "planDigest"); require(result.getString("status") == "complete" && result.getString("captureId") == captureId)
        return hash(result.getString("planDigest"))
    }
    suspend fun cancelCapture(captureId: String) = cancelCapture(captureId, null)
    /** Exact local draft descriptor is required for an absent server job:
     * only a transactional terminal tombstone can fence a late begin. */
    suspend fun cancelCapture(capture: ManagedBusinessSnapshot, accountKey: String) =
        cancelCapture(capture.captureId, captureDescriptor(capture, accountKey))
    private suspend fun cancelCapture(captureId: String, descriptor: JSONObject?) {
        val request = JSONObject().put("captureId", uuid(captureId))
        if (descriptor != null) request.put("descriptor", descriptor)
        val result = call("CancelCapture", request)
        result.exact("status", "captureId"); require(result.getString("status") == "cancelled" && result.getString("captureId") == captureId)
    }
    suspend fun listPendingCaptures(): List<PortablePendingCapture> {
        val result = call("ListPendingCaptures", JSONObject().put("scope", scope.json())); result.exact("captures")
        val rows = result.getJSONArray("captures"); require(rows.length() <= 2)
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index); row.exact("captureId", "source", "accountKey", "state", "verifiedPins", "totalPins")
            val total = row.number("totalPins").also { require(it <= 10_001) }.toInt()
            PortablePendingCapture(uuid(row.getString("captureId")), row.getJSONObject("source").sourceScope(scope), uuid(row.getString("accountKey")),
                row.getString("state").also { require(it in setOf("pending", "snapshot-verified", "cancelling")) }, row.number("verifiedPins").also { require(it <= total) }.toInt(), total)
        }.also { require(it.map { item -> item.captureId }.distinct().size == it.size) }
    }
    suspend fun listCompletedCaptures(accountKey: String, afterCaptureId: String? = null): PortableCapturePage {
        val result = call("ListCompletedCaptures", JSONObject().put("scope", scope.json()).put("accountKey", uuid(accountKey))
            .put("afterCaptureId", afterCaptureId?.let(::uuid) ?: JSONObject.NULL).put("limit", 50))
        result.exact("captures", "nextCaptureId")
        val rows = result.getJSONArray("captures"); require(rows.length() <= 50)
        val captures = List(rows.length()) { rows.getJSONObject(it).completed(scope) }
        require(captures.map { it.capture.captureId }.distinct().size == captures.size)
        return PortableCapturePage(captures, result.textOrNull("nextCaptureId")?.let(::uuid))
    }
    suspend fun openRestore(accountKey: String, captureId: String): PortableCompletedCapture =
        call("OpenRestore", JSONObject().put("accountKey", uuid(accountKey)).put("captureId", uuid(captureId))).completed(scope)
            .also { require(it.capture.captureId == captureId) }
    suspend fun readRestoreChunk(accountKey: String, captureId: String, kind: String, reference: PortableBackupReference, offset: Long): PortableBackupChunk {
        require(kind in setOf("snapshot", "photo") && offset in 0 until reference.sizeBytes && offset % PORTABLE_BACKUP_CHUNK_BYTES == 0L)
        val result = call("ReadRestoreChunk", JSONObject().put("accountKey", uuid(accountKey)).put("captureId", uuid(captureId)).put("kind", kind).put("reference", reference.json()).put("offset", offset))
        result.exact("kind", "reference", "offset", "nextOffset", "chunkSha256", "bytesBase64")
        require(result.getString("kind") == kind && result.getJSONObject("reference").reference() == reference && result.number("offset") == offset)
        val length = minOf(PORTABLE_BACKUP_CHUNK_BYTES.toLong(), reference.sizeBytes - offset).toInt()
        val encoded = result.getString("bytesBase64"); require(encoded.length == 4 * ((length + 2) / 3))
        val bytes = Base64.decode(encoded, Base64.NO_WRAP); val chunkSha = hash(result.getString("chunkSha256"))
        require(bytes.size == length && Base64.encodeToString(bytes, Base64.NO_WRAP) == encoded && LocalBackup.hash(bytes) == chunkSha && result.number("nextOffset") == offset + length)
        return PortableBackupChunk(offset, bytes, chunkSha)
    }
}
