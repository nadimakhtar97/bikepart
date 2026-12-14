package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** #156 Task 7: setup activation guards (journal flip, no silent replace). */
class PhoneSetupActivationTest {

    @Test fun stagedCaptureWithMarkerDatasetActivatesOverUnsetSeed() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-setup-${UUID.randomUUID()}.db"
        val source = "activation-setup-src-${UUID.randomUUID()}.db"
        try {
            // Build the "existing shop" capture on a second DB.
            val capture = Shop.open(context, source).use { src ->
                val category = src.snapshot().categories.first().id
                src.createProduct("Verified pad", category, "", "7", "90")
                src.captureLocalBackup().also { src.close() }
            }
            val verifiedDataset = Shop.open(context, source).use { it.datasetId() }
            Shop.open(context, name).use { shop ->
                assertTrue(shop.isUnsetLocalSeed())
                val staged = shop.validateLocalRestore(capture.file)
                staged.use {
                    assertEquals(verifiedDataset, it.snapshot.datasetId)
                    shop.activateStagedRestore(it, confirmed = true, expectedDatasetId = verifiedDataset)
                }
            }
            Shop.open(context, name).use { reopened ->
                assertEquals(verifiedDataset, reopened.datasetId())
                assertEquals("Verified pad", reopened.snapshot().products.single().title)
                assertEquals(7L, reopened.snapshot().products.single().quantity)
            }
        } finally {
            context.deleteDatabase(name); context.deleteDatabase(source)
        }
    }

    @Test fun wrongExpectedDatasetAndChangedTargetNeverActivate() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-setup-guard-${UUID.randomUUID()}.db"
        val source = "activation-setup-guard-src-${UUID.randomUUID()}.db"
        try {
            val capture = Shop.open(context, source).use { src ->
                src.createProduct("Guard pad", src.snapshot().categories.first().id, "", "1", "10")
                src.captureLocalBackup().also { src.close() }
            }
            val verifiedDataset = Shop.open(context, source).use { it.datasetId() }
            Shop.open(context, name).use { shop ->
                val before = shop.snapshot()
                shop.validateLocalRestore(capture.file).use { staged ->
                    try {
                        shop.activateStagedRestore(staged, true, UUID.randomUUID().toString())
                        fail("Wrong dataset accepted")
                    } catch (e: IllegalStateException) {
                        assertEquals("setup-dataset-mismatch", e.message)
                    }
                    assertEquals(before, shop.snapshot())
                    // Local work appears after validation: setup must refuse.
                    shop.createProduct("Late local edit", shop.snapshot().categories.first().id, "", "1", "5")
                    try {
                        shop.activateStagedRestore(staged, true, verifiedDataset)
                        fail("Changed target accepted")
                    } catch (e: IllegalStateException) {
                        assertEquals("setup-target-changed", e.message)
                    }
                }
                assertEquals(before.datasetId, shop.datasetId())
            }
        } finally {
            context.deleteDatabase(name); context.deleteDatabase(source)
        }
    }
}
