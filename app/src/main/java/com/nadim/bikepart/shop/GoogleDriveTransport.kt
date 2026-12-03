package com.nadim.bikepart.shop


import com.nadim.bikepart.R
import com.nadim.bikepart.sync.PrivatePhotoDrive
import com.nadim.bikepart.sync.requireDriveId
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement

private val driveJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class DriveGeneratedIds(val ids: List<String>)

@Serializable
private data class DriveFileMetadata(
    val id: String,
    val mimeType: String,
    val trashed: Boolean = false,
    val ownedByMe: Boolean = false,
    val capabilities: DriveCapabilities? = null,
    val parents: List<String>? = null,
)

@Serializable
private data class DriveCapabilities(
    val canListChildren: Boolean = false,
    val canDelete: Boolean = false,
)

@Serializable
private data class DriveInventoryEntry(
    val id: String,
    val name: String,
    val size: JsonPrimitive? = null,
    val version: JsonPrimitive? = null,
    val capabilities: DriveCapabilities? = null,
)

@Serializable
private data class DriveFilePage(
    val files: List<DriveInventoryEntry>,
    val nextPageToken: String? = null,
    val incompleteSearch: Boolean = false,
)

@Serializable
private data class DriveFileCreate(
    val name: String,
    val mimeType: String,
    val id: String? = null,
    val parents: List<String>? = null,
)

@Serializable
private data class DrivePermissionList(val permissions: List<DrivePermission>)

@Serializable
private data class DrivePermission(val type: String, val role: String)

/** Token stays in memory; session URLs stay in the non-exported operational journal. */
internal data class DriveHttpResponse(val code: Int, val bytes: ByteArray, val location: String?, val range: String?)

