package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlinx.coroutines.runBlocking

class PhoneSetupTest {
    private val verified = VerifiedShop("dataset-A", "epoch-1")

    @Test fun matchingDatasetIsReady() =
        assertEquals(PhoneSetup.Ready, classifyPhoneSetup("dataset-A", true, true, verified))

    @Test fun matchingDatasetIsReadyEvenWithoutLocalWorkFlag() =
        assertEquals(PhoneSetup.Ready, classifyPhoneSetup("dataset-A", false, false, verified))

    @Test fun freshInstallSeedNeedsSetup() =
        assertEquals(PhoneSetup.NeedsSetup, classifyPhoneSetup("dataset-B", false, false, verified))

    @Test fun noLocalShopNeedsSetup() =
        assertEquals(PhoneSetup.NeedsSetup, classifyPhoneSetup(null, false, false, verified))

    @Test fun differentDatasetWithWorkIsBlocked() =
        assertEquals(PhoneSetup.BlockedDifferentDataset, classifyPhoneSetup("dataset-B", true, false, verified))

    @Test fun offlinePreviouslySetUpPhoneIsReady() =
        assertEquals(PhoneSetup.Ready, classifyPhoneSetup("dataset-A", true, true, null))

    @Test fun offlineNeverSetUpPhoneNeedsSetupNotReady() =
        assertEquals(PhoneSetup.NeedsSetup, classifyPhoneSetup("dataset-B", false, false, null))

    @Test fun offlineWorkWithoutProofIsNotAConfirmedMismatch() =
        assertEquals(PhoneSetup.NeedsSetup, classifyPhoneSetup("dataset-B", true, false, null))

    @Test fun rotationAndRepeatedEmissionsShareOneAttemptUntilManualRetry() = runBlocking {
        val session = PhoneSetupSession()
        val seed = session.classify("seed", true, false, verified)
        var calls = 0
        assertEquals(false, session.start(seed, null, false) { calls++ })
        session.start(seed, verified, false) {
            calls++
            // A recreated observer and a repeated tap arrive before the failed attempt returns.
            assertEquals(false, session.start(seed, verified, false) { calls++ })
            assertEquals(false, session.start(seed, verified, true) { calls++ })
        }
        repeat(3) { session.start(seed, verified, false) { calls++ } }
        assertEquals(1, calls)
        session.start(seed, verified, true) { calls++ }
        session.start(seed, verified, false) { calls++ }
        assertEquals(2, calls)
    }

    @Test fun cachedEvidenceCannotOverrideKnownMismatch() {
        val session = PhoneSetupSession()
        assertEquals(PhoneSetup.BlockedDifferentDataset, session.classify("other", false, true, verified))
        assertEquals(PhoneSetup.BlockedDifferentDataset, session.classify("other", false, true, null))
    }
}
