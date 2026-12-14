package com.nadim.bikepart.sync

/** Verified server identity for the one configured shop. */
internal data class VerifiedShop(val datasetId: String, val epoch: String)

/** What this installation must do before the shop may open. */
internal sealed interface PhoneSetup {
    /** Local dataset already equals the verified dataset. Open normally (offline OK). */
    data object Ready : PhoneSetup
    /** No local shop data beyond the auto-seed. Download the verified shop, then open. */
    data object NeedsSetup : PhoneSetup
    /** Different dataset WITH local work. Never replace, relabel, replay, or discard. */
    data object BlockedDifferentDataset : PhoneSetup
}

/** Why setup cannot proceed. Mapped to user copy in PhoneSetupRoute. */
internal sealed interface SetupFailure {
    data object NoShopAccess : SetupFailure
    data object NotReady : SetupFailure
    data object Offline : SetupFailure
    data object LoadFailed : SetupFailure
    data object SessionChanged : SetupFailure
    /**
     * Staff-visible data cannot prove a complete baseline under unchanged rules
     * (e.g. stock-operation history is Admin-list-only). Actionable fallback:
     * ask the shop admin to finish setup. Never counts as completed setup.
     */
    data object AdminRequired : SetupFailure
}

/**
 * [localDatasetId] is `shop_state.datasetId`, or null when no shop_state row exists.
 * [hasLocalWork] is true when the local shop holds anything beyond the fresh-install
 * auto-seed. [previouslySetUp] is true when this phone completed setup before
 * (enrollment or applied checkpoint for the local dataset). [verified] is the
 * server-confirmed `sync/live` marker for the signed-in account, or null when
 * unverifiable (offline / denied / absent).
 */
internal fun classifyPhoneSetup(
    localDatasetId: String?,
    hasLocalWork: Boolean,
    previouslySetUp: Boolean,
    verified: VerifiedShop?,
): PhoneSetup = when {
    verified != null && localDatasetId == verified.datasetId -> PhoneSetup.Ready
    verified == null && previouslySetUp -> PhoneSetup.Ready // offline resume, no download
    localDatasetId == null || !hasLocalWork -> PhoneSetup.NeedsSetup
    else -> PhoneSetup.BlockedDifferentDataset
}