internal class GoogleDriveTransport internal constructor(private val context: android.content.Context, private val token: String,
    private val fullMetadataAccess: Boolean = false,
    private val privateUploads: Boolean = false,
    private val exchange: (suspend (String, String, ByteArray?, Map<String, String>) -> DriveHttpResponse)?,
) : PrivatePhotoDrive {
    constructor(context: android.content.Context, token: String) : this(context, token, exchange = null)
    constructor(context: android.content.Context, token: String, fullMetadataAccess: Boolean) : this(context, token, fullMetadataAccess, exchange = null)
    constructor(context: android.content.Context, token: String, beforeRequest: suspend () -> Unit) : this(context, token, exchange = null) {
        this.beforeRequest = beforeRequest
    }
    private var beforeRequest: suspend () -> Unit = {}
    companion object {
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"

        fun forProductPhotos(context: android.content.Context, token: String, beforeRequest: () -> Unit) =
            GoogleDriveTransport(context, token, privateUploads = true, exchange = null).apply { this.beforeRequest = { beforeRequest() } }
    }
    private suspend fun request(url: String, method: String = "GET", bytes: ByteArray? = null, headers: Map<String, String> = emptyMap(), maxResponseBytes: Int? = null): DriveHttpResponse = withContext(Dispatchers.IO) {
        beforeRequest()
        val uri = java.net.URI(url)
        require(uri.scheme == "https" && uri.host == "www.googleapis.com") { context.getString(R.string.invalid_drive_upload_session) }
        exchange?.let { return@withContext it(url, method, bytes, headers) }
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method; connection.instanceFollowRedirects = false
            connection.connectTimeout = 30_000; connection.readTimeout = 60_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (bytes != null) { connection.doOutput = true; connection.setFixedLengthStreamingMode(bytes.size); connection.outputStream.use { it.write(bytes) } }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)?.use {
                if (maxResponseBytes == null) it.readBytes() else it.readNBytes(maxResponseBytes + 1)
            } ?: byteArrayOf()
            if (maxResponseBytes != null && body.size > maxResponseBytes) {
                throw IOException(context.getString(R.string.choose_a_photo_no_larger_than))
            }
            DriveHttpResponse(code, body, connection.getHeaderField("Location"), connection.getHeaderField("Range"))
        } finally { connection.disconnect() }
    }
    private fun DriveHttpResponse.checked(): DriveHttpResponse {
        if (code !in 200..299) throw IOException(if (code == 401 || code == 403) context.getString(R.string.drive_access_needs_repair_reconnect_the) else context.getString(R.string.drive_request_failed_retry_the_previous, code.toString()))
        return this
    }
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    private inline fun <reified T> DriveHttpResponse.decode(): T =
        driveJson.decodeFromString(checked().bytes.decodeToString())

    override suspend fun newId(): String =
        request("$API/files/generateIds?count=1&space=drive&type=files")
            .decode<DriveGeneratedIds>().ids.first()
    override suspend fun download(id: String): ByteArray? {
        val response = request("$API/files/${encode(id)}?alt=media")
        return if (response.code == 404) null else response.checked().bytes
    }
    override suspend fun downloadPhoto(id: String): ByteArray? {
        val response = request("$API/files/${encode(id)}?alt=media", maxResponseBytes = MAX_PHOTO_BYTES.toInt())
        return if (response.code == 404) null else response.checked().bytes
    }
    override suspend fun replace(id: String, bytes: ByteArray) {
        request("https://www.googleapis.com/upload/drive/v3/files/${encode(id)}?uploadType=media", "PATCH", bytes,
            mapOf("Content-Type" to "application/json; charset=UTF-8")).checked()
    }
    override suspend fun list(folder: String): List<DriveEntry> = listQuery("'${folder.replace("'", "\\'")}' in parents and trashed = false")
    override suspend fun inventory(folder: String): DriveInventory {
        check(fullMetadataAccess) { context.getString(R.string.complete_drive_metadata_access_is_required) }
        val metadata = request("$API/files/${encode(folder)}?fields=id,mimeType,trashed,ownedByMe,capabilities(canListChildren)")
            .decode<DriveFileMetadata>()
        val owner = metadata.id == folder && metadata.mimeType == FOLDER_MIME_TYPE &&
            !metadata.trashed && metadata.ownedByMe && metadata.capabilities?.canListChildren == true
        check(owner) { context.getString(R.string.folder_ownership_or_listing_permissions_are_2) }
        val entries = queryFiles("'${folder.replace("'", "\\'")}' in parents and trashed = false", "id,name,size,version,capabilities(canDelete)").map { file ->
            DriveStoredFile(
                file.id,
                file.name,
                file.size?.contentOrNull?.toLongOrNull(),
                file.capabilities?.canDelete == true,
                file.version?.contentOrNull?.takeIf(String::isNotBlank),
            )
        }
        return DriveInventory(entries, owner)
    }
    override suspend fun delete(id: String) {
        request("$API/files/${encode(id)}", "DELETE").checked()
    }
    suspend fun folders(): List<DriveEntry> = listQuery("mimeType = 'application/vnd.google-apps.folder' and trashed = false")
    private suspend fun listQuery(query: String): List<DriveEntry> =
        queryFiles(query, "id,name").map { DriveEntry(it.id, it.name) }

    private suspend fun queryFiles(query: String, fields: String): List<DriveInventoryEntry> {
        val result = mutableListOf<DriveInventoryEntry>()
        var page = ""
        val pages = mutableSetOf<String>()
        do {
            check(pages.add(page)) { context.getString(R.string.drive_pagination_repeated_listing_is_uncertain) }
            val listing = request("$API/files?q=${encode(query)}&fields=nextPageToken,incompleteSearch,files($fields)&pageSize=1000&pageToken=${encode(page)}")
                .decode<DriveFilePage>()
            check(!listing.incompleteSearch) { context.getString(R.string.drive_listing_was_incomplete_retry_later) }
            result += listing.files
            page = listing.nextPageToken.orEmpty()
        } while (page.isNotEmpty())
        check(result.map { it.id }.toSet().size == result.size) { context.getString(R.string.drive_listing_duplicated_a_file_retry) }
        return result
    }

    suspend fun createFolder(name: String): DriveEntry {
        require(name.isNotBlank())
        val metadata = DriveFileCreate(name.trim(), FOLDER_MIME_TYPE)
        val file = request(
            "$API/files?fields=id,name", "POST", driveJson.encodeToString(metadata).encodeToByteArray(),
            mapOf("Content-Type" to "application/json; charset=UTF-8"),
        ).decode<DriveInventoryEntry>()
        return DriveEntry(file.id, file.name)
    }
    override suspend fun ensurePrivatePhotoFolder(id: String) {
        requireDriveId(id)
        val existing = request("$API/files/$id?fields=id")
        if (existing.code == 404) {
            val folder = DriveFileCreate(context.getString(R.string.private_product_photos), FOLDER_MIME_TYPE, id)
            val created = request("$API/files?ignoreDefaultVisibility=true&fields=id", "POST", driveJson.encodeToString(folder).encodeToByteArray(),
                mapOf("Content-Type" to "application/json; charset=UTF-8"))
            if (created.code != 409) created.checked()
        } else existing.checked()
        verifyPrivatePhotoFolder(id)
    }

    override suspend fun verifyPrivatePhotoFolder(id: String) = verifyPrivatePhotoEntry(id, parent = null)

    override suspend fun verifyPrivatePhotoFile(id: String, folderId: String) = verifyPrivatePhotoEntry(id, parent = folderId)

    private suspend fun verifyPrivatePhotoEntry(id: String, parent: String?) {
        requireDriveId(id)
        val metadata = request("$API/files/$id?fields=id,mimeType,trashed,ownedByMe,driveId,parents")
            .decode<JsonObject>()
        val file = driveJson.decodeFromJsonElement<DriveFileMetadata>(metadata)
        val expectedType = if (parent == null) FOLDER_MIME_TYPE else "application/octet-stream"
        val belongsToFolder = parent == null || file.parents?.singleOrNull() == parent
        if (file.id != id || file.trashed || !file.ownedByMe ||
            "driveId" in metadata || file.mimeType != expectedType || !belongsToFolder) {
            throw IOException(context.getString(R.string.private_photo_drive_error))
        }
        val response = request("$API/files/$id/permissions?pageSize=100&fields=nextPageToken,permissions(type,role)")
            .decode<JsonObject>()
        val permissions = driveJson.decodeFromJsonElement<DrivePermissionList>(response).permissions
        if ("nextPageToken" in response || permissions.singleOrNull() != DrivePermission("user", "owner")) {
            throw IOException(context.getString(R.string.private_photo_drive_error))
        }
    }

    override suspend fun upload(id: String, folder: String, name: String, bytes: ByteArray, session: String?, progress: suspend (String?, Long) -> Unit) {
        var uri = session
        var offset = 0L
        if (uri != null) {
            val status = request(uri, "PUT", byteArrayOf(), mapOf("Content-Range" to "bytes */${bytes.size}"))
            when (status.code) {
                200, 201 -> return
                308 -> offset = status.range?.substringAfterLast('-')?.toLong()?.plus(1) ?: 0L
                404, 410 -> { uri = null; progress(null, 0) }
                else -> status.checked()
            }
        }
        if (uri == null) {
            val metadata = DriveFileCreate(name, "application/octet-stream", id, listOf(folder))
            val visibility = if (privateUploads) "&ignoreDefaultVisibility=true" else ""
            val response = request("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable$visibility", "POST", driveJson.encodeToString(metadata).encodeToByteArray(),
                mapOf("Content-Type" to "application/json; charset=UTF-8", "X-Upload-Content-Type" to "application/octet-stream", "X-Upload-Content-Length" to bytes.size.toString())).checked()
            uri = requireNotNull(response.location); progress(uri, 0)
        }
        do {
            val end = minOf(offset + 256 * 1024, bytes.size.toLong())
            val response = request(uri, "PUT", bytes.copyOfRange(offset.toInt(), end.toInt()), mapOf("Content-Type" to "application/octet-stream", "Content-Range" to if (bytes.isEmpty()) "bytes */0" else "bytes $offset-${end - 1}/${bytes.size}"))
            if (response.code in 200..299) { progress(uri, bytes.size.toLong()); return }
            if (response.code != 308) response.checked()
            val accepted = response.range?.substringAfterLast('-')?.toLong()?.plus(1) ?: 0L
            check(accepted > offset && accepted <= end) { context.getString(R.string.drive_upload_made_no_progress_retry) }
            offset = accepted; progress(uri, offset)
        } while (offset < bytes.size)
        throw IOException(context.getString(R.string.upload_completion_requires_reconciliation_retry))
    }
}
