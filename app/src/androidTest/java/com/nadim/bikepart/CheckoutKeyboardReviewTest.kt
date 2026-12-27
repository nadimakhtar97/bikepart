package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.checkout.CheckoutRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import org.junit.Rule
import org.junit.Test

class CheckoutKeyboardReviewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun lightCheckout() = checkCheckout(Appearance.Light)
    @Test fun darkCheckout() = checkCheckout(Appearance.Dark)

    private fun checkCheckout(theme: Appearance) {
        val product = Product("part", "sample", "Front brake pads", "parts", "", 650, 20)
        val cart = Cart("draft", 1, "", 2, listOf(CartLine("part", 2, 650)))
        val shop = ShopSnapshot(listOf(Category("parts", "Brakes")), listOf(product), 1, theme, carts = listOf(cart))
        compose.setContent {
            CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin) {
                BikepartTheme(theme) {
                    Box(Modifier.width(360.dp).imePadding()) {
                        CheckoutRoute(shop, cart, null, false, null, {}, { _, _, _ -> }, {})
                    }
                }
            }
        }
        val cash = compose.onNodeWithContentDescription("Cash received (₹)")
        cash.performScrollTo().performClick()
        cash.performTextReplacement("1500")
        compose.onNodeWithText("Change: ₹200").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Draft total: ₹1,300").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Complete cash sale").performScrollTo().assertIsDisplayed().assertIsEnabled()
        cash.assertIsFocused()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.getExternalFilesDir(null), "route-keyboard-360-$theme.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
