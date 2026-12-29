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
    fun origin(): RestoreOrigin? = committedJournal()?.takeUnless { it.optString("sourceKind") == "primary-setup" }?.let { value ->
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
        val held = currentCoroutineContext()[Held]?.gates.orEmpty()
        if (gate in held) return block()
        // Trusted setup holds a distinct staged source and target. Preserve
        // both reentrant capabilities while validating the copied generation.
        return gate.mutex.withLock { withContext(Held(held + gate)) { block() } }
    }

    /**
     * Verify both the safety copy and the selected backup against their expected histories.
     * Only the journal switch makes the staged database and photos active together. Before
     * that switch a restart opens the previous shop, even if all new files reached disk.
     */
    suspend fun activate(shop: Shop, staged: ValidatedRestore, generation: String?,
        boundary: suspend (RestoreBoundary) -> Unit): LocalCapture =
        checkNotNull(activateStaged(shop, staged, generation, captureSafetyCopy = true, boundary,
            expectedDatasetId = null, requireUnsetSeed = false)) {
            context.getString(R.string.recovery_copy_verification_failed)
        }

    /**
     * Stage [validated] as a new generation and flip the journal atomically (#156).
     * [captureSafetyCopy] is restore-only; setup passes false (seed check has
     * already proven there is nothing to lose). When [requireUnsetSeed] is true the
     * current shop must still be the untouched placeholder, and when
     * [expectedDatasetId] is non-null the staged dataset must equal it — both
     * re-checked inside this lock so a stale staging can never flip.
     */
    suspend fun activateStaged(
        shop: Shop,
        validated: ValidatedRestore,
        generation: String?,
        captureSafetyCopy: Boolean,
        boundary: suspend (RestoreBoundary) -> Unit,
        expectedDatasetId: String?,
        requireUnsetSeed: Boolean,
    ): LocalCapture? = exclusive {
        checkActive(generation)
        check(!shop.hasLocalPrimaryAuthority()) { "Primary checkout authority requires explicit recovery before replacing its database" }
        if (requireUnsetSeed) {
            check(shop.isUnsetLocalSeed()) { "setup-target-changed" }
        }
        if (expectedDatasetId != null) {
            check(validated.snapshot.datasetId == expectedDatasetId) { "setup-dataset-mismatch" }
        }
        // Keep this copy outside the selected generation so it survives any later activation.
        // Exact original ordering: capture, boundary, validate — fault-injection
        // callbacks at SafetySaved corrupt the just-captured archive before validation.
        val safety = if (captureSafetyCopy) {
            shop.captureLocalBackup(File(base, "recovery")).also { captured ->
                boundary(RestoreBoundary.SafetySaved)
                shop.validateLocalRestore(captured.file).use { restored ->
                    // The current installation's numbering clock is device-only.
                    // Receipt and cart origin identities are business columns and
                    // must still compare exactly; never copy the local clock.
                    check(restored.history == shop.restoreHistory() &&
                        restored.snapshot == shop.snapshot().copy(localOriginDeviceId = "")) {
                        context.getString(R.string.recovery_copy_verification_failed)
                    }
                }
            }
        } else null
        // Reconstruct and validate again from our retained archive; a preview is not a mutable DB capability.
        RestoreValidation.prepare(context, File(validated.directory, "capture.zip"), File(drive(generation), "restore")) {
            boundary(RestoreBoundary.StagedDatabaseOpening)
        }.use { revalidated ->
            check(revalidated.history == validated.history && revalidated.snapshot == validated.snapshot) {
                context.getString(R.string.validated_restore_changed_select_and_validate)
            }
            if (requireUnsetSeed) {
                check(shop.isUnsetLocalSeed()) { "setup-target-changed" }
            }
            if (expectedDatasetId != null) {
                check(revalidated.snapshot.datasetId == expectedDatasetId) { "setup-dataset-mismatch" }
            }
            val staged = revalidated
            // The revalidated copy is a fresh ValidatedRestore built only from
            // the retained capture manifest; caller-enriched provenance added
            // after first validation (e.g. Drive's sourceWriter/sourceManifest/
            // sourceAccount/sourceFolder in DriveBackup.validateRestore) lives
            // only on `validated`. Carry the originally validated provenance
            // forward so the journal retains it, exactly as the pre-#156
            // activate() built the journal from the caller's `staged`.
            // Revalidated base fields (sourceDataset/sourceCapture/...) are
            // kept underneath; caller values win and are never invented when
            // the source had none. The new activation generation still wins.
            val validatedProvenance = validated.provenance
            val provenance = JSONObject(staged.provenance.toString())
            for (key in validatedProvenance.keys()) provenance.put(key, validatedProvenance.get(key))
            installPreparedGeneration(shop, generation, File(staged.directory, "shop.db"),
                File(staged.directory, "blobs").listFiles().orEmpty().toList(), provenance, safety, boundary)
        }
        safety
    }

    /** The new path accepts an isolated server-staged DB, not a user-supplied
     * archive. Full foreign keys/integrity and proof cursors are checked in
     * the prepared copy; the old archive validator is untouched. */
    suspend fun activatePrimarySetup(shop: Shop, staged: Shop, generation: String?,
        proof: com.nadim.bikepart.sync.PrimarySetupProof, member: com.nadim.bikepart.sync.ShopMembership,
        publicRevision: Long, privateRevision: Long, verifyImmediatelyBeforeFlip: suspend () -> Unit,
        boundary: suspend (RestoreBoundary) -> Unit) = exclusive {
        checkActive(generation)
        check(shop.isUnsetLocalSeed() && !shop.hasLocalPrimaryAuthority()) { "setup-target-changed" }
        staged.withPrimarySetupSource(proof, member, publicRevision, privateRevision) { sourceDb, blobs, revision ->
            val provenance = JSONObject().put("sourceKind", "primary-setup").put("sourceDataset", proof.scope.datasetId)
                .put("sourceRevision", revision).put("sourceCapturedAt", System.currentTimeMillis())
                .put("liveEpoch", proof.scope.liveEpoch).put("checkoutFence", proof.scope.checkoutFence)
                .put("authorityEpoch", proof.status.authorityEpoch ?: JSONObject.NULL)
                .put("confirmedSequence", proof.status.lastConfirmedSequence ?: JSONObject.NULL)
            installPreparedGeneration(shop, generation, sourceDb, blobs, provenance, null, boundary,
                validatePrepared = { root ->
                    boundary(RestoreBoundary.StagedDatabaseOpening)
                    val db = Shop.openDatabase(context, File(root, "shop.db").absolutePath)
                    try {
                        val sql = db.openHelper.writableDatabase
                        sql.query("PRAGMA integrity_check").use { check(it.moveToFirst() && it.getString(0) == "ok") }
                        sql.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
                        Shop.staged(context, db, root).validatePrimarySetupLocal(proof, member, publicRevision, privateRevision)
                        sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use { check(it.moveToFirst() && it.getInt(0) == 0) }
                    } finally { db.close() }
                }, beforeFlip = {
                    checkActive(generation)
                    check(shop.isUnsetLocalSeed()) { "setup-target-changed" }
                    verifyImmediatelyBeforeFlip()
                    check(shop.isUnsetLocalSeed()) { "setup-target-changed" }
                })
        }
    }

    private suspend fun installPreparedGeneration(shop: Shop, generation: String?, sourceDb: File,
        sourceBlobs: List<File>, provenance: JSONObject, safety: LocalCapture?,
        boundary: suspend (RestoreBoundary) -> Unit, validatePrepared: suspend (File) -> Unit = {},
        beforeFlip: suspend () -> Unit = {}) {
        val next = UUID.randomUUID().toString()
        val root = File(base, next).apply { check(mkdirs()) }
        copySynced(sourceDb, File(root, "shop.db"))
        boundary(RestoreBoundary.DatabaseStaged)
        val blobs = File(root, "blobs").apply { check(mkdirs()) }
        sourceBlobs.forEach { copySynced(it, File(blobs, it.name)) }
        sync(blobs)
        boundary(RestoreBoundary.AttachmentsStaged)
        validatePrepared(root)
        val target = shop.driveBackup.status()
        val operational = drive(next).apply { check(mkdirs()) }
        val state = JSONObject().put("generation", next).put("connection", UUID.randomUUID().toString())
            .put("allowMobileData", target.allowMobileData)
        target.target?.let { state.put("target", JSONObject().put("account", it.account).put("folderId", it.folderId).put("folderName", it.folderName)) }
        writeSynced(File(operational, "state.json"), state.toString().toByteArray())
        syncAncestors(operational, context.noBackupFilesDir)
        boundary(RestoreBoundary.GenerationStaged)
        provenance.put("generation", next)
            .put("recovery", safety?.file?.absolutePath ?: JSONObject.NULL)
            .put("previousGeneration", generation ?: JSONObject.NULL)
        writeSynced(File(root, "provenance.json"), provenance.toString().toByteArray())
        syncAncestors(root, context.filesDir)
        boundary(RestoreBoundary.RootPrepared)
        beforeFlip()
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

    /** Only delete the private deterministic fresh-setup workspace, never a
     * selected generation or the target phone's ordinary database. Caller owns
     * the per-stage setup lock and has closed every database handle. */
    fun discardPrimarySetupStage() {
        check(com.nadim.bikepart.sync.PrimarySetupStageIdentity.ownedName.matches(name) && active == null)
        if (context.getDatabasePath(name).exists()) check(context.deleteDatabase(name))
        for (path in listOf(photos(null), backups(null), drive(null), base)) {
            if (path.exists()) check(path.deleteRecursively())
        }
    }

    private class Gate {
        val mutex = Mutex()
        val changes = MutableStateFlow(0L)
        val submissions = FirestoreSubmissions()
    }
    private class Held(val gates: Set<Gate>) : AbstractCoroutineContextElement(Key) {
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
