package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.sync.ShopAccessApprovalGrant
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.approval.ApprovalUiItem
import com.nadim.bikepart.ui.approval.ApprovalUiStatus
import com.nadim.bikepart.ui.approval.ShopAccessReviewContent
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ShopAccessAdminReviewPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun ownerCheckoutIsInheritedAndDoesNotBecomeAnExplicitStaffGrant() {
        val approvals = mutableListOf<ShopAccessApprovalGrant>()
        val item = ApprovalUiItem(UUID.randomUUID().toString(), 1, "Shop access", "Ravi Kumar", "", "Need access",
            "", ApprovalUiStatus.Pending, icon = R.drawable.ic_person)
        compose.setContent {
            BikepartTheme {
                ShopAccessReviewContent(item, null, true, false, null,
                    { _, _, grant -> if (grant != null) approvals += grant }, {})
            }
        }
        compose.onNodeWithText("Approve access").reachShopAccessAction().assertIsNotEnabled()
        compose.onNodeWithText("Owner").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Checkout").performScrollTo().assertIsOn().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Receive stock").performScrollTo().performClick()
        compose.onNodeWithText("Staff").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Checkout").performScrollTo().assertIsOff().assertIsEnabled()
        compose.onNodeWithText("Approve access").reachShopAccessAction().performClick()
        compose.onNode(hasText("Confirm approval") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(ShopAccessApprovalGrant(ShopRole.Staff, setOf(ShopPermission.ReceiveStock))), approvals) }
    }
}

private fun SemanticsNodeInteraction.reachShopAccessAction(): SemanticsNodeInteraction = apply { if (!isDisplayed()) performScrollTo() }
