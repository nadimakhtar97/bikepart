package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ManagedPhotoScope
import com.nadim.bikepart.sync.ManagedPhotoHead
import com.nadim.bikepart.sync.ManagedPhotoPage
import com.nadim.bikepart.sync.ManagedPhotoPageEntry
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import java.util.UUID
import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ManagedPhotoRoomStateTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
    private val staff = ShopMembership("synthetic-staff", ShopRole.Staff, emptySet())
    private fun scope(dataset: String) = ManagedPhotoScope("demo-bikepart-permissions", "synthetic-shop", dataset, UUID.randomUUID().toString())
    private fun photo(): PhotoChange.Import {
        val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        val bytes = try {
            bitmap.eraseColor(Color.RED)
            ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out); out.toByteArray() }
        } finally { bitmap.recycle() }
        return PhotoChange.Import { bytes.inputStream() }
    }

    @Test fun managedLocalEditCapturesDurableOrderedRefsStampAndStableUploadIds() = runBlocking {
        val name = "managed-state-" + UUID.randomUUID() + ".db"
        val dataset = Shop.open(context, name).use { shop ->
            val s = scope(shop.datasetId())
            assertTrue(shop.enableManagedPhotoMode(s, admin) { true })
            val id = shop.createProduct("Synthetic photos", shop.snapshot().categories.first().id, "", "0", "10",
                photo = photo(), photoActorUid = admin.uid)
            val pending = shop.managedPendingPhotos(s, admin).single()
            assertEquals(id, pending.productId)
            assertEquals(1, pending.references.size)
            assertTrue(pending.references.single().sizeBytes <= 500_000)
            assertTrue(shop.photoSyncRows(s.datasetId).isEmpty())
            assertNotNull(shop.readPhoto(pending.references.single()))
            Triple(s, id, pending)
        }
        Shop.open(context, name).use { reopened ->
            val (s, id, previous) = dataset
            val actual = reopened.managedPendingPhotos(s, admin).single()
            assertEquals(previous, actual)
            assertEquals(previous.uploadId(previous.references.single()), actual.uploadId(actual.references.single()))
            assertTrue(reopened.managedPendingPhotos(s, staff).isEmpty())
            reopened.managedPhotoMembership(staff) { true }
            assertNull(reopened.snapshot().products.single { it.id == id }.photo)
            assertTrue(reopened.managedPendingPhotos(s, admin).isEmpty())
            reopened.managedPhotoMembership(admin) { true }
            assertEquals(previous.references.single(), reopened.snapshot().products.single { it.id == id }.photo)
            assertEquals(previous, reopened.managedPendingPhotos(s, admin).single())
            // Newer local edit must not be overwritten by a late ACK for prior operation.
            reopened.editProduct(id, "Synthetic photos", reopened.snapshot().categories.first().id, "",
                photo = PhotoChange.Remove, photoActorUid = admin.uid)
            val newer = reopened.managedPendingPhotos(s, admin).single()
            assertNotEquals(previous.operationId, newer.operationId)
            assertTrue(newer.references.isEmpty())
            reopened.settleManagedPhoto(s, admin, id, previous.operationId,
                ManagedPhotoHead(id, previous.operationId, 1, previous.references)) { true }
            assertEquals(newer, reopened.managedPendingPhotos(s, admin).single())
            assertNull(reopened.snapshot().products.single { it.id == id }.photo)
            assertTrue(reopened.snapshot().products.single { it.id == id }.additionalPhotos.isEmpty())
        }
    }

    @Test fun capacityFullPreservesPendingEditAndStillReceivesOtherAcceptedImage(): Unit = runBlocking {
        Shop.open(context, "managed-quota-" + UUID.randomUUID() + ".db").use { shop ->
            val s = scope(shop.datasetId())
            assertTrue(shop.enableManagedPhotoMode(s, admin) { true })
            val category = shop.snapshot().categories.first().id
            val pendingProduct = shop.createProduct("Local pending photo", category, "", "0", "10", photo = photo(), photoActorUid = admin.uid)
            val receivingProduct = shop.createProduct("Other accepted photo", category, "", "0", "10")
            val pending = shop.managedPendingPhotos(s, admin).single()
            val incomingBitmap = Bitmap.createBitmap(60, 30, Bitmap.Config.ARGB_8888)
            val raw = try {
                incomingBitmap.eraseColor(Color.BLUE)
                ByteArrayOutputStream().use { out -> incomingBitmap.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
            } finally { incomingBitmap.recycle() }
            val incomingBytes = com.nadim.bikepart.shop.ManagedPhotoEncoder(context).encode(PhotoChange.Import { raw.inputStream() })
            val reference = PhotoReference(com.nadim.bikepart.shop.LocalBackup.hash(incomingBytes), incomingBytes.size.toLong())
            val referenceJson = org.json.JSONObject().put("sha256", reference.sha256).put("sizeBytes", reference.sizeBytes)
            val head = org.json.JSONObject().put("productId", receivingProduct).put("operationId", UUID.randomUUID().toString())
                .put("revision", 1).put("photos", org.json.JSONArray().put(referenceJson))
            val client = com.nadim.bikepart.sync.ManagedPhotoClient(s, com.nadim.bikepart.sync.ManagedPhotoTransport { method, data ->
                when(method) {
                    "Mode" -> org.json.JSONObject().put("mode", "managed")
                    "ReadChanges" -> org.json.JSONObject().put("targetRevision", 1).put("throughRevision", 1)
                        .put("changes", org.json.JSONArray().apply {
                            if (data.getLong("afterRevision") == 0L) put(org.json.JSONObject().put("revision", 1).put("productId", receivingProduct).put("head", head))
                        })
                    "Upload" -> throw com.nadim.bikepart.sync.ManagedPhotoFailure("capacity-exhausted")
                    "ReadBlob" -> org.json.JSONObject().put("reference", referenceJson).put("bytesBase64", android.util.Base64.encodeToString(incomingBytes, android.util.Base64.NO_WRAP))
                    else -> error("Unexpected request: $method")
                }
            })
            var status: com.nadim.bikepart.sync.ManagedPhotoProgress? = null
            assertTrue(com.nadim.bikepart.sync.ManagedPhotoSync(s, client).runOnce(shop, admin, { true }) { status = it })
            assertEquals(com.nadim.bikepart.sync.ManagedPhotoProgress.CapacityFull, status)
            assertEquals(pending, shop.managedPendingPhotos(s, admin).single())
            assertEquals(pendingProduct, pending.productId)
            assertEquals(1, shop.snapshot().managedPhotoPendingCount)
            assertArrayEquals(incomingBytes, shop.readPhoto(reference))
            assertEquals(reference, shop.snapshot().products.single { it.id == receivingProduct }.photo)
            shop.managedPhotoMembership(staff) { true }
            assertEquals(0, shop.snapshot().managedPhotoPendingCount)
        }
    }

    @Test fun managedStateCannotBeMisrepresentedAsCompleteLegacyBackup(): Unit = runBlocking {
        Shop.open(context, "managed-backup-" + UUID.randomUUID() + ".db").use { shop ->
            assertTrue(shop.enableManagedPhotoMode(scope(shop.datasetId()), admin) { true })
            val failure = runCatching { shop.captureLocalBackup() }.exceptionOrNull()
            assertNotNull(failure)
            assertTrue(failure?.message.orEmpty().contains("Managed photo backup"))
            assertTrue(shop.managedPhotoState() != null)
        }
    }

    @Test fun managedInboundAcceptsMetadataWithoutBlobAndRejectsIncompletePage() = runBlocking {
        Shop.open(context, "managed-inbound-" + UUID.randomUUID() + ".db").use { shop ->
            val s = scope(shop.datasetId())
            assertTrue(shop.enableManagedPhotoMode(s, staff) { true })
            val id = shop.createProduct("Synthetic inbound", shop.snapshot().categories.first().id, "", "0", "10")
            val ref = PhotoReference("a".repeat(64), 123L)
            val head = ManagedPhotoHead(id, UUID.randomUUID().toString(), 1, listOf(ref))
            val page = ManagedPhotoPage(1, 1, listOf(ManagedPhotoPageEntry(1, id, head)))
            assertTrue(shop.applyManagedPhotoPage(s, staff, page) { true })
            assertNull(shop.readPhoto(ref))
            assertEquals(listOf(ref), shop.managedAcceptedPhotos(s).single().photos)
            assertEquals(1L, shop.managedPhotoState()?.appliedRevision)
            val invalid = ManagedPhotoPage(3, 3, listOf(ManagedPhotoPageEntry(3, id, head.copy(revision = 3))))
            assertFalse(shop.applyManagedPhotoPage(s, staff, invalid) { true })
            assertEquals(1L, shop.managedPhotoState()?.appliedRevision)
            val empty = ManagedPhotoHead(id, UUID.randomUUID().toString(), 2, emptyList())
            assertTrue(shop.applyManagedPhotoPage(s, staff, ManagedPhotoPage(2, 2, listOf(ManagedPhotoPageEntry(2, id, empty)))) { true })
            assertTrue(shop.managedAcceptedPhotos(s).single().photos.isEmpty())
        }
    }
}
