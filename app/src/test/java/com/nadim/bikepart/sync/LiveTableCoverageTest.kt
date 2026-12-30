package com.nadim.bikepart.sync

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Coverage gate for the v2 live-sync table matrix.
 *
 * Buckets: v2-replicated families must name record types accepted by the real wire
 * vocabulary and real apply/publish adapters; local-only tables never cross the wire;
 * legacy-immutable tables are replicated only by the immutable legacy stock/receipt path.
 * This attests classification and adapter presence, not per-family behaviour.
 */
private data class AdapterRef(val className: String, val methodName: String)

private data class TableCoverage(
    val bucket: String,
    val recordTypes: List<String> = emptyList(),
    val audience: String = "—",
    val applyAdapters: List<AdapterRef> = emptyList(),
    val publishAdapters: List<AdapterRef> = emptyList(),
)

private data class DocRow(
    val bucket: String,
    val recordTypes: Set<String>,
    val audience: String,
    val applyAdapters: Set<String>,
    val publishAdapters: Set<String>,
)

private val APPLY_CATALOG = AdapterRef("com.nadim.bikepart.shop.ApplyLiveRecordsKt", "projectLiveRecords")
private val APPLY_CART = AdapterRef("com.nadim.bikepart.shop.ApplyLiveRecordsKt", "applyLiveCartRecords")
private val APPLY_COST = AdapterRef("com.nadim.bikepart.shop.ApplyLiveRecordsKt", "applyLivePrivateCost")
private val APPLY_OPENING_COST = AdapterRef("com.nadim.bikepart.shop.ApplyLiveRecordsKt", "applyLiveOpeningCost")
private val APPLY_PHOTOS = AdapterRef("com.nadim.bikepart.shop.ApplyLiveRecordsKt", "applyLivePrivatePhotos")
private val PUB_CATALOG = AdapterRef("com.nadim.bikepart.shop.LiveSyncWritesKt", "queueLiveProductEdit")
private val PUB_CART = AdapterRef("com.nadim.bikepart.shop.LiveSyncWritesKt", "queueLiveCartEdit")
private val PUB_PHOTOS = AdapterRef("com.nadim.bikepart.shop.Shop", "publishProductPhotosHead")

private const val STABLE_ID = "00000000-0000-4000-8000-000000000000"
private const val CONTACT = "contact-replicated"
private const val V2 = "v2-replicated"
private const val LOCAL = "local-only"
private const val LEGACY = "legacy-immutable"

