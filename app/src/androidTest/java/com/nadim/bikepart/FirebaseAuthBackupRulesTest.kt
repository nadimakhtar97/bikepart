package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.sync.awaitResult
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.xmlpull.v1.XmlPullParser

/** A real local Firebase Auth SDK session; inspect only synthetic filenames,
 * never credential values or any physical phone's preference files. */
class FirebaseAuthBackupRulesTest {
    @Test fun actualFirebaseAuthSessionFileIsExcludedFromEverySystemBackupMode() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.applicationInfo.dataDir, "shared_prefs")
        fun names() = dir.listFiles().orEmpty().map { it.name }.toSet()
        val before = names()
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId("demo-bikepart-permissions").setApplicationId("1:123456789:android:123456789").build(),
            "synthetic-backup-auth-${UUID.randomUUID()}")
        val port = InstrumentationRegistry.getArguments().getString("liveAuthPort")?.toInt() ?: 9297
        val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", port) }
        try {
            assertNotNull(auth.signInAnonymously().awaitResult().user)
            val filename = withTimeout(10_000) {
                while (true) {
                    val fresh = (names() - before).filter { it.startsWith("com.google.firebase.auth.api.Store.") && it.endsWith(".xml") }
                    if (fresh.isNotEmpty()) return@withTimeout fresh.single()
                    delay(50)
                }
                error("Synthetic SDK auth store not found")
            }
            fun excludes(resource: Int, mode: String?): Boolean {
                context.resources.getXml(resource).use { parser ->
                    var inMode = mode == null
                    while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                        if (parser.eventType == XmlPullParser.START_TAG) {
                            if (parser.name == mode) inMode = true
                            if (inMode && parser.name == "exclude" && parser.getAttributeValue(null, "domain") == "sharedpref") {
                                val path = parser.getAttributeValue(null, "path")
                                if (path == "." || path == filename) return true
                            }
                        } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == mode) inMode = false
                        parser.next()
                    }
                }
                return false
            }
            assertTrue("Legacy mode must exclude actual SDK auth session", excludes(R.xml.backup_rules, null))
            for (mode in listOf("cloud-backup", "device-transfer")) {
                assertTrue("$mode must exclude actual SDK auth session", excludes(R.xml.data_extraction_rules, mode))
            }
        } finally { auth.signOut(); app.delete() }
    }
}
