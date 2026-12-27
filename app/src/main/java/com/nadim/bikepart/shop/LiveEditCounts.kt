package com.nadim.bikepart.shop

internal data class LiveEditCounts(
    val held: Int = 0,
    val queued: Int = 0,
    val awaitingResult: Int = 0,
    val rejected: Int = 0,
    val unsupportedRuntime: Boolean = false,
)

/** Only count this member's edits. Acknowledgement removes rows, so absence proves no outcome. */
internal fun liveEditCounts(rows: List<LiveSyncOutboxRow>, datasetId: String, actorUid: String, epoch: String?): LiveEditCounts {
    val own = rows.filter { it.datasetId == datasetId && it.actorUid == actorUid }
    val bound = own.filter { it.epoch != null && it.epoch == epoch }
    val rejected = bound.filter { it.state == "rejected" || it.state == "rejected-awaiting-apply" }
    return LiveEditCounts(
        held = own.count { it.epoch == null && it.state == "awaiting-enrollment" },
        queued = bound.count { it.state == "pending" },
        awaitingResult = bound.count { it.state == "awaiting-result" },
        rejected = rejected.size,
        unsupportedRuntime = rejected.any { it.errorCode == "unsupported-normalization-runtime" },
    )
}
