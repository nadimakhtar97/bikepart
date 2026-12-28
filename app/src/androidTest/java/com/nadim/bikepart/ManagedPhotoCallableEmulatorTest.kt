package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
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
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopDatabase
import com.nadim.bikepart.shop.ShopValidation
import com.nadim.bikepart.shop.StateRow
import com.nadim.bikepart.shop.CategoryRow
import com.nadim.bikepart.shop.ProductRow
import com.nadim.bikepart.shop.BalanceRow
import com.nadim.bikepart.sync.ManagedPhotoClient
import com.nadim.bikepart.sync.ManagedPhotoEmulatorTransport
import com.nadim.bikepart.sync.ManagedPhotoFailure
import com.nadim.bikepart.sync.ManagedPhotoScope
import com.nadim.bikepart.sync.ManagedPhotoSync
import com.nadim.bikepart.sync.ManagedPhotoTransport
import com.nadim.bikepart.sync.ManagedPhotoMode
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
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
                seed("$base/managedPhotoSettings/current", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch, "primaryAccountKey" to "11111111-1111-4111-8111-111111111111"))
                seed("$base/managedPhotoAccounts/11111111-1111-4111-8111-111111111111", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch,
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

    @Test fun durableManagedRoomOutboxReopensAndFreshStaffCachesAcrossCallable(): Unit = runBlocking {
        val authPort = port("liveAuthPort")
        val firestorePort = port("liveFirestorePort")
        val functionsPort = port("managedPhotoFunctionsPort")
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val adminApp = FirebaseApp.initializeApp(context, options, "managed-room-admin-" + UUID.randomUUID())
        val staffApp = FirebaseApp.initializeApp(context, options, "managed-room-staff-" + UUID.randomUUID())
        try {
            withTimeout(120_000) {
                val adminAuth = FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1", authPort) }
                val staffAuth = FirebaseAuth.getInstance(staffApp).apply { useEmulator("127.0.0.1", authPort) }
                val adminUid = requireNotNull(adminAuth.signInAnonymously().awaitResult().user).uid
                val staffUid = requireNotNull(staffAuth.signInAnonymously().awaitResult().user).uid
                val admin = ShopMembership(adminUid, ShopRole.Admin, emptySet())
                val staff = ShopMembership(staffUid, ShopRole.Staff, emptySet())
                val name = "managed-outbox-" + UUID.randomUUID() + ".db"
                val epoch = UUID.randomUUID().toString()
                val root = "http://127.0.0.1:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                val captured = Shop.open(context, name).use { shop ->
                    val dataset = shop.datasetId()
                    val scope = ManagedPhotoScope(project, shopId, dataset, epoch)
                    val base = "$root/liveGenerations/$epoch"
                    seed("$root/members/$adminUid", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
                    seed("$root/members/$staffUid", mapOf("active" to true, "role" to "staff", "permissions" to emptyList<String>()))
                    seed("$root/sync/live", mapOf("schemaVersion" to 2, "minimumClientProtocol" to 2, "datasetId" to dataset, "epoch" to epoch, "state" to "active"))
                    seed("$base/managedPhotoProtocol/current", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch, "state" to "active"))
                    seed("$base/managedPhotoSettings/current", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch, "primaryAccountKey" to "11111111-1111-4111-8111-111111111111"))
                    seed("$base/managedPhotoAccounts/11111111-1111-4111-8111-111111111111", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch,
                        "provider" to "fake", "folderKey" to "private-folder", "purpose" to "live", "enabled" to true))
                    val client = ManagedPhotoClient(scope, ManagedPhotoEmulatorTransport(adminAuth, adminUid, project, functionsPort))
                    val sync = ManagedPhotoSync(scope, client)
                    assertEquals(ManagedPhotoMode.Managed, sync.prepare(shop, admin) { true })
                    val bitmap = Bitmap.createBitmap(160, 80, Bitmap.Config.ARGB_8888)
                    val source = try {
                        bitmap.eraseColor(Color.GREEN)
                        ByteArrayOutputStream().use { out -> assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)); out.toByteArray() }
                    } finally { bitmap.recycle() }
                    val category = shop.snapshot().categories.first()
                    val id = shop.createProduct("Synthetic managed product", category.id, "", "0", "10",
                        photo = PhotoChange.Import { source.inputStream() }, photoActorUid = adminUid)
                    seed("$base/publicHeads/products-$id", mapOf("recordKey" to "products-$id", "deleted" to false))
                    val pending = shop.managedPendingPhotos(scope, admin).single()
                    Triple(scope, shop.snapshot().products.single { it.id == id }, pending)
                }
                val (scope, product, pending) = captured
                val adminTransport = ManagedPhotoEmulatorTransport(adminAuth, adminUid, project, functionsPort)
                val adminClient = ManagedPhotoClient(scope, adminTransport)
                val original = Shop.open(context, name).use { reopened ->
                    assertEquals(pending, reopened.managedPendingPhotos(scope, admin).single())
                    val reference = pending.references.single()
                    val canonical = requireNotNull(reopened.readPhoto(reference))
                    assertFalse(ManagedPhotoSync(scope, adminClient).runOnce(reopened, admin, current = { true }))
                    assertTrue(reopened.managedPendingPhotos(scope, admin).isEmpty())
                    assertEquals(listOf(reference), adminClient.readHead(product.id)?.photos)
                    canonical
                }
                val staffDb = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
                val staffDirectory = java.io.File(context.cacheDir, "managed-staff-" + UUID.randomUUID()).apply { mkdirs() }
                Shop.staged(context, staffDb, staffDirectory).use { staffShop ->
                    staffDb.dao().apply {
                        putState(StateRow(datasetId = scope.datasetId))
                        insertCategory(CategoryRow(product.categoryId, "Synthetic", "synthetic", 0))
                        insertProduct(ProductRow(product.id, product.sku, product.title, product.categoryId, "", 10))
                        insertBalance(BalanceRow(product.id, 0))
                    }
                    val actual = ManagedPhotoEmulatorTransport(staffAuth, staffUid, project, functionsPort)
                    val unavailable = ManagedPhotoTransport { method, data ->
                        if (method == "ReadBlob") throw ManagedPhotoFailure("retry") else actual.call(method, data)
                    }
                    assertTrue(ManagedPhotoSync(scope, ManagedPhotoClient(scope, unavailable)).runOnce(staffShop, staff, current = { true }))
                    val reference = pending.references.single()
                    assertEquals(reference, staffShop.snapshot().products.single().photo)
                    assertNull(staffShop.readPhoto(reference))
                    assertEquals(1L, staffShop.managedPhotoState()?.appliedRevision)
                    assertFalse(ManagedPhotoSync(scope, ManagedPhotoClient(scope, actual)).runOnce(staffShop, staff, current = { true }))
                    assertArrayEquals(original, staffShop.readPhoto(reference))
                    val rejected = runCatching { staffShop.editProduct(product.id, product.title, product.categoryId, "",
                        photo = PhotoChange.Remove, photoActorUid = staffUid) }.exceptionOrNull()
                    assertTrue(rejected is ShopValidation)
                    assertEquals(reference, staffShop.snapshot().products.single().photo)
                }
                staffDirectory.deleteRecursively()
            }
        } finally {
            adminApp.delete()
            staffApp.delete()
        }
    }

    @Test fun actualBatchMoveAndExactSelectedBytesRecoveryKeepStaffProductRefStable(): Unit = runBlocking {
        val authPort = port("liveAuthPort")
        val firestorePort = port("liveFirestorePort")
        val functionsPort = port("managedPhotoFunctionsPort")
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val adminApp = FirebaseApp.initializeApp(context, options, "managed-move-admin-" + UUID.randomUUID())
        val staffApp = FirebaseApp.initializeApp(context, options, "managed-move-staff-" + UUID.randomUUID())
        try {
            withTimeout(120_000) {
                val adminAuth = FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1", authPort) }
                val staffAuth = FirebaseAuth.getInstance(staffApp).apply { useEmulator("127.0.0.1", authPort) }
                val adminUid = requireNotNull(adminAuth.signInAnonymously().awaitResult().user).uid
                val staffUid = requireNotNull(staffAuth.signInAnonymously().awaitResult().user).uid
                val dataset = UUID.randomUUID().toString(); val epoch = UUID.randomUUID().toString(); val product = UUID.randomUUID().toString()
                val scope = ManagedPhotoScope(project, shopId, dataset, epoch)
                val primary = UUID.randomUUID().toString(); val secondary = UUID.randomUUID().toString()
                val root = "http://127.0.0.1:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                val base = "$root/liveGenerations/$epoch"
                seed("$root/members/$adminUid", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
                seed("$root/members/$staffUid", mapOf("active" to true, "role" to "staff", "permissions" to emptyList<String>()))
                seed("$root/sync/live", mapOf("schemaVersion" to 2, "minimumClientProtocol" to 2, "datasetId" to dataset, "epoch" to epoch, "state" to "active"))
                seed("$base/managedPhotoProtocol/current", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch, "state" to "active"))
                seed("$base/managedPhotoSettings/current", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch, "primaryAccountKey" to primary, "accountKeys" to listOf(primary, secondary)))
                for ((key, folder) in listOf(primary to "private-primary", secondary to "private-secondary")) seed("$base/managedPhotoAccounts/$key", mapOf("schemaVersion" to 1, "datasetId" to dataset, "epoch" to epoch, "provider" to "fake", "folderKey" to folder, "purpose" to "live", "enabled" to true))
                seed("$base/publicHeads/products-$product", mapOf("recordKey" to "products-$product", "deleted" to false))
                val bitmap = Bitmap.createBitmap(96, 48, Bitmap.Config.ARGB_8888)
                val source = try { bitmap.eraseColor(Color.RED); ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() } } finally { bitmap.recycle() }
                val bytes = ManagedPhotoEncoder(context).encode(PhotoChange.Import { source.inputStream() })
                val reference = PhotoReference(LocalBackup.hash(bytes), bytes.size.toLong())
                val admin = ManagedPhotoClient(scope, ManagedPhotoEmulatorTransport(adminAuth, adminUid, project, functionsPort))
                val staff = ManagedPhotoClient(scope, ManagedPhotoEmulatorTransport(staffAuth, staffUid, project, functionsPort))
                admin.upload(product, UUID.randomUUID().toString(), reference, bytes)
                admin.publish(product, UUID.randomUUID().toString(), System.currentTimeMillis(), 0, listOf(reference))
                assertArrayEquals(bytes, staff.readBlob(product, reference))
                val jobId = UUID.randomUUID().toString()
                val preview = admin.previewMove(primary, secondary, jobId)
                assertEquals("preview", preview.state); assertEquals(1, preview.assetCount); assertEquals(reference.sizeBytes, preview.totalBytes)
                assertEquals(reference, preview.assets?.single()?.reference)
                assertEquals("ready", admin.confirmMove(jobId, listOf(reference.sha256)).state)
                val moved = admin.runMove(jobId)
                assertEquals("complete", moved.state); assertEquals(1, moved.verifiedCount)
                assertEquals(jobId, admin.listMoveJobs().jobs.single().jobId)
                assertTrue(admin.listAssets(primary).assets.isEmpty())
                val actual = admin.listAssets(secondary).assets.single()
                assertEquals(reference, actual.reference); assertEquals(2L, actual.locationRevision)
                assertArrayEquals(bytes, staff.readBlob(product, reference))
                val recovered = admin.reconcileBytes(reference, UUID.randomUUID().toString(), secondary, actual.locationRevision, bytes)
                assertEquals(3L, recovered)
                assertEquals(3L, admin.listAssets(secondary).assets.single().locationRevision)
                assertEquals(listOf(reference), staff.readHead(product)?.photos)
                assertArrayEquals(bytes, staff.readBlob(product, reference))
                assertEquals("denied", (runCatching { staff.listAssets(secondary) }.exceptionOrNull() as? ManagedPhotoFailure)?.reason)
                assertEquals("denied", (runCatching { staff.previewMove(secondary, primary, UUID.randomUUID().toString()) }.exceptionOrNull() as? ManagedPhotoFailure)?.reason)
            }
        } finally { adminApp.delete(); staffApp.delete() }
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
