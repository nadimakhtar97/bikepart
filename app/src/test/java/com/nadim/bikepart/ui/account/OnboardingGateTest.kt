package com.nadim.bikepart.ui.account

import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.PhoneSetup
import com.nadim.bikepart.sync.SetupFailure
import org.junit.Assert.assertEquals
import org.junit.Test

class OnboardingGateTest {
    @Test fun gatePrefersAuthorizedThenPending() {
        val pending = ShopMember("u", false, ShopRole.PendingApproval, emptySet())
        val verifiedPending = ShopAccess("u", null, ShopAccess.Status.Verified, pendingMember = pending)
        assertEquals(OnboardingGate.PendingApproval, onboardingGate(verifiedPending, null))
        // Offline after submit: listener silent, Room row carries the gate.
        assertEquals(OnboardingGate.PendingApproval,
            onboardingGate(ShopAccess("u", null, ShopAccess.Status.Failed), ShopRole.PendingApproval))
        // Approved online beats a stale Room pending row.
        val approved = ShopAccess("u", ShopMembership("u", ShopRole.Staff, emptySet()), ShopAccess.Status.Verified)
        assertEquals(OnboardingGate.Authorized, onboardingGate(approved, ShopRole.PendingApproval))
    }

    @Test fun gateDistinguishesOnboardingFromCheckingAndSignIn() {
        assertEquals(OnboardingGate.Onboarding, onboardingGate(ShopAccess("u", null, ShopAccess.Status.Verified), null))
        assertEquals(OnboardingGate.Checking, onboardingGate(ShopAccess("u", null, ShopAccess.Status.Checking), null))
        assertEquals(OnboardingGate.Checking, onboardingGate(ShopAccess("u", null, ShopAccess.Status.Failed), null))
        assertEquals(OnboardingGate.SignIn, onboardingGate(ShopAccess(), null))
    }

    @Test fun gateMissingStatusMeansOnboardingForSignedInUser() {
        assertEquals(OnboardingGate.Onboarding,
            onboardingGate(ShopAccess("u", null, ShopAccess.Status.Missing), null))
        // Server-verified absence beats a stale Room pending mirror.
        assertEquals(OnboardingGate.Onboarding,
            onboardingGate(ShopAccess("u", null, ShopAccess.Status.Missing), ShopRole.PendingApproval))
        // Signed-out Missing has no uid, so SignIn is preserved.
        assertEquals(OnboardingGate.SignIn,
            onboardingGate(ShopAccess(null, null, ShopAccess.Status.Missing), null))
        assertEquals(OnboardingGate.SignIn,
            onboardingGate(ShopAccess(null, null, ShopAccess.Status.Missing), ShopRole.PendingApproval))
    }

    @Test fun setupGateMirrorsPhoneSetup() {
        assertEquals(SetupGate.Ready, setupGate(PhoneSetup.Ready, null))
        assertEquals(SetupGate.NeedsSetup, setupGate(PhoneSetup.NeedsSetup, null))
        assertEquals(SetupGate.SetupFailed, setupGate(PhoneSetup.NeedsSetup, SetupFailure.LoadFailed))
        assertEquals(SetupGate.SetupFailed, setupGate(PhoneSetup.NeedsSetup, SetupFailure.Offline))
        assertEquals(SetupGate.BlockedDifferentDataset, setupGate(PhoneSetup.BlockedDifferentDataset, null))
    }

    @Test fun transientRecheckIsPresentationOnlyForPreviouslyReadyWorkspace() {
        assertEquals(true, shouldShowWorkspaceRecheck(null, null, true))
        assertEquals(false, shouldShowWorkspaceRecheck(null, null, false))
        assertEquals(false, shouldShowWorkspaceRecheck(null, SetupFailure.LoadFailed, true))
        assertEquals(false, shouldShowWorkspaceRecheck(PhoneSetup.NeedsSetup, null, true))
        assertEquals(false, shouldShowWorkspaceRecheck(PhoneSetup.BlockedDifferentDataset, null, true))
        assertEquals(false, shouldShowWorkspaceRecheck(PhoneSetup.Ready, null, true))
    }
}
