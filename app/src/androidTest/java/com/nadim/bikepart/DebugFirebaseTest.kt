package com.nadim.bikepart

import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class DebugFirebaseTest {
    @Test fun startupPinsDefaultClientsBeforeUse() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.nadim.bikepart.debug", context.packageName)
        assertEquals("demo-bikepart-ci", FirebaseApp.getInstance().options.projectId)
        val settings = FirebaseFirestore.getInstance().firestoreSettings
        assertEquals("127.0.0.1:8080", settings.host)
        assertFalse(settings.isSslEnabled)
    }

    /** A successful anonymous sign-in with a fake API key requires the local Auth emulator. */
    @Test fun forwardedPortsReachLocalEmulators() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineDebug") == "true")
        startupPinsDefaultClientsBeforeUse()
        val auth = FirebaseAuth.getInstance()
        try {
            val result = Tasks.await(auth.signInAnonymously(), 20, TimeUnit.SECONDS)
            assertTrue(requireNotNull(result.user).isAnonymous)
            // The local rules deny this path. An unreachable server would return UNAVAILABLE.
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, probeFailure())
        } finally {
            auth.signOut()
        }
    }

    /** Run on a fresh emulator without port forwarding or local Firebase listeners. */
    @Test fun missingEmulatorsLeaveDefaultClientsOffline() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineDebug") == "true")
        startupPinsDefaultClientsBeforeUse()
        val auth = FirebaseAuth.getInstance()
        // A previous online run can leave a cached anonymous user and skip the request.
        auth.signOut()
        val authFailure = runCatching {
            Tasks.await(auth.signInAnonymously(), 20, TimeUnit.SECONDS)
        }.exceptionOrNull()
        // Auth 24 wraps connection refusal in FirebaseException. Check the attempted endpoint.
        val cause = (authFailure as? ExecutionException)?.cause
        assertTrue(cause is FirebaseException && cause.message.orEmpty().contains("127.0.0.1:9099"))

        assertEquals(FirebaseFirestoreException.Code.UNAVAILABLE, probeFailure())
        startupPinsDefaultClientsBeforeUse()
    }

    private fun probeFailure(): FirebaseFirestoreException.Code? {
        val store = FirebaseFirestore.getInstance()
        val failure = runCatching {
            Tasks.await(store.document("probe/offline").get(Source.SERVER), 20, TimeUnit.SECONDS)
        }.exceptionOrNull()
        return (failure?.cause as? FirebaseFirestoreException)?.code
    }
}
