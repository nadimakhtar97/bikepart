package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.PhoneSetup
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.VerifiedShop
import com.nadim.bikepart.sync.classifyPhoneSetup
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #156 Task 2/3: seed detection, prior-setup detection, classifier glue (real Room). */
class PhoneSetupClassificationTest {

    private suspend fun freshDb(context: Context): Pair<Shop, String> {
        val name = "phone-setup-${UUID.randomUUID()}.db"
        return Shop.open(context, name) to name
    }

    @Test fun freshInstallIsUnsetSeedAndNeverSetUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (shop, name) = freshDb(context)
        try {
            shop.use {
                assertTrue(it.isUnsetLocalSeed())
                assertFalse(it.wasPreviouslySetUp())
                val local = it.snapshot().datasetId
                assertTrue(runCatching { UUID.fromString(local) }.isSuccess)
                assertEquals(
                    PhoneSetup.NeedsSetup,
                    classifyPhoneSetup(local, hasLocalWork = !it.isUnsetLocalSeed(),
                        previouslySetUp = it.wasPreviouslySetUp(),
                        verified = VerifiedShop(UUID.randomUUID().toString(), UUID.randomUUID().toString())),
                )
                assertEquals(
                    PhoneSetup.Ready,
                    classifyPhoneSetup(local, hasLocalWork = false, previouslySetUp = false,
                        verified = VerifiedShop(local, UUID.randomUUID().toString())),
                )
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun productCreationOrCorrectionEndsSeedState() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (shop, name) = freshDb(context)
        try {
            shop.use {
                val category = it.snapshot().categories.first().id
                val product = it.createProduct("Setup probe pad", category, "", "3", "50")
                assertFalse(it.isUnsetLocalSeed())
                val local = it.datasetId()
                assertEquals(
                    PhoneSetup.BlockedDifferentDataset,
                    classifyPhoneSetup(local, hasLocalWork = true, previouslySetUp = it.wasPreviouslySetUp(),
                        verified = VerifiedShop(UUID.randomUUID().toString(), UUID.randomUUID().toString())),
                )
                it.correctStock(UUID.randomUUID().toString(), product,
                    com.nadim.bikepart.shop.CorrectionKind.PhysicalCount, "2", "counted", null)
                assertFalse(it.isUnsetLocalSeed())
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun enrollmentMarksPreviouslySetUpAndPlaceholderStaysUnenrolled() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (shop, name) = freshDb(context)
        try {
            shop.use {
                // Task 3 regression: the auto-minted placeholder is never enrolled.
                assertFalse(it.hasLiveProductEnrollment())
                assertEquals(null, it.liveProductEnrollment("synthetic-admin"))
                val session = LiveSyncSession(it.datasetId(), UUID.randomUUID().toString(),
                    ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
                assertTrue(it.enrollLiveProductEdits("shops/synthetic", session) { true })
                assertTrue(it.wasPreviouslySetUp())
                assertTrue(it.hasLiveProductEnrollment())
            }
        } finally { context.deleteDatabase(name) }
    }
}
