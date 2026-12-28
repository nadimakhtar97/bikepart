package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ManagedPortableBusinessSnapshotTest {
    @Test fun snapshotExcludesBlobsAndPendingButVerifiedReassemblyRestoresExactBusinessAndPhotos(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val parent = File(context.cacheDir, "managed-portable-" + UUID.randomUUID()).apply { mkdirs() }
        val name = "managed-portable-" + UUID.randomUUID() + ".db"
        try {
            Shop.open(context, name).use { shop ->
                val member = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
                val scope = ManagedPhotoScope("demo-bikepart-permissions", "synthetic", shop.datasetId(), UUID.randomUUID().toString())
                assertTrue(shop.enableManagedPhotoMode(scope, member) { true })
                val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
                val source = try { bitmap.eraseColor(Color.BLUE); ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() } } finally { bitmap.recycle() }
                val id = shop.createProduct("Synthetic portable", shop.snapshot().categories.first().id, "", "3", "100", photo = PhotoChange.Import { source.inputStream() }, buyingPriceRupees = "65", photoActorUid = member.uid)
                val pending = shop.managedPendingPhotos(scope, member).single()
                assertNotNull(runCatching { shop.captureManagedBusinessSnapshot(scope, member) { true } }.exceptionOrNull())
                val ref = pending.references.single()
                val head = ManagedPhotoHead(id, pending.operationId, 1, listOf(ref))
                assertTrue(shop.applyManagedPhotoPage(scope, member, ManagedPhotoPage(1, 1, listOf(ManagedPhotoPageEntry(1, id, head)))) { true })
                val capture = shop.captureManagedBusinessSnapshot(scope, member) { true }
                if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("exportSyntheticManagedSubset") == "true") {
                    capture.file.copyTo(File(context.cacheDir, "managed-subset-synthetic.zip"), overwrite = true)
                }
                assertEquals(listOf(ManagedBackupPhotoSet("product", id, listOf(ref))), capture.photoSets)
                assertTrue(capture.sizeBytes > 0)
                ZipFile(capture.file).use { zip -> assertTrue(zip.entries().asSequence().none { it.name.startsWith("blobs/") }) }
                assertNotNull(runCatching { LocalBackup.inspect(context, capture.file) }.exceptionOrNull())
                val fullBytes = requireNotNull(shop.readPhoto(ref))
                assertArrayEquals(fullBytes, requireNotNull(shop.openManagedBackupPhoto(capture, ref, member) { true }).use { it.readBytes() })
                assertNull(shop.openManagedBackupPhoto(capture, ref, ShopMembership("staff", ShopRole.Staff, emptySet())) { true })
                val blob = File(parent, ref.sha256).apply { writeBytes(fullBytes) }
                val damaged = File(parent, "damaged").apply { writeBytes(ByteArray(fullBytes.size)) }
                assertNotNull(runCatching { reassembleManagedArchive(context, capture, parent, { true }) { damaged } }.exceptionOrNull())
                val archive = reassembleManagedArchive(context, capture, parent, { true }) { dependency -> assertEquals(ref, dependency); blob }
                shop.validateLocalRestore(archive).use { staged ->
                    val product = staged.snapshot.products.single { it.id == id }
                    assertEquals(3L, product.quantity)
                    assertEquals(65L, product.buyingPriceRupees)
                    assertEquals(ref, product.photo)
                    assertArrayEquals(fullBytes, staged.readPhoto(ref))
                }
                assertNotNull(runCatching { shop.captureManagedBusinessSnapshot(scope, ShopMembership("staff", ShopRole.Staff, emptySet())) { true } }.exceptionOrNull())
                val draft = shop.startManagedBackupDraft(scope, member, UUID.randomUUID().toString()) { true }
                assertEquals(draft.snapshot.captureId, shop.managedBackupDrafts(scope, member) { true }.single().snapshot.captureId)
                assertTrue(shop.managedBackupDrafts(scope, ShopMembership("other-admin", ShopRole.Admin, emptySet())) { true }.isEmpty())
                val started = shop.markManagedBackupStarted(draft, member) { true }
                assertTrue(shop.managedBackupDrafts(scope, member) { true }.single().serverStarted)
                assertNotNull(runCatching { shop.retireManagedBackupDraft(started, ManagedBackupRetirement.Cancelled(started.snapshot.captureId), member) { false } }.exceptionOrNull())
                assertTrue(started.snapshot.file.exists())
                // Synthetic terminal acknowledgement, no actual backup/provider data deleted.
                shop.retireManagedBackupDraft(started, ManagedBackupRetirement.Cancelled(started.snapshot.captureId), member) { true }
                shop.retireManagedBackupDraft(started, ManagedBackupRetirement.Cancelled(started.snapshot.captureId), member) { true }
                assertFalse(started.snapshot.file.exists())
                assertTrue(shop.managedBackupDrafts(scope, member) { true }.isEmpty())
                assertArrayEquals(fullBytes, shop.readPhoto(ref))
            }
        } finally { parent.deleteRecursively(); context.deleteDatabase(name) }
    }
}
