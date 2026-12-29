package com.nadim.bikepart.shop


import com.nadim.bikepart.R
import android.database.Cursor
import android.system.Os
import android.system.OsConstants
import androidx.room.withTransaction
import java.io.File
import java.io.FileOutputStream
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

data class LocalCapture(val file: File, val id: String, val revision: Long, val capturedAt: Long)
data class BackupTable(val columns: List<String>, val records: List<Map<String, String?>>)
data class BackupContents(val datasetId: String, val revision: Long, val tables: Map<String, BackupTable>, val blobs: Map<String, ByteArray>)

/** Portable codec, versioned independently of Room. Reading verifies every required byte. */
object LocalBackup {
    const val FORMAT_VERSION = 3

    fun inspect(context: android.content.Context, file: File): LocalCapture {
        readContents(context, file, includeBlobs = false)
        return ZipFile(file).use { zip ->
            val manifest = JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader(Charsets.UTF_8).use { it.readText() })
            LocalCapture(file, manifest.getString("captureId"), manifest.getString("revision").toLong(), manifest.getString("capturedAt").toLong())
        }
    }
    // Explicit coverage: a future entity must be classified before this codec can capture it.
    internal val deviceTables = setOf("workspace_access_proof", "primary_local_authority", "primary_activation_pending", "primary_stock_ledger", "secondary_checkout_requests", "secondary_stock_requests", "primary_stock_projection", "primary_stock_projection_cursor", "primary_stock_snapshot_progress", "primary_history_cursor", "customer_contact_outbox", "offline_allocations", "offline_sale_queue", "product_photo_sync", "managed_photo_state", "managed_photo_pending", "managed_photo_accepted", "stock_sync_outbox", "stock_sync_heads", "online_checkout_receipts", "live_sync_outbox", "live_sync_inbox", "live_sync_checkpoints", "live_sync_clock", "live_sync_errors", "live_sync_enrollments", "member_profiles")
    internal val businessTables = setOf("customer_contacts", "categories", "products", "balances", "opening_stock", "shop_state",
        "category_attributes", "attribute_options", "attribute_values", "motorcycle_makes", "motorcycle_models",
        "storage_locations", "product_fitments", "product_locations", "product_photos", "product_templates",
        "stock_corrections", "carts", "cart_lines", "cart_sequence", "draft_numbers", "sales", "sale_lines", "stock_arrivals",
        "barcode_aliases", "barcode_assignments", "live_record_versions")

    fun read(context: android.content.Context, file: File): BackupContents = readContents(context, file, includeBlobs = true)

    internal fun readForRestore(context: android.content.Context, file: File): BackupContents = read(context, file)

    internal fun readForRestore(context: android.content.Context, file: File, verifiedBlobDirectory: File): BackupContents =
        readContents(context, file, includeBlobs = false, verifiedBlobDirectory = verifiedBlobDirectory)

    internal fun readManagedSubset(context: android.content.Context, file: File): BackupContents =
        readContents(context, file, includeBlobs = false, managedSubset = true)

    private fun readContents(context: android.content.Context, file: File, includeBlobs: Boolean,
        verifiedBlobDirectory: File? = null, managedSubset: Boolean = false): BackupContents = ZipFile(file).use { zip ->
        val names = zip.entries().asSequence().map { it.name }.toList()
        require(names.size == names.toSet().size) { context.getString(R.string.duplicate_backup_file) }
        val manifest = JSONObject(utf8(zip.getInputStream(requireNotNull(zip.getEntry("manifest.json")) { context.getString(R.string.missing_backup_manifest) }).use {
            if (managedSubset) it.readNBytes(MAX_MANAGED_BACKUP_MANIFEST_BYTES + 1).also { bytes -> require(bytes.size <= MAX_MANAGED_BACKUP_MANIFEST_BYTES) }
            else it.readBytes()
        }))
        require(manifest.get("exportVersion") == FORMAT_VERSION) { context.getString(R.string.unsupported_export_version) }
        require((if (managedSubset) manifest.get("complete") == false && manifest.getInt("managedSubsetVersion") == 1
            else manifest.get("complete") == true && !manifest.has("managedSubsetVersion")) && manifest.getString("encoding") == "UTF-8") { context.getString(R.string.incomplete_backup_or_unsupported_encoding) }
        require(manifest.getString("revision").matches(Regex("0|[1-9][0-9]*")) && manifest.getString("revision").toLongOrNull() != null) { context.getString(R.string.invalid_capture_revision) }
        require(manifest.getString("capturedAt").toLongOrNull() != null) { context.getString(R.string.invalid_capture_time) }
        for (key in listOf("captureId", "datasetId")) require(runCatching { UUID.fromString(manifest.getString(key)).toString() == manifest.getString(key) }.getOrDefault(false)) { context.getString(R.string.invalid, key) }
        val files = manifest.getJSONArray("files")
        val verified = mutableMapOf<String, ByteArray>()
        val sizes = mutableMapOf<String, Long>()
        var subsetBytes = 0L
        for (i in 0 until files.length()) {
            val item = files.getJSONObject(i)
            val path = item.getString("path")
            require(integer(context, item, "size") >= 0) { context.getString(R.string.invalid_file_size, path) }
            require(path.matches(Regex("(tables/[a-z_]+\\.csv|blobs/[0-9a-f]{64}|schema\\.json)")))
            require(path !in sizes)
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            val isBlob = path.startsWith("blobs/")
            if (managedSubset) {
                require(!isBlob)
                subsetBytes = Math.addExact(subsetBytes, item.getLong("size"))
                require(subsetBytes <= MAX_MANAGED_BUSINESS_SNAPSHOT_BYTES)
            }
            val collected = if (!isBlob || includeBlobs) java.io.ByteArrayOutputStream() else null
            val declared = item.getLong("size")
            if (isBlob) require(declared in 1..MAX_PHOTO_BYTES)
            val target = if (isBlob && verifiedBlobDirectory != null) File(verifiedBlobDirectory, path.removePrefix("blobs/")) else null
            target?.let { require(it.parentFile == verifiedBlobDirectory && !it.exists()) }
            val output = target?.outputStream()
            try {
                zip.getInputStream(requireNotNull(zip.getEntry(path))).use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size = Math.addExact(size, count.toLong())
                        require(size <= declared) { context.getString(R.string.backup_content_failed_verification, path) }
                        digest.update(buffer, 0, count); collected?.write(buffer, 0, count); output?.write(buffer, 0, count)
                    }
                }
            } finally { output?.close() }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            require(size == item.getLong("size") && hash == item.getString("sha256")) { context.getString(R.string.backup_content_failed_verification, path) }
            if (path.startsWith("blobs/")) require(path == "blobs/$hash")
            sizes[path] = size
            val bytes = collected?.toByteArray() ?: byteArrayOf()
            verified[path] = bytes
        }
        require(names.toSet() == verified.keys + "manifest.json") { context.getString(R.string.unexpected_backup_contents) }
        val schema = JSONObject(utf8(requireNotNull(verified["schema.json"])))
        require(schema.get("roomVersion") is Int && schema.get("roomVersion") == manifest.get("roomVersion")) { context.getString(R.string.schema_version_mismatch) }
        val tableMetadata = schema.getJSONArray("tables")
        require(tableMetadata.toString() == manifest.getJSONArray("tables").toString())
        val tables = mutableMapOf<String, BackupTable>()
        for (i in 0 until tableMetadata.length()) {
            val metadata = tableMetadata.getJSONObject(i)
            val name = metadata.getString("name")
            require(name !in tables)
            val rows = decodeCsv(utf8(requireNotNull(verified["tables/$name.csv"])))
            val columns = rows.first().map { requireNotNull(it) }
            require(columns.size == columns.toSet().size) { context.getString(R.string.duplicate_column_in, name) }
            require(columns == metadata.getJSONArray("columns").let { array -> (0 until array.length()).map { array.getJSONObject(it).getString("name") } })
            require((rows.size - 1).toLong() == integer(context, metadata, "rowCount")) { context.getString(R.string.invalid_row_count, name) }
            tables[name] = BackupTable(columns, rows.drop(1).map { row -> require(row.size == columns.size); columns.zip(row).toMap() })
        }
        val sourceVersion = schema.getInt("roomVersion")
        require(sourceVersion == SHOP_SCHEMA_VERSION) { context.getString(R.string.unsupported_shop_schema_version_update_the, sourceVersion.toString()) }
        // Pre-release format 1 archives are intentionally unsupported, including former Room v1.
        val sourceDatabase = context.assets.open("com.nadim.bikepart.shop.ShopDatabase/$sourceVersion.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        require(schema.getString("roomIdentity") == sourceDatabase.getString("identityHash")) { context.getString(R.string.shop_schema_identity_does_not_match, sourceVersion.toString()) }
        val sourceEntities = sourceDatabase.getJSONArray("entities")
        val expectedTables = (0 until sourceEntities.length()).map { sourceEntities.getJSONObject(it).getString("tableName") }.toSet() - deviceTables
        require(tables.keys == expectedTables)
        require(verified.keys == tables.keys.map { "tables/$it.csv" }.toSet() + "schema.json" + verified.keys.filter { it.startsWith("blobs/") }) { context.getString(R.string.unexpected_files_outside_the_declared_schema) }
        val state = tables.getValue("shop_state").records.single()
        require(state["datasetId"] == manifest.getString("datasetId") && state["revision"] == manifest.getString("revision"))
        val dependencies = manifest.getJSONArray("dependencies")
        val blobs = verified.filterKeys { it.startsWith("blobs/") }.mapKeys { it.key.removePrefix("blobs/") }
        val expected = mutableSetOf<String>()
        val dependencySizes = mutableMapOf<String, Long>()
        for (i in 0 until dependencies.length()) {
            val dependency = dependencies.getJSONObject(i)
            val digest = dependency.getString("sha256")
            val size = integer(context, dependency, "size")
            require(digest.matches(Regex("[0-9a-f]{64}")) && size in 1..MAX_PHOTO_BYTES)
            if (!managedSubset) require(sizes["blobs/$digest"] == size)
            dependencySizes[digest] = size
            require(expected.add(digest)) { context.getString(R.string.duplicate_blob_dependency) }
        }
        require(blobs.keys == if (managedSubset) emptySet<String>() else expected)
        val references = tables["product_photos"]?.records.orEmpty().map { PhotoReference(requireNotNull(it["sha256"]), requireNotNull(it["sizeBytes"]).toLong()) } +
            tables["product_templates"]?.records.orEmpty().mapNotNull { decodeCatalog(requireNotNull(it["catalog"])).photo }
        require(references.map { it.sha256 }.toSet() == expected)
        references.forEach { require(dependencySizes[it.sha256] == it.sizeBytes) }
        BackupContents(manifest.getString("datasetId"), manifest.getString("revision").toLong(), tables, blobs)
    }

    internal fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    internal fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        .decode(java.nio.ByteBuffer.wrap(bytes)).toString()

    internal fun integer(context: android.content.Context, json: JSONObject, key: String): Long {
        val value = json.get(key)
        require(value is Int || value is Long) { context.getString(R.string.must_be_a_whole_number, key) }
        return (value as Number).toLong()
    }

    internal fun csv(rows: List<List<String?>>): ByteArray = rows.joinToString("") { row ->
        row.joinToString(",") { value -> value?.let { "\"${it.replace("\"", "\"\"")}\"" } ?: "\\N" } + "\r\n"
    }.toByteArray(Charsets.UTF_8)

    private fun decodeCsv(text: String): List<List<String?>> {
        val rows = mutableListOf<List<String?>>()
        var position = 0
        while (position < text.length) {
            val row = mutableListOf<String?>()
            while (true) {
                if (text[position] == '"') {
                    position++
                    val value = StringBuilder()
                    while (true) {
                        require(position < text.length)
                        val character = text[position++]
                        if (character != '"') value.append(character)
                        else if (position < text.length && text[position] == '"') { value.append('"'); position++ }
                        else break
                    }
                    row += value.toString()
                } else {
                    require(text.startsWith("\\N", position)); position += 2; row += null
                }
                if (position < text.length && text[position] == ',') { position++; continue }
                require(text.startsWith("\r\n", position)); position += 2; break
            }
            rows += row
        }
        return rows
    }
}

