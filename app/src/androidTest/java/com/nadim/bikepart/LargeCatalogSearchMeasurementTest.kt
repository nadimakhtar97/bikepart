package com.nadim.bikepart

import android.util.Log
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.AttributeOption
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.CatalogSearch
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.CategoryAttribute
import com.nadim.bikepart.shop.MotorcycleMake
import com.nadim.bikepart.shop.MotorcycleModel
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ProductFilter
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.StockHealth
import com.nadim.bikepart.shop.StorageLocation
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

/** Isolates search CPU work from Room loading and screen rendering using synthetic snapshots. */
class LargeCatalogSearchMeasurementTest {
    private data class Query(val name: String, val filter: ProductFilter, val expectedCount: Int)

    @Test fun compareFiveAndFiftyThousandProductSnapshots() {
        // Warm up the search implementation on a separate small fixture before either size.
        CatalogSearch(snapshot(100)).find(ProductFilter(query = "workshop bolt"))
        for (size in listOf(5_000, 50_000)) {
            val snapshot = snapshot(size)
            lateinit var search: CatalogSearch
            val preparation = milliseconds { search = CatalogSearch(snapshot) }
            val queries = listOf(
                Query("all", ProductFilter(), size),
                Query("broad", ProductFilter(query = "workshop bolt"), size),
                Query("decimal-choice", ProductFilter(query = "8.000 zinc"), size / 2),
                Query("numeric-8", ProductFilter(query = "8"), size / 2),
                Query("numeric-0", ProductFilter(query = "0"), size * 3 / 10),
                Query("numeric-18", ProductFilter(query = "18"), size / 20),
                Query("numeric-decimal", ProductFilter(query = "8.00"), size / 2),
                Query("negative-8", ProductFilter(query = "-8"), 0),
                Query("positive-8", ProductFilter(query = "+8"), size / 2),
                Query("full-width-8", ProductFilter(query = "８"), size / 2),
                Query("combined", ProductFilter(query = "touring zinc", categoryId = "category-0",
                    health = StockHealth.InStock), size / 4),
                Query("exact-sku", ProductFilter(query = snapshot.products.last().sku), 1),
                Query("absent", ProductFilter(query = "absent-part"), 0),
            )
            val expectedOrder = queries.associate { query ->
                query.name to search.find(query.filter).map { it.id }
            }
            for (query in queries) {
                val actual = search.find(query.filter)
                assertEquals(query.name, query.expectedCount, actual.size)
                if (query.name == "exact-sku") assertEquals(snapshot.products.last().id, actual.single().id)
            }
            repeat(3) { queries.forEach { search.find(it.filter) } }
            Log.i(TAG, "products=$size preparationMs=$preparation")
            for (query in queries) {
                // Check every result outside the timed region; don't assert a device-dependent latency.
                val samples = List(10) {
                    lateinit var result: List<Product>
                    val elapsed = milliseconds { result = search.find(query.filter) }
                    assertEquals(query.name, query.expectedCount, result.size)
                    assertEquals(query.name, expectedOrder.getValue(query.name), result.map { it.id })
                    elapsed
                }.sorted()
                Log.i(TAG, "products=$size query=${query.name} matches=${query.expectedCount} " +
                    "p50Ms=${(samples[4] + samples[5]) / 2} maxMs=${samples.last()}")
            }
        }
    }

    private fun milliseconds(block: () -> Unit): Double = measureNanoTime(block) / 1_000_000.0

    internal fun snapshot(size: Int): ShopSnapshot {
        val categories = List(4) { Category("category-$it", "Workshop category $it") }
        val diameters = categories.map { CategoryAttribute("diameter-${it.id}", it.id, "Diameter", AttributeType.Decimal, false, "mm") }
        val finishes = categories.map { CategoryAttribute("finish-${it.id}", it.id, "Finish", AttributeType.SingleChoice, false, "") }
        val options = finishes.map { AttributeOption("option-${it.id}", it.id, "Zinc plated") }
        val makes = List(4) { MotorcycleMake("make-$it", "Workshop make $it") }
        val models = List(20) { MotorcycleModel("model-$it", makes[it % 4].id, "Touring $it") }
        val locations = List(10) { StorageLocation("location-$it", "Shelf $it") }
        val products = List(size) { i ->
            val category = i % 4
            Product(
                id = "part-$i",
                sku = "BP-${i.toString().padStart(8, '0')}",
                title = "Workshop flanged bolt $i",
                categoryId = categories[category].id,
                description = "Stainless fastener for engine mounting and workshop repairs",
                priceRupees = 200,
                quantity = (i % 4 + 2).toLong(),
                attributes = mapOf(
                    diameters[category].id to AttributeValue.Decimal(if (i % 2 == 0) "008.00" else "10.000"),
                    finishes[category].id to AttributeValue.Choices(setOf(options[category].id)),
                ),
                modelIds = setOf(models[i % 20].id),
                locationIds = setOf(locations[i % 10].id),
            )
        }
        return ShopSnapshot(categories, products, 1L, Appearance.System,
            attributes = diameters + finishes, options = options,
            makes = makes, models = models, locations = locations)
    }

    private companion object {
        const val TAG = "LargeCatalogSearch"
    }
}
