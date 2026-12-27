package com.nadim.bikepart.shop

import android.content.Context
import com.google.firebase.FirebaseApp
import com.nadim.bikepart.BuildConfig
import java.security.MessageDigest

/** No staging build is allowed to construct a general Drive backup transport. */
internal fun driveTransportAllowed(buildType: String, connectedStaging: Boolean, privateUploads: Boolean,
    stagingIdentityVerified: Boolean): Boolean =
    buildType != "staging" || connectedStaging && privateUploads && stagingIdentityVerified

internal fun productPhotoDriveAvailable(context: Context): Boolean =
    driveTransportAllowed(BuildConfig.BUILD_TYPE, BuildConfig.CONNECTED_STAGING, privateUploads = true,
        stagingIdentityVerified = connectedStagingDriveIdentity(context))

/** The startup initializer already verifies package/signing/config. Recheck the initialized project and app. */
internal fun connectedStagingDriveIdentity(context: Context): Boolean {
    if (BuildConfig.BUILD_TYPE != "staging" || !BuildConfig.CONNECTED_STAGING ||
        context.packageName != "com.nadim.bikepart.staging") return false
    return runCatching {
        val options = FirebaseApp.getInstance().options
        options.projectId == "bikepart-staging-97" && options.applicationId == BuildConfig.STAGING_APP_ID
    }.getOrDefault(false)
}

/** App-private marker binds the new folder to this staging dataset and its authorized Admin.
 * Existing folders without this exact marker are never reused or relabelled. */
internal class StagingPhotoBinding(val datasetId: String, val ownerUid: String, private val expectedEmail: String) {
    init { require(datasetId.isNotBlank() && ownerUid.isNotBlank() && expectedEmail.isNotBlank()) }
    fun matchesEmail(actual: String?): Boolean = actual != null && actual.equals(expectedEmail, ignoreCase = true)
    val properties: Map<String, String> get() {
        val source = "bikepart-staging-97\u0000${datasetId.length}:$datasetId\u0000${ownerUid.length}:$ownerUid"
        val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return mapOf("bikepartStagePhotoScope" to "v1:$digest")
    }
    fun matches(actual: Map<String, String>?): Boolean =
        actual?.get("bikepartStagePhotoScope") == properties.getValue("bikepartStagePhotoScope")
}
