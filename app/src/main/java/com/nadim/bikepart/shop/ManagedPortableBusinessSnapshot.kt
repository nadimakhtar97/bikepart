package com.nadim.bikepart.shop

import android.content.Context
import android.system.Os
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.ManagedPhotoScope
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val MAX_MANAGED_BUSINESS_SNAPSHOT_BYTES = 64L * 1024 * 1024
internal const val MAX_MANAGED_BACKUP_MANIFEST_BYTES = 2 * 1024 * 1024
internal data class ManagedBackupPhotoSet(val kind: String, val id: String, val references: List<PhotoReference>)
internal data class ManagedBusinessSnapshot(val file: File, val scope: ManagedPhotoScope, val captureId: String, val revision: Long,
    val capturedAt: Long, val roomVersion: Int, val roomIdentity: String, val sha256: String, val sizeBytes: Long,
    val photoSets: List<ManagedBackupPhotoSet>)

private fun List<List<String?>>.records(): List<Map<String, String?>> {
    val columns = first().map { requireNotNull(it) }
    return drop(1).map { row -> columns.zip(row).toMap() }
}
private fun photoSets(products: List<Map<String, String?>>, templates: List<Map<String, String?>>): List<ManagedBackupPhotoSet> =
    (products.groupBy { requireNotNull(it["productId"]) }.map { (id, rows) ->
        val ordered = rows.sortedBy { requireNotNull(it["position"]).toInt() }
        require(ordered.map { requireNotNull(it["position"]).toInt() } == ordered.indices.toList())
        ManagedBackupPhotoSet("product", id, ordered.map { PhotoReference(requireNotNull(it["sha256"]), requireNotNull(it["sizeBytes"]).toLong()) })
    } + templates.mapNotNull { row -> decodeCatalog(requireNotNull(row["catalog"])).photo?.let { ManagedBackupPhotoSet("template", requireNotNull(row["id"]), listOf(it)) } })
        .sortedBy { "${it.kind}:${it.id}" }.also { sets ->
            require(sets.sumOf { it.references.size } <= 10_000)
            require(sets.map { "${it.kind}:${it.id}" }.distinct().size == sets.size)
            sets.forEach { set -> require(UUID.fromString(set.id).toString() == set.id && set.references.map { it.sha256 }.distinct().size == set.references.size) }
            require(sets.flatMap { it.references }.groupBy { it.sha256 }.values.all { refs -> refs.map { it.sizeBytes }.distinct().size == 1 })
        }
private fun checksum() = MessageDigest.getInstance("SHA-256")
private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }
private suspend fun InputStream.copyVerified(output: java.io.OutputStream?, declared: Long, expectedHash: String): Long {
    var copied = 0L
    val digest = checksum()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count < 0) break
        copied += count
        require(copied <= declared)
        digest.update(buffer, 0, count); output?.write(buffer, 0, count)
    }
    require(copied == declared && digest.hex() == expectedHash) { "managed-backup-verification-failed" }
    return copied
}
private suspend fun hashFile(file: File): String {
    val digest = checksum()
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) { currentCoroutineContext().ensureActive(); val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
    }
    return digest.hex()
}

/** The incomplete managed subset is NOT a legacy restore point. Freeze only
 * consistent accepted product references and local business data; photo bytes
 * are independent portable objects. The artifact remains app-private. */
