package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Inactive v2 durability foundation. No transport is enabled by these tables. */
@Entity(tableName = "live_sync_outbox")
internal data class LiveSyncOutboxRow(
    @PrimaryKey val operationId: String,
    val datasetId: String?,
    val epoch: String?,
    val actorUid: String?,
    val deviceId: String,
    val kind: String,
    val editedAtMillis: Long,
    val counter: Long,
    val payloadJson: String,
    val payloadDigest: String,
    val state: String = "pending",
    val errorCode: String? = null,
)

/** Installation-local approval. Never portable and never replaced to rebind an actor/dataset. */
@Entity(tableName = "live_sync_enrollments", primaryKeys = ["datasetId", "actorUid"])
internal data class LiveSyncEnrollmentRow(
    val datasetId: String,
    val actorUid: String,
    val shopPath: String,
    val epoch: String,
    val deviceId: String,
    val approvedAtMillis: Long,
)

/** Accepted business evidence is portable; it is not a new outgoing edit on restore. */
@Entity(tableName = "live_record_versions", primaryKeys = ["audience", "recordKey"])
internal data class LiveRecordVersionRow(
    val audience: String,
    val recordKey: String,
    val payloadJson: String,
    val groupStampsJson: String,
    val tombstone: Boolean,
    val acceptedRevision: Long,
)

@Entity(tableName = "live_sync_inbox", primaryKeys = ["epoch", "audience", "revision", "chunkId"])
internal data class LiveSyncInboxRow(
    val epoch: String,
    val audience: String,
    val revision: Long,
    val chunkId: String,
    val payloadJson: String,
    val manifestJson: String,
)

@Entity(tableName = "live_sync_checkpoints", primaryKeys = ["epoch", "audience"])
internal data class LiveSyncCheckpointRow(val epoch: String, val audience: String, val appliedRevision: Long)

@Entity(tableName = "live_sync_clock")
internal data class LiveSyncClockRow(
    @PrimaryKey val id: Int = 1,
    val deviceId: String,
    val lastIssuedMillis: Long = 0,
    val counter: Long = 0,
    val serverTimeOffsetMillis: Long? = null,
    val serverAnchorMillis: Long? = null,
)

@Entity(tableName = "live_sync_errors")
internal data class LiveSyncErrorRow(
    @PrimaryKey val id: String,
    val scope: String,
    val recordKey: String?,
    val operationId: String?,
    val messageCode: String,
    val retryState: String,
    val observedAtMillis: Long,
)
