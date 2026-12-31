package com.nadim.bikepart

import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.rememberPickerProducts
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Every emitted non-null result must belong to the current query and snapshot.
 * Equal data in a distinct snapshot must eventually produce its own result. */
class PickerSearchStateTest {
    @get:Rule val compose = createComposeRule()

    private data class Emission(val snapshot: ShopSnapshot, val query: String, val products: List<Product>?)

    @Test fun onlyCurrentSelectionsAreExposedAcrossQueryAndSnapshotChanges() {
        val bolt = Product("a", "SYN-BOLT", "Bolt", "parts", "", priceRupees = 10, quantity = 1)
        val nut = Product("b", "SYN-NUT", "Nut", "parts", "", priceRupees = 10, quantity = 1)
        val initial = ShopSnapshot(listOf(Category("parts", "Parts")), listOf(bolt, nut), 1, Appearance.Light)
        val shop = mutableStateOf(initial, referentialEqualityPolicy())
        val query = mutableStateOf("SYN-BOLT")
        val emissions = CopyOnWriteArrayList<Emission>()
        compose.setContent {
            val snapshot = shop.value
            val text = query.value
            val matches = rememberPickerProducts(snapshot, text)
            SideEffect { emissions.add(Emission(snapshot, text, matches)) }
            Text(matches?.joinToString { it.title } ?: "Searching")
        }
        fun awaitResult(snapshot: ShopSnapshot, text: String, expected: Product) = compose.waitUntil(10_000) {
            emissions.any { it.snapshot === snapshot && it.query == text && it.products?.singleOrNull() === expected }
        }
        awaitResult(initial, "SYN-BOLT", bolt)
        compose.runOnIdle { query.value = "SYN-NUT" }
        awaitResult(initial, "SYN-NUT", nut)
        val identical = initial.copy(products = initial.products.map { it.copy() })
        assertEquals(initial, identical)
        assertTrue(initial !== identical)
        compose.runOnIdle { shop.value = identical }
        awaitResult(identical, "SYN-NUT", identical.products.last())
        val changed = identical.copy(products = listOf(bolt, nut.copy(quantity = 0)))
        compose.runOnIdle { shop.value = changed; query.value = "SYN-BOLT" }
        awaitResult(changed, "SYN-BOLT", bolt)
        assertTrue("initial pending is not an empty match", emissions.any {
            it.snapshot === initial && it.query == "SYN-BOLT" && it.products == null
        })
        for (emission in emissions) {
            val matches = emission.products ?: continue
            val expected = emission.snapshot.products.single { it.sku == emission.query }
            assertTrue("stale selection", matches.singleOrNull() === expected)
        }
    }
}
