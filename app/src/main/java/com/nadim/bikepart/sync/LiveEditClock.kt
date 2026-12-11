package com.nadim.bikepart.sync

internal data class LiveClockState(
    val lastIssuedMillis: Long = 0,
    val counter: Long = 0,
    val serverTimeOffsetMillis: Long? = null,
)

/** The caller persists the returned clock and intent in the same Room transaction. */
internal fun issueLiveEditStamp(
    state: LiveClockState,
    wallTimeMillis: Long,
    actorId: String,
    operationId: String,
): Pair<LiveEditStamp, LiveClockState> {
    require(state.lastIssuedMillis >= 0 && state.counter >= 0 && wallTimeMillis >= 0)
    val adjusted = Math.addExact(wallTimeMillis, state.serverTimeOffsetMillis ?: 0)
    require(adjusted >= 0)
    val time = maxOf(adjusted, state.lastIssuedMillis)
    val counter = if (adjusted > state.lastIssuedMillis) 0 else Math.addExact(state.counter, 1)
    val stamp = LiveEditStamp(time, counter, actorId, operationId)
    return stamp to state.copy(lastIssuedMillis = stamp.editedAtMillis, counter = stamp.counter)
}
