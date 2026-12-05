package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.CUTOVER_LOCAL_RECORDS
import com.nadim.bikepart.shop.CatalogMutation
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.decodeCatalog

internal enum class CatalogDecision(val wireName: String) {
    Confirmed("confirmed"), Proposed("proposed"),
}

internal data class CatalogConflictReview(
    val mutation: CatalogMutation,
    val revision: Long,
    val current: Map<String, Map<String, Any?>>,
    val duplicates: List<Map<String, Any?>>,
) {
    val operationId get() = mutation.operationId
    val possibleDuplicate get() = mutation.conflict == POSSIBLE_DUPLICATE
}

internal data class CatalogSyncStatus(
    val actorUid: String? = null,
    val datasetId: String? = null,
    val reviews: List<CatalogConflictReview>? = null,
    val lastSuccessfulSync: Long? = null,
)

internal const val POSSIBLE_DUPLICATE = "possible duplicate product"
internal const val LOCAL_ONLY_DUPLICATE = "kept on this phone"
internal const val CATALOG_PERMISSION_REVOKED = "permission-revoked"
internal const val CATALOG_PERMISSION_DENIED = "permission-denied"

internal fun CatalogMutation.hasRemoteCatalogConflict(): Boolean =
    conflict != null && conflict != LOCAL_ONLY_DUPLICATE && conflict != CUTOVER_LOCAL_RECORDS &&
        conflict != CATALOG_PERMISSION_REVOKED && conflict != CATALOG_PERMISSION_DENIED

internal fun matchingProducts(
    key: String,
    candidate: Map<String, Any?>,
    rows: Map<String, Map<String, Any?>>,
): List<Pair<String, Map<String, Any?>>> {
    val proposed = decodeCatalog(candidate.getValue("details") as String)
    return rows.mapNotNull { (otherKey, row) ->
        if (otherKey == key || !otherKey.startsWith("products-") || row["archived"] != false) return@mapNotNull null
        val existing = decodeCatalog(row.getValue("details") as String)
        if (existing.categoryId == proposed.categoryId &&
            LookupNames.key(existing.title) == LookupNames.key(proposed.title)
        ) otherKey to row else null
    }
}
