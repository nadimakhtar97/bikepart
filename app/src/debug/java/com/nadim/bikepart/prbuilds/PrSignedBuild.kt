package com.nadim.bikepart.prbuilds

import com.nadim.bikepart.updates.AvailableUpdate
import com.nadim.bikepart.updates.InstalledApp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Dedicated signed-channel contract; never consumes ordinary CI debug artifacts. */
internal object PrSignedBuild {
    private const val packageId = "com.nadim.bikepart.debug"
    private const val channel = "pr-test-signed"
    private val sha = Regex("[0-9a-f]{40}")
    private val digest = Regex("[0-9a-f]{64}")

    fun path(info: PrBuildInfo): String? {
        val id = info.runId ?: return null
        val attempt = info.runAttempt ?: return null
        if (!info.eligible || info.status != "completed" || info.conclusion != "success" ||
            info.number <= 0 || id <= 0 || attempt <= 0) return null
        return "https://github.com/$PR_BUILD_REPOSITORY/releases/download/pr-test-${info.number}-$id-$attempt"
    }

    /** The installed certificate is the trust anchor; direct installation rechecks the APK itself. */
    fun candidate(info: PrBuildInfo, installed: InstalledApp, data: String): AvailableUpdate? = try {
        val root = path(info) ?: error("Unavailable")
        val json = Json.parseToJsonElement(data) as JsonObject
        fun str(key: String): String = (json[key] as JsonPrimitive).also { require(it.isString) }.content
        fun num(key: String): Long = (json[key] as JsonPrimitive).also { require(!it.isString) }.content.toLong()
        require(installed.packageId == packageId && str("packageId") == packageId &&
            str("channel") == channel && num("formatVersion") == 1L)
        require(num("pullRequest") == info.number.toLong() && num("runId") == info.runId &&
            num("runAttempt") == info.runAttempt && str("headSha") == info.headSha && str("baseSha") == info.baseSha)
        val tested = str("testedMergeSha")
        require(sha.matches(tested) && tested != info.headSha && tested != info.baseSha)
        require(str("apkFileName") == "app-debug.apk")
        val signer = str("signerSha256")
        require(digest.matches(signer) && installed.signers == setOf(signer))
        val checksum = str("sha256")
        require(digest.matches(checksum))
        val code = num("versionCode")
        require(code > installed.versionCode && code <= 2_100_000_000L)
        val minSdk = num("minSdk")
        require(minSdk in 1..installed.androidApi.toLong())
        val size = num("sizeBytes")
        require(size in 1..268_435_456L)
        val version = str("versionName")
        require(version.isNotBlank() && version.length <= 100 && version.none { it.isISOControl() })
        AvailableUpdate(num("runId"), code, version, size, "PR ${info.number}, tested merge $tested",
            "$root/app-debug.apk", checksum, minSdk.toInt())
    } catch (_: Exception) {
        null
    }
}
