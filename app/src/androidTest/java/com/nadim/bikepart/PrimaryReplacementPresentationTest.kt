package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.ui.approval.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PrimaryReplacementPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val item = ApprovalUiItem(UUID.randomUUID().toString(), 1, "Primary replacement", "Ravi · Owner", "Samsung S23", "Replace counter", "", ApprovalUiStatus.Pending)

    @Test fun requestExplainsNormalDrainAndNeverLeaksInstallationCode() {
        val requests = mutableListOf<String>()
        compose.setContent {
            BikepartTheme { PrimaryReplacementRequestContent("Samsung S23", null, true, false, null, { requests += it }, {}) }
        }
        compose.onNodeWithText("Request replacement").assertIsDisplayed()
        compose.onNodeWithText("Samsung S23").assertIsDisplayed()
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
        compose.onNodeWithText("Reason (optional)").performScrollTo().performTextInput("Replace counter")
        val send = compose.onNodeWithText("Send replacement request")
        if (!send.isDisplayed()) send.performScrollTo()
        send.performClick()
        compose.runOnIdle { assertEquals(listOf("Replace counter"), requests) }
    }

    @Test fun reviewRequiresExplicitNormalDrainConfirmationAndNoActivation() {
        val decisions = mutableListOf<Boolean>()
        compose.setContent {
            BikepartTheme { PrimaryReplacementReviewContent(item, true, false, false, null, null,
                { accepted, _ -> decisions += accepted }, {}, {}, {}) }
        }
        val approve = compose.onNodeWithText("Approve normal drain")
        if (!approve.isDisplayed()) approve.performScrollTo()
        approve.performClick()
        compose.runOnIdle { assertEquals(emptyList<Boolean>(), decisions) }
        compose.onNode(hasText("Confirm normal drain") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(true), decisions) }
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
    }
}
