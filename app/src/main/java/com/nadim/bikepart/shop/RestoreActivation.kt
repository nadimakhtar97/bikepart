package com.nadim.bikepart.shop


import com.nadim.bikepart.R
import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import com.nadim.bikepart.sync.FirestoreSubmissions
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class RestoreBoundary { SafetySaved, StagedDatabaseOpening, DatabaseStaged, AttachmentsStaged, GenerationStaged, RootPrepared, JournalWritten, JournalCommitted, Activated }
class ShopReplaced(message: String) : IllegalStateException(message)
internal class RestoreSubmissionPending(message: String) : IllegalStateException(message)

/** One journal entry selects the database, blobs and operational generation together.
 * Prepared roots and the previous state are retained; startup never guesses from partial files.
 */
internal class ShopStorage(private val context: Context, val name: String) {
    private val key = LocalBackup.hash(name.toByteArray(Charsets.UTF_8))
    private val base = File(context.filesDir, "shop-activations/$key")
    private val journal get() = AtomicFile(File(base, "active.json"))
    private val gate = gates.getOrPut(base.absolutePath) { Gate() }
    val changes get() = gate.changes
    private fun retrySubmission() = RestoreSubmissionPending(context.getString(R.string.restore_wait_for_pending_shop_writes))

    suspend fun <T> withRemoteSubmissions(generation: String?, checkCurrent: () -> Unit, block: suspend () -> T): T =
        gate.submissions.withScope({
            checkActive(generation)
            checkCurrent()
        }, block)

    suspend fun <T> pauseRemoteSubmissions(block: suspend () -> T): T =
        gate.submissions.duringActivation(::retrySubmission, block)
    // AtomicFile.openRead can discard a staged write. Readers need only the committed rename.
    private fun committedJournal(): JSONObject? = journal.baseFile.takeIf { it.isFile }?.bufferedReader()?.use {
        JSONObject(it.readText())
    }

    val active: String? get() = committedJournal()?.getString("generation")
    fun origin(): RestoreOrigin? = committedJournal()?.let { value ->
        RestoreOrigin(value.getString("sourceDataset"), value.getString("sourceCapture"), value.getLong("sourceRevision"), value.getLong("sourceCapturedAt"),
            value.optString("sourceManifest").ifEmpty { null }, value.optString("sourceAccount").ifEmpty { null },
            value.optString("sourceFolder").ifEmpty { null }, value.optString("sourceWriter").ifEmpty { null })
    }
    fun database(generation: String?) = generation?.let { File(base, "$it/shop.db").absolutePath } ?: name
    fun photos(generation: String?) = generation?.let { File(base, "$it/blobs") } ?: File(context.filesDir, "product-photos/$key")
    fun backups(generation: String?) = File(context.filesDir, "local-backups/$key" + (generation?.let { "/$it" } ?: ""))
    fun drive(generation: String?) = File(context.noBackupFilesDir, "drive/$key" + (generation?.let { "/$it" } ?: ""))
    fun recoveryCopy(): LocalCapture? = committedJournal()?.optString("recovery")?.takeIf { it.isNotEmpty() }
        ?.let { runCatching { LocalBackup.inspect(context, File(it)) }.getOrNull() }
    fun checkActive(generation: String?) { if (active != generation) throw ShopReplaced(context.getString(R.string.the_shop_was_restored_reopen_it)) }

    suspend fun <T> exclusive(block: suspend () -> T): T {
        if (currentCoroutineContext()[Held]?.gate === gate) return block()
        return gate.mutex.withLock { withContext(Held(gate)) { block() } }
    }

