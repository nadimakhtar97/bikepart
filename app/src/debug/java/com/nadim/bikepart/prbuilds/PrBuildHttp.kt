package com.nadim.bikepart.prbuilds

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Public read-only metadata; never accepts credentials or follows redirects. */
internal class PrBuildHttp {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        require(path.matches(allowedPath))
        val request = Request.Builder().url("https://api.github.com/repos/$PR_BUILD_REPOSITORY$path")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "BikePart-Debug-build-check")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Build metadata unavailable")
            val body = response.body ?: throw IOException("Missing public build metadata")
            if (body.contentLength() > MAX_BYTES) throw IOException("Build metadata too large")
            val bytes = body.byteStream().readNBytes(MAX_BYTES + 1)
            if (bytes.size > MAX_BYTES) throw IOException("Build metadata too large")
            bytes.toString(Charsets.UTF_8)
        }
    }

    private companion object {
        const val MAX_BYTES = 1_048_576
        val allowedPath = Regex(
            "(?:/pulls/[1-9][0-9]{0,8}|/actions/workflows/pr-checks\\.yml/runs\\?event=pull_request&head_sha=[0-9a-f]{40}&per_page=100|/actions/runs/[1-9][0-9]*/artifacts\\?per_page=100)"
        )
    }
}
