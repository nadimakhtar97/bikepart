package com.nadim.bikepart.sync

import timber.log.Timber
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.nadim.bikepart.shop.Shop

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
    data object PhotoConsentRequired : SetupFailure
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
 * auto-seed. [previouslySetUp] comes from `Shop.wasPreviouslySetUp`, including
 * public catalog versions that survive activation. [verified] is the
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
    verified == null || !hasLocalWork -> PhoneSetup.NeedsSetup
    else -> PhoneSetup.BlockedDifferentDataset
}

/** Owned by one ViewModel grant and Room generation. Losing connectivity does not
 * grant another automatic attempt or erase a server-confirmed mismatch. */
internal class PhoneSetupSession {
    private var running = false
    private var attempted = false
    private var mismatch = false
    private var requireServerProof = false
    private var readyIdentity: VerifiedShop? = null
    private var identityChanged = false

    /** Only an actual matching server read in this exact grant/Room generation
     * allows the visible workspace to survive verification in the background. */
    fun mayKeepReady(datasetId: String?): Boolean = datasetId != null &&
        readyIdentity?.datasetId == datasetId && !requireServerProof && !mismatch && !identityChanged

    fun invalidateProof() { requireServerProof = true }

    /**
     * A verified membership can outlive connectivity to the marker transaction.
     * Only transport loss or cached membership permits Room proof. A null server
     * answer includes denied or malformed evidence. A stale caller publishes nothing.
     */
    suspend fun checkPhoneSetup(
        account: ShopAccess,
        shop: Shop,
        retry: Boolean,
        active: () -> Boolean,
        onProofInvalidated: () -> Unit = {},
        readMarker: suspend () -> VerifiedShop?,
    ): PhoneSetupCheck? {
        val member = account.membership ?: return null
        if (member.uid != account.uid || !active()) return null
        val cached = account.status == ShopAccess.Status.Offline
        if (!cached && account.status != ShopAccess.Status.Verified) return null
        // Read the local identity before the server call. A definitive negative
        // response must not leave the old workspace active across more Room I/O.
        val local = shop.datasetId()
        val unset = shop.isUnsetLocalSeed()
        val strict = shop.primarySharedRuntime
        val durable = if (strict) shop.workspaceAccessProof() else null
        if (!active()) return null
        if (durable != null && (durable.identityChanged || durable.datasetId != local)) identityChanged = true
        if (strict) {
            if (durable?.usable == true && durable.matches(member) && !identityChanged) {
                readyIdentity = durable.identity()
            } else requireServerProof = true
        }
        var offline = cached && !retry
        var denied = false
        val verified = if (offline) null else try {
            readMarker()
        } catch (error: FirebaseFirestoreException) {
            when (error.code) {
                Code.UNAVAILABLE, Code.DEADLINE_EXCEEDED -> offline = true
                Code.PERMISSION_DENIED, Code.UNAUTHENTICATED, Code.NOT_FOUND -> denied = true
                else -> throw error
            }
            null
        }
        if (!active()) return null
        // A later disconnect cannot undo a negative server response for this grant.
        if (!offline) requireServerProof = verified == null
        val previousIdentity = durable?.identity() ?: readyIdentity
        if (verified != null && previousIdentity != null && verified != previousIdentity) identityChanged = true
        val wrongCachedGrant = strict && offline && durable != null && !durable.matches(member)
        if (identityChanged || (!offline && verified == null) || wrongCachedGrant) {
            requireServerProof = true
            onProofInvalidated()
            if (strict) shop.invalidateWorkspaceAccessProof(identityChanged = identityChanged, current = active)
        }
        val proof = offline && !requireServerProof && !identityChanged &&
            (mayKeepReady(local) || (!strict && shop.wasPreviouslySetUp()))
        if (!active()) return null
        var setup = if (identityChanged) PhoneSetup.BlockedDifferentDataset else classify(local, unset, proof, verified)
        if (setup == PhoneSetup.Ready && verified != null) {
            if (strict && !shop.recordWorkspaceAccessProof(member, verified, active)) {
                identityChanged = true
                requireServerProof = true
                onProofInvalidated()
                setup = PhoneSetup.BlockedDifferentDataset
            } else readyIdentity = verified
        }
        if (!active()) return null
        val failure = when {
            identityChanged -> SetupFailure.SessionChanged
            setup != PhoneSetup.NeedsSetup || verified != null -> null
            denied -> SetupFailure.NoShopAccess
            offline -> SetupFailure.Offline
            else -> SetupFailure.NotReady
        }
        val step = "step=access"
        when {
            setup == PhoneSetup.BlockedDifferentDataset -> Timber.w("$step outcome=blocked reason=${if (identityChanged) "identity_changed" else "dataset_mismatch"}")
            denied -> Timber.w("$step outcome=blocked reason=denied")
            offline && setup == PhoneSetup.Ready -> Timber.d("$step outcome=ready reason=offline")
            offline -> Timber.d("$step outcome=blocked reason=offline")
            verified == null -> Timber.w("$step outcome=blocked reason=unverified")
            else -> Timber.d("$step outcome=verified")
        }
        return PhoneSetupCheck(setup, verified, failure)
    }

    fun classify(local: String?, unset: Boolean, previouslySetUp: Boolean, verified: VerifiedShop?): PhoneSetup {
        if (verified == null && mismatch) return PhoneSetup.BlockedDifferentDataset
        val result = classifyPhoneSetup(local, !unset, previouslySetUp, verified)
        mismatch = result == PhoneSetup.BlockedDifferentDataset
        return result
    }

    /** Called on Main. Claim before suspension, and keep failures latched until explicit retry. */
    suspend fun start(
        setup: PhoneSetup,
        verified: VerifiedShop?,
        retry: Boolean,
        download: suspend () -> Unit,
    ): Boolean {
        if (running || setup != PhoneSetup.NeedsSetup || verified == null || (attempted && !retry)) return false
        attempted = true
        running = true
        try {
            Timber.d("step=download outcome=${if (retry) "retry" else "started"}")
            download()
        } finally {
            running = false
        }
        return true
    }
}

internal data class PhoneSetupCheck(
    val setup: PhoneSetup,
    val verified: VerifiedShop?,
    val failure: SetupFailure?,
)
