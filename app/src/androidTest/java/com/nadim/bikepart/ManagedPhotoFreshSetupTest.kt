package com.nadim.bikepart

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.PhoneSetupFixture.seed
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.ManagedPhotoEncoder
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.sync.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Actual fresh-phone downloader/activation and managed callable with no legacy photo dependency.
 * Separate from the ordinary setup class so existing Auth/Firestore-only suites do not require Functions. */
class ManagedPhotoFreshSetupTest {
    @Test fun freshAdminAndStaffKeepCoreSetupIndependentOfManagedBlobAvailability(): Unit = runBlocking {
        val test = PhoneSetupEmulatorTest()
        val functionsPort = requireNotNull(InstrumentationRegistry.getArguments().getString("managedPhotoFunctionsPort")?.toIntOrNull())
        with(test) {
            withFixture(syntheticShopId = "managed-photo-callable-shop") {
                val scope = ManagedPhotoScope("demo-bikepart-permissions", remote.id, session.datasetId, session.epoch)
                val base = "$root/liveGenerations/${session.epoch}"
                seed("$base/managedPhotoProtocol/current", JSONObject().put("schemaVersion", 1).put("datasetId", session.datasetId).put("epoch", session.epoch).put("state", "active"))
                seed("$base/managedPhotoSettings/current", JSONObject().put("schemaVersion", 1).put("datasetId", session.datasetId).put("epoch", session.epoch).put("primaryAccountKey", "11111111-1111-4111-8111-111111111111"))
                seed("$base/managedPhotoAccounts/11111111-1111-4111-8111-111111111111", JSONObject().put("schemaVersion", 1).put("datasetId", session.datasetId).put("epoch", session.epoch)
                    .put("provider", "fake").put("folderKey", "private-folder").put("purpose", "live").put("enabled", true))
                val costKey = "productCosts-${product.id}"
                val dependency = "products-${product.id}"
                val operation = UUID.randomUUID().toString()
                val costHead = JSONObject().put("recordKey", costKey).put("fields", JSONObject().put("buyingPrice", "73"))
                    .put("stamps", JSONObject().put("buyingPrice", JSONObject().put("editedAtMillis", "1000").put("counter", "0")
                        .put("actorId", session.member.uid).put("operationId", operation)))
                    .put("deleted", false).put("dependencies", JSONArray(listOf(dependency))).put("recordedAtMillis", 1000L)
                seed("$base/privateHeads/$costKey", costHead)
                val commit = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
                    .put("audience", "private").put("revision", 1).put("operationId", operation).put("complete", true)
                    .put("dependencies", JSONArray(listOf(dependency))).put("chunks", JSONArray().put(JSONObject().put("id", "0")
                        .put("changes", JSONArray().put(JSONObject(costHead.toString()).apply { remove("recordedAtMillis") }))))
                commit.put("digest", LocalBackup.hash(canonicalLiveJson(commit).toByteArray(Charsets.UTF_8)))
                seed("$base/privateCommits/0000000000000001", commit)
                seed("$base/head/private", JSONObject().put("revision", 1).put("operationId", operation))
                val bitmap = Bitmap.createBitmap(96, 48, Bitmap.Config.ARGB_8888)
                val source = try { bitmap.eraseColor(Color.GREEN); ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() } } finally { bitmap.recycle() }
                val bytes = ManagedPhotoEncoder(context).encode(PhotoChange.Import { source.inputStream() })
                val reference = PhotoReference(LocalBackup.hash(bytes), bytes.size.toLong())
                val admin = session.member
                val transport = ManagedPhotoEmulatorTransport(auth, admin.uid, scope.projectId, functionsPort)
                val client = ManagedPhotoClient(scope, transport)
                assertEquals("managed", client.mode())
                client.upload(product.id, UUID.randomUUID().toString(), reference, bytes)
                client.publish(product.id, UUID.randomUUID().toString(), System.currentTimeMillis(), 0, listOf(reference))
                val unavailable = ManagedPhotoTransport { method, data -> if (method == "ReadBlob") throw ManagedPhotoFailure("retry") else transport.call(method, data) }
                // Core setup must finish even if the only managed image cannot be fetched.
                assertEquals(SetupResult.Ready, runSetup(onStaged = { staged ->
                    assertEquals(1L, staged.liveSyncAppliedRevision(session, "private"))
                    assertEquals(73L, staged.snapshot().products.single { it.id == product.id }.buyingPriceRupees)
                }))
                Shop.open(context, shopName).use { opened ->
                    assertEquals(9L, opened.snapshot().products.single { it.id == product.id }.quantity)
                    assertNull(opened.snapshot().products.single { it.id == product.id }.photo)
                    assertEquals(73L, opened.snapshot().products.single { it.id == product.id }.buyingPriceRupees)
                    assertTrue(ManagedPhotoSync(scope, ManagedPhotoClient(scope, unavailable)).runOnce(opened, admin, current = { true }))
                    assertEquals(reference, opened.snapshot().products.single { it.id == product.id }.photo)
                    assertNull(opened.readPhoto(reference))
                    assertFalse(ManagedPhotoSync(scope, client).runOnce(opened, admin, current = { true }))
                    assertArrayEquals(bytes, opened.readPhoto(reference))
                    assertEquals(73L, opened.snapshot().products.single { it.id == product.id }.buyingPriceRupees)
                }
                // New signed-in Staff and distinct target Room; no Drive credential request.
                auth.signOut()
                val staffUid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val staff = ShopMembership(staffUid, ShopRole.Staff, setOf(ShopPermission.ReadSales))
                seed("$root/members/$staffUid", JSONObject().put("active", true).put("role", "staff").put("permissions", JSONArray(staff.permissions.map { it.wireName })))
                val staffName = "managed-fresh-staff-${UUID.randomUUID()}.db"
                try {
                    val staffFixture = PhoneSetupEmulatorTest.Fixture(context, app, store, auth, remote, root, staffName, session.copy(member = staff), product, saleId, cartId)
                    assertEquals(SetupResult.Ready, staffFixture.runSetup())
                    Shop.open(context, staffName).use { opened ->
                        val staffClient = ManagedPhotoClient(scope, ManagedPhotoEmulatorTransport(auth, staffUid, scope.projectId, functionsPort))
                        assertFalse(ManagedPhotoSync(scope, staffClient).runOnce(opened, staff, current = { true }))
                        assertEquals(9L, opened.snapshot().products.single { it.id == product.id }.quantity)
                        assertEquals(reference, opened.snapshot().products.single { it.id == product.id }.photo)
                        assertArrayEquals(bytes, opened.readPhoto(reference))
                        assertEquals(0L, opened.snapshot().products.single { it.id == product.id }.buyingPriceRupees)
                    }
                } finally { context.deleteDatabase(staffName) }
            }
        }
    }
}
