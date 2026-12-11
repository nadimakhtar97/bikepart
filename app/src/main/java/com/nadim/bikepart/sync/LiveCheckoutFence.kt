package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.Source

/** Epoch-scoped checkout barrier; not a stock balance or business edit timestamp. */
internal data class LiveCheckoutFence(val epoch: String, val revision: Long) {
    fun matches(attempt: Map<String, Any>?): Boolean = attempt?.get("lifecycleEpoch") == epoch &&
        attempt["lifecycleFence"] == revision
}

/** Shared read-only decision for the active v2 generation. */
internal data class LiveMarker(
    val epoch: String,
    val checkoutRevision: Long,
    val legacyWritersBlocked: Boolean,
)

internal class LiveMarkerReader(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
) {
    suspend fun read(datasetId: String): LiveMarker? {
        if (auth.currentUser == null) return null
        val marker = remoteShop.collection("sync").document("live").get(Source.SERVER).awaitResult()
        if (!marker.liveServerConfirmed()) return null
        return runCatching { readLiveMarker(marker.data, datasetId) }.getOrNull()
    }
}

internal fun readLiveMarker(marker: Map<String, Any>?, datasetId: String): LiveMarker? {
    val fence = readLiveCheckoutFence(marker, datasetId) ?: return null
    return LiveMarker(fence.epoch, fence.revision, legacyWritersBlocked = true)
}

internal fun readLiveCheckoutFence(marker: Map<String, Any>?, datasetId: String): LiveCheckoutFence? {
    if (marker == null || marker["state"] != "active" || marker["datasetId"] != datasetId) return null
    require(marker["schemaVersion"] == 2L && marker["minimumClientProtocol"] == 2L) { "unsupported-live-checkout-protocol" }
    val required = setOf("schemaVersion", "minimumClientProtocol", "datasetId", "epoch", "state")
    val activation = setOf(
        "activationId", "seedDigest", "convertedDigest", "parityDigest",
        "legacyWriters", "legacyCollections", "counts",
    )
    require(marker.keys.containsAll(required) && (marker.keys - required - activation - "checkoutFence").isEmpty()) {
        "invalid-live-checkout-marker"
    }
    marker["activationId"]?.let { activationId ->
        require(activationId is String && activationId.isNotBlank()) { "invalid-live-activation-id" }
    }
    for (key in listOf("seedDigest", "convertedDigest", "parityDigest")) {
        marker[key]?.let { digest ->
            require(digest is String && digest.matches(Regex("[0-9a-f]{64}"))) { "invalid-live-digest" }
        }
    }
    marker["legacyWriters"]?.let { require(it == "blocked") { "unsupported-live-legacy-writers" } }
    marker["legacyCollections"]?.let { require(it == "read-only") { "unsupported-live-legacy-collections" } }
    marker["counts"]?.let { counts ->
        require(counts is Map<*, *> && counts.keys.all { it is String }) { "invalid-live-counts" }
        require(counts.values.all { value ->
            value is Number && value.toLong() >= 0 && value.toDouble() == value.toLong().toDouble()
        }) { "invalid-live-counts" }
    }
    val epoch = marker["epoch"] as? String ?: error("invalid-live-checkout-epoch")
    require(java.util.UUID.fromString(epoch).toString() == epoch) { "invalid-live-checkout-epoch" }
    val revision = if (marker.containsKey("checkoutFence")) marker["checkoutFence"] as? Long else 0L
    require(revision != null && revision in 0..9_007_199_254_740_991L) { "invalid-live-checkout-fence" }
    return LiveCheckoutFence(epoch, revision)
}
