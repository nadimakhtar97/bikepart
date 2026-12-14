package com.nadim.bikepart.sync

import com.nadim.bikepart.BuildConfig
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
        readMarker: suspend () -> VerifiedShop?,
    ): PhoneSetupCheck? {
        val member = account.membership ?: return null
        if (member.uid != account.uid || !active()) return null
        val cached = account.status == ShopAccess.Status.Offline
        if (!cached && account.status != ShopAccess.Status.Verified) return null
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
        val local = shop.datasetId()
        val unset = shop.isUnsetLocalSeed()
        val proof = offline && !requireServerProof && shop.wasPreviouslySetUp()
        if (!active()) return null
        val setup = classify(local, unset, proof, verified)
        val failure = when {
            setup != PhoneSetup.NeedsSetup || verified != null -> null
            denied -> SetupFailure.NoShopAccess
            offline -> SetupFailure.Offline
            else -> SetupFailure.NotReady
        }
        if (BuildConfig.BUILD_TYPE == "debug") {
            val step = "at=PhoneSetupSession.checkPhoneSetup step=access"
            val tree = Timber.tag("BikePartSetup")
            when {
                setup == PhoneSetup.BlockedDifferentDataset -> tree.w("$step outcome=blocked reason=dataset_mismatch")
                denied -> tree.w("$step outcome=blocked reason=denied")
                offline && setup == PhoneSetup.Ready -> tree.d("$step outcome=ready reason=offline")
                offline -> tree.d("$step outcome=blocked reason=offline")
                verified == null -> tree.w("$step outcome=blocked reason=unverified")
                else -> tree.d("$step outcome=verified")
            }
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
            if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartSetup").d("at=PhoneSetupSession.start step=download outcome=${if (retry) "retry" else "started"}")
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
