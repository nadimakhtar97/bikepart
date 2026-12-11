package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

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

/** Retain category identities and every dependent row when a category is tombstoned. */
internal val LIVE_SYNC_MIGRATION_22_23 = object : Migration(22, 23) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE categories ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
    }
}

internal val LIVE_SYNC_MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS live_sync_enrollments (datasetId TEXT NOT NULL, actorUid TEXT NOT NULL, shopPath TEXT NOT NULL, epoch TEXT NOT NULL, deviceId TEXT NOT NULL, approvedAtMillis INTEGER NOT NULL, PRIMARY KEY(datasetId, actorUid))")
    }
}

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

internal val LIVE_SYNC_MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS live_sync_outbox (operationId TEXT NOT NULL PRIMARY KEY, datasetId TEXT, epoch TEXT, actorUid TEXT, deviceId TEXT NOT NULL, kind TEXT NOT NULL, editedAtMillis INTEGER NOT NULL, counter INTEGER NOT NULL, payloadJson TEXT NOT NULL, payloadDigest TEXT NOT NULL, state TEXT NOT NULL, errorCode TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS live_record_versions (audience TEXT NOT NULL, recordKey TEXT NOT NULL, payloadJson TEXT NOT NULL, groupStampsJson TEXT NOT NULL, tombstone INTEGER NOT NULL, acceptedRevision INTEGER NOT NULL, PRIMARY KEY(audience, recordKey))")
        db.execSQL("CREATE TABLE IF NOT EXISTS live_sync_inbox (epoch TEXT NOT NULL, audience TEXT NOT NULL, revision INTEGER NOT NULL, chunkId TEXT NOT NULL, payloadJson TEXT NOT NULL, manifestJson TEXT NOT NULL, PRIMARY KEY(epoch, audience, revision, chunkId))")
        db.execSQL("CREATE TABLE IF NOT EXISTS live_sync_checkpoints (epoch TEXT NOT NULL, audience TEXT NOT NULL, appliedRevision INTEGER NOT NULL, PRIMARY KEY(epoch, audience))")
        db.execSQL("CREATE TABLE IF NOT EXISTS live_sync_clock (id INTEGER NOT NULL PRIMARY KEY, deviceId TEXT NOT NULL, lastIssuedMillis INTEGER NOT NULL, counter INTEGER NOT NULL, serverTimeOffsetMillis INTEGER, serverAnchorMillis INTEGER)")
        db.execSQL("CREATE TABLE IF NOT EXISTS live_sync_errors (id TEXT NOT NULL PRIMARY KEY, scope TEXT NOT NULL, recordKey TEXT, operationId TEXT, messageCode TEXT NOT NULL, retryState TEXT NOT NULL, observedAtMillis INTEGER NOT NULL)")
        // Generate once inside the migration transaction, not from datasetId or an unknown shared label.
        val origin = UUID.randomUUID().toString()
        db.execSQL("INSERT INTO live_sync_clock(id,deviceId,lastIssuedMillis,counter) VALUES(1,?,0,0)", arrayOf(origin))
        db.execSQL("ALTER TABLE products ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
        for (table in listOf("carts", "sales")) {
            db.execSQL("ALTER TABLE $table ADD COLUMN originDeviceId TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE $table ADD COLUMN originLabel TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE $table SET originDeviceId = ?, originLabel = 'This phone'", arrayOf(origin))
        }
        db.execSQL("DROP INDEX index_carts_number")
        db.execSQL("CREATE UNIQUE INDEX index_carts_originDeviceId_number ON carts(originDeviceId,number)")
    }
}
