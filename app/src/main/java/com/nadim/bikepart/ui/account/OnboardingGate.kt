package com.nadim.bikepart.ui.account

import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopRole

internal enum class OnboardingGate { SignIn, Checking, Onboarding, PendingApproval, Authorized }

/** Shown inside Authorized instead of the shop until the phone is set up (#156). */
internal enum class SetupGate { Ready, NeedsSetup, BlockedDifferentDataset, SetupFailed }

internal fun setupGate(setup: com.nadim.bikepart.sync.PhoneSetup, failure: com.nadim.bikepart.sync.SetupFailure?): SetupGate = when (setup) {
    com.nadim.bikepart.sync.PhoneSetup.Ready -> SetupGate.Ready
    com.nadim.bikepart.sync.PhoneSetup.NeedsSetup -> if (failure == null) SetupGate.NeedsSetup else SetupGate.SetupFailed
    com.nadim.bikepart.sync.PhoneSetup.BlockedDifferentDataset -> SetupGate.BlockedDifferentDataset
}

internal fun onboardingGate(access: ShopAccess, ownProfileRole: ShopRole?): OnboardingGate = when {
    access.membership != null -> OnboardingGate.Authorized
    access.pendingMember != null -> OnboardingGate.PendingApproval
    access.uid != null && (access.status == ShopAccess.Status.Verified ||
        access.status == ShopAccess.Status.Missing) -> OnboardingGate.Onboarding
    access.uid != null && ownProfileRole == ShopRole.PendingApproval -> OnboardingGate.PendingApproval
    access.uid != null -> OnboardingGate.Checking
    else -> OnboardingGate.SignIn
}

/** Presentation only: a known workspace can show a neutral checking surface.
 * It must not render the shop until the existing phone-setup proof is Ready.
 */
internal fun shouldShowWorkspaceRecheck(
    setup: com.nadim.bikepart.sync.PhoneSetup?,
    failure: com.nadim.bikepart.sync.SetupFailure?,
    hadReadyWorkspace: Boolean,
): Boolean = hadReadyWorkspace && setup == null && failure == null
