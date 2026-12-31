package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.ui.approval.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PrimaryReplacementPresentationTest {
    @get:Rule val compose = createComposeRule()
    private fun screenshot(name: String) {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val directory=File(context.filesDir,"approval-remaining-ui-screens").apply{mkdirs()}
        File(directory,name).outputStream().use{compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
    }

    private val item = ApprovalUiItem(UUID.randomUUID().toString(), 1, "Primary replacement", "Ravi · Owner", "Samsung S23", "Replace counter", "", ApprovalUiStatus.Pending)

    @Test fun requestExplainsNormalDrainAndNeverLeaksInstallationCode() {
        val requests = mutableListOf<String>()
        compose.setContent {
            BikepartTheme { PrimaryReplacementRequestContent("Samsung S23", null, true, false, null, { requests += it }, {}) }
        }
        compose.onNodeWithText("Request replacement").assertIsDisplayed()
        compose.onNodeWithText("Samsung S23").assertIsDisplayed()
        screenshot("replacement-request-light.png")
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
            BikepartTheme { PrimaryReplacementReviewContent(item, true, false, false, null, "active",
                { accepted, _ -> decisions += accepted }, {}, {}, {}) }
        }
        screenshot("replacement-review-light.png")
        val approve = compose.onNodeWithText("Approve normal drain")
        if (!approve.isDisplayed()) approve.performScrollTo()
        approve.performClick()
        compose.runOnIdle { assertEquals(emptyList<Boolean>(), decisions) }
        compose.onNode(hasText("Confirm normal drain") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(true), decisions) }
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
    }
    @Test fun drainResultShowsSeparateUnfinishedAuthoritySteps() {
        val approved=item.copy(status=ApprovalUiStatus.Approved,revision=2)
        compose.setContent { BikepartTheme { PrimaryReplacementReviewContent(approved,false,false,false,null,"draining",{_,_->error("No decision")},{},{},{}) } }
        compose.onAllNodesWithText("Drain requested").onFirst().performScrollTo().assertIsDisplayed()
        screenshot("replacement-result-light.png")
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
        val refresh=compose.onNodeWithText("Refresh primary status");if(!refresh.isDisplayed())refresh.performScrollTo();refresh.assertIsEnabled()
        val sync=compose.onNodeWithText("View Sync status");if(!sync.isDisplayed())sync.performScrollTo();sync.assertIsEnabled()
    }

}
