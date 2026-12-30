package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.canonicalLiveJson
import org.json.JSONObject
import org.json.JSONArray

internal data class SetupCatalogHead(val record: LiveRecord, val seeded: Boolean)
internal data class SetupCatalogVersion(val revision: Long, val record: LiveRecord)
internal data class SetupCatalogOpening(val revision: Long, val opening: LiveStockInitialization)
internal data class PrimarySetupCatalogProof(
    val session: LiveSyncSession,
    val audience: String,
    val revision: Long,
    val records: List<SetupCatalogVersion>,
    val openings: List<SetupCatalogOpening>,
    val aliases: List<SetupCatalogVersion>,
    val retainedHistory: Map<String, JSONArray>,
)

/** Accumulate only complete, verified server commits. A fresh phone does not
 * replay the entire catalog graph for each edit; prove the final graph and each
 * immutable opening/alias event instead. No untrusted local writes enter here. */
internal class PrimarySetupCatalogEvidence(private val session: LiveSyncSession, private val audience: String,
    private val target: Long) {
    private var cursor = 0L
    private val latest = linkedMapOf<String, SetupCatalogVersion>()
    private val projected = linkedMapOf<String, SetupCatalogVersion>()
    private val openings = linkedMapOf<String, SetupCatalogOpening>()
    private val aliasTransitions = mutableListOf<SetupCatalogVersion>()
    private val seen = mutableSetOf<String>()
    private val historical = mutableMapOf<String, JSONArray>()
    init { require(audience in setOf("public", "private") && target >= 0L) }

    fun accept(commit: LiveCommit) {
        require(commit.datasetId == session.datasetId && commit.epoch == session.epoch &&
            commit.audience == audience && commit.revision == cursor + 1 && commit.revision <= target) { "setup-catalog-gap" }
        for (record in commit.records) {
            val key = record.recordKey
            val old = projected[key]?.record
            val merged = mergeAcceptedSetupRecord(old, record)
            val immutableField = when (key.substringBefore('-')) {
                "products" -> "sku"
                "models" -> "makeId"
                "attributes" -> "type"
                "options" -> "definitionId"
                else -> null
            }
            if (immutableField != null && old?.fields?.has(immutableField) == true) {
                require(old.fields.get(immutableField) == merged.fields.get(immutableField)) { "immutable-catalog-identity" }
            }
            if (key.startsWith("products-")) {
                merged.fields.optJSONObject("categoryAttributes")?.optJSONArray("historicalAttributes")?.let {
                    if (it.length() == 0) historical.remove(key) else historical[key] = it
                }
            }
            if (key.startsWith("aliases-")) {
                require(audience == "public" && !merged.deleted && merged.fields.length() > 0) { "setup-alias-lifecycle" }
                if (old == null || old.fields.getString("targetKind") != merged.fields.getString("targetKind") ||
                    old.fields.getString("targetId") != merged.fields.getString("targetId")) {
                    aliasTransitions += SetupCatalogVersion(commit.revision, merged)
                }
            }
            if (key.startsWith("openingCosts-") && old != null) {
                require(!merged.deleted && canonicalLiveJson(old.fields) == canonicalLiveJson(merged.fields)) { "immutable-opening-cost" }
            }
            latest[key] = SetupCatalogVersion(commit.revision, record)
            projected[key] = SetupCatalogVersion(commit.revision, merged)
        }
        for (opening in commit.stockInitializations) {
            require(audience == "public" && openings.putIfAbsent(opening.productId,
                SetupCatalogOpening(commit.revision, opening)) == null) { "duplicate-setup-opening" }
        }
        cursor = commit.revision
    }

    /** Verify exact latest raw heads before materializing anything. A tombstone
     * may omit prior fields; the separately folded accepted record keeps them. */
    fun acceptHead(head: SetupCatalogHead) {
        require(cursor == target) { "setup-catalog-incomplete" }
        val (record, seeded) = head
        val key = record.recordKey
        require(seen.add(key)) { "duplicate-catalog-head" }
        val last = latest[key]?.record
        if (last != null) {
            require(record.stamps == last.stamps && record.deleted == last.deleted &&
                record.dependencies == last.dependencies && canonicalLiveJson(record.fields) == canonicalLiveJson(last.fields)) {
                "stale-catalog-head"
            }
        } else {
            // Only initial non-stock metadata can be seeded; the new strict
            // pre-release architecture has no migrated products or aliases.
            require(seeded && audience == "public" && !key.startsWith("products-") && !key.startsWith("aliases-")) {
                "catalog-head-without-commit"
            }
            projected[key] = SetupCatalogVersion(0L, record)
        }
        if (key.startsWith("products-")) {
            require(!seeded && key.substringAfter('-') in openings &&
                projected.getValue(key).record.fields.length() > 0) { "missing-setup-opening" }
        }
        require(!seeded || !key.startsWith("aliases-")) { "unprovable-seeded-alias" }
        latest.remove(key)
    }

    fun finish(heads: List<SetupCatalogHead>): PrimarySetupCatalogProof {
        heads.forEach(::acceptHead)
        return finish()
    }

    fun finish(): PrimarySetupCatalogProof {
        require(cursor == target && latest.isEmpty() && projected.keys == seen &&
            openings.keys.all { "products-$it" in seen }) { "missing-catalog-head" }
        // The old group wire permits omission of historicalAttributes; the
        // visible rows then retain their prior historical values. Keep that
        // projection separately so accepted wire evidence stays exact.
        val retained = historical.filterKeys { key -> projected.getValue(key).record.fields
            .getJSONObject("categoryAttributes").optJSONArray("historicalAttributes") == null }
        return PrimarySetupCatalogProof(session, audience, target, projected.values.toList(), openings.values.toList(),
            aliasTransitions.toList(), retained)
    }
}

/** Use the identical LWW ordering and equality rule as ordinary accepted
 * record projection, while retaining fields absent from a deletion tombstone. */
private fun mergeAcceptedSetupRecord(previous: LiveRecord?, incoming: LiveRecord): LiveRecord {
    if (previous == null) return incoming
    val fields = JSONObject(previous.fields.toString())
    val stamps = previous.stamps.toMutableMap()
    var deleted = previous.deleted
    for ((field, stamp) in incoming.stamps) {
        val value = if (field == "\$deleted") incoming.deleted else incoming.fields.get(field)
        val oldValue = if (field == "\$deleted") deleted else fields.opt(field)
        val order = stamps[field]?.let(stamp::compareTo) ?: 1
        require(order != 0 || canonicalLiveJson(oldValue) == canonicalLiveJson(value)) { "operation-identity-reuse" }
        if (order > 0) {
            if (field == "\$deleted") deleted = value as Boolean else fields.put(field, value)
            stamps[field] = stamp
        }
    }
    return incoming.copy(fields = fields, stamps = stamps, deleted = deleted)
}
