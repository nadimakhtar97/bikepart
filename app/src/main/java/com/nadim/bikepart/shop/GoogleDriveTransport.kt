package com.nadim.bikepart.shop

import com.nadim.bikepart.BuildConfig

import android.content.Context
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.PrivatePhotoDrive
import com.nadim.bikepart.sync.requireDriveId
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.HeaderMap
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Streaming
import retrofit2.http.Tag
import retrofit2.http.Url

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
    val name: String? = null,
    val appProperties: Map<String, String>? = null,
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
    val appProperties: Map<String, String>? = null,
)

@Serializable
private data class DrivePermissionList(val permissions: List<DrivePermission>)

@Serializable
private data class DrivePermission(val type: String, val role: String)

private const val DRIVE_HOST = "www.googleapis.com"
private const val DRIVE_BASE_URL = "https://$DRIVE_HOST/"

private data class DriveResponseLimit(val bytes: Int, val message: () -> String)

private val driveClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        // OkHttp can retry a 503 with Retry-After: 0 independently of retryOnConnectionFailure.
        // Leave retries to callers so every request runs the transfer's beforeRequest check.
        if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
    }
    .addInterceptor { chain ->
        val request = chain.request()
        val response = chain.proceed(request)
        val limit = request.tag(DriveResponseLimit::class.java)
        if (limit != null) {
            // Retrofit buffers error responses even when the endpoint is marked @Streaming.
            // Apply the limit before Retrofit handles either a successful or unsuccessful body.
            try {
                if (response.body?.source()?.request(limit.bytes.toLong() + 1) == true) {
                    throw IOException(limit.message())
                }
            } catch (error: IOException) {
                response.close()
                throw error
            }
        }
        response
    }
    .build()

private interface DriveApi {
    @Streaming
    @GET
    fun get(@Url url: String, @HeaderMap headers: Map<String, String>, @Tag limit: DriveResponseLimit?): Call<ResponseBody>

    @Streaming
    @DELETE
    fun delete(@Url url: String, @HeaderMap headers: Map<String, String>): Call<ResponseBody>

    @Streaming
    @PATCH
    fun patch(@Url url: String, @HeaderMap headers: Map<String, String>, @Body body: RequestBody): Call<ResponseBody>

    @Streaming
    @POST
    fun post(@Url url: String, @HeaderMap headers: Map<String, String>, @Body body: RequestBody): Call<ResponseBody>

    @Streaming
    @PUT
    fun put(@Url url: String, @HeaderMap headers: Map<String, String>, @Body body: RequestBody): Call<ResponseBody>
}

private fun driveApi(client: OkHttpClient): DriveApi = Retrofit.Builder()
    .baseUrl(DRIVE_BASE_URL)
    .client(client)
    .build()
    .create(DriveApi::class.java)

private val defaultDriveApi = driveApi(driveClient)

private data class DriveHttpResponse(val code: Int, val bytes: ByteArray, val location: String?, val range: String?)

