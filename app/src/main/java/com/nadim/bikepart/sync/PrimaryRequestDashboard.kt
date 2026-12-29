package com.nadim.bikepart.sync

/** Bounded UI projection. Never includes request payload, signature, cash,
 * contact details, buying price, or another actor's outgoing request. */
internal data class PrimaryRequestCount(val kind: String, val direction: String, val state: String, val count: Long)

internal data class PrimaryRequestDashboardItem(
    val requestId: String,
    val subjectId: String,
    val kind: String,
    val direction: String,
    val state: String,
    val rejectionReason: String?,
    val cartNumber: Long?,
    val productTitle: String?,
) {
    val canCancel: Boolean get() = direction == "outgoing" && state in setOf("unsent", "pending")
    val permission: ShopPermission get() = when (kind) {
        "checkout" -> ShopPermission.Checkout
        "arrival" -> ShopPermission.ReceiveStock
        "correction" -> ShopPermission.CorrectStock
        else -> error("Unknown request kind")
    }
}

internal enum class PrimaryRequestGroup { Waiting, Processing, Confirmed, Attention, Cancelled }

/** A server-confirmed checkout still needs its exact local receipt projection. */
internal fun primaryRequestGroup(kind: String, direction: String, state: String): PrimaryRequestGroup = when (state) {
    "unsent", "submit-pending", "pending" -> PrimaryRequestGroup.Waiting
    "claimed", "local-sale", "local-movement", "local-rejected" -> PrimaryRequestGroup.Processing
    "confirmed" -> if (kind == "checkout" && direction == "outgoing") PrimaryRequestGroup.Processing else PrimaryRequestGroup.Confirmed
    "applied" -> PrimaryRequestGroup.Confirmed
    "cancelled" -> PrimaryRequestGroup.Cancelled
    else -> PrimaryRequestGroup.Attention
}

internal data class PrimaryRequestDashboard(
    val member: ShopMembership,
    val datasetId: String,
    val primary: Boolean = false,
    val counts: List<PrimaryRequestCount> = emptyList(),
    val recent: List<PrimaryRequestDashboardItem> = emptyList(),
) {
    fun total(direction: String, group: PrimaryRequestGroup): Long = counts
        .filter { it.direction == direction && primaryRequestGroup(it.kind, it.direction, it.state) == group }
        .sumOf { it.count }
}
