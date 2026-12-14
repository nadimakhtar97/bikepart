package com.nadim.bikepart.sync

import android.util.Log
import com.nadim.bikepart.BuildConfig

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

    fun logFailure() {
        if (BuildConfig.BUILD_TYPE == "debug") {
            Log.w("BikePartSetup", code)
        }
    }
}
