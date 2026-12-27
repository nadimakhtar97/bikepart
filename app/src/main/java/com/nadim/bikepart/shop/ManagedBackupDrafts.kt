package com.nadim.bikepart.shop

import android.content.Context
import android.system.Os
import com.nadim.bikepart.sync.ManagedPhotoScope
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Local, app-private no-backup draft journal. Capture bytes never change and
 * retries reuse the server capture identity. No OAuth secrets, provider paths,
 * or untrusted external file paths are persisted. */
internal data class ManagedBackupDraft(val snapshot: ManagedBusinessSnapshot, val actorUid: String, val accountKey: String, val planDigest: String? = null, val serverStarted: Boolean = false)
internal sealed interface ManagedBackupRetirement {
    val captureId: String
    data class Complete(override val captureId: String, val planDigest: String) : ManagedBackupRetirement
    data class Cancelled(override val captureId: String) : ManagedBackupRetirement
    data class NeverSubmitted(override val captureId: String) : ManagedBackupRetirement
}
internal class ManagedBackupDrafts(private val context: Context, private val directory: File) {
    private fun validId(id: String) = UUID.fromString(id).toString() == id
    private fun descriptor(id: String): File { require(validId(id)); return File(directory, "$id.backup-draft.json") }
    suspend fun save(draft: ManagedBackupDraft, current: () -> Boolean) = withContext(Dispatchers.IO) {
        check(current()); val capture = draft.snapshot
        require(validId(capture.captureId) && validId(draft.accountKey) && draft.actorUid.isNotBlank() && draft.actorUid.length <= 128)
        require(capture.file.parentFile == directory && capture.file.name == "${capture.captureId}.managed-subset.zip" && capture.file.length() == capture.sizeBytes)
        require(draft.planDigest == null || draft.planDigest.matches(Regex("[0-9a-f]{64}")))
        check(directory.isDirectory || directory.mkdirs())
        val target = descriptor(capture.captureId)
        val temporary = File.createTempFile("backup-draft-", ".partial", directory)
        try {
            val json = JSONObject().put("version", 1).put("actorUid", draft.actorUid).put("accountKey", draft.accountKey)
                .put("scope", capture.scope.json()).put("captureId", capture.captureId).put("revision", capture.revision.toString())
                .put("capturedAt", capture.capturedAt.toString()).put("roomVersion", capture.roomVersion).put("roomIdentity", capture.roomIdentity)
                .put("sha256", capture.sha256).put("sizeBytes", capture.sizeBytes).put("planDigest", draft.planDigest ?: JSONObject.NULL).put("serverStarted", draft.serverStarted)
            FileOutputStream(temporary).use { output -> output.write(json.toString().encodeToByteArray()); output.fd.sync() }
            check(current()); Os.rename(temporary.path, target.path); syncDirectory(directory)
        } finally { temporary.delete() }
    }
    suspend fun retire(draft: ManagedBackupDraft, proof: ManagedBackupRetirement, current: () -> Boolean) = withContext(Dispatchers.IO) {
        check(current()); val snapshot = draft.snapshot
        require(proof.captureId == snapshot.captureId)
        when (proof) {
            is ManagedBackupRetirement.Complete -> require(proof.planDigest.matches(Regex("[0-9a-f]{64}")) && draft.serverStarted)
            is ManagedBackupRetirement.Cancelled -> require(draft.serverStarted)
            is ManagedBackupRetirement.NeverSubmitted -> require(!draft.serverStarted)
        }
        val file = snapshot.file
        require(file.name == "${snapshot.captureId}.managed-subset.zip" && file.canonicalFile.parentFile == directory.canonicalFile)
        val journal = descriptor(snapshot.captureId)
        if (journal.exists()) {
            val json = JSONObject(journal.readText())
            require(json.getString("actorUid") == draft.actorUid && json.getString("captureId") == snapshot.captureId &&
                json.getString("accountKey") == draft.accountKey && json.getString("sha256") == snapshot.sha256 && json.getLong("sizeBytes") == snapshot.sizeBytes && json.getBoolean("serverStarted") == draft.serverStarted)
            require(json.getJSONObject("scope").toString() == snapshot.scope.json().toString())
        }
        check(current())
        // Only temporary app-owned subset and journal. Never provider assets,
        // local product photo cache or a completed portable backup object.
        if (file.exists()) check(file.delete())
        if (journal.exists()) check(journal.delete())
        if (directory.isDirectory) syncDirectory(directory)
    }
    suspend fun list(scope: ManagedPhotoScope, actorUid: String, current: () -> Boolean): List<ManagedBackupDraft> = withContext(Dispatchers.IO) {
        if (!current()) return@withContext emptyList()
        val results = mutableListOf<ManagedBackupDraft>()
        val files = directory.listFiles().orEmpty().filter { it.name.endsWith(".backup-draft.json") }.sortedByDescending { it.lastModified() }
        for (file in files.take(20)) {
            if (!current()) return@withContext emptyList()
            try {
                require(file.length() in 1..16_384)
                val json = JSONObject(file.readText())
                require(json.keys().asSequence().toSet() == setOf("version", "actorUid", "accountKey", "scope", "captureId", "revision", "capturedAt", "roomVersion", "roomIdentity", "sha256", "sizeBytes", "planDigest", "serverStarted"))
                if (json.getInt("version") != 1 || json.getString("actorUid") != actorUid) continue
                val raw = json.getJSONObject("scope")
                val actual = ManagedPhotoScope(raw.getString("projectId"), raw.getString("shopId"), raw.getString("datasetId"), raw.getString("epoch"))
                if (actual != scope) continue
                val id = json.getString("captureId"); val account = json.getString("accountKey")
                require(validId(id) && validId(account) && file == descriptor(id))
                val digest = if (json.isNull("planDigest")) null else json.getString("planDigest").also { require(it.matches(Regex("[0-9a-f]{64}"))) }
                // Completed server backup is discoverable through server history;
                // only incomplete local drafts are offered for resume.
                if (digest != null) continue
                val subset = File(directory, "$id.managed-subset.zip")
                val capture = inspectManagedBusinessSnapshot(context, subset, scope, id, json.getString("revision").toLong(),
                    json.getString("capturedAt").toLong(), json.getInt("roomVersion"), json.getString("roomIdentity"), json.getString("sha256"), json.getLong("sizeBytes"))
                if (current()) results += ManagedBackupDraft(capture, actorUid, account, serverStarted = json.getBoolean("serverStarted"))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Invalid or foreign staging never becomes a resumable draft. */ }
        }
        results
    }
}
