package com.nadim.bikepart.sync

internal data class LiveEditStamp(
    val editedAtMillis: Long,
    val counter: Long,
    val actorId: String,
    val operationId: String,
) : Comparable<LiveEditStamp> {
    init {
        require(editedAtMillis >= 0 && counter >= 0)
        require(actorId.isNotBlank() && operationId.isNotBlank())
    }

    override fun compareTo(other: LiveEditStamp): Int =
        compareValuesBy(this, other,
            { it.editedAtMillis }, { it.counter }, { it.actorId }, { it.operationId })
}

internal data class LiveStampedValue<T>(val value: T, val stamp: LiveEditStamp)

internal fun <T> liveWinner(current: LiveStampedValue<T>?, incoming: LiveStampedValue<T>): LiveStampedValue<T> {
    if (current == null) return incoming
    val order = incoming.stamp.compareTo(current.stamp)
    require(order != 0 || incoming.value == current.value) { "Operation identity reused with different data" }
    return if (order > 0) incoming else current
}