private val coverageMatrix: Map<String, TableCoverage> = linkedMapOf(
    "customer_contacts" to TableCoverage(CONTACT, listOf("customerContacts-*"), "checkout-private", listOf(AdapterRef("com.nadim.bikepart.shop.Shop", "applyCustomerContacts")), listOf(AdapterRef("com.nadim.bikepart.sync.CustomerContactSync", "drain"))),
    "customer_contact_outbox" to TableCoverage(LOCAL),
    "attribute_options" to TableCoverage(V2, listOf("options-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "attribute_values" to TableCoverage(V2, listOf("products-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "balances" to TableCoverage(LEGACY),
    "barcode_aliases" to TableCoverage(V2, listOf("aliases-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "barcode_assignments" to TableCoverage(LOCAL),
    "cart_lines" to TableCoverage(V2, listOf("carts-*"), "cart", listOf(APPLY_CART), listOf(PUB_CART)),
    "cart_sequence" to TableCoverage(LOCAL),
    "carts" to TableCoverage(V2, listOf("carts-*"), "cart", listOf(APPLY_CART), listOf(PUB_CART)),
    "draft_numbers" to TableCoverage(LEGACY),
    "categories" to TableCoverage(V2, listOf("categories-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "category_attributes" to TableCoverage(V2, listOf("attributes-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "live_record_versions" to TableCoverage(LOCAL),
    "live_sync_checkpoints" to TableCoverage(LOCAL),
    "live_sync_clock" to TableCoverage(LOCAL),
    "live_sync_enrollments" to TableCoverage(LOCAL),
    "live_sync_errors" to TableCoverage(LOCAL),
    "live_sync_inbox" to TableCoverage(LOCAL),
    "live_sync_outbox" to TableCoverage(LOCAL),
    "member_profiles" to TableCoverage(LOCAL),
    "motorcycle_makes" to TableCoverage(V2, listOf("makes-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "motorcycle_models" to TableCoverage(V2, listOf("models-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "primary_activation_pending" to TableCoverage(LOCAL),
    "primary_local_authority" to TableCoverage(LOCAL),
    "primary_stock_ledger" to TableCoverage(LOCAL),
    "secondary_checkout_requests" to TableCoverage(LOCAL),
    "secondary_stock_requests" to TableCoverage(LOCAL),
    "primary_stock_projection" to TableCoverage(LOCAL),
    "primary_stock_projection_cursor" to TableCoverage(LOCAL),
    "primary_stock_snapshot_progress" to TableCoverage(LOCAL),
    "primary_history_cursor" to TableCoverage(LOCAL),
    "workspace_access_proof" to TableCoverage(LOCAL),
    "offline_allocations" to TableCoverage(LOCAL),
    "offline_sale_queue" to TableCoverage(LOCAL),
    "online_checkout_receipts" to TableCoverage(LOCAL),
    "opening_stock" to TableCoverage(V2, listOf("openingCosts-*"), "private", listOf(APPLY_OPENING_COST), listOf(PUB_CATALOG)),
    "product_fitments" to TableCoverage(V2, listOf("products-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "product_locations" to TableCoverage(V2, listOf("products-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "product_photo_sync" to TableCoverage(LOCAL),
    "managed_photo_state" to TableCoverage(LOCAL),
    "managed_photo_pending" to TableCoverage(LOCAL),
    "managed_photo_accepted" to TableCoverage(LOCAL),
    "product_photos" to TableCoverage(V2, listOf("productPhotos-*"), "private", listOf(APPLY_PHOTOS), listOf(PUB_PHOTOS)),
    "product_templates" to TableCoverage(V2, listOf("templates-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
    "products" to TableCoverage(V2, listOf("products-*", "productCosts-*"), "public + private",
        listOf(APPLY_CATALOG, APPLY_COST), listOf(PUB_CATALOG)),
    "sale_lines" to TableCoverage(LEGACY),
    "sales" to TableCoverage(LEGACY),
    "shop_state" to TableCoverage(LOCAL),
    "stock_arrivals" to TableCoverage(LEGACY),
    "stock_corrections" to TableCoverage(LEGACY),
    "stock_sync_heads" to TableCoverage(LOCAL),
    "stock_sync_outbox" to TableCoverage(LOCAL),
    "storage_locations" to TableCoverage(V2, listOf("locations-*"), "public", listOf(APPLY_CATALOG), listOf(PUB_CATALOG)),
)

class LiveTableCoverageTest {
    private val repoRoot: File = findRepoRoot()

    @Test
    fun everySchemaTableIsClassified() {
        val database = readRequired("app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt")
        val current = requireNotNull(Regex("""SHOP_SCHEMA_VERSION\s*=\s*(\d+)""").find(database)).groupValues[1].toInt()
        val schemaText = readRequired("app/schemas/com.nadim.bikepart.shop.ShopDatabase/$current.json")
        val version = Regex("\"version\"\\s*:\\s*(\\d+)").find(schemaText)?.groupValues?.get(1)?.toIntOrNull()
        assertTrue("schema version must be $current but was $version", version == current)
        val schemaTables = Regex("\"tableName\"\\s*:\\s*\"([^\"]+)\"").findAll(schemaText)
            .map { it.groupValues[1] }.toSet()
        assertEquals("schema table count", 54, schemaTables.size)
        val unclassified = (schemaTables - coverageMatrix.keys).sorted()
        val stale = (coverageMatrix.keys - schemaTables).sorted()
        assertTrue("unclassified=$unclassified stale=$stale", unclassified.isEmpty() && stale.isEmpty())
    }

    @Test
    fun everyV2FamilyHasVerifiedApplyAndPublishAdapters() {
        val v2Tables = coverageMatrix.filterValues { it.bucket == V2 }
        assertEquals("v2-replicated table count", 16, v2Tables.size)
        val loader = requireNotNull(LiveTableCoverageTest::class.java.classLoader)
        for ((table, coverage) in v2Tables) {
            assertTrue("$table must claim at least one v2 record type", coverage.recordTypes.isNotEmpty())
            assertTrue("$table must claim an apply adapter", coverage.applyAdapters.isNotEmpty())
            assertTrue("$table must claim a publish adapter", coverage.publishAdapters.isNotEmpty())
            for (recordType in coverage.recordTypes) {
                assertTrue("$table record type must use the prefix form: $recordType",
                    recordType.endsWith("-*") && recordType.length > 2)
                val prefix = recordType.removeSuffix("-*")
                try {
                    requireLiveRecordKey("$prefix-$STABLE_ID")
                } catch (e: IllegalArgumentException) {
                    fail("$table record type $recordType is not in the v2 wire vocabulary: ${e.message}")
                }
            }
            assertUnknownPrefixRejected()
            for (adapter in coverage.applyAdapters + coverage.publishAdapters) {
                assertTrue("$table adapter ${adapter.className}#${adapter.methodName} was not found",
                    adapterResolves(adapter, loader))
            }
        }
    }

    @Test
    fun contactStreamHasRealAdapters() {
        val loader = requireNotNull(javaClass.classLoader)
        val coverage = coverageMatrix.getValue("customer_contacts")
        for (adapter in coverage.applyAdapters + coverage.publishAdapters) assertTrue(adapterResolves(adapter, loader))
    }

    @Test
    fun documentationMatrixMatchesCodeMatrix() {
        val docText = readRequired("docs/sync/table-coverage.md")
        val doc = parseDocMatrix(docText)
        val docTables = doc.keys
        assertEquals("documentation table set: missing=${coverageMatrix.keys - docTables} stale=${docTables - coverageMatrix.keys}",
            coverageMatrix.keys, docTables)
        for ((table, expected) in coverageMatrix) {
            val actual = requireNotNull(doc[table]) { "documentation row missing for $table" }
            assertEquals("$table bucket", expected.bucket, actual.bucket)
            assertEquals("$table audience", expected.audience, actual.audience)
            assertEquals("$table record types", expected.recordTypes.toSet(), actual.recordTypes)
            assertEquals("$table apply adapters", expected.applyAdapters.map { it.methodName }.toSet(), actual.applyAdapters)
            assertEquals("$table publish adapters", expected.publishAdapters.map { it.methodName }.toSet(), actual.publishAdapters)
        }
        val codeCounts = coverageMatrix.values.groupingBy { it.bucket }.eachCount()
        assertEquals("code v2-replicated count", 16, codeCounts[V2] ?: -1)
        assertEquals("code legacy-immutable count", 6, codeCounts[LEGACY] ?: -1)
        assertEquals("code local-only count", 31, codeCounts[LOCAL] ?: -1)
        assertEquals("code contact count", 1, codeCounts[CONTACT])
        val docCounts = parseDocCounts(docText)
        assertEquals("documented contact count", 1, docCounts[CONTACT])
        assertEquals("documented v2-replicated count", 16, docCounts[V2] ?: -1)
        assertEquals("documented legacy-immutable count", 6, docCounts[LEGACY] ?: -1)
        assertEquals("documented local-only count", 31, docCounts[LOCAL] ?: -1)
        assertEquals("documented total count", 54, docCounts["Total"] ?: -1)
    }

    @Test
    fun v2ClaimsStayInsideTheLiveWireVocabulary() {
        val usedPrefixes = coverageMatrix.values
            .filter { it.bucket == V2 }
            .flatMap { it.recordTypes }
            .map { it.removeSuffix("-*") }
            .toSet()
        val knownPrefixes = setOf("products", "categories", "attributes", "options", "makes",
            "models", "locations", "templates", "aliases", "productCosts", "openingCosts", "productPhotos", "carts")
        assertEquals("v2 record prefixes outside the known vocabulary",
            emptySet<String>(), usedPrefixes - knownPrefixes)
        for (prefix in usedPrefixes) {
            try {
                requireLiveRecordKey("$prefix-$STABLE_ID")
            } catch (e: IllegalArgumentException) {
                fail("v2 record prefix $prefix is rejected by the wire vocabulary: ${e.message}")
            }
        }
        assertUnknownPrefixRejected()
    }

    private fun assertUnknownPrefixRejected() {
        val rejected = try {
            requireLiveRecordKey("syntheticFuture-$STABLE_ID")
            false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue("requireLiveRecordKey must reject an unknown record prefix", rejected)
    }

    private fun adapterResolves(adapter: AdapterRef, loader: ClassLoader): Boolean {
        try {
            val type = Class.forName(adapter.className, false, loader)
            if (type.declaredMethods.any { it.name == adapter.methodName }) return true
        } catch (_: ClassNotFoundException) {
            // Fall through to the source-declaration scan.
        } catch (_: LinkageError) {
            // A missing transitive class must not make the adapter claim pass by itself.
        }
        return sourceDeclares(adapter)
    }

    private fun sourceDeclares(adapter: AdapterRef): Boolean {
        val packageName = adapter.className.substringBeforeLast('.', "")
        val simpleName = adapter.className.substringAfterLast('.')
        val sourceName = if (simpleName.length > 2 && simpleName.endsWith("Kt")) simpleName.dropLast(2) else simpleName
        val packagePath = packageName.replace('.', '/')
        val candidates = listOf(
            "app/src/main/java/$packagePath/$simpleName.kt",
            "app/src/main/java/$packagePath/$sourceName.kt",
        ).map { File(repoRoot, it) }.distinct()
        val declaration = Regex(
            "\\bfun\\s+(?:[A-Za-z0-9_.]+\\s*\\.\\s*)?${Regex.escape(adapter.methodName)}\\s*\\(")
        return candidates.any { it.isFile && declaration.containsMatchIn(it.readText()) }
    }

    private fun parseDocMatrix(text: String): Map<String, DocRow> {
        val rows = linkedMapOf<String, DocRow>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (!line.startsWith("|") || !line.endsWith("|")) continue
            val cells = line.removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
            if (cells.size != 7) continue
            val tableTokens = backticked(cells[0])
            if (tableTokens.size != 1) continue
            val table = tableTokens.first()
            if (!table.matches(Regex("[a-z][a-z0-9_]*"))) continue
            rows[table] = DocRow(
                bucket = cells[1],
                recordTypes = backticked(cells[2]),
                audience = cells[3],
                applyAdapters = backticked(cells[4]),
                publishAdapters = backticked(cells[5]),
            )
        }
        return rows
    }

    private fun parseDocCounts(text: String): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (!line.startsWith("|") || !line.endsWith("|")) continue
            val cells = line.removePrefix("|").removeSuffix("|").split("|").map { it.trim().trim('*').trim() }
            if (cells.size != 2 || cells[0] !in setOf(V2, LEGACY, LOCAL, CONTACT, "Total")) continue
            cells[1].toIntOrNull()?.let { counts[cells[0]] = it }
        }
        return counts
    }

    private fun backticked(cell: String): Set<String> =
        Regex("`([^`]+)`").findAll(cell).map { it.groupValues[1] }.toSet()

    private fun readRequired(relativePath: String): String {
        val file = File(repoRoot, relativePath)
        assertTrue("missing required file: ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    private fun findRepoRoot(): File {
        val start = requireNotNull(System.getProperty("user.dir"))
        var directory: File? = File(start).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        throw AssertionError("could not find settings.gradle.kts above $start")
    }
}
