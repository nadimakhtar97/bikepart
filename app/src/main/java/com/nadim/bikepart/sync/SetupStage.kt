package com.nadim.bikepart.sync

import timber.log.Timber
import com.nadim.bikepart.BuildConfig
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code

/** Closed vocabulary only. Neither remote values nor exception messages are diagnostic codes. */
internal enum class SetupReadReason(val code: String) {
    Denied("denied"),
    Transient("transient"),
    SessionChanged("session_changed"),
    InvalidKey("invalid_key"),
    InvalidWire("invalid_wire"),
    WrongAudience("wrong_audience"),
    Unverified("unverified"),
    Missing("missing"),
    Malformed("malformed"),
    Unknown("unknown"),
}

internal fun FirebaseFirestoreException.setupReadReason(): SetupReadReason = when (code) {
    Code.PERMISSION_DENIED, Code.UNAUTHENTICATED -> SetupReadReason.Denied
    Code.UNAVAILABLE, Code.DEADLINE_EXCEEDED, Code.ABORTED, Code.RESOURCE_EXHAUSTED -> SetupReadReason.Transient
    else -> SetupReadReason.Unknown
}

/** Only fixed stage codes may reach Logcat. Failure details can contain remote IDs or exception text. */
internal enum class SetupStage(private val code: String) {
    Unknown("unknown"),
    Verification("verification"),
    Baseline("baseline"),
    PrivateRevision("private_revision"),
    PublicHeads("public_heads"),
    PrivateHeads("private_heads"),
    PublicCommits("public_commits"),
    PrivateCommits("private_commits"),
    StockBalances("stock_balances"),
    Sales("sales"),
    Operations("operations"),
    Staging("staging"),
    PublicApply("public_apply"),
    PrivateApply("private_apply"),
    History("history"),
    Recheck("recheck"),
    StagedValidation("staged_validation"),
    Activation("activation"),
    Reopen("reopen");

    fun failureCode(reason: SetupReadReason): String = when (this) {
        PrivateRevision, PublicHeads, PrivateHeads -> "${code}_${reason.code}"
        else -> code
    }

    fun logFailure(reason: SetupReadReason) {
        if (BuildConfig.BUILD_TYPE == "debug") {
            val source = when (this) {
                PublicHeads, PrivateHeads -> "PhoneSetupDownloader.readHeads"
                PrivateRevision -> "PhoneSetupDownloader.readAudienceRevision"
                Unknown, StagedValidation, Activation, Reopen -> "ShopViewModel.runPhoneSetup"
                else -> "PhoneSetupDownloader.setup"
            }
            val cause = when (this) {
                PublicHeads, PrivateHeads, PrivateRevision -> "read_${reason.code}"
                else -> reason.code
            }
            Timber.tag("BikePartSetup").w("at=$source step=$code outcome=failed reason=$cause")
        }
    }
}
