package com.nadim.bikepart

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.sync.PendingShopAccessApprovalStatus
import com.nadim.bikepart.sync.PendingShopAccessIntent
import com.nadim.bikepart.ui.approval.ShopAccessApplicantContent
import com.nadim.bikepart.ui.approval.ShopAccessApplicantView
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ShopAccessApprovalPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun anUnconfirmedIntentOnlyRetriesItsOriginalReason() {
        val clicks = mutableListOf<String>()
        val intent = PendingShopAccessIntent(UUID.randomUUID().toString(), "Original reason")
        val view = mutableStateOf(ShopAccessApplicantView(retained = intent))
        compose.setContent {
            BikepartTheme {
                ShopAccessApplicantContent("Ravi Kumar", view.value, false, { clicks += it }, {}, {}, {})
            }
        }
        compose.onNodeWithText("Request submitted").assertDoesNotExist()
        compose.onNodeWithText("Original reason").assertExists()
        compose.onNodeWithText("Retry request").reachShopAccessAction().performClick()
        compose.runOnIdle { assertEquals(listOf("Original reason"), clicks) }
    }

    @Test fun aDifferentPendingRequestCanBeCancelledWhileExactLocalIntentRemainsRetained() {
        val intent = PendingShopAccessIntent(UUID.randomUUID().toString(), "Unconfirmed attempt")
        val other = PendingShopAccessApprovalStatus(UUID.randomUUID().toString(), "Existing request", "PENDING", 1,
            1, 1, 3, null, null, "NOT_STARTED")
        val cancelled = mutableListOf<PendingShopAccessApprovalStatus>()
        compose.setContent {
            BikepartTheme {
                ShopAccessApplicantContent("Ravi Kumar", ShopAccessApplicantView(record = other, retained = intent),
                    false, {}, {}, { cancelled += it }, {})
            }
        }
        compose.onNodeWithText("Existing request").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Unconfirmed attempt").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Retry request").reachShopAccessAction().assertIsNotEnabled()
        compose.onNodeWithText("Cancel request").reachShopAccessAction().performClick()
        compose.onAllNodesWithText("Cancel request").filter(hasClickAction()).onLast().performClick()
        compose.runOnIdle { assertEquals(listOf(other), cancelled) }
    }

    @Test fun approvedButUnverifiedAccessCannotEnterShopOrCreateAnotherRequest() {
        val record = PendingShopAccessApprovalStatus(UUID.randomUUID().toString(), "Need access", "APPROVED", 2,
            1, 2, 3, 2, "", "COMPLETED")
        val refresh = mutableListOf<Unit>()
        compose.setContent {
            BikepartTheme {
                ShopAccessApplicantContent("Ravi Kumar", ShopAccessApplicantView(record = record), false,
                    {}, { refresh += Unit }, {}, {})
            }
        }
        compose.onNodeWithText("Access approved").assertExists()
        compose.onNodeWithText("Send request").assertDoesNotExist()
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
        compose.onNodeWithText("Refresh access").reachShopAccessAction().performClick()
        compose.runOnIdle { assertEquals(1, refresh.size) }
    }
}

private fun SemanticsNodeInteraction.reachShopAccessAction(): SemanticsNodeInteraction = apply { if (!isDisplayed()) performScrollTo() }
