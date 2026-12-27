package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.PhoneSetupFixture.seed
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Actual Android producer, real local callable/Auth/Firestore, independent fake
 * backup provider and historical restore. No Google chooser/real credentials. */
class PortableBackupCallableEmulatorTest {
    @Test fun AndroidPortableBackupResumesAndRestoresHistoricalCaptureWithExactPhoto(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun port(name: String) = requireNotNull(InstrumentationRegistry.getArguments().getString(name)?.toIntOrNull()?.takeIf { it in 1..65535 })
        val authPort = port("liveAuthPort"); val firestorePort = port("liveFirestorePort"); val functionsPort = port("managedPhotoFunctionsPort")
        val project = "demo-bikepart-permissions"; val shopId = "portable-backup-callable-shop"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(context, options, "portable-callable-" + UUID.randomUUID())
        val other = FirebaseApp.initializeApp(context, options, "portable-restore-" + UUID.randomUUID())
        val staffApp = FirebaseApp.initializeApp(context, options, "portable-staff-" + UUID.randomUUID())
        val database = "portable-callable-${UUID.randomUUID()}.db"
        val restoreDirectory = File(context.noBackupFilesDir, "portable-callable-test-${UUID.randomUUID()}")
        try {
            withTimeout(180_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", authPort) }
                val another = FirebaseAuth.getInstance(other).apply { useEmulator("127.0.0.1", authPort) }
                val staffAuth = FirebaseAuth.getInstance(staffApp).apply { useEmulator("127.0.0.1", authPort) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val otherUid = requireNotNull(another.signInAnonymously().awaitResult().user).uid
                val staffUid = requireNotNull(staffAuth.signInAnonymously().awaitResult().user).uid
                val root = "http://127.0.0.1:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$shopId"
                for ((id, role) in listOf(uid to "admin", otherUid to "admin", staffUid to "staff")) seed("$root/members/$id", JSONObject().put("active", true).put("role", role).put("permissions", JSONArray()))
                Shop.open(context, database).use { shop ->
                    val source = ManagedPhotoScope(project, shopId, shop.datasetId(), UUID.randomUUID().toString())
                    seed("$root/sync/live", JSONObject().put("schemaVersion", 2).put("minimumClientProtocol", 2).put("datasetId", source.datasetId).put("epoch", source.epoch).put("state", "active"))
                    val member = ShopMembership(uid, ShopRole.Admin, emptySet())
                    assertTrue(shop.enableManagedPhotoMode(source, member) { true })
                    val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
                    val random = java.util.Random(42)
                    val pixels = IntArray(320 * 320) { 0xff000000.toInt() or random.nextInt(0x1000000) }
                    bitmap.setPixels(pixels, 0, 320, 0, 0, 320, 320)
                    val raw = try { ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() } } finally { bitmap.recycle() }
                    val id = shop.createProduct("Synthetic portable HTTP", shop.snapshot().categories.first().id, "", "4", "120",
                        photo = PhotoChange.Import { raw.inputStream() }, buyingPriceRupees = "77", photoActorUid = uid)
                    val pending = shop.managedPendingPhotos(source, member).single(); val ref = pending.references.single()
                    val head = ManagedPhotoHead(id, pending.operationId, 1, listOf(ref))
                    assertTrue(shop.applyManagedPhotoPage(source, member, ManagedPhotoPage(1, 1, listOf(ManagedPhotoPageEntry(1, id, head)))) { true })
                    val photoBytes = requireNotNull(shop.readPhoto(ref)); assertTrue(photoBytes.size <= 128 * 1024)
                    val portableScope = PortableBackupScope(project, shopId)
                    val client = PortableBackupClient(portableScope, PortableBackupEmulatorTransport(auth, uid, project, functionsPort))
                    val receiver = PortableBackupClient(portableScope, PortableBackupEmulatorTransport(another, otherUid, project, functionsPort))
                    val staff = PortableBackupClient(portableScope, PortableBackupEmulatorTransport(staffAuth, staffUid, project, functionsPort))
                    val attempt = client.beginEnrollment(null)
                    val account = client.finishEnrollment(attempt.attemptId, "synthetic-code")
                    assertTrue(client.listAccounts().any { it.accountKey == account && it.enabled })
                    assertNotNull(runCatching { staff.listAccounts() }.exceptionOrNull())
                    val draft = shop.markManagedBackupStarted(shop.startManagedBackupDraft(source, member, account) { true }, member) { true }
                    val capture = draft.snapshot
                    if (InstrumentationRegistry.getArguments().getString("exportSyntheticManagedSubset") == "true") {
                        capture.file.copyTo(File(context.cacheDir, "portable-http-synthetic-subset.zip"), overwrite = true)
                        File(context.cacheDir, "portable-http-synthetic-photo.jpg").writeBytes(photoBytes)
                    }
                    // A phone-local marker alone is not authoritative: require the actual
                    // active server generation before any backup bytes can be accepted.
                    val refused = runCatching { client.beginCapture(capture, account) }.exceptionOrNull() as? ManagedPhotoFailure
                    assertEquals("session-changed", refused?.reason)
                    seed("$root/liveGenerations/${source.epoch}/managedPhotoProtocol/current", JSONObject()
                        .put("schemaVersion", 1).put("datasetId", source.datasetId).put("epoch", source.epoch).put("state", "active"))
                    // Upload one exact chunk first, then the normal producer resumes the same capture.
                    val begin = client.beginCapture(capture, account)
                    val first = capture.file.inputStream().use { it.readNBytes(PORTABLE_BACKUP_CHUNK_BYTES) }
                    val chunk = PortableBackupChunk(0, first, LocalBackup.hash(first))
                    assertEquals(first.size.toLong(), client.append(capture.captureId, requireNotNull(begin.uploadId), chunk))
                    assertEquals(first.size.toLong(), client.append(capture.captureId, requireNotNull(begin.uploadId), chunk))
                    val digest = PortableBackupTransfer(client).backup(capture, account, { true }, { r -> shop.openManagedBackupPhoto(capture, r, member) { true } }) {}
                    assertTrue(digest.matches(Regex("[0-9a-f]{64}")))
                    shop.retireManagedBackupDraft(draft, ManagedBackupRetirement.Complete(capture.captureId, digest), member) { true }
                    assertFalse(capture.file.exists()); assertArrayEquals(photoBytes, shop.readPhoto(ref))
                    val listed = receiver.listCompletedCaptures(account).captures.single { it.capture.captureId == capture.captureId }
                    assertEquals(digest, listed.planDigest)
                    // Synthetic historical restore: source live epoch no longer current.
                    seed("$root/sync/live", JSONObject().put("schemaVersion", 2).put("minimumClientProtocol", 2)
                        .put("datasetId", UUID.randomUUID().toString()).put("epoch", UUID.randomUUID().toString()).put("state", "active"))
                    val material = PortableBackupTransfer(receiver).restore(context, account, capture.captureId, restoreDirectory, { true }) {}
                    shop.validateLocalRestore(material.archive).use { staged ->
                        val product = staged.snapshot.products.single { it.id == id }
                        assertEquals(4L, product.quantity); assertEquals(77L, product.buyingPriceRupees); assertEquals(ref, product.photo)
                        assertArrayEquals(photoBytes, staged.readPhoto(ref))
                    }
                    assertNotNull(runCatching { staff.openRestore(account, capture.captureId) }.exceptionOrNull())
                }
            }
        } finally { app.delete(); other.delete(); staffApp.delete(); restoreDirectory.deleteRecursively(); context.deleteDatabase(database) }
    }
}
