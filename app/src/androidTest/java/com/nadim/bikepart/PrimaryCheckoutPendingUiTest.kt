package com.nadim.bikepart

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.PrimaryCheckoutNotice
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.checkout.CheckoutRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals

class PrimaryCheckoutPendingUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pendingRequestIsNotACashFormOrReceiptAndOnlyUnclaimedCanCancel() {
        val product = Product("part", "sample", "Front brake pads", "parts", "", 650, 20)
        val cart = Cart("draft", 1, "", 2, listOf(CartLine("part", 2, 650)))
        val shop = ShopSnapshot(listOf(Category("parts", "Brakes")), listOf(product), 1, Appearance.Light, carts = listOf(cart))
        val request = mutableStateOf(PrimaryCheckoutNotice("req", cart.id, "pending"))
        var cancelled = 0
        var submitted = 0
        compose.setContent {
            CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin) {
                BikepartTheme(Appearance.Light) {
                    CheckoutRoute(shop, cart, null, false, null, {}, { _, _, _ -> submitted++ }, {},
                        request = request.value, canCancelRequest = true, onCancelRequest = { cancelled++ })
                }
            }
        }
        compose.onNodeWithText("Waiting for primary phone").assertIsDisplayed()
        compose.onNodeWithText("Complete cash sale").assertDoesNotExist()
        compose.onNodeWithText("Cancel request").performClick()
        assertEquals(1, cancelled)
        compose.runOnIdle { request.value = request.value.copy(state = "claimed") }
        compose.onNodeWithText("Primary phone is processing").assertIsDisplayed()
        compose.onNodeWithText("Cancel request").assertDoesNotExist()
        compose.runOnIdle { request.value = request.value.copy(state = "rejected", rejectionReason = "insufficient-stock") }
        compose.onNodeWithText("Not enough stock on the primary phone.").assertIsDisplayed()
        compose.onNodeWithText("Complete cash sale").performScrollTo().assertIsDisplayed()
        assertEquals(0, submitted)
    }
    @Test fun lostOutcomeNeverShowsCashFormAndRequiresExplicitManualClose() {
        val product = Product("part", "sample", "Front brake pads", "parts", "", 650, 20)
        val cart = Cart("draft", 1, "", 2, listOf(CartLine("part", 2, 650)))
        val shop = ShopSnapshot(listOf(Category("parts", "Brakes")), listOf(product), 1, Appearance.Light, carts = listOf(cart))
        val request = mutableStateOf(PrimaryCheckoutNotice("req", cart.id, "rejected", "primary-lost-review"))
        val online = mutableStateOf(false)
        var closed = 0
        var submitted = 0
        compose.setContent {
            CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin) {
                BikepartTheme(Appearance.Light) {
                    CheckoutRoute(shop, cart, null, false, null, {}, { _, _, _ -> submitted++ }, {},
                        request = request.value, canCloseLostReview = online.value, onCloseLostReview = { closed++ })
                }
            }
        }
        compose.onNodeWithText("Review lost-phone outcome").assertIsDisplayed()
        compose.onNodeWithText("Complete cash sale").assertDoesNotExist()
        compose.onNodeWithText("Close reviewed cart").assertIsNotEnabled()
        compose.runOnIdle { online.value = true }
        compose.onNodeWithText("Close reviewed cart").performClick()
        compose.onNodeWithText("Close without receipt").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, closed)
        compose.onNodeWithText("Close reviewed cart").performClick()
        compose.onNodeWithText("Close without receipt").performClick()
        assertEquals(1, closed)
        compose.runOnIdle { request.value = request.value.copy(state = "terminal-closed") }
        compose.onNodeWithText("Reviewed and closed without receipt").assertIsDisplayed()
        compose.onNodeWithText("Complete cash sale").assertDoesNotExist()
        assertEquals(0, submitted)
    }

}
