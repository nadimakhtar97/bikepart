package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.canonicalLiveJson
import org.json.JSONObject

/** A staging database belongs to one exact account grant and catalog snapshot,
 * not merely to a dataset. Confirmed stock sequence can grow on the same grant. */
internal data class PrimarySetupStageIdentity(
    val scope: PrimaryCheckoutScope,
    val state: String,
    val authorityEpoch: Long?,
    val installationId: String?,
    val audience: String,
    val publicRevision: Long,
    val privateRevision: Long,
) {
    init {
        scope.validate()
        require(state in setOf("unconfigured", "preparing", "active") && publicRevision >= 0 && privateRevision >= 0)
        require(audience.matches(Regex("[a-f0-9]{64}")))
        require(if (state == "unconfigured") authorityEpoch == null && installationId == null
            else authorityEpoch != null && authorityEpoch > 0 && installationId?.matches(Regex("[a-f0-9]{64}")) == true)
    }
    fun matches(currentScope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus, currentAudience: String): Boolean =
        scope == currentScope && audience == currentAudience && state == status.state &&
            authorityEpoch == status.authorityEpoch && installationId == status.primaryInstallationId

    fun name(): String = "primary-setup-stage-" + LocalBackup.hash(canonicalLiveJson(JSONObject()
        .put("scope", scope.json()).put("state", state)
        .put("authorityEpoch", authorityEpoch ?: JSONObject.NULL)
        .put("installationId", installationId ?: JSONObject.NULL).put("audience", audience)
        .put("publicRevision", publicRevision).put("privateRevision", privateRevision)).encodeToByteArray()) + ".db"

    companion object {
        val ownedName = Regex("primary-setup-stage-[a-f0-9]{64}\\.db")
    }
}
