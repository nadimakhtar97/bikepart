package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.ManagedPhotoEncoder
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.sync.ManagedPhotoClient
import com.nadim.bikepart.sync.ManagedPhotoEmulatorTransport
import com.nadim.bikepart.sync.ManagedPhotoFailure
import com.nadim.bikepart.sync.ManagedPhotoScope
import com.nadim.bikepart.sync.awaitResult
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Only the separate demo-bikepart-permissions callable harness may serve
 * this test. Seeds exact synthetic accepted product/member evidence locally.
 */
@RunWith(AndroidJUnit4::class)
class ManagedPhotoCallableEmulatorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val project = "demo-bikepart-permissions"
    private val shopId = "managed-photo-callable-shop"

    @Test fun androidCanonicalBytesAreAcceptedAndStaffReadsOnlyCurrentRef() = runBlocking {
        val authPort = port("liveAuthPort")
        val firestorePort = port("liveFirestorePort")
        val functionsPort = port("managedPhotoFunctionsPort")
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val adminApp = FirebaseApp.initializeApp(context, options, "managed-admin-" + UUID.randomUUID())
        val staffApp = FirebaseApp.initializeApp(context, options, "managed-staff-" + UUID.randomUUID())
        try {
            withTimeout(90_000) {
                val adminAuth = FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1", authPort) }
                val staffAuth = FirebaseAuth.getInstance(staffApp).apply { useEmulator("127.0.0.1", authPort) }
                val admin = requireNotNull(adminAuth.signInAnonymously().awaitResult().user).uid
                val staff = requireNotNull(staffAuth.signInAnonymously().awaitResult().user).uid
                val dataset = UUID.randomUUID().toString()
                val epoch = UUID.randomUUID().toString()
                val product = UUID.randomUUID().toString()
                val scope = ManagedPhotoScope(project, shopId, dataset, epoch)
                val root = "http://127.0.0.1:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                val base = "$root/liveGenerations/$epoch"
                seed("$root/members/$admin", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
                seed("$root/members/$staff", mapOf("active" to true, "role" to "staff", "permissions" to emptyList<String>()))
                seed("$root/sync/live", mapOf("schemaVersion" to 2, "minimumClientProtocol" to 2, "datasetId" to dataset, "epoch" to epoch, "state" to "active"))
                seed("$base/publicHeads/products-$product", mapOf("recordKey" to "products-$product", "deleted" to false))
                seed("$base/managedPhotoProtocol/current", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch, "state" to "active"))
                seed("$base/managedPhotoSettings/current", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch, "primaryAccountKey" to "fake-account"))
                seed("$base/managedPhotoAccounts/fake-account", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch,
                    "provider" to "fake", "folderKey" to "private-folder", "purpose" to "live", "enabled" to true))
                val adminClient = ManagedPhotoClient(scope, ManagedPhotoEmulatorTransport(adminAuth, admin, project, functionsPort))
                val staffClient = ManagedPhotoClient(scope, ManagedPhotoEmulatorTransport(staffAuth, staff, project, functionsPort))
                val source = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888)
                val original = try {
                    source.eraseColor(Color.BLUE)
                    ByteArrayOutputStream().use { stream -> assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 95, stream)); stream.toByteArray() }
                } finally { source.recycle() }
                val canonical = ManagedPhotoEncoder(context).encode(PhotoChange.Import { original.inputStream() })
                val reference = PhotoReference(LocalBackup.hash(canonical), canonical.size.toLong())
                assertNull(staffClient.readHead(product))
                val denied = runCatching { staffClient.upload(product, UUID.randomUUID().toString(), reference, canonical) }.exceptionOrNull()
                assertEquals("denied", (denied as? ManagedPhotoFailure)?.reason)
                val uploadId = UUID.randomUUID().toString()
                adminClient.upload(product, uploadId, reference, canonical)
                adminClient.upload(product, uploadId, reference, canonical)
                val headId = UUID.randomUUID().toString()
                val first = adminClient.publish(product, headId, 1000, 0, listOf(reference))
                assertEquals("applied", first.status)
                assertEquals(first, adminClient.publish(product, headId, 1000, 0, listOf(reference)))
                assertEquals(listOf(reference), staffClient.readHead(product)?.photos)
                assertArrayEquals(canonical, staffClient.readBlob(product, reference))
                val page = staffClient.readChanges(0)
                assertEquals(1L, page.throughRevision)
                assertEquals(listOf(reference), page.changes.single().head?.photos)
                adminClient.publish(product, UUID.randomUUID().toString(), 2000, 0, emptyList())
                assertEquals(emptyList<PhotoReference>(), staffClient.readHead(product)?.photos)
                assertEquals("denied", (runCatching { staffClient.readBlob(product, reference) }.exceptionOrNull() as? ManagedPhotoFailure)?.reason)
            }
        } finally {
            adminApp.delete()
            staffApp.delete()
        }
    }

    private fun port(name: String): Int = requireNotNull(InstrumentationRegistry.getArguments().getString(name)?.toIntOrNull()?.takeIf { it in 1..65535 }) {
        "Required local emulator instrumentation argument: $name"
    }

    private suspend fun seed(url: String, fields: Map<String, Any>) = withContext(Dispatchers.IO) {
        fun field(value: Any): JSONObject = when (value) {
            is Boolean -> JSONObject().put("booleanValue", value)
            is Int -> JSONObject().put("integerValue", value.toString())
            is String -> JSONObject().put("stringValue", value)
            is List<*> -> JSONObject().put("arrayValue", JSONObject().put("values", JSONArray().apply { value.forEach { put(field(requireNotNull(it))) } }))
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
        } finally { connection.disconnect() }
    }
}
