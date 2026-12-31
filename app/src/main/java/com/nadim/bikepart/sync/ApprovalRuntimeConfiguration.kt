package com.nadim.bikepart.sync

import com.google.firebase.FirebaseApp
import com.nadim.bikepart.BuildConfig

internal enum class ApprovalEndpointKind(val function: String) {
    Hub("approvalHub"), Iam("iamUpdateGrant"),
}

/** One local-only or explicitly opted-in signed Connected Staging boundary.
 * This does not authorize membership, grants, or primary authority. The
 * separate Staging startup initializer verifies APK signing and resources. */
internal data class ApprovalRuntimeConfiguration(
    val buildType: String,
    val connectedStaging: Boolean,
    val primaryCheckout: Boolean,
    val optedIn: Boolean,
    val authProject: String?,
    val authAppId: String?,
    val stagingAppId: String,
) {
    private val localDebug get() = buildType == "debug" && !connectedStaging && !optedIn
    val hostedNotificationsEnabled get() = buildType == "staging" && connectedStaging && primaryCheckout && optedIn &&
        authProject == "bikepart-staging-97" && stagingAppId.isNotBlank() && authAppId == stagingAppId
    val revisionlessTransitionVerified get() = localDebug && primaryCheckout && authProject == "demo-bikepart-ci"
    val sessionEnabled get() = revisionlessTransitionVerified || hostedNotificationsEnabled
    val sessionEmulatorPort get() = if (revisionlessTransitionVerified) 5001 else null

    fun endpoint(kind: ApprovalEndpointKind, project: String, emulatorPort: Int?): String? {
        if (authProject != project) return null
        if (emulatorPort != null) {
            if (!localDebug) return null
            val allowed = when (project) {
                "demo-bikepart-ci" -> primaryCheckout && emulatorPort == 5001
                "demo-bikepart-permissions" -> if (kind == ApprovalEndpointKind.Hub) emulatorPort == 8387 else emulatorPort in 1..65535
                else -> false
            }
            return if (allowed) "http://127.0.0.1:$emulatorPort/$project/asia-south2/${kind.function}" else null
        }
        return if (hostedNotificationsEnabled && project == "bikepart-staging-97")
            "https://asia-south2-bikepart-staging-97.cloudfunctions.net/${kind.function}" else null
    }
}

internal fun approvalRuntimeConfiguration(app: FirebaseApp) = ApprovalRuntimeConfiguration(
    BuildConfig.BUILD_TYPE, BuildConfig.CONNECTED_STAGING, BuildConfig.PRIMARY_CHECKOUT_RUNTIME,
    BuildConfig.APPROVAL_HUB_STAGING, app.options.projectId, app.options.applicationId, BuildConfig.STAGING_APP_ID,
)