internal data class CapturedShop(val revision: Long, val time: Long, val dataset: String, val schema: JSONObject,
    val tables: Map<String, List<List<String?>>>, val photos: List<PhotoReference>)

/** Shared trusted business-table capture, with managed caller-specific scope validation and a bounded deterministic mode. */
internal suspend fun readCapturedShop(context: android.content.Context, database: ShopDatabase,
    deterministic: Boolean = false, maxTextBytes: Long? = null, validate: suspend (ShopDao) -> Unit): CapturedShop {
    return database.withTransaction {
        validate(database.dao())
        var capturedTextBytes = 0L
        val db = database.openHelper.writableDatabase
        val actual = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_master_table')").use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        check(actual == LocalBackup.businessTables + LocalBackup.deviceTables) { context.getString(R.string.update_backup_coverage_for_the_current) }
        val state = requireNotNull(database.dao().state())
        val metadata = JSONArray()
        val data = LocalBackup.businessTables.sorted().associateWith { name ->
            val columns = JSONArray()
            db.query("PRAGMA table_info(`$name`)").use { cursor -> while (cursor.moveToNext()) {
                columns.put(JSONObject().put("name", cursor.getString(1)).put("type", cursor.getString(2))
                    .put("notNull", cursor.getInt(3)).put("default", cursor.getString(4) ?: JSONObject.NULL).put("primaryKey", cursor.getInt(5)))
            } }
            val dependencies = JSONArray()
            db.query("PRAGMA foreign_key_list(`$name`)").use { cursor -> while (cursor.moveToNext()) {
                dependencies.put(JSONObject().put("table", cursor.getString(2)).put("from", cursor.getString(3)).put("to", cursor.getString(4)))
            } }
            val primary = (0 until columns.length()).map { columns.getJSONObject(it) }.filter { it.getInt("primaryKey") > 0 }
                .sortedBy { it.getInt("primaryKey") }.map { it.getString("name") }
            val order = if (deterministic && primary.isNotEmpty()) " ORDER BY " + primary.joinToString(",") { "`$it`" } else ""
            val rows = db.query("SELECT * FROM `$name`$order").use { cursor ->
                buildList {
                    add(cursor.columnNames.toList())
                    while (cursor.moveToNext()) {
                        val row = (0 until cursor.columnCount).map { index ->
                        when (cursor.getType(index)) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index).toString()
                            Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
                            else -> error("Unsupported portable column type")
                        }
                        }
                        if (maxTextBytes != null) {
                            capturedTextBytes = Math.addExact(capturedTextBytes, LocalBackup.csv(listOf(row)).size.toLong())
                            require(capturedTextBytes <= maxTextBytes) { context.getString(R.string.managed_backup_snapshot_too_large) }
                        }
                        add(row)
                    }
                }
            }
            metadata.put(JSONObject().put("name", name).put("columns", columns).put("foreignKeys", dependencies).put("rowCount", rows.size - 1))
            rows
        }
        val references = (database.dao().productPhotos().map { PhotoReference(it.sha256, it.sizeBytes) } +
            database.dao().templates().mapNotNull { decodeCatalog(it.catalog).photo }).distinct()
        val ddl = JSONArray()
        db.query("SELECT sql FROM sqlite_master WHERE type IN ('table', 'index') AND sql IS NOT NULL AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_master_table') ORDER BY type DESC, name").use { cursor ->
            while (cursor.moveToNext()) ddl.put(cursor.getString(0))
        }
        val roomIdentity = db.query("SELECT identity_hash FROM room_master_table WHERE id=42").use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) }
        val schema = JSONObject().put("roomVersion", db.version).put("roomIdentity", roomIdentity).put("sqliteSchema", ddl).put("tables", metadata)
            .put("numberingOriginDeviceId", database.dao().liveSyncClock()?.deviceId ?: JSONObject.NULL)
        CapturedShop(state.revision, System.currentTimeMillis(), state.datasetId, schema, data, references)
    }
}