/** Token stays in memory; session URLs stay in the non-exported operational journal. */
internal class GoogleDriveTransport(
    private val context: Context,
    private val token: String,
    private val fullMetadataAccess: Boolean = false,
    private val privateUploads: Boolean = false,
    interceptor: Interceptor? = null,
    private val beforeRequest: suspend () -> Unit = {},
    private val stagingBinding: StagingPhotoBinding? = null,
) : PrivatePhotoDrive {
    init {
        check(driveTransportAllowed(BuildConfig.BUILD_TYPE, BuildConfig.CONNECTED_STAGING, privateUploads,
            connectedStagingDriveIdentity(context))) { "Drive transport is disabled for this build" }
        check(stagingBinding == null || privateUploads && !fullMetadataAccess)
        check(BuildConfig.BUILD_TYPE != "staging" || stagingBinding != null)
    }
    private var verifiedStagingFolder: String? = null
    private var verifiedStagingAccount = false

    private suspend fun verifyStagingAccount() {
        val binding = stagingBinding ?: return
        if (verifiedStagingAccount) return
        val about = request("$API/about?fields=user(emailAddress)").decode<JsonObject>()
        val email = (about["user"] as? JsonObject)?.get("emailAddress")?.jsonPrimitive?.contentOrNull
        if (!binding.matchesEmail(email)) throw com.nadim.bikepart.sync.PrivatePhotoAccountMismatch()
        verifiedStagingAccount = true
    }

    private fun requireBackupTransport() {
        check(stagingBinding == null) { "Drive backup is disabled in Staging" }
    }

    private fun requireVerifiedStagingFolder(folder: String? = null): String? {
        if (stagingBinding == null) return null
        val verified = checkNotNull(verifiedStagingFolder) { "Staging photo folder not verified" }
        check(folder == null || folder == verified) { "Staging photo folder mismatch" }
        return verified
    }

    private val api = if (interceptor == null) {
        defaultDriveApi
    } else {
        driveApi(driveClient.newBuilder().addInterceptor(interceptor).build())
    }

    companion object {
        private const val API = "${DRIVE_BASE_URL}drive/v3"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"

        fun forProductPhotos(context: Context, token: String, datasetId: String, ownerUid: String, accountEmail: String?, beforeRequest: () -> Unit) =
            GoogleDriveTransport(context, token, privateUploads = true, beforeRequest = { beforeRequest() },
                stagingBinding = if (BuildConfig.CONNECTED_STAGING) StagingPhotoBinding(datasetId, ownerUid, requireNotNull(accountEmail)) else null)
    }

    private fun validateDriveUrl(url: String) {
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            null
        }
        require(uri?.scheme == "https" && uri.host == DRIVE_HOST && uri.rawUserInfo == null) {
            context.getString(R.string.invalid_drive_upload_session)
        }
    }

    private suspend fun request(
        url: String,
        method: String = "GET",
        bytes: ByteArray? = null,
        headers: Map<String, String> = emptyMap(),
        maxResponseBytes: Int? = null,
    ): DriveHttpResponse = withContext(Dispatchers.IO) {
        beforeRequest()
        ensureActive()
        validateDriveUrl(url)
        val requestHeaders = headers + ("Authorization" to "Bearer $token")
        val call = when (method) {
            "GET" -> api.get(url, requestHeaders, maxResponseBytes?.let { limit ->
                DriveResponseLimit(limit) { context.getString(R.string.choose_a_photo_no_larger_than) }
            })
            "DELETE" -> api.delete(url, requestHeaders)
            "PATCH" -> api.patch(url, requestHeaders, requireNotNull(bytes).toRequestBody())
            "POST" -> api.post(url, requestHeaders, requireNotNull(bytes).toRequestBody())
            "PUT" -> api.put(url, requestHeaders, requireNotNull(bytes).toRequestBody())
            else -> error("Unsupported Drive request method")
        }
        val response = call.execute()
        val body = if (response.isSuccessful) response.body() else response.errorBody()
        DriveHttpResponse(
            response.code(),
            body?.use { it.byteStream().readBytes() } ?: byteArrayOf(),
            response.headers()["Location"],
            response.headers()["Range"],
        )
    }
    private fun DriveHttpResponse.checked(): DriveHttpResponse {
        if (code !in 200..299) throw IOException(if (code == 401 || code == 403) context.getString(R.string.drive_access_needs_repair_reconnect_the) else context.getString(R.string.drive_request_failed_retry_the_previous, code.toString()))
        return this
    }
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    private inline fun <reified T> DriveHttpResponse.decode(): T =
        driveJson.decodeFromString(checked().bytes.decodeToString())

    override suspend fun newId(): String {
        verifyStagingAccount()
        return request("$API/files/generateIds?count=1&space=drive&type=files")
            .decode<DriveGeneratedIds>().ids.first()
    }
    override suspend fun download(id: String): ByteArray? {
        requireBackupTransport()
        val response = request("$API/files/${encode(id)}?alt=media")
        return if (response.code == 404) null else response.checked().bytes
    }
    override suspend fun downloadPhoto(id: String): ByteArray? {
        requireVerifiedStagingFolder()?.let { folder ->
            if (!verifyPrivatePhotoEntry(id, folder, allowMissing = true)) return null
        }
        val response = request("$API/files/${encode(id)}?alt=media", maxResponseBytes = MAX_PHOTO_BYTES.toInt())
        return if (response.code == 404) null else response.checked().bytes
    }
    override suspend fun replace(id: String, bytes: ByteArray) {
        requireBackupTransport()
        request("https://www.googleapis.com/upload/drive/v3/files/${encode(id)}?uploadType=media", "PATCH", bytes,
            mapOf("Content-Type" to "application/json; charset=UTF-8")).checked()
    }
    override suspend fun list(folder: String): List<DriveEntry> {
        requireBackupTransport()
        return listQuery("'${folder.replace("'", "\\'")}' in parents and trashed = false")
    }
    override suspend fun inventory(folder: String): DriveInventory {
        requireBackupTransport()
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
        requireBackupTransport()
        request("$API/files/${encode(id)}", "DELETE").checked()
    }
    suspend fun folders(): List<DriveEntry> {
        requireBackupTransport()
        return listQuery("mimeType = 'application/vnd.google-apps.folder' and trashed = false")
    }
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
        requireBackupTransport()
        require(name.isNotBlank())
        val metadata = DriveFileCreate(name.trim(), FOLDER_MIME_TYPE)
        val file = request(
            "$API/files?fields=id,name", "POST", driveJson.encodeToString(metadata).encodeToByteArray(),
            mapOf("Content-Type" to "application/json; charset=UTF-8"),
        ).decode<DriveInventoryEntry>()
        return DriveEntry(file.id, file.name)
    }
    override suspend fun ensurePrivatePhotoFolder(id: String) {
        verifyStagingAccount()
        requireDriveId(id)
        val existing = request("$API/files/$id?fields=id")
        if (existing.code == 404) {
            val folder = DriveFileCreate(
                if (stagingBinding != null) context.getString(R.string.private_product_photos_staging)
                else context.getString(R.string.private_product_photos),
                FOLDER_MIME_TYPE, id, appProperties = stagingBinding?.properties,
            )
            val created = request("$API/files?ignoreDefaultVisibility=true&fields=id", "POST", driveJson.encodeToString(folder).encodeToByteArray(),
                mapOf("Content-Type" to "application/json; charset=UTF-8"))
            if (created.code != 409) created.checked()
        } else existing.checked()
        verifyPrivatePhotoFolder(id)
    }

    override suspend fun verifyPrivatePhotoFolder(id: String) {
        verifiedStagingFolder = null
        verifyStagingAccount()
        verifyPrivatePhotoEntry(id, parent = null)
        if (stagingBinding != null) verifiedStagingFolder = id
    }

    override suspend fun verifyPrivatePhotoFile(id: String, folderId: String) {
        requireVerifiedStagingFolder(folderId)
        verifyPrivatePhotoEntry(id, parent = folderId)
    }

    private suspend fun verifyPrivatePhotoEntry(id: String, parent: String?, allowMissing: Boolean = false): Boolean {
        requireDriveId(id)
        val extra = if (stagingBinding != null && parent == null) ",name,appProperties" else ""
        val responseMetadata = request("$API/files/$id?fields=id,mimeType,trashed,ownedByMe,driveId,parents$extra")
        if (allowMissing && responseMetadata.code == 404) return false
        val metadata = responseMetadata.decode<JsonObject>()
        val file = driveJson.decodeFromJsonElement<DriveFileMetadata>(metadata)
        val expectedType = if (parent == null) FOLDER_MIME_TYPE else "application/octet-stream"
        val belongsToFolder = parent == null || file.parents?.singleOrNull() == parent
        val correctStagingFolder = stagingBinding == null || parent != null ||
            stagingBinding.matches(file.appProperties) && file.name == context.getString(R.string.private_product_photos_staging)
        if (!correctStagingFolder || file.id != id || file.trashed || !file.ownedByMe ||
            "driveId" in metadata || file.mimeType != expectedType || !belongsToFolder) {
            throw IOException(context.getString(R.string.private_photo_drive_error))
        }
        val response = request("$API/files/$id/permissions?pageSize=100&fields=nextPageToken,permissions(type,role)")
            .decode<JsonObject>()
        val permissions = driveJson.decodeFromJsonElement<DrivePermissionList>(response).permissions
        if ("nextPageToken" in response || permissions.singleOrNull() != DrivePermission("user", "owner")) {
            throw IOException(context.getString(R.string.private_photo_drive_error))
        }
        return true
    }

    override suspend fun upload(id: String, folder: String, name: String, bytes: ByteArray, session: String?, progress: suspend (String?, Long) -> Unit) {
        requireVerifiedStagingFolder(folder)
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
            uri = requireNotNull(response.location)
            validateDriveUrl(uri)
            progress(uri, 0)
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
