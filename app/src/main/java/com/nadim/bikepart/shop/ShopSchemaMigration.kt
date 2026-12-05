package com.nadim.bikepart.shop

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val SHOP_SCHEMA_18_TO_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS index_barcode_assignments_namespace_code_revision ON barcode_assignments (namespace, code, revision)")
    }
}

internal val SHOP_SCHEMA_19_TO_20 = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS online_checkout_receipts (
                saleId TEXT NOT NULL PRIMARY KEY,
                actorUid TEXT NOT NULL,
                FOREIGN KEY (saleId) REFERENCES sales (id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
    }
}

// The two-phone sync baseline renumbered the schema from 17 to 1.
// Version 18 keeps version 7's structure and resumes numbering above both histories.
internal val SHOP_SCHEMA_7_TO_18 = object : Migration(7, 18) {
    override fun migrate(db: SupportSQLiteDatabase) = Unit
}

internal val SHOP_SCHEMA_17_TO_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Bring the pre-baseline tables to schema 1 before applying the sync migrations.
        db.execSQL(
            """
            CREATE TABLE offline_allocations (
                productId TEXT NOT NULL PRIMARY KEY,
                designationId TEXT NOT NULL,
                remaining INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE offline_sale_queue (
                saleId TEXT NOT NULL PRIMARY KEY,
                designationId TEXT NOT NULL,
                actorUid TEXT NOT NULL,
                revision INTEGER NOT NULL
            )
            """.trimIndent()
        )
        CATALOG_SYNC_MIGRATION.migrate(db)
        SELLING_PRICE_SYNC_MIGRATION.migrate(db)
        CATALOG_RECEIVE_MIGRATION.migrate(db)
        CATALOG_MUTATION_MIGRATION.migrate(db)
        PRODUCT_PHOTO_SYNC_MIGRATION.migrate(db)
        STOCK_SYNC_MIGRATION.migrate(db)
    }
}
