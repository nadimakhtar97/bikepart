package com.nadim.bikepart

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.sync.PrimaryStockNotice
import com.nadim.bikepart.ui.corrections.CorrectionRoute
import com.nadim.bikepart.ui.receiving.ArrivalRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PrimaryStockRequestUiTest {
    @get:Rule val compose = createComposeRule()
    private val product = Product("part", "sample", "Front brake pads", "parts", "", 650, 20)

    @Test fun pendingInventoryRequestDoesNotShowAnEditableFormOrFalseSuccess() {
        val notice = mutableStateOf(PrimaryStockNotice("request", product.id, "arrival", "pending"))
        var cancelled = 0
        var saves = 0
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                ArrivalRoute(product, "request", false, null, {}, { _, _, _ -> saves++ },
                    primaryMode = true, request = notice.value, canCancelRequest = true, onCancelRequest = { cancelled++ })
            }
        }
        compose.onNodeWithText("Waiting for primary phone").assertIsDisplayed()
        compose.onNodeWithText("Submit stock change").assertDoesNotExist()
        compose.onNodeWithText("Cancel request").performClick()
        assertEquals(1, cancelled)
        compose.runOnIdle { notice.value = notice.value.copy(state = "claimed") }
        compose.onNodeWithText("Primary phone is processing").assertIsDisplayed()
        compose.onNodeWithText("Cancel request").assertDoesNotExist()
        compose.runOnIdle { notice.value = notice.value.copy(state = "confirmed") }
        compose.onNodeWithText("Stock request confirmed").assertIsDisplayed()
        compose.onNodeWithText("Submit stock change").assertDoesNotExist()
        assertEquals(0, saves)
    }

    @Test fun lifecycleRequestShowsPendingAndConfirmedWithoutClaimingLocalProductChange() {
        val notice = mutableStateOf(PrimaryStockNotice("delete-request", product.id, "delete", "pending"))
        var cancelled = 0
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                com.nadim.bikepart.ui.stock.PrimaryStockRequestNotice(notice.value, false, true) { cancelled++ }
            }
        }
        compose.onNodeWithText("Waiting for primary phone").assertIsDisplayed()
        compose.onNodeWithText("No product change has been made on this phone. Wait for the primary, or check Sync status.").assertExists()
        compose.onNodeWithText("Cancel request").performClick()
        assertEquals(1, cancelled)
        compose.runOnIdle { notice.value = notice.value.copy(state = "confirmed") }
        compose.onAllNodesWithText("Product change confirmed").onFirst().assertIsDisplayed()
        compose.onNodeWithText("The primary completed this request. Product details update after catalog sync.").assertExists()
        compose.onNodeWithText("Cancel request").assertDoesNotExist()
    }

    @Test fun changingStockDuringAReviewRequiresAnExplicitNewCount() {
        val current = mutableStateOf(product)
        var reviewed = -1L
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                CorrectionRoute(current.value, "corr", CorrectionKind.PhysicalCount, false, null, {}, { _, _ -> },
                    primaryMode = true, saveReviewed = { _, _, balance -> reviewed = balance })
            }
        }
        compose.onNodeWithText("Submit stock change").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { current.value = product.copy(quantity = 19) }
        compose.onNodeWithText("Stock changed while you were reviewing.").assertIsDisplayed()
        compose.onNodeWithText("Submit stock change").assertDoesNotExist()
        compose.onNodeWithText("Review latest stock").performClick()
        compose.onNodeWithText("Submit stock change").performScrollTo().performClick()
        assertEquals(19L, reviewed)
    }
}
