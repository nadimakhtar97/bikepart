package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.PhoneSetupFixture
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Real local Firebase auth + Android Keystore notification-only key. Tokens
 * are synthetic; no messaging provider or stock authority is involved. */
class ApprovalNotificationBindingEmulatorTest {
    @Test fun notificationOnlyKeyBindsAndSwitchesAccountsWithoutCheckoutEnrollment() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val project = "demo-bikepart-permissions"
        val shopId = "primary-checkout-callable-shop"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val first = FirebaseApp.initializeApp(context, options, "notification-staff-${UUID.randomUUID()}")
        val second = FirebaseApp.initializeApp(context, options, "notification-admin-${UUID.randomUUID()}")
        val alias = "approval-notification-test-${UUID.randomUUID()}"
        val key = PrimaryCheckoutDeviceKeyStore(alias).createForEnrollment()
        try {
            withTimeout(60_000) {
                val args = InstrumentationRegistry.getArguments()
                val authPort = args.getString("liveAuthPort")?.toInt() ?: 9297
                val storePort = args.getString("liveFirestorePort")?.toInt() ?: 8287
                val functionPort = args.getString("primaryCheckoutFunctionsPort")?.toInt() ?: 8387
                val staff = FirebaseAuth.getInstance(first).apply { useEmulator("127.0.0.1", authPort) }
                val admin = FirebaseAuth.getInstance(second).apply { useEmulator("127.0.0.1", authPort) }
                val staffUid = requireNotNull(staff.signInAnonymously().awaitResult().user).uid
                val adminUid = requireNotNull(admin.signInAnonymously().awaitResult().user).uid
                val scope = PrimaryCheckoutScope(project, shopId, UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0)
                val root = "http://127.0.0.1:$storePort/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                for ((uid, role) in listOf(staffUid to "staff", adminUid to "admin")) {
                    PhoneSetupFixture.seed("$root/members/$uid", JSONObject().put("active", true)
                        .put("role", role).put("permissions", JSONArray()))
                }
                PhoneSetupFixture.seed("$root/sync/live", JSONObject().put("schemaVersion", 2).put("minimumClientProtocol", 2)
                    .put("state", "active").put("datasetId", scope.datasetId).put("epoch", scope.liveEpoch))
                val staffClient = ApprovalNotificationBindingClient(scope, staffUid,
                    PrimaryCheckoutHttpTransport(staff, staffUid, project, functionPort, SignedCallableFamily.ApprovalHub))
                val adminClient = ApprovalNotificationBindingClient(scope, adminUid,
                    PrimaryCheckoutHttpTransport(admin, adminUid, project, functionPort, SignedCallableFamily.ApprovalHub))
                val token = "synthetic-notification-token-${UUID.randomUUID()}"
                val challenge = staffClient.begin(token, key.publicIdentity, NotificationBindingOperation.Bind)
                val original = staffClient.finish(challenge, token, key)
                assertNotNull(original.bindingId)
                assertEquals(original, staffClient.finish(challenge, token, key))
                val switched = adminClient.bind(token, key)
                assertNotEquals(original.bindingId, switched.bindingId)
                assertEquals("approval-stale", (runCatching { staffClient.finish(challenge, token, key) }.exceptionOrNull()
                    as PrimaryCheckoutFailure).reason)
                assertNull(adminClient.unbind(token, key).bindingId)
                val fresh = staffClient.bind(token, key)
                assertNotEquals(switched.bindingId, fresh.bindingId)
            }
        } finally {
            FirebaseAuth.getInstance(first).signOut(); FirebaseAuth.getInstance(second).signOut()
            first.delete(); second.delete()
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
}
