package com.nadim.bikepart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.settings.PrimaryDeviceControls
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PrimaryApprovalRequestPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun ownerRequestsWithoutCopyingCodeAndRetriesOriginalReason() {
        val scope = PrimaryCheckoutScope("demo-bikepart-ci", "shop", UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0)
        val code = "a".repeat(64)
        val state = PrimaryDeviceSetupState(scope, code, true, PrimaryAuthorityStatus("unconfigured", null, null, null),
            false, false)
        val submitted = mutableListOf<String>()
        val pending = mutableStateOf<PrimarySelectionApprovalRequest?>(null)
        compose.setContent {
            BikepartTheme {
                CompositionLocalProvider(LocalShopMembership provides ShopMembership("owner", ShopRole.Owner, emptySet())) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PrimaryDeviceControls(state, true, false, null, {}, {}, {}, {},
                            approvalEnabled = true, pendingApproval = pending.value,
                            onRequestPrimaryApproval = { submitted.add(it) }, onOpenApprovals = {})
                    }
                }
            }
        }
        compose.onNodeWithText(code).assertDoesNotExist()
        compose.onNodeWithText("Copy phone code").assertDoesNotExist()
        compose.onNodeWithText("Request primary access").performScrollTo().performClick()
        compose.onNodeWithText("Reason (optional)").performTextInput("Counter setup")
        compose.onNodeWithText("Send request").performClick()
        compose.runOnIdle {
            assertEquals(listOf("Counter setup"), submitted)
            pending.value = PrimarySelectionApprovalRequest(UUID.randomUUID().toString(), scope, code, "Synthetic",
                PrimarySelectionPrior("unconfigured", null, null), "Exact original reason")
        }
        compose.onNodeWithText("Retry previous request").performScrollTo().performClick()
        compose.onNodeWithText("Exact original reason").assertIsDisplayed()
        compose.onNodeWithText("Retry request").performClick()
        compose.runOnIdle { assertEquals(listOf("Counter setup", "Exact original reason"), submitted) }
    }
    @Test fun disconnectedDraftNeverSubmitsUntilAccessIsVerified() {
        val scope = PrimaryCheckoutScope("demo-bikepart-ci", "shop", UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0)
        val state = PrimaryDeviceSetupState(scope, "a".repeat(64), true, PrimaryAuthorityStatus("unconfigured", null, null, null),
            false, false)
        val verified = mutableStateOf(false)
        val submitted = mutableListOf<String>()
        compose.setContent {
            BikepartTheme {
                CompositionLocalProvider(LocalShopMembership provides ShopMembership("owner", ShopRole.Owner, emptySet())) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PrimaryDeviceControls(state, verified.value, false, null, {}, {}, {}, {},
                            approvalEnabled = true, onRequestPrimaryApproval = { submitted.add(it) }, onOpenApprovals = {})
                    }
                }
            }
        }
        compose.onNodeWithText("Request primary access").performScrollTo().performClick()
        compose.onNodeWithText("Not sent. Connect and verify access to submit this request.").assertIsDisplayed()
        compose.onNodeWithText("Reason (optional)").performTextInput("Offline note")
        compose.onNodeWithText("Send request").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(emptyList<String>(), submitted); verified.value = true }
        compose.onNodeWithText("Send request").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("Offline note"), submitted) }
    }

}
