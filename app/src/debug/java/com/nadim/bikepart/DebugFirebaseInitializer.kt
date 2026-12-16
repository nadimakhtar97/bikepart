package com.nadim.bikepart

import android.content.Context
import androidx.startup.Initializer
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

/** Runs before Hilt and workers, including under the instrumentation application. */
class DebugFirebaseInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        val options = checkNotNull(FirebaseOptions.fromResource(context))
        check(context.packageName == "com.nadim.bikepart.debug" &&
            options.projectId == "demo-bikepart-ci" &&
            options.applicationId == "1:000000000000:android:0000000000000000000000" &&
            options.apiKey == "CI_ONLY_NOT_A_REAL_FIREBASE_API_KEY"
        ) { "Unexpected Debug Firebase configuration" }

        // Pin both clients unconditionally. A missing adb reverse leaves them offline.
        val app = FirebaseApp.initializeApp(context, options)
        FirebaseAuth.getInstance(app).useEmulator("127.0.0.1", 9099)
        FirebaseFirestore.getInstance(app).useEmulator("127.0.0.1", 8080)
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
