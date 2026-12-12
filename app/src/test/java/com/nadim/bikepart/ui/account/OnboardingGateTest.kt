package com.nadim.bikepart.ui.account

import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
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
        // Task 2 observer emits Missing (never Verified) for an absent member doc.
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
}