/** Only the in-memory read is transactional. Disk staging never holds the business transaction. */
internal suspend fun captureBackup(context: android.content.Context, database: ShopDatabase, photos: ProductPhotos, directory: File,
    onCaptured: suspend (Long) -> Unit): LocalCapture {
    val captured = readCapturedShop(context, database) { dao ->
        check(dao.managedPhotoState() == null) { context.getString(R.string.managed_photo_backup_unavailable) }
    }
    return withContext(Dispatchers.IO) {
        check(directory.isDirectory || directory.mkdirs()) { context.getString(R.string.could_not_create_local_backup_storage) }
        val id = UUID.randomUUID().toString()
        val partial = File(directory, "$id.partial")
        val target = File(directory, "$id.zip")
        val dependencies = JSONArray().apply { captured.photos.forEach { put(JSONObject().put("sha256", it.sha256).put("size", it.sizeBytes)) } }
        // Retained even after interruption. Photo cleanup must treat these references as roots.
        FileOutputStream(File(directory, "$id.pins.json")).use { output ->
            output.write(JSONObject().put("captureId", id).put("revision", captured.revision.toString()).put("dependencies", dependencies).toString().toByteArray(Charsets.UTF_8)); output.fd.sync()
        }
        syncDirectory(directory); syncDirectory(requireNotNull(directory.parentFile))
        directory.parentFile?.parentFile?.let { syncDirectory(it) }
        onCaptured(captured.revision)
        val manifestFiles = JSONArray()
        FileOutputStream(partial).use { output ->
            ZipOutputStream(output).use { zip ->
                fun entry(path: String, bytes: ByteArray) {
                    zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
                    manifestFiles.put(JSONObject().put("path", path).put("size", bytes.size.toLong()).put("sha256", LocalBackup.hash(bytes)))
                }
                entry("schema.json", captured.schema.toString().toByteArray(Charsets.UTF_8))
                for ((name, rows) in captured.tables) { currentCoroutineContext().ensureActive(); entry("tables/$name.csv", LocalBackup.csv(rows)) }
                for (reference in captured.photos) {
                    currentCoroutineContext().ensureActive()
                    entry("blobs/${reference.sha256}", checkNotNull(photos.read(reference)) { "A required photo is missing or damaged" })
                }
                val manifest = JSONObject().put("exportVersion", LocalBackup.FORMAT_VERSION).put("roomVersion", captured.schema.getInt("roomVersion"))
                    .put("captureId", id).put("datasetId", captured.dataset).put("revision", captured.revision.toString()).put("capturedAt", captured.time.toString())
                    .put("encoding", "UTF-8").put("csv", "RFC4180; all non-null fields quoted; unquoted \\N is null; integers base10; decimals exact text")
                    .put("complete", true).put("files", manifestFiles).put("dependencies", dependencies)
                    .put("tables", captured.schema.getJSONArray("tables"))
                zip.putNextEntry(ZipEntry("manifest.json")); zip.write(manifest.toString().toByteArray(Charsets.UTF_8)); zip.closeEntry()
                zip.finish(); zip.flush(); output.fd.sync()
            }
        }
        LocalBackup.inspect(context, partial)
        currentCoroutineContext().ensureActive()
        Os.rename(partial.path, target.path)
        syncDirectory(directory)
        LocalCapture(target, id, captured.revision, captured.time)
    }
}

internal fun syncDirectory(directory: File) {
    val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
    try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
}
