package com.nadim.bikepart.sync

import android.content.Context
import android.os.StatFs
import com.nadim.bikepart.shop.ManagedBusinessSnapshot
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.inspectManagedBusinessSnapshot
import com.nadim.bikepart.shop.reassembleManagedArchive
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PortableBackupProgress(val verified: Int, val total: Int)
internal data class PortableRestoreMaterial(val archive: File, val source: PortableCompletedCapture)

/** Capture IDs and source bytes are immutable. Caller persists the private
 * descriptor until an explicit user resume or verified completion. No
 * background uploads or automatic live restore activation. */
internal class PortableBackupTransfer(private val client: PortableBackupClient) {
    private suspend fun dependencies(captureId: String, accountKey: String?, current: () -> Boolean): List<PhotoReference> {
        val collected = mutableListOf<PhotoReference>()
        var offset = 0
        do {
            check(current())
            val page = client.dependencies(captureId, offset, accountKey)
            collected += page.references
            require(collected.size <= 10_000)
            val next = page.nextIndex ?: break
            require(next > offset); offset = next
        } while (true)
        require(collected.map { it.sha256 } == collected.map { it.sha256 }.distinct().sorted())
        return collected
    }

    suspend fun backup(capture: ManagedBusinessSnapshot, accountKey: String, current: () -> Boolean,
        openPhoto: suspend (PhotoReference) -> InputStream?, status: (PortableBackupProgress) -> Unit): String {
        check(current())
        val begin = client.beginCapture(capture, accountKey)
        check(current())
        if (begin.status == "complete") return client.completeCapture(capture.captureId)
        if (begin.status == "pending") {
            val uploadId = requireNotNull(begin.uploadId)
            uploadPortableChunks(PortableBackupReference(capture.sha256, capture.sizeBytes), begin.nextOffset, current,
                { capture.file.inputStream() }) { client.append(capture.captureId, uploadId, it) }
        }
        check(current())
        val sealed = client.sealSnapshot(capture.captureId)
        val expected = capture.photoSets.flatMap { it.references }.distinct().sortedBy { it.sha256 }
        val remote = dependencies(capture.captureId, null, current)
        check(remote == expected && sealed.dependencyCount == expected.size) { "backup-dependency-mismatch" }
        var verified = 1
        status(PortableBackupProgress(verified, sealed.totalPins))
        for (reference in remote) {
            check(current())
            val state = client.beginPhoto(capture.captureId, reference)
            if (state.status == "pending") {
                val uploadId = requireNotNull(state.uploadId)
                uploadPortableChunks(PortableBackupReference(reference.sha256, reference.sizeBytes), state.nextOffset, current,
                    { openPhoto(reference) ?: throw ManagedPhotoFailure("backup-photo-unavailable") }) {
                    client.append(capture.captureId, uploadId, it)
                }
                check(current()); client.sealPhoto(capture.captureId, uploadId, reference)
            }
            check(current()); status(PortableBackupProgress(++verified, sealed.totalPins))
        }
        check(current())
        return client.completeCapture(capture.captureId).also { check(current()) }
    }

    /** Historical independent backup scope, not today's live locator. Download
     * and verify bounded chunks into a unique app-private staging directory,
     * reconstruct complete v3 archive; caller still validates and never silently
     * activates a live shop replacement. */
    suspend fun restore(context: Context, accountKey: String, captureId: String, parent: File, current: () -> Boolean,
        status: (PortableBackupProgress) -> Unit): PortableRestoreMaterial = withContext(Dispatchers.IO) {
        check(current())
        val selected = client.openRestore(accountKey, captureId)
        val refs = dependencies(captureId, accountKey, current)
        require(refs.size == selected.dependencyCount)
        val total = refs.fold(selected.snapshot.sizeBytes) { bytes, ref -> Math.addExact(bytes, ref.sizeBytes) }
        check(parent.isDirectory || parent.mkdirs())
        // Conservative space for downloaded objects, full archive and isolated
        // DB/blob validation copy; stop before filling phone storage.
        val requiredBytes = Math.addExact(Math.multiplyExact(total, 4), 64L * 1024 * 1024)
        check(StatFs(parent.absolutePath).availableBytes >= requiredBytes) { "backup-insufficient-local-storage" }
        val directory = File(parent, UUID.randomUUID().toString()).apply { check(mkdirs()) }
        var keep = false
        try {
            val snapshotFile = downloadPortableObject(selected.snapshot, File(directory, "business-subset.zip"), current) { offset ->
                client.readRestoreChunk(accountKey, captureId, "snapshot", selected.snapshot, offset)
            }
            val identity = selected.capture
            val subset = inspectManagedBusinessSnapshot(context, snapshotFile, selected.source, identity.captureId, identity.revision,
                identity.capturedAt, identity.roomVersion, identity.roomIdentity, selected.snapshot.sha256, selected.snapshot.sizeBytes)
            require(subset.photoSets.flatMap { it.references }.distinct().sortedBy { it.sha256 } == refs)
            var verified = 1
            status(PortableBackupProgress(verified, refs.size + 1))
            val blobDirectory = File(directory, "verified-blobs").apply { check(mkdirs()) }
            for (ref in refs) {
                check(current()); val objectRef = PortableBackupReference(ref.sha256, ref.sizeBytes)
                downloadPortableObject(objectRef, File(blobDirectory, ref.sha256), current) { offset ->
                    client.readRestoreChunk(accountKey, captureId, "photo", objectRef, offset)
                }
                status(PortableBackupProgress(++verified, refs.size + 1))
            }
            val archive = reassembleManagedArchive(context, subset, directory, current) { File(blobDirectory, it.sha256) }
            check(current()); keep = true
            PortableRestoreMaterial(archive, selected)
        } finally { if (!keep) directory.deleteRecursively() }
    }
}
