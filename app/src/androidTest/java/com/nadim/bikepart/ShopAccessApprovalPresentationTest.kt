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
        compose.onNodeWithText("Retry request").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("Original reason"), clicks) }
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
        compose.onNodeWithText("Refresh access").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, refresh.size) }
    }
}