    /**
     * Verify both the safety copy and the selected backup against their expected histories.
     * Only the journal switch makes the staged database and photos active together. Before
     * that switch a restart opens the previous shop, even if all new files reached disk.
     */
    suspend fun activate(shop: Shop, staged: ValidatedRestore, generation: String?,
        boundary: suspend (RestoreBoundary) -> Unit): LocalCapture = exclusive {
        checkActive(generation)
        // Keep this copy outside the selected generation so it survives any later activation.
        val safety = shop.captureLocalBackup(File(base, "recovery"))
        boundary(RestoreBoundary.SafetySaved)
        shop.validateLocalRestore(safety.file).use { restored ->
            check(restored.history == shop.restoreHistory() && restored.snapshot == shop.snapshot()) {
                context.getString(R.string.recovery_copy_verification_failed)
            }
        }
        // Reconstruct and validate again from our retained archive; a preview is not a mutable DB capability.
        RestoreValidation.prepare(context, File(staged.directory, "capture.zip"), File(drive(generation), "restore")) {
            boundary(RestoreBoundary.StagedDatabaseOpening)
        }.use { validated ->
            check(validated.history == staged.history && validated.snapshot == staged.snapshot) {
                context.getString(R.string.validated_restore_changed_select_and_validate)
            }
            val next = UUID.randomUUID().toString()
            val root = File(base, next).apply { check(mkdirs()) }
            copySynced(File(validated.directory, "shop.db"), File(root, "shop.db"))
            boundary(RestoreBoundary.DatabaseStaged)
            val blobs = File(root, "blobs").apply { check(mkdirs()) }
            File(validated.directory, "blobs").listFiles().orEmpty().forEach { copySynced(it, File(blobs, it.name)) }
            sync(blobs)
            boundary(RestoreBoundary.AttachmentsStaged)
            val target = shop.driveBackup.status()
            val operational = drive(next).apply { check(mkdirs()) }
            val state = JSONObject().put("generation", next).put("connection", UUID.randomUUID().toString())
                .put("allowMobileData", target.allowMobileData)
            target.target?.let { state.put("target", JSONObject().put("account", it.account).put("folderId", it.folderId).put("folderName", it.folderName)) }
            writeSynced(File(operational, "state.json"), state.toString().toByteArray())
            syncAncestors(operational, context.noBackupFilesDir)
            boundary(RestoreBoundary.GenerationStaged)
            val provenance = JSONObject(staged.provenance.toString()).put("generation", next)
                .put("recovery", safety.file.absolutePath).put("previousGeneration", generation ?: JSONObject.NULL)
            writeSynced(File(root, "provenance.json"), provenance.toString().toByteArray())
            syncAncestors(root, context.filesDir)
            boundary(RestoreBoundary.RootPrepared)
            // AtomicFile recovers the previous entry if death interrupts this write.
            val output = journal.startWrite()
            try {
                output.write(provenance.toString().toByteArray()); output.fd.sync()
                boundary(RestoreBoundary.JournalWritten)
                journal.finishWrite(output)
            }
            catch (error: Throwable) { journal.failWrite(output); throw error }
            try {
                check(active == next) { context.getString(R.string.could_not_commit_the_restore_activation) }
                boundary(RestoreBoundary.JournalCommitted)
                sync(base)
            } finally {
                // A lost response/fsync failure after rename must still wake old handles.
                gate.changes.value++
            }
            boundary(RestoreBoundary.Activated)
        }
        safety
    }

    private class Gate {
        val mutex = Mutex()
        val changes = MutableStateFlow(0L)
        val submissions = FirestoreSubmissions()
    }
    private class Held(val gate: Gate) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Held>
    }
    private companion object {
        val gates = ConcurrentHashMap<String, Gate>()
        fun copySynced(source: File, target: File) = FileOutputStream(target).use { output -> source.inputStream().use { it.copyTo(output) }; output.fd.sync() }
        fun writeSynced(target: File, bytes: ByteArray) = FileOutputStream(target).use { it.write(bytes); it.fd.sync() }
        fun sync(directory: File) {
            val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
            try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
        }
        fun syncAncestors(directory: File, stop: File) {
            var current = directory
            while (true) { sync(current); if (current == stop) break; current = requireNotNull(current.parentFile) }
        }
    }
}
