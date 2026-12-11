package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.requireStableId
import org.json.JSONArray

internal fun JSONArray.liveFindingIds(): Set<String> {
    require(length() <= 100) { "finding-budget" }
    val ids = (0 until length()).map { (get(it) as? String ?: throw IllegalArgumentException("invalid-identity")).also(::requireStableId) }
    require(ids == ids.distinct().sorted()) { "noncanonical-finding-set" }
    return ids.toSet()
}
