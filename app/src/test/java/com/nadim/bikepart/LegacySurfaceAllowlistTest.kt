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
        "catalogRecordEdits",
    )
    private val FORBIDDEN_TABLES = listOf(
        "catalog_sync_outbox", "catalog_confirmed_prices",
        "catalog_confirmed_aliases", "catalog_mutations",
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
        // Client-facing legacy write collections must stay gone. The exact whole-collection
        // block is checked (not the bare path prefix) because L5 deliberately retained the
        // read-only records sub-collection as seed evidence for the stock-head initialiser.
        listOf(
            "match /catalog/{productId}",
            "match /priceEdits/{operationId}",
            "match /imports/initialCatalog",
            "match /sync/sellingPrices",
            "match /roomCatalogEdits/{generation} {",
        ).forEach { assertFalse("$it still matched", rules.contains(it)) }
        assertTrue(rules.contains("match /roomCatalog/active"))
        assertTrue(rules.contains("match /photoSync/{datasetId}"))
        // Read-only seed evidence that surviving production code still reads.
        assertTrue(rules.contains("match /roomCatalogEdits/{generation}/records/{key}"))
    }

    @Test fun retainedCatalogEditSeedEvidenceIsReadOnly() {
        val rules = File(repoRoot, "firestore.rules").readText()
        val marker = "match /roomCatalogEdits/{generation}/records/{key}"
        val start = rules.indexOf(marker)
        assertTrue("$marker missing", start >= 0)
        val open = rules.indexOf('{', start + marker.length)
        var depth = 0
        var end = -1
        for (i in open until rules.length) {
            when (rules[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        end = i
                        break
                    }
                }
            }
        }
        assertTrue("unbalanced $marker", end > open)
        val block = rules.substring(open + 1, end)
        assertFalse("catalog edit seed evidence must be read-only: $block", block.contains("allow write"))
        listOf("create", "update", "delete").forEach { verb ->
            assertFalse("catalog edit seed evidence must not allow $verb: $block", block.contains("allow $verb"))
        }
        assertTrue("catalog edit seed evidence must stay readable", block.contains("allow read"))
    }

    @Test fun noLegacyTooling() {
        assertFalse(File(repoRoot, "tools/firestore/catalog-cutover.mjs").exists())
        val migrate = File(repoRoot, "tools/firestore/live-sync-migrate.mjs").readText()
        assertFalse(migrate.contains("--legacy-intents"))
    }

    @Test fun schemaIs24() {
        assertTrue(File(repoRoot,
            "app/schemas/com.nadim.bikepart.shop.ShopDatabase/24.json").exists())
        val database = File(repoRoot,
            "app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt").readText()
        assertTrue(database.contains("SHOP_SCHEMA_VERSION = 24"))
    }

    private val STALE_DOC_TERMS = listOf(
        "catalog-cutover.mjs", "--legacy-intents", "roomCatalogEdits/{generation}",
        "live-sync-migrate.mjs --legacy-intents",
    )

    @Test fun noLegacyProcedureDocs() {
        val offenders = File(repoRoot, "docs").walk()
            .filter { it.isFile && it.extension == "md" }
            .filter { f ->
                val rel = f.relativeTo(repoRoot).path.replace('\\', '/')
                !rel.startsWith("docs/adr/") && !rel.startsWith("docs/superpowers/")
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
