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
