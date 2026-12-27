package com.nadim.bikepart.shop

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val CATALOG_SYNC_MIGRATION = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE catalog_sync_outbox (
                operationId TEXT NOT NULL PRIMARY KEY,
                productId TEXT NOT NULL,
                revision INTEGER NOT NULL,
                beforeJson TEXT,
                afterJson TEXT NOT NULL
            )
        """.trimIndent())
    }
}

internal val SELLING_PRICE_SYNC_MIGRATION = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE catalog_sync_outbox ADD COLUMN priceActorUid TEXT")
        db.execSQL("ALTER TABLE catalog_sync_outbox ADD COLUMN priceBaseRupees INTEGER")
        db.execSQL("ALTER TABLE catalog_sync_outbox ADD COLUMN priceBaseOperationId TEXT")
        db.execSQL("ALTER TABLE catalog_sync_outbox ADD COLUMN priceSyncState TEXT")
        db.execSQL("""
            CREATE TABLE catalog_confirmed_prices (
                productId TEXT NOT NULL PRIMARY KEY,
                sku TEXT NOT NULL,
                priceRupees INTEGER NOT NULL,
                version INTEGER NOT NULL,
                operationId TEXT NOT NULL
            )
        """.trimIndent())
    }
}

internal val CATALOG_RECEIVE_MIGRATION = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE catalog_receive_checkpoint (id INTEGER NOT NULL PRIMARY KEY, sequence INTEGER NOT NULL)")
        db.execSQL("""
            CREATE TABLE catalog_confirmed_aliases (
                namespace TEXT NOT NULL, code TEXT NOT NULL, kind TEXT NOT NULL, targetId TEXT NOT NULL,
                PRIMARY KEY(namespace, code)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE catalog_stock_confirmations (
                productId TEXT NOT NULL, revision INTEGER NOT NULL, quantity INTEGER NOT NULL,
                PRIMARY KEY(productId, revision), FOREIGN KEY(productId) REFERENCES products(id)
            )
        """.trimIndent())
    }
}

internal val CATALOG_MUTATION_MIGRATION = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE catalog_receive_checkpoint ADD COLUMN liveRevision INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""
            CREATE TABLE catalog_mutations (
                operationId TEXT NOT NULL PRIMARY KEY,
                revision INTEGER NOT NULL,
                actorUid TEXT NOT NULL,
                changes TEXT NOT NULL,
                conflict TEXT
            )
        """.trimIndent())
    }
}

internal val SHOP_SCHEMA_23_24 = object : Migration(23, 24) {
    override fun migrate(db: SupportSQLiteDatabase) {
        listOf("catalog_sync_outbox", "catalog_confirmed_prices",
               "catalog_confirmed_aliases", "catalog_mutations")
            .forEach { db.execSQL("DROP TABLE IF EXISTS `$it`") }
    }
}

internal val SHOP_SCHEMA_24_25 = object : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS `catalog_receive_checkpoint`")
        db.execSQL("DROP TABLE IF EXISTS `catalog_stock_confirmations`")
    }
}

internal val SHOP_SCHEMA_25_26 = object : Migration(25, 26) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `member_profiles` (`uid` TEXT NOT NULL, `displayName` TEXT NOT NULL, `phone` TEXT NOT NULL, `email` TEXT NOT NULL, `role` TEXT NOT NULL, `active` INTEGER NOT NULL, `permissions` TEXT NOT NULL, `updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`uid`))")
    }
}

internal val SHOP_SCHEMA_26_27 = object : Migration(26, 27) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE carts ADD COLUMN customerPhone TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE sales ADD COLUMN customerPhone TEXT NOT NULL DEFAULT ''")
    }
}

internal val SHOP_SCHEMA_27_28 = object : Migration(27, 28) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE draft_numbers (cartId TEXT NOT NULL PRIMARY KEY, origin TEXT NOT NULL, day TEXT NOT NULL, ordinal INTEGER)")
        db.execSQL("CREATE UNIQUE INDEX index_draft_numbers_origin_day_ordinal ON draft_numbers(origin, day, ordinal)")
    }
}
