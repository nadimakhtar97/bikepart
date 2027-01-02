package com.nadim.bikepart

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import com.nadim.bikepart.ui.ShopBottomBar
import com.nadim.bikepart.ui.Screen
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.stock.StockRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StockRouteTest {
    @get:Rule val compose = createComposeRule()
    private val bolt = Product(
        "a", "A", "Flanged stainless bolt for rear wheel assembly", "parts", "", 1200, 20,
        locationIds = setOf("shelf"), photo = PhotoReference("a".repeat(64), 1),
    )
    private val nut = bolt.copy(id = "b", sku = "B", title = "Wheel nut", quantity = 3, photo = null)
    private val products = mutableStateOf(listOf(bolt, nut))
    private var opened = ""
    private var scans = 0
    private var selected: Screen? = null

    private fun show(appearance: Appearance, scale: Float) {
        compose.setContent {
            val shop = ShopSnapshot(
                listOf(Category("parts", "Fasteners")), products.value, 1, appearance,
                locations = listOf(StorageLocation("shelf", "B3")),
            )
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, scale),
                LocalShopMembership provides TestShopSession.admin,
            ) {
                BikepartTheme(appearance) {
                    Scaffold(
                        modifier = Modifier.width(360.dp),
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        bottomBar = {
                            ShopBottomBar(TestShopSession.admin, Screen.Stock, false) { selected = it }
                        },
                    ) { padding ->
                        androidx.compose.foundation.layout.Box(Modifier.padding(padding).consumeWindowInsets(padding)) {
                            StockRoute(
                                shop, false, rememberSaveableStateHolder(), 0, "InStock", "wheel",
                                loadPhoto = { null }, onAdd = {}, onOpen = { opened = it },
                                onScan = { scans++ }, onProductAction = { _, _ -> },
                            )
                        }
                    }
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("${products.value.size} matching products").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun capture(name: String) {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val file = java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "counter-$name.png")
        file.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap()
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun sortPreservesSearchHealthAndProductActions() {
        show(Appearance.Light, 1f)
        capture("light")
        compose.onNodeWithText(nut.title).performScrollTo()
        capture("row")
        compose.onNodeWithText("Sort: Catalog order").performScrollTo().performClick()
        compose.onNodeWithText("Fewest pieces first").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(nut.title).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Fasteners").onFirst().assertTextContains(nut.title)
        compose.onNodeWithText("In stock").assertIsSelected()
        compose.onNodeWithContentDescription("Search products").assertTextContains("wheel")
        compose.onNodeWithContentDescription("Scan stock").performScrollTo().performClick()
        compose.onNodeWithText(nut.title).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, scans)
            assertEquals(nut.id, opened)
        }
    }

    @Test fun unavailablePhotoKeepsLongTitlePriceAndShelfAtDoubleScale() {
        show(Appearance.Dark, 2f)
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(bolt.title)))
            .performTouchInput { swipeUp() }
        compose.onAllNodesWithText("Locations: B3", useUnmergedTree = true).onFirst().performScrollTo()
        capture("dark")
        val row = compose.onNodeWithText(bolt.title)
        row.assertTextContains("20 pieces").assertTextContains("₹1,200")
            .assertTextContains("Locations: B3")
        compose.onNodeWithText(bolt.title, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Locations: B3", useUnmergedTree = true).onFirst()
            .performScrollTo().assertIsDisplayed()
    }

    @Test fun narrowBarExposesSelectionAndFullSizeTargets() {
        show(Appearance.Dark, 2f)
        capture("tabs")
        for (label in listOf("Home", "Stock", "Sales", "More")) {
            compose.onNode(hasText(label) and hasClickAction()).assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
        compose.onNode(hasText("Stock") and isSelected()).assertIsDisplayed()
        compose.onNodeWithText("Sales").assertIsNotSelected().performClick()
        compose.runOnIdle { assertEquals(Screen.Carts, selected) }
    }

    // Two compact rows can fit above the fold on tall phones.
    private fun scrollableCatalog() = listOf(bolt) + List(8) { nut.copy(id = "nut-$it", sku = "N-$it") }

    @Test fun titleCanReturnWhenTheListEmptiesWhileCollapsed() {
        products.value = scrollableCatalog()
        show(Appearance.Light, 1f)
        val title = compose.onNode(hasText("Stock") and !hasClickAction())
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(bolt.title)))
            .performTouchInput { swipeUp() }
        title.assertIsNotDisplayed()
        compose.runOnIdle { products.value = emptyList() }
        compose.onNode(hasScrollAction()).performTouchInput { swipeDown() }
        title.assertIsDisplayed()
        compose.onNode(hasScrollAction()).performTouchInput { swipeUp() }
        title.assertIsDisplayed()
    }

    @Test fun scrollHidesAndRestoresStockTitle() {
        products.value = scrollableCatalog()
        show(Appearance.Light, 1f)
        // The first row may be disposed after the swipe. Find the scroll
        // owner itself so the reverse gesture still targets the same list.
        val list = compose.onNode(hasScrollToIndexAction())
        compose.onNode(hasText("Stock") and !hasClickAction()).assertIsDisplayed()
        list.performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onNode(hasText("Stock") and !hasClickAction()).assertIsNotDisplayed()
        list.performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.onNode(hasText("Stock") and !hasClickAction()).assertIsDisplayed()
    }
}
