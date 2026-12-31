package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.approval.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PermissionChangePresentationTest {
    @get:Rule val compose = createComposeRule()
    private fun screenshot(name: String) {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val directory=File(context.filesDir,"approval-remaining-ui-screens").apply{mkdirs()}
        File(directory,name).outputStream().use{compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
    }

    @Test fun requesterCannotSelectEffectiveGrantAndSendsOnlyMissingPermissions() {
        val submissions = mutableListOf<Set<ShopPermission>>()
        compose.setContent { BikepartTheme { PermissionChangeRequestContent(ShopMembership("owner",ShopRole.Owner,setOf(ShopPermission.ReceiveStock)),null,true,false,null,{ ids,_ -> submissions += ids },{}) } }
        compose.onNodeWithText("Checkout").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("permission-change-checkout").assertIsNotEnabled()
        compose.onNodeWithTag("permission-change-receiveStock").assertIsNotEnabled()
        compose.onNodeWithText("Send request").assertIsNotEnabled()
        compose.onNodeWithTag("permission-change-readSales").performScrollTo().performClick()
        screenshot("permission-request-light.png")
        val send=compose.onNodeWithText("Send request");if(!send.isDisplayed())send.performScrollTo();send.performClick()
        compose.runOnIdle { assertEquals(listOf(setOf(ShopPermission.ReadSales)),submissions) }
    }
    @Test fun adminReviewShowsExactUnionAndRequiresConfirmation() {
        val decisions=mutableListOf<Boolean>()
        val item=ApprovalUiItem(java.util.UUID.randomUUID().toString(),1,"Request permissions","Ravi · Owner","","Need reports","",ApprovalUiStatus.Pending)
        compose.setContent { BikepartTheme { PermissionChangeReviewContent(item,ShopRole.Owner,setOf(ShopPermission.ReceiveStock),setOf(ShopPermission.ReadSales),true,false,false,null,
            { decision,_ -> decisions += decision },{},{},{}) } }
        screenshot("permission-review-light.png")
        compose.onNodeWithText("Current explicit grants").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Requested additions").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Grants after approval").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Current role: Owner").performScrollTo().assertIsDisplayed()
        screenshot("permission-review-union-light.png")
        val approve=compose.onNodeWithText("Approve permissions"); if(!approve.isDisplayed())approve.performScrollTo();approve.performClick()
        compose.runOnIdle { assertEquals(emptyList<Boolean>(),decisions) }
        compose.onNode(hasText("Confirm permission approval") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(true),decisions) }
    }

}
