package com.nadim.bikepart.shop

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val STOCK_SYNC_MIGRATION = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS stock_sync_outbox (
                operationId TEXT NOT NULL PRIMARY KEY,
                productId TEXT NOT NULL,
                actorUid TEXT NOT NULL,
                datasetId TEXT NOT NULL,
                kind TEXT NOT NULL,
                payload TEXT NOT NULL,
                revision INTEGER NOT NULL,
                conflict TEXT,
                remoteBalance INTEGER
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_stock_sync_outbox_productId_revision ON stock_sync_outbox (productId, revision)"
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS stock_sync_heads (
                productId TEXT NOT NULL PRIMARY KEY,
                datasetId TEXT NOT NULL,
                remoteRevision INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }
}
