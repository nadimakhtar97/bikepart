package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrimaryCheckoutCallableEmulatorTest {
    private val project = "demo-bikepart-permissions"
    private val shop = "primary-checkout-callable-shop"
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun realOwnerDeviceEnrollsAndAdminPreparesWithoutAuthorityActivation() = runBlocking {
        val authPort = port("liveAuthPort")
        val firestorePort = port("liveFirestorePort")
        val functionPort = port("primaryCheckoutFunctionsPort")
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val ownerApp = FirebaseApp.initializeApp(context, options, "primary-owner-" + UUID.randomUUID())
        val adminApp = FirebaseApp.initializeApp(context, options, "primary-admin-" + UUID.randomUUID())
        val alias = "bikepart-primary-enrollment-test-" + UUID.randomUUID()
        try {
            withTimeout(90_000) {
                val owner = FirebaseAuth.getInstance(ownerApp).apply { useEmulator("127.0.0.1", authPort) }
                val admin = FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1", authPort) }
                val ownerUid = requireNotNull(owner.signInAnonymously().awaitResult().user).uid
                val adminUid = requireNotNull(admin.signInAnonymously().awaitResult().user).uid
                val scope = PrimaryCheckoutScope(project, shop, UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0)
                val root = "http://127.0.0.1:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$shop"
                seed("$root/members/$ownerUid", mapOf("active" to true, "role" to "owner", "permissions" to emptyList<String>()))
                seed("$root/members/$adminUid", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
                seed("$root/sync/live", mapOf("schemaVersion" to 2, "minimumClientProtocol" to 2,
                    "datasetId" to scope.datasetId, "epoch" to scope.liveEpoch, "state" to "active"))
                val ownerClient = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutHttpTransport(owner, ownerUid, project, functionPort))
                val adminClient = PrimaryCheckoutClient(scope, adminUid, PrimaryCheckoutHttpTransport(admin, adminUid, project, functionPort))
                assertEquals("unconfigured", ownerClient.status().state)
                assertNull(ownerClient.status().primaryInstallationId)
                val signer = PrimaryCheckoutDeviceKeyStore(alias).createForEnrollment()
                val installation = ownerClient.enroll(signer)
                assertEquals(signer.publicIdentity.installationId, installation)
                assertEquals("authority-denied", (runCatching { ownerClient.prepare(installation) }.exceptionOrNull() as PrimaryCheckoutFailure).reason)
                val prepared = adminClient.prepare(installation)
                assertEquals("preparing", prepared.state)
                assertEquals(installation, prepared.primaryInstallationId)
                assertEquals(1L, prepared.authorityEpoch)
                assertEquals(0L, prepared.lastConfirmedSequence)
                assertEquals(prepared, ownerClient.status())
                owner.signOut()
                assertTrue(runCatching { ownerClient.status() }.isFailure)
            }
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            ownerApp.delete()
            adminApp.delete()
        }
    }

    private fun port(name: String): Int =
        requireNotNull(InstrumentationRegistry.getArguments().getString(name)?.toIntOrNull()?.takeIf { it in 1..65535 })

    private suspend fun seed(url: String, fields: Map<String, Any>) = withContext(Dispatchers.IO) {
        fun field(value: Any): JSONObject = when (value) {
            is Boolean -> JSONObject().put("booleanValue", value)
            is Int -> JSONObject().put("integerValue", value.toString())
            is String -> JSONObject().put("stringValue", value)
            is List<*> -> JSONObject().put("arrayValue", JSONObject().put("values", JSONArray().apply {
                value.forEach { put(field(requireNotNull(it))) }
            }))
            else -> error("unsupported fixture field")
        }
        val body = JSONObject().put("fields", JSONObject().apply { fields.forEach { (key, value) -> put(key, field(value)) } })
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().encodeToByteArray()) }
            assertEquals(200, connection.responseCode)
            connection.inputStream.close()
        } finally {
            connection.disconnect()
        }
    }
}
