package com.nadim.bikepart

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.stock.StockRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** A sync refresh can publish equal data in a different snapshot. The real
 * stock search must finish rather than indefinitely waiting for an old key. */
class StockSnapshotIdentityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun equalSnapshotReplacementCompletesSearchAndKeepsCurrentSelection() {
        val products = listOf(
            Product("a", "SYN-A", "Wheel bolt", "parts", "", 10, 4),
            Product("b", "SYN-B", "Wheel nut", "parts", "", 20, 3),
        )
        val initial = ShopSnapshot(listOf(Category("parts", "Parts")), products, 1, Appearance.Light)
        val snapshot = mutableStateOf(initial, referentialEqualityPolicy())
        var opened = ""
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin) {
                    StockRoute(snapshot.value, false, rememberSaveableStateHolder(), 0, null, "wheel",
                        loadPhoto = { null }, onAdd = {}, onOpen = { opened = it },
                        onScan = {}, onProductAction = { _, _ -> })
                }
            }
        }
        fun awaitMatches() = compose.waitUntil(10_000) {
            compose.onAllNodesWithText("2 matching products").fetchSemanticsNodes().isNotEmpty()
        }
        awaitMatches()
        val identical = initial.copy(products = products.map { it.copy() })
        assertEquals(initial, identical)
        assertTrue(initial !== identical)
        compose.runOnIdle { snapshot.value = identical }
        compose.waitForIdle()
        awaitMatches()
        compose.onNodeWithText("Wheel nut").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("b", opened) }
    }
}
