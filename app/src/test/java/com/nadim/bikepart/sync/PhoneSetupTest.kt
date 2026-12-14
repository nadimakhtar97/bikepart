package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import org.junit.Test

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

    @Test fun offlineMismatchedPhoneWithWorkIsBlocked() =
        assertEquals(PhoneSetup.BlockedDifferentDataset, classifyPhoneSetup("dataset-B", true, false, null))
}
