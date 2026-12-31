package com.nadim.bikepart

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.account.AdminPermissionsRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AdminPermissionsRouteTest {
    @get:Rule val compose=createComposeRule()
    private val admin=ShopAccess("admin",ShopMembership("admin",ShopRole.Admin,emptySet()),ShopAccess.Status.Verified)
    private val access=mutableStateOf(admin)
    private val owner=AdminGrantMemberProjection(ShopMember("owner",true,ShopRole.Owner,emptySet(),displayName="Ravi Kumar"),3)
    private var members=listOf(owner)
    private var retained: AdminGrantCommand?=null
    private val submitted=mutableListOf<AdminGrantCommand>()
    private var result: AdminGrantSubmissionOutcome=AdminGrantSubmissionOutcome.Unconfirmed

    private fun render(){
        compose.setContent {
            BikepartTheme(Appearance.Light){
                AdminPermissionsRoute(access.value,true,
                    load={AdminGrantWorkspaceSnapshot(members,retained,false)},
                    submit={ command ->
                        submitted+=command
                        when(val outcome=result){
                            AdminGrantSubmissionOutcome.Unconfirmed->retained=command
                            is AdminGrantSubmissionOutcome.Saved->{retained=null;members=listOf(outcome.member)}
                            else->retained=null
                        }
                        result
                    },onApprovalHub={})
            }
        }
    }

    private fun openOwner(){
        compose.waitUntil(10_000){compose.onAllNodes(hasText("Ravi Kumar") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()}
        compose.onNode(hasText("Ravi Kumar") and hasClickAction()).performClick()
    }

    @Test fun nestedEditorDirtyBackRequiresDiscardAndNoMutation(){
        render();openOwner()
        compose.onNodeWithTag("iam_permission_receiveStock").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Discard unsaved changes?").assertIsDisplayed()
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithTag("iam_permission_receiveStock").assertIsOn()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Discard changes").performClick()
        compose.onNodeWithText("Manage access").assertIsDisplayed()
        compose.runOnIdle { assertTrue(submitted.isEmpty()) }
    }

    @Test fun unknownOutcomeRetriesSameKnownCommandAndSavedOnlyAfterVerifiedResult(){
        render();openOwner()
        compose.onNodeWithTag("iam_permission_receiveStock").performScrollTo().performClick()
        compose.onNodeWithText("Save changes").performClick()
        compose.onNodeWithText("Retry save").assertIsDisplayed()
        compose.onNodeWithTag("iam_permission_readSales").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1,submitted.size)
            result=AdminGrantSubmissionOutcome.Saved(owner.copy(member=owner.member.copy(
                permissions=setOf(ShopPermission.ReceiveStock)),grantRevision=4))
        }
        compose.onNodeWithText("Retry save").performClick()
        compose.onNodeWithText("Changes verified").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2,submitted.size);assertEquals(submitted[0],submitted[1]) }
    }

    @Test fun recoveredIntentBlocksOtherEditsAndAccessLossClearsProtectedUi(){
        retained=AdminGrantCommand("owner","00000000-0000-4000-8000-000000000001",3,
            ShopRole.Owner,true,setOf(ShopPermission.ReceiveStock))
        render()
        compose.onNodeWithText("Previous change not confirmed").assertIsDisplayed()
        compose.onNode(hasText("Ravi Kumar") and hasClickAction()).assertDoesNotExist()
        compose.runOnIdle { access.value=admin.copy(status=ShopAccess.Status.Checking) }
        compose.onNodeWithText("Connect and verify Admin access to manage permissions.").assertIsDisplayed()
        compose.onNodeWithText("Ravi Kumar").assertDoesNotExist()
        compose.onNodeWithText("Retry save").assertDoesNotExist()
    }
}
