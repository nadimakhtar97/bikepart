package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.components.LocalShopRouteBack
import com.nadim.bikepart.ui.products.ProductDetailRoute
import com.nadim.bikepart.ui.stock.StockRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StockDetailsReviewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun stockAndDetailsAcrossCompactWidths() {
        val part = Product("sample", "sample", "Front brake pads", "parts", "Ceramic pads", 650, 20)
        val history = StockHistoryReader(MutableStateFlow(null), MutableStateFlow(ShopAccess()))
        val width = mutableStateOf(360)
        val mode = mutableStateOf(Appearance.Light)
        val scale = mutableStateOf(1f)
        val details = mutableStateOf(false)
        var edited = false
        compose.setContent {
            // Stock search binds results to the exact snapshot instance across recompositions.
            val shop = remember(mode.value) {
                ShopSnapshot(listOf(Category("parts", "Brakes")), listOf(part), 1, mode.value)
            }
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, scale.value),
                LocalShopMembership provides TestShopSession.admin,
                LocalShopRouteBack provides { details.value = false },
            ) {
                BikepartTheme(mode.value) {
                    Box(Modifier.width(width.value.dp).imePadding()) {
                        if (details.value) {
                            ProductDetailRoute(
                                shop, part, null, false, null, { null }, history,
                                onEdit = { edited = true }, onManageFields = {}, onCopy = {},
                                onMakeTemplate = {}, onCorrection = {}, onArchive = {}, onReceive = {},
                                onLabels = {}, onChange = {}, onThresholdSave = {},
                            )
                        } else {
                            StockRoute(
                                shop, false, rememberSaveableStateHolder(), 0, null, "",
                                loadPhoto = { null }, onAdd = {}, onOpen = { details.value = true },
                                onScan = {}, onProductAction = { _, _ -> },
                            )
                        }
                    }
                }
            }
        }
        for (dp in listOf(360, 412)) for (appearance in listOf(Appearance.Light, Appearance.Dark)) {
            for (font in listOf(1f, 1.5f)) {
                compose.runOnIdle {
                    width.value = dp
                    mode.value = appearance
                    scale.value = font
                    edited = false
                }
                val variant = "$dp-$appearance-$font"
                compose.waitUntil(15_000) { compose.onAllNodesWithText(part.title).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(part.title).performScrollTo().assertIsDisplayed()
                capture("stock-$variant")
                compose.onNodeWithText(part.title).performClick()
                compose.onNodeWithText("Edit details").assertIsDisplayed().assertWidthIsAtLeast(48.dp)
                compose.onNodeWithText("20 pieces").assertExists()
                capture("details-$variant")
                compose.onNodeWithText("Edit details").assertHeightIsAtLeast(48.dp).performClick()
                compose.runOnIdle { assertTrue(edited) }
                compose.onNodeWithContentDescription("Back").performClick()
                val search = compose.onNodeWithContentDescription("Search products")
                search.performTextReplacement("nonexistent")
                compose.waitUntil(15_000) { compose.onAllNodesWithText("No matching products").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("No matching products").performScrollTo().assertIsDisplayed()
                capture("empty-$variant")
                search.performTextClearance()
                compose.onNodeWithContentDescription("Finish editing search").performClick()
                compose.waitForIdle()
            }
        }
    }

    private fun capture(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.getExternalFilesDir(null), "review-$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
