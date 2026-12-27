package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.PhoneSetup
import com.nadim.bikepart.sync.VerifiedShop
import com.nadim.bikepart.sync.classifyPhoneSetup
import com.nadim.bikepart.ui.account.SetupGate
import com.nadim.bikepart.ui.account.setupGate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #156 Task 6 (device-safe part): composer gate decision against real Room state.
 * Compose rendering itself is covered by assembleDebug/lint; fp
 * `PhoneSetupWorkflowTest` Compose UI tests cannot run on this emulator image
 * (pre-existing: RestoreWorkflowTest fails identically with "No compose
 * hierarchies found"). The pure [setupGate] decision is JVM-tested in
 * OnboardingGateTest; here we prove the Room inputs it consumes.
 */
class PhoneSetupGateDeviceTest {

    @Test fun unsetSeedWithVerifiedDifferentDatasetGatesToNeedsSetup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "phone-setup-gate-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val local = shop.datasetId()
                val setup = classifyPhoneSetup(
                    local, hasLocalWork = !shop.isUnsetLocalSeed(),
                    previouslySetUp = shop.wasPreviouslySetUp(),
                    verified = VerifiedShop(UUID.randomUUID().toString(), UUID.randomUUID().toString()))
                assertEquals(PhoneSetup.NeedsSetup, setup)
                assertEquals(SetupGate.NeedsSetup, setupGate(setup, null))
                // Matching verified dataset is Ready regardless of seed flag.
                val ready = classifyPhoneSetup(local, false, false, VerifiedShop(local, UUID.randomUUID().toString()))
                assertEquals(SetupGate.Ready, setupGate(ready, null))
                assertTrue(shop.isUnsetLocalSeed())
            }
        } finally { context.deleteDatabase(name) }
    }
}