internal suspend fun captureManagedBusinessSnapshot(context: Context, database: ShopDatabase, directory: File,
    scope: ManagedPhotoScope, member: ShopMembership, current: () -> Boolean): ManagedBusinessSnapshot {
    val captured = readCapturedShop(context, database, deterministic = true, maxTextBytes = MAX_MANAGED_BUSINESS_SNAPSHOT_BYTES) { dao ->
        val mode = dao.managedPhotoState()
        check(current() && member.role == ShopRole.Admin && mode?.matches(scope) == true && mode.editorUid == member.uid &&
            mode.metadataReady && dao.datasetId() == scope.datasetId && dao.managedPhotoPendingRows().isEmpty()) { context.getString(R.string.managed_photo_backup_waiting) }
        val accepted = dao.managedPhotoAcceptedRows().associate { it.productId to it.head().photos }
        val local = dao.productPhotos().groupBy { it.productId }.mapValues { (_, rows) -> rows.map { PhotoReference(it.sha256, it.sizeBytes) } }
        check(local.all { (id, refs) -> accepted[id] == refs } && accepted.all { (id, refs) -> dao.product(id) == null || local[id].orEmpty() == refs }) {
            context.getString(R.string.managed_photo_backup_waiting)
        }
    }
    val sets = photoSets(captured.tables.getValue("product_photos").records(), captured.tables.getValue("product_templates").records())
    val photos = sets.flatMap { it.references }.distinct().sortedBy { it.sha256 }
    require(photos.toSet() == captured.photos.toSet())
    return withContext(Dispatchers.IO) {
        check(current() && (directory.isDirectory || directory.mkdirs()))
        syncDirectory(directory); directory.parentFile?.let(::syncDirectory)
        val id = UUID.randomUUID().toString()
        val partial = File(directory, "$id.partial")
        val target = File(directory, "$id.managed-subset.zip")
        try {
            val files = JSONArray()
            FileOutputStream(partial).use { output -> ZipOutputStream(output).use { zip ->
                suspend fun entry(path: String, chunks: Sequence<ByteArray>) {
                    val digest = checksum(); var size = 0L
                    zip.putNextEntry(ZipEntry(path).apply { time = 0 })
                    for (bytes in chunks) { currentCoroutineContext().ensureActive(); size += bytes.size; digest.update(bytes); zip.write(bytes) }
                    zip.closeEntry(); files.put(JSONObject().put("path", path).put("size", size).put("sha256", digest.hex()))
                }
                entry("schema.json", sequenceOf(captured.schema.toString().encodeToByteArray()))
                for ((name, rows) in captured.tables) entry("tables/$name.csv", rows.asSequence().map { LocalBackup.csv(listOf(it)) })
                val dependencies = JSONArray().apply { photos.forEach { put(JSONObject().put("sha256", it.sha256).put("size", it.sizeBytes)) } }
                val manifest = JSONObject().put("exportVersion", LocalBackup.FORMAT_VERSION).put("roomVersion", captured.schema.getInt("roomVersion"))
                    .put("captureId", id).put("datasetId", captured.dataset).put("revision", captured.revision.toString()).put("capturedAt", captured.time.toString())
                    .put("encoding", "UTF-8").put("csv", "RFC4180; all non-null fields quoted; unquoted \\N is null; integers base10; decimals exact text")
                    .put("complete", false).put("managedSubsetVersion", 1).put("files", files).put("dependencies", dependencies)
                    .put("tables", captured.schema.getJSONArray("tables"))
                val manifestBytes = manifest.toString().encodeToByteArray()
                require(manifestBytes.size <= MAX_MANAGED_BACKUP_MANIFEST_BYTES)
                zip.putNextEntry(ZipEntry("manifest.json").apply { time = 0 }); zip.write(manifestBytes); zip.closeEntry()
                zip.finish(); zip.flush(); output.fd.sync()
            } }
            require(partial.length() in 1..MAX_MANAGED_BUSINESS_SNAPSHOT_BYTES)
            val verified = LocalBackup.readManagedSubset(context, partial)
            require(photoSets(verified.tables.getValue("product_photos").records, verified.tables.getValue("product_templates").records) == sets)
            val hash = hashFile(partial)
            check(current()); Os.rename(partial.path, target.path); syncDirectory(directory)
            ManagedBusinessSnapshot(target, scope, id, captured.revision, captured.time, captured.schema.getInt("roomVersion"),
                captured.schema.getString("roomIdentity"), hash, target.length(), sets)
        } finally { partial.delete() }
    }
}

