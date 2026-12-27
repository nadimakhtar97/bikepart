package com.nadim.bikepart

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Permanent guard for the legacy sync removal (ADR 0010): the v1 catalog,
 * selling-price and cutover protocol must never come back.
 *
 * Source-level checks, deliberately independent of the compiled module: they fail on a
 * reintroduced symbol, table, rule path or tool, not only when old code is reachable from UI.
 */
class LegacySurfaceAllowlistTest {
    private val repoRoot: File = findRepoRoot()

    private val FORBIDDEN_SYMBOLS = listOf(
        "RoomCatalogSync", "RoomCatalogWire", "CatalogMutation", "CatalogSyncOutbox",
        "SellingPriceSync", "ConfirmedCatalog", "CatalogCutover", "ApplyCatalogRecords",
        "catalogRecordEdits", "SharedProduct", "publishInitialCatalog",
    )
    private val FORBIDDEN_TABLES = listOf(
        "catalog_sync_outbox", "catalog_confirmed_prices",
        "catalog_confirmed_aliases", "catalog_mutations",
        "catalog_receive_checkpoint", "catalog_stock_confirmations",
    )

    @Test fun noLegacySymbolsInMainSources() {
        val hits = File(repoRoot, "app/src/main/java").walk()
            .filter { it.isFile && it.extension == "kt" }
            .filter { f -> FORBIDDEN_SYMBOLS.any { f.readText().contains(it) } }
            .toList()
        assertEquals(emptyList<File>(), hits)
    }

    @Test fun noLegacyTablesInDatabase() {
        val source = File(repoRoot,
            "app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt").readText()
        FORBIDDEN_TABLES.forEach { assertFalse("$it still declared", source.contains(it)) }
    }

    @Test fun noLegacyRulePaths() {
        val rules = File(repoRoot, "firestore.rules").readText()
        listOf(
            "match /catalog/{productId}",
            "match /priceEdits/{operationId}",
            "match /imports/initialCatalog",
            "match /sync/sellingPrices",
            "match /roomCatalogEdits/{generation} {",
            "match /roomCatalogEdits/{generation}/records/{key}",
            "match /roomCatalog/cutover",
            "match /roomCatalog/active",
            "match /roomCatalogGenerations/{generation}/pages/{page}",
        ).forEach { assertFalse("$it still matched", rules.contains(it)) }
        assertTrue(rules.contains("match /photoSync/{datasetId}"))
        assertTrue(rules.contains("match /sync/live"))
    }

    @Test fun noLegacyTooling() {
        assertFalse(File(repoRoot, "tools/firestore/catalog-cutover.mjs").exists())
        val migrate = File(repoRoot, "tools/firestore/live-sync-migrate.mjs").readText()
        assertFalse(migrate.contains("--legacy-intents"))
        assertFalse(migrate.contains("legacyQueues"))
        assertFalse(migrate.contains("legacyWriters"))
        assertFalse(migrate.contains("legacyCollections"))
        assertFalse(migrate.contains("convertedDigest"))
    }

    @Test fun schemaIsFreshBaselineWithoutDowngradeFallback() {
        val directory = File(repoRoot, "app/schemas/com.nadim.bikepart.shop.ShopDatabase")
        assertEquals(listOf("1.json"), directory.listFiles()!!.map { it.name }.sorted())
        val database = File(repoRoot, "app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt").readText()
        assertTrue(database.contains("SHOP_SCHEMA_VERSION = 1"))
        val shop = File(repoRoot, "app/src/main/java/com/nadim/bikepart/shop/Shop.kt").readText()
        assertFalse(shop.contains(".addMigrations("))
        assertFalse(shop.contains(".fallbackToDestructiveMigration"))
    }

    @Test fun oldPortableFormatCannotBeMistakenForResetSchemaOne() {
        val backup = File(repoRoot, "app/src/main/java/com/nadim/bikepart/shop/LocalBackup.kt").readText()
        assertTrue(backup.contains("FORMAT_VERSION = 2"))
    }

    @Test fun saleDraftWriterUsesDailyNumbersInEveryBuildType() {
        val shop = File(repoRoot, "app/src/main/java/com/nadim/bikepart/shop/Shop.kt").readText()
        assertTrue(Regex("""createSaleDraft\(\): String =\s*createDailyDraft\(\)""").containsMatchIn(shop))
    }

    private val STALE_DOC_TERMS = listOf(
        "catalog-cutover.mjs", "--legacy-intents",
        "roomCatalogEdits/{generation}", "roomCatalog/active",
        "roomCatalogGenerations", "catalog_receive_checkpoint",
        "catalog_stock_confirmations", "catalog_sync_outbox",
        "catalog_mutations", "legacyWriters", "legacyCollections",
    )

    @Test fun noLegacyProcedureDocs() {
        val offenders = File(repoRoot, "docs").walk()
            .filter { it.isFile && it.extension == "md" }
            .filter { f ->
                val rel = f.relativeTo(repoRoot).path.replace('\\', '/')
                !rel.startsWith("docs/adr/") && !rel.startsWith("docs/superpowers/") &&
                    rel != "docs/sync/deployment-record-2026-12-10.md" &&
                    rel != "docs/sync/deployment-record-2026-12-11.md" &&
                    rel != "docs/sync/legacy-removal-gate.md"
            }
            .filter { f -> STALE_DOC_TERMS.any { f.readText().contains(it) } }
            .toList()
        assertEquals("docs still describe deleted tooling: $offenders", emptyList<File>(), offenders)
    }

    private fun findRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return requireNotNull(dir) { "repo root not found" }
    }
}
