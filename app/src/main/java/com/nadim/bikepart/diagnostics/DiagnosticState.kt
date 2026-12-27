package com.nadim.bikepart.diagnostics

import com.nadim.bikepart.sync.ShopRole
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Only these fixed events can enter the in-memory diagnostic buffer. No string log input. */
@Serializable
internal enum class DiagnosticEvent {
    ACCESS_CHECKING, ACCESS_VERIFIED, ACCESS_OFFLINE, ACCESS_MISSING, ACCESS_FAILED,
    CAMERA_LAUNCHED, CAMERA_RECEIVED, CAMERA_CANCELLED, CAMERA_EMPTY_RESULT, CAMERA_LAUNCH_FAILED,
    CAMERA_PERMISSION_DENIED, LIVE_SYNC_ACTIVE, LIVE_SYNC_INACTIVE, LIVE_SYNC_REJECTED, STOCK_SYNC_REJECTED,
}

internal class DiagnosticEventBuffer(private val capacity: Int = 64) {
    init { require(capacity in 1..64) }
    private val events = ArrayDeque<DiagnosticEvent>()
    @Synchronized fun record(event: DiagnosticEvent) {
        if (events.size == capacity) events.removeFirst()
        events.addLast(event)
    }
    @Synchronized fun snapshot(): List<DiagnosticEvent> = events.toList()
    @Synchronized fun clear() = events.clear()
}

internal val diagnosticEvents = DiagnosticEventBuffer()

internal fun diagnosticAllowed(role: ShopRole?, buildType: String, unlocked: Boolean): Boolean =
    role == ShopRole.Admin && when (buildType) {
        "debug", "staging" -> true
        "release" -> unlocked
        else -> false
    }

internal fun diagnosticTestToolsAllowed(role: ShopRole?, buildType: String, connectedStaging: Boolean): Boolean =
    role == ShopRole.Admin && (buildType == "debug" || buildType == "staging" && !connectedStaging)

internal class DiagnosticUnlock {
    private var taps = 0
    val unlocked get() = taps >= 7
    fun tap(): Boolean {
        if (!unlocked) taps++
        return unlocked
    }
}

/** Never copy an arbitrary conflict code into an export; unknowns use one generic label. */
internal fun diagnosticConflictCounts(codes: List<String?>): Map<String, Int> = codes
    .map { code -> when (code) {
        "stock-count-changed", "stock-changed", "insufficient-stock", "stock-below-offline-allocation",
        "missing-stock-head", "different-dataset", "invalid-stock-head", "operation-id-reused",
        "quantity-overflow", "denied", "unsupported-normalization-runtime" -> code
        else -> "other"
    } }.groupingBy { it }.eachCount()

@Serializable
internal data class DiagnosticState(
    val versionName: String,
    val versionCode: Int,
    val buildType: String,
    val roomVersion: Int,
    val connectedStaging: Boolean,
    val screen: String,
    val accessStatus: String,
    val photoSyncStatus: String,
    val liveSyncActive: Boolean,
    val liveSyncEnrolled: Boolean,
    val stockPending: Int,
    val offlineSalesPending: Int,
    val stockRejected: Int,
    val liveHeld: Int,
    val liveQueued: Int,
    val liveAwaitingResult: Int,
    val liveRejected: Int,
    val unsupportedNormalizationRuntime: Boolean,
    val stockConflictReasons: Map<String, Int>,
    val memory: DiagnosticMemory?,
    val lastExit: DiagnosticExit?,
    val recentEvents: List<DiagnosticEvent>,
) {
    fun encode(): String = DiagnosticJson.encodeToString(this)
}
private val DiagnosticJson = Json { prettyPrint = true }

@Serializable
internal data class DiagnosticMemory(val availableMb: Long, val totalMb: Long, val lowMemory: Boolean)
@Serializable
internal data class DiagnosticExit(val reason: String, val timestampMillis: Long)
