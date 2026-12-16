package com.nadim.bikepart

import android.content.Context
import android.content.pm.PackageManager
import androidx.startup.Initializer
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.nadim.bikepart.updates.sha256
import com.nadim.bikepart.updates.signingDigests

/** Validate the installed APK and merged resources before any Firebase client can start. */
class StagingFirebaseInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val options = checkNotNull(FirebaseOptions.fromResource(context))
        check(
            context.packageName == "com.nadim.bikepart.staging" &&
                signingDigests(info) == setOf(BuildConfig.STAGING_CERT_SHA256) &&
                options.projectId == "bikepart-staging-97" &&
                options.applicationId == BuildConfig.STAGING_APP_ID &&
                sha256(checkNotNull(options.apiKey).toByteArray()) == BuildConfig.STAGING_KEY_SHA256
        ) { "Unexpected Staging identity" }
        FirebaseApp.initializeApp(context, options)
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
