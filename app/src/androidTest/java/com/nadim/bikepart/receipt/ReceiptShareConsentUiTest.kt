package com.nadim.bikepart.receipt

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CartLine
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.SaleLine
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.checkout.CashCheckout
import com.nadim.bikepart.ui.sales.ReceiptShareActions
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReceiptShareConsentUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun checkoutConsentIsOffByDefaultAndInvalidPhoneDoesNotBlockCash() {
        val product = Product("p", "sku", "Brake pad", "cat", "", 75L, 3L)
        val cart = mutableStateOf(Cart("cart", 2, "", 1, listOf(CartLine("p", 2, 75)),
            customerPhone = "98765 43210"))
        val completions = mutableListOf<Pair<String, String?>>()
        compose.setContent {
            BikepartTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    CashCheckout(ShopSnapshot(listOf(Category("cat", "Parts")), listOf(product), 0, Appearance.System),
                        cart.value, false, null, {}, allowReceiptShare = true,
                        complete = { cash, consent -> completions += cash to consent })
                }
            }
        }
        val checkbox = compose.onNodeWithText("Open WhatsApp receipt after sale")
        checkbox.performScrollTo().assertIsOff()
        compose.onNodeWithText("Exact amount").performScrollTo().performClick()
        compose.onNodeWithText("Complete cash sale").performScrollTo().performClick()
        assertEquals(listOf("150" to null), completions)
        checkbox.performScrollTo().performClick().assertIsOn()
        compose.onNodeWithText("Complete cash sale").performScrollTo().performClick()
        assertEquals("150" to "919876543210", completions.last())
        compose.runOnIdle { cart.value = cart.value.copy(customerPhone = "123") }
        checkbox.assertDoesNotExist()
        compose.onNodeWithText("Complete cash sale").performScrollTo().performClick()
        assertEquals("150" to null, completions.last())
    }

    @Test fun receiptShareActionsAreDisabledAfterAccessLoss() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val allowed = mutableStateOf(true)
        val launches = mutableListOf<Intent>()
        val fake = AndroidReceiptShareLauncher(context, canStart = { true }, start = { launches += it })
        val sale = Sale("sale", "cart", 2, "", 1_700_000_000_000L, 1, 75, 75, 0,
            listOf(SaleLine("p", "sku", "Brake pad", "Parts", "", "", 1, 75, 2, 1, -1)),
            customerPhone = "9876543210")
        compose.setContent { BikepartTheme { ReceiptShareActions(sale, fake, canShareNow = { allowed.value }) } }
        compose.runOnIdle { allowed.value = false }
        compose.onNodeWithText("Open text receipt in WhatsApp").assertIsNotEnabled()
        compose.onNodeWithText("Share receipt image in WhatsApp").assertIsNotEnabled()
        assertTrue(launches.isEmpty())
    }

    @Test fun displayingReceiptDoesNotLaunchAndAlternativeImageShareRequiresATap() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launches = mutableListOf<Intent>()
        val fake = AndroidReceiptShareLauncher(context, canStart = { false }, start = { launches += it })
        val sale = Sale("sale-id", "cart-id", 99, "", 1_700_000_000_000L, 1, 150, 160, 10,
            listOf(SaleLine("p", "sku", "Brake pad", "Parts", "", "", 2, 75, 3, 1, -2)),
            customerPhone = "9876543210", displayNumber = 2)
        compose.setContent { BikepartTheme { ReceiptShareActions(sale, fake) } }
        compose.waitForIdle()
        assertTrue(launches.isEmpty())
        compose.onNodeWithText("Share image with another app").assertDoesNotExist()
        compose.onNodeWithText("Share receipt image in WhatsApp").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Share image with another app").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(launches.isEmpty())
        compose.onNodeWithText("Share image with another app").performClick()
        compose.waitUntil(10_000) { launches.isNotEmpty() }
        assertEquals(Intent.ACTION_CHOOSER, launches.single().action)
    }
}