/** Independently derive ordered owners/refs from a downloaded exact subset. */
internal suspend fun inspectManagedBusinessSnapshot(context: Context, file: File, source: ManagedPhotoScope, captureId: String,
    revision: Long, capturedAt: Long, roomVersion: Int, roomIdentity: String, sha256: String, sizeBytes: Long): ManagedBusinessSnapshot = withContext(Dispatchers.IO) {
    require(file.length() == sizeBytes && sizeBytes in 1..MAX_MANAGED_BUSINESS_SNAPSHOT_BYTES && hashFile(file) == sha256)
    val parsed = LocalBackup.readManagedSubset(context, file)
    require(parsed.datasetId == source.datasetId && parsed.revision == revision)
    ZipFile(file).use { zip ->
        val manifest = JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).use { LocalBackup.utf8(it.readNBytes(MAX_MANAGED_BACKUP_MANIFEST_BYTES + 1)) })
        val schema = JSONObject(zip.getInputStream(zip.getEntry("schema.json")).use { LocalBackup.utf8(it.readNBytes(MAX_MANAGED_BACKUP_MANIFEST_BYTES + 1)) })
        require(manifest.getString("captureId") == captureId && manifest.getString("capturedAt").toLong() == capturedAt &&
            manifest.getInt("roomVersion") == roomVersion && schema.getString("roomIdentity") == roomIdentity)
    }
    ManagedBusinessSnapshot(file, source, captureId, revision, capturedAt, roomVersion, roomIdentity, sha256, sizeBytes,
        photoSets(parsed.tables.getValue("product_photos").records, parsed.tables.getValue("product_templates").records))
}

/** Rebuild a complete v3 archive using verified independent backup blobs only.
 * The returned file is still isolated staging; caller must run full existing
 * restore validation and obtain separate replacement/activation approval. */
internal suspend fun reassembleManagedArchive(context: Context, capture: ManagedBusinessSnapshot, directory: File,
    current: () -> Boolean, blobFile: suspend (PhotoReference) -> File): File = withContext(Dispatchers.IO) {
    require(current() && capture.file.length() == capture.sizeBytes && capture.sizeBytes in 1..MAX_MANAGED_BUSINESS_SNAPSHOT_BYTES)
    require(hashFile(capture.file) == capture.sha256)
    val subset = LocalBackup.readManagedSubset(context, capture.file)
    require(subset.datasetId == capture.scope.datasetId && subset.revision == capture.revision)
    val sets = photoSets(subset.tables.getValue("product_photos").records, subset.tables.getValue("product_templates").records)
    require(sets == capture.photoSets)
    check(directory.isDirectory || directory.mkdirs())
    val partial = File(directory, UUID.randomUUID().toString() + ".partial")
    val target = File(directory, UUID.randomUUID().toString() + ".zip")
    try {
        ZipFile(capture.file).use { source ->
            val manifest = JSONObject(source.getInputStream(source.getEntry("manifest.json")).use { LocalBackup.utf8(it.readNBytes(MAX_MANAGED_BACKUP_MANIFEST_BYTES + 1)) })
            require(manifest.getString("captureId") == capture.captureId && manifest.getString("capturedAt").toLong() == capture.capturedAt && manifest.getInt("roomVersion") == capture.roomVersion)
            val schema = JSONObject(source.getInputStream(source.getEntry("schema.json")).use { LocalBackup.utf8(it.readNBytes(MAX_MANAGED_BACKUP_MANIFEST_BYTES + 1)) })
            require(schema.getString("roomIdentity") == capture.roomIdentity)
            val files = manifest.getJSONArray("files")
            FileOutputStream(partial).use { output -> ZipOutputStream(output).use { zip ->
                for (index in 0 until files.length()) {
                    check(current()); val item = files.getJSONObject(index); val path = item.getString("path")
                    zip.putNextEntry(ZipEntry(path).apply { time = 0 })
                    source.getInputStream(source.getEntry(path)).use { it.copyVerified(zip, item.getLong("size"), item.getString("sha256")) }
                    zip.closeEntry()
                }
                for (ref in sets.flatMap { it.references }.distinct().sortedBy { it.sha256 }) {
                    check(current()); val file = blobFile(ref); require(file.isFile && file.length() == ref.sizeBytes)
                    val path = "blobs/${ref.sha256}"; zip.putNextEntry(ZipEntry(path).apply { time = 0 })
                    file.inputStream().use { it.copyVerified(zip, ref.sizeBytes, ref.sha256) }; zip.closeEntry()
                    files.put(JSONObject().put("path", path).put("size", ref.sizeBytes).put("sha256", ref.sha256))
                }
                manifest.remove("managedSubsetVersion"); manifest.put("complete", true)
                zip.putNextEntry(ZipEntry("manifest.json").apply { time = 0 }); zip.write(manifest.toString().encodeToByteArray()); zip.closeEntry()
                zip.finish(); zip.flush(); output.fd.sync()
            } }
        }
        check(current()); LocalBackup.inspect(context, partial); Os.rename(partial.path, target.path); syncDirectory(directory); target
    } finally { partial.delete() }
}
