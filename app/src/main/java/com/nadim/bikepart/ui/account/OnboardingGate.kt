package com.nadim.bikepart.ui.account

import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopRole

internal enum class OnboardingGate { SignIn, Checking, Onboarding, PendingApproval, Authorized }

internal fun onboardingGate(access: ShopAccess, ownProfileRole: ShopRole?): OnboardingGate = when {
    access.membership != null -> OnboardingGate.Authorized
    access.pendingMember != null -> OnboardingGate.PendingApproval
    access.uid != null && (access.status == ShopAccess.Status.Verified ||
        access.status == ShopAccess.Status.Missing) -> OnboardingGate.Onboarding
    access.uid != null && ownProfileRole == ShopRole.PendingApproval -> OnboardingGate.PendingApproval
    access.uid != null -> OnboardingGate.Checking
    else -> OnboardingGate.SignIn
}
