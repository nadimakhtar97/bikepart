package com.nadim.bikepart

import com.nadim.bikepart.shop.GoogleDriveTransport
import com.nadim.bikepart.shop.MAX_PHOTO_BYTES
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class DriveUploadTransportTest {
    private val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext

    private fun transport(
        fullMetadataAccess: Boolean = false,
        privateUploads: Boolean = false,
        beforeRequest: suspend () -> Unit = {},
        respond: (Request) -> Response,
    ) = GoogleDriveTransport(
        context = context,
        token = "memory-token",
        fullMetadataAccess = fullMetadataAccess,
        privateUploads = privateUploads,
        beforeRequest = beforeRequest,
        interceptor = Interceptor { chain -> respond(chain.request()) },
    )

    private fun Request.response(
        code: Int,
        body: ResponseBody = byteArrayOf().toResponseBody(),
        location: String? = null,
        range: String? = null,
    ): Response = Response.Builder()
        .request(this)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Drive test response")
        .body(body)
        .apply {
            location?.let { header("Location", it) }
            range?.let { header("Range", it) }
        }
        .build()

    private fun Request.bodyBytes(): ByteArray {
        val buffer = Buffer()
        requireNotNull(body).writeTo(buffer)
        return buffer.readByteArray()
    }

    @Test fun storageRequiresTheMetadataGrantAndEveryListingPageAndNeverTreats404AsDeleted() = runBlocking {
        val withoutGrant = transport { error("A limited token must not start an inventory") }
        try { withoutGrant.inventory("folder"); fail("Limited file access cannot prove a full inventory") }
        catch (error: IllegalStateException) { assertTrue(error.message!!.contains("metadata access")) }
        var incomplete = true
        var repeatToken = false
        var deletedStatus = 204
        val transport = transport(fullMetadataAccess = true) { request ->
            val url = request.url.toString()
            val body = when {
                request.method == "DELETE" -> return@transport request.response(deletedStatus)
                url.contains("/files/folder?") -> """{"id":"folder","mimeType":"application/vnd.google-apps.folder","ownedByMe":true,"capabilities":{"canListChildren":true}}"""
                url.endsWith("pageToken=next") -> """{"incompleteSearch":$incomplete,${if (repeatToken) "\"nextPageToken\":\"next\"," else ""}"files":[{"id":"two","name":"photo","size":"5","version":"8","capabilities":{"canDelete":true}}]}"""
                else -> """{"nextPageToken":"next","files":[{"id":"one","name":"table","size":"3","version":"7","capabilities":{"canDelete":true}}]}"""
            }
            request.response(200, body.toResponseBody())
        }
        try { transport.inventory("folder"); fail("Incomplete second page was accepted") }
        catch (error: IllegalStateException) { assertTrue(error.message!!.contains("incomplete")) }
        incomplete = false
        val inventory = transport.inventory("folder")
        assertTrue(inventory.ownerCanListAll)
        assertEquals(listOf("one", "two"), inventory.entries.map { it.id })
        assertEquals(listOf("7", "8"), inventory.entries.map { it.version })
        assertEquals(8L, inventory.entries.sumOf { it.size!! })
        repeatToken = true
        try { transport.inventory("folder"); fail("Repeated page token was accepted") }
        catch (error: IllegalStateException) { assertTrue(error.message!!.contains("pagination")) }
        transport.delete("old-file")
        for (status in listOf(403, 404)) {
            deletedStatus = status
            try { transport.delete("old-file"); fail("Uncertain delete response was accepted") } catch (_: IOException) { }
        }
    }

    @Test fun markerReplacementUpdatesOnlyTheSelectedRemoteFileAndRejectsPermissionFailure() = runBlocking {
        val bytes = "{\"datasetId\":\"shop\",\"generation\":\"new-writer\"}".toByteArray()
        var forbidden = false
        val transport = transport { request ->
            assertEquals("https://www.googleapis.com/upload/drive/v3/files/marker-id?uploadType=media", request.url.toString())
            assertEquals("PATCH", request.method)
            assertEquals("Bearer memory-token", request.header("Authorization"))
            assertEquals("application/json; charset=UTF-8", request.body?.contentType()?.toString())
            assertArrayEquals(bytes, request.bodyBytes())
            request.response(if (forbidden) 403 else 200)
        }
        transport.replace("marker-id", bytes)
        forbidden = true
        try { transport.replace("marker-id", bytes); fail("Permission failure accepted") }
        catch (error: IOException) { assertTrue(error.message!!.contains("repair")) }
    }
    @Test fun productPhotosRequireOwnerOnlyDrivePermissionsAndTheConfiguredParent() = runBlocking {
        var shared = false
        var extraFileMetadata = ""
        var extraPermissionMetadata = ""
        var parent = "private-folder"
        val transport = transport(privateUploads = true) { request ->
            val url = request.url.toString()
            val response = when {
                url.contains("/permissions?") -> if (shared) {
                    """{"permissions":[{"type":"user","role":"owner"},{"type":"user","role":"reader"}]}"""
                } else """{"permissions":[{"type":"user","role":"owner"}]$extraPermissionMetadata}"""
                url.contains("/files/private-folder?") -> """{"id":"private-folder","mimeType":"application/vnd.google-apps.folder","ownedByMe":true}"""
                else -> """{"id":"photo-file","mimeType":"application/octet-stream","ownedByMe":true,"parents":["$parent"]$extraFileMetadata}"""
            }
            request.response(200, response.toResponseBody())
        }
        transport.verifyPrivatePhotoFolder("private-folder")
        transport.verifyPrivatePhotoFile("photo-file", "private-folder")
        extraFileMetadata = ""","driveId":null"""
        assertThrows(IOException::class.java) { runBlocking { transport.verifyPrivatePhotoFile("photo-file", "private-folder") } }
        extraFileMetadata = ""
        extraPermissionMetadata = ""","nextPageToken":null"""
        assertThrows(IOException::class.java) { runBlocking { transport.verifyPrivatePhotoFolder("private-folder") } }
        extraPermissionMetadata = ""
        shared = true
        assertThrows(IOException::class.java) { runBlocking { transport.verifyPrivatePhotoFolder("private-folder") } }
        assertThrows(IOException::class.java) { runBlocking { transport.verifyPrivatePhotoFile("photo-file", "private-folder") } }
        shared = false
        parent = "another-folder"
        assertThrows(IOException::class.java) { runBlocking { transport.verifyPrivatePhotoFile("photo-file", "private-folder") } }
        Unit
    }

    @Test fun automaticNetworkPolicyIsCheckedBeforeOpeningEveryDriveRequest() = runBlocking {
        var checks = 0
        val methods = mutableListOf<String>()
        val transport = transport(beforeRequest = {
            if (++checks == 2) throw IOException("Wi-Fi unavailable")
        }) { request ->
            methods += request.method
            request.response(200, location = "https://www.googleapis.com/upload/session")
        }
        val error = assertThrows(IOException::class.java) {
            runBlocking {
                transport.upload("id", "folder", "photo", byteArrayOf(1), null) { _, _ -> }
            }
        }
        assertEquals("Wi-Fi unavailable", error.message)
        assertEquals(2, checks)
        assertEquals(listOf("POST"), methods)
    }

    @Test fun uploadRejectsUnapprovedSessionHostsAndSchemesBeforeSending() = runBlocking {
        val transport = transport { request -> error("Unexpected request to ${request.url}") }
        for (session in listOf(
            "http://www.googleapis.com/upload/session",
            "https://www.googleapis.com.example.org/upload/session",
            "https://www.googleapis.com@example.org/upload/session",
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    transport.upload("id", "folder", "photo", byteArrayOf(1), session) { _, _ -> }
                }
            }
        }
    }

    @Test fun uploadRejectsAnUnapprovedNewSessionBeforeSavingItsUrl() = runBlocking {
        val transport = transport { request ->
            assertEquals("POST", request.method)
            request.response(200, location = "https://example.org/upload/session")
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                transport.upload("id", "folder", "photo", byteArrayOf(1), null) { _, _ ->
                    error("An unapproved URL must never be saved")
                }
            }
        }
        Unit
    }

    @Test fun photoDownloadAcceptsTheLimitAndReturnsNullForMissingFiles() = runBlocking {
        val bytes = ByteArray(MAX_PHOTO_BYTES.toInt()) { 1 }
        val transport = transport { request ->
            if (request.url.pathSegments.last() == "photo-id") {
                request.response(200, body = bytes.toResponseBody())
            } else {
                request.response(404)
            }
        }
        assertArrayEquals(bytes, transport.downloadPhoto("photo-id"))
        assertNull(transport.downloadPhoto("missing-id"))
    }

    @Test fun photoDownloadStopsReadingAtItsLimitEvenForUnsuccessfulResponses() = runBlocking {
        for (code in listOf(200, 404)) {
            var bytesRead = 0L
            var closed = false
            val transport = transport { request ->
                val source = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        val count = minOf(byteCount, MAX_PHOTO_BYTES * 2 - bytesRead)
                        if (count == 0L) return -1L
                        sink.write(ByteArray(count.toInt()))
                        bytesRead += count
                        return count
                    }

                    override fun timeout() = Timeout.NONE

                    override fun close() {
                        closed = true
                    }
                }.buffer()
                request.response(code, body = object : ResponseBody() {
                    override fun contentType() = null
                    override fun contentLength() = -1L
                    override fun source() = source
                })
            }
            assertThrows(IOException::class.java) {
                runBlocking { transport.downloadPhoto("id") }
            }
            assertTrue(bytesRead in (MAX_PHOTO_BYTES + 1)..(MAX_PHOTO_BYTES + 8192))
            assertTrue(closed)
        }
    }
    @Test fun partialAcknowledgementResumesAtServerOffsetAfterLostChunkResponse() = runBlocking {
        val bytes = ByteArray(600_000) { (it % 251).toByte() }
        var savedSession: String? = null
        var acknowledged = 0
        var interrupted = false
        val received = java.io.ByteArrayOutputStream()
        val transport = transport { request ->
            val session = "https://www.googleapis.com/upload/session"
            if (request.method == "POST") {
                return@transport request.response(200, location = session)
            }
            assertEquals(session, request.url.toString())
            val body = request.bodyBytes()
            if (request.header("Content-Range") == "bytes */600000") {
                assertEquals(0, body.size)
                return@transport request.response(308, location = session + "/unused", range = "bytes=0-${acknowledged - 1}")
            }
            assertEquals("bytes $acknowledged-${acknowledged + body.size - 1}/600000", request.header("Content-Range"))
            received.write(body)
            acknowledged += body.size
            if (!interrupted) {
                interrupted = true
                throw IOException("Response lost after server accepted first chunk")
            }
            request.response(if (acknowledged == bytes.size) 200 else 308, range = "bytes=0-${acknowledged - 1}")
        }
        try { transport.upload("id", "folder", "photo", bytes, null) { session, _ -> savedSession = session }; fail("Expected interruption") } catch (_: IOException) { }
        assertEquals(262144, acknowledged)
        transport.upload("id", "folder", "photo", bytes, savedSession) { _, _ -> }
        assertArrayEquals(bytes, received.toByteArray())
    }

    @Test fun expiredSessionRestartsUsingTheSameRemoteIdentityAndJournalsTheNewSession() = runBlocking {
        val sessions = mutableListOf<String?>()
        val transport = transport { request ->
            when {
                request.method == "POST" -> {
                    val metadata = org.json.JSONObject(request.bodyBytes().toString(Charsets.UTF_8))
                    assertEquals("stable-id", metadata.getString("id"))
                    assertEquals("table", metadata.getString("name"))
                    assertEquals("folder", metadata.getJSONArray("parents").getString(0))
                    assertEquals("application/octet-stream", metadata.getString("mimeType"))
                    request.response(200, location = "https://www.googleapis.com/upload/replacement")
                }
                request.header("Content-Range") == "bytes */3" -> request.response(410)
                else -> {
                    assertArrayEquals(byteArrayOf(1, 2, 3), request.bodyBytes())
                    request.response(200)
                }
            }
        }
        transport.upload("stable-id", "folder", "table", byteArrayOf(1, 2, 3), "https://www.googleapis.com/upload/expired") { session, _ -> sessions += session }
        assertNull(sessions.first())
        assertEquals("https://www.googleapis.com/upload/replacement", sessions.last())
    }
}
