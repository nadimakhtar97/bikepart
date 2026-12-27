package com.nadim.bikepart

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CartLine
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.carts.CartEditor
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Real Compose controls at compact widths and larger font settings; persistence is tested separately. */
@RunWith(Parameterized::class)
class CartEditorStockUiTest(private val widthDp: Int, private val fontScale: Float, private val appearance: Appearance) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}dp-{1}-{2}")
        fun configurations(): List<Array<Any>> = listOf(360, 412).flatMap { width ->
            listOf(1f, 2f).flatMap { scale ->
                listOf(Appearance.Light, Appearance.Dark).map { mode -> arrayOf<Any>(width, scale, mode) }
            }
        }
    }

    @get:Rule val compose = createComposeRule()

    @Test fun maxStockKeepsIncrementDisabledAndExplicitRemovalAccessible() {
        val product = Product("sample-pad", "PAD-001",
            "Synthetic workshop motorcycle rear replacement brake pad", "brakes", "", 50, 5)
        val cart = Cart("sample-cart", 1, "Synthetic customer", 1, listOf(CartLine(product.id, 3, 50)))
        val shop = ShopSnapshot(revision = 1, categories = listOf(Category("brakes", "Brakes")),
            products = listOf(product), appearance = appearance, carts = listOf(cart))
        val draftState = mutableStateOf(CartDraft(cart))
        var removed: String? = null
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // Render precisely the requested logical width on whatever test display is available.
                val deviceDensity = LocalDensity.current.density
                val widthDensity = deviceDensity * maxWidth.value / widthDp
                CompositionLocalProvider(LocalDensity provides Density(widthDensity, fontScale)) {
                    BikepartTheme(appearance) {
                        Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                CartEditor(shop, cart, draftState.value, false, null,
                                    edit = {}, editPhone = {}, step = { _, _ -> },
                                    add = {}, retry = {}, reload = {},
                                    removeProduct = { removed = it })
                            }
                        }
                    }
                }
            }
        }
        val plus = compose.onNodeWithContentDescription("Increase quantity of ${product.title}")
        val minus = compose.onNodeWithContentDescription("Decrease quantity of ${product.title}")
        val actions = compose.onNodeWithContentDescription("Actions for ${product.title}")
        plus.performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { draftState.value = CartDraft(cart, quantities = mapOf(product.id to "5"), dirty = true) }
        plus.assertIsNotEnabled()
        minus.assertIsEnabled()
        actions.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithText("Remove product").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(product.id, removed) }
    }
}
