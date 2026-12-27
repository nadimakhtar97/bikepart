package com.nadim.bikepart.updates

import com.nadim.bikepart.BuildConfig
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ProtocolException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.Streaming
import retrofit2.http.Url

data class UpdateHttpResponse(val status: Int, val body: String)

/** Reads public GitHub release data and assets with bounded streaming and socket cancellation. */
class UpdateHttp internal constructor(timeoutMillis: Int = 10_000, client: OkHttpClient = OkHttpClient()) {
    private val api = Retrofit.Builder()
        .baseUrl("https://api.github.com/")
        .client(client.newBuilder()
            .connectTimeout(timeoutMillis.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMillis.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .apply { interceptors().add(0, Interceptor(::exchange)) }
            .build())
        .build()
        .create(UpdateService::class.java)

    suspend fun get(url: String): UpdateHttpResponse =
        execute(api.get(url, "application/vnd.github+json")) { response, checkActive ->
            val status = response.code()
            val body = if (status == 200) {
                requireBody(response).use { body ->
                    checkActive()
                    if (body.contentLength() > MAX_METADATA_BYTES) throw IOException("Update response is too large")
                    val bytes = body.byteStream().readNBytes(MAX_METADATA_BYTES + 1)
                    if (bytes.size > MAX_METADATA_BYTES) throw IOException("Update response is too large")
                    bytes.toString(Charsets.UTF_8)
                }
            } else ""
            UpdateHttpResponse(status, body)
        }

    /** Streams an APK to [destination] and reports cumulative bytes after each write. */
    suspend fun download(url: String, destination: File, maxBytes: Long, onProgress: (Long) -> Unit): Long =
        execute(api.get(url, "application/octet-stream")) { response, checkActive ->
            if (response.code() != 200) throw IOException("Update server returned ${response.code()}")
            requireBody(response).use { body ->
                val declared = body.contentLength()
                val limit = minOf(maxBytes, MAX_UPDATE_BYTES)
                if (declared > limit) throw UpdateTooLargeException()
                var total = 0L
                val input = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                checkActive()
                FileOutputStream(destination).use { output ->
                    while (true) {
                        checkActive()
                        val count = try {
                            input.read(buffer)
                        } catch (_: EOFException) {
                            throw UpdateIntegrityException("Update download was truncated")
                        } catch (_: ProtocolException) {
                            throw UpdateIntegrityException("Update download was truncated")
                        }
                        if (count < 0) break
                        if (count > limit - total) throw UpdateTooLargeException()
                        output.write(buffer, 0, count)
                        total += count
                        onProgress(total)
                    }
                    if (declared >= 0 && total != declared) throw UpdateIntegrityException("Update download was truncated")
                    checkActive()
                    output.fd.sync()
                }
                total
            }
        }

    private fun requireBody(response: retrofit2.Response<ResponseBody>): ResponseBody =
        response.body() ?: throw IOException("Missing update response body")

    private suspend fun <T> execute(
        call: Call<ResponseBody>,
        consume: (retrofit2.Response<ResponseBody>, checkActive: () -> Unit) -> T,
    ): T {
        if (BuildConfig.BUILD_TYPE == "staging") throw IOException("Updates are disabled in Staging")
        val finished = CompletableDeferred<Unit>()
        var dispatched = false
        try {
            return suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                Dispatchers.IO.dispatch(continuation.context, Runnable {
                    try {
                        fun checkActive() {
                            if (!continuation.isActive) throw CancellationException()
                        }
                        checkActive()
                        continuation.resume(consume(call.execute(), ::checkActive))
                    } catch (error: Exception) {
                        continuation.resumeWithException(error)
                    } finally {
                        finished.complete(Unit)
                    }
                })
                dispatched = true
            }
        } finally {
            // Cancelling the call closes the socket. Wait for the writer to close
            // its file before the caller removes the partial download or retries.
            if (dispatched) withContext(NonCancellable) { finished.await() }
        }
    }

    private fun exchange(chain: Interceptor.Chain): Response {
        var request = chain.request()
        if (!request.url.isReleaseList() && !request.url.isReleaseDownload()) {
            throw IOException("Unapproved update URL")
        }
        var redirects = 0
        while (true) {
            val response = chain.proceed(request)
            if (response.code == 200) return response
            response.use {
                if (response.code !in REDIRECT_CODES) {
                    // Retrofit buffers error bodies even with @Streaming. The
                    // updater only needs the status, so discard the body first.
                    return response.newBuilder().body(ByteArray(0).toResponseBody()).build()
                }
                if (redirects == MAX_REDIRECTS) throw IOException("Too many update redirects")
                val destination = response.header("Location")?.let(request.url::resolve)
                    ?.takeIf(HttpUrl::isReleaseDownload)
                    ?: throw IOException("Unapproved update redirect")
                request = request.newBuilder().url(destination).build()
                redirects++
            }
        }
    }
}

private interface UpdateService {
    @Streaming
    @Headers("User-Agent: Bikepart-updater")
    @GET
    fun get(@Url url: String, @Header("Accept") accept: String): Call<ResponseBody>
}

private fun HttpUrl.isHttpsDestination() =
    isHttps && port == 443 && username.isEmpty() && password.isEmpty()

private fun HttpUrl.isReleaseList() =
    isHttpsDestination() && host == "api.github.com" && encodedPath == "/repos/nadimakhtar97/bikepart/releases"

private fun HttpUrl.isReleaseDownload() = isHttpsDestination() && when (host) {
    "github.com" -> encodedPath.startsWith("/nadimakhtar97/bikepart/releases/download/")
    "release-assets.githubusercontent.com", "objects.githubusercontent.com" -> true
    else -> false
}

private const val MAX_METADATA_BYTES = 1_048_576
private const val MAX_UPDATE_BYTES = 256L * 1024 * 1024
private const val MAX_REDIRECTS = 5
private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
