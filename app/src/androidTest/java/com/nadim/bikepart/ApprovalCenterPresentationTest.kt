package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.ui.approval.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ApprovalCenterPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val pending = ApprovalUiItem("request-1", 1, "Primary phone access", "Ravi · Owner",
        "Samsung S23", "Set up the shop counter.", "Today, 2:12 PM", ApprovalUiStatus.Pending)

    private fun screenshot(name: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.filesDir, "approval-ui-screens").apply { mkdirs() }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun inboxTabsFiltersAndCardsUseExplicitCallbacks() {
        val tab = mutableStateOf(ApprovalTab.Review)
        val filter = mutableStateOf(ApprovalFilter.Pending)
        val opened = mutableListOf<String>()
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                ApprovalCenterContent(tab.value, filter.value, listOf(pending), true, false, null, false,
                    onTab = { tab.value = it }, onFilter = { filter.value = it },
                    onOpen = { opened.add(it) }, onRefresh = {}, onMore = {})
            }
        }
        compose.onNodeWithText("Notifications").assertIsDisplayed()
        compose.onNodeWithText("To review").assertIsDisplayed()
        screenshot("inbox-light.png")
        compose.onNodeWithText("My requests").performClick()
        compose.runOnIdle { assertEquals(ApprovalTab.Mine, tab.value) }
        compose.onNodeWithText("History").performClick()
        compose.runOnIdle { assertEquals(ApprovalFilter.History, filter.value) }
        compose.onNodeWithText("Primary phone access").performClick()
        compose.runOnIdle { assertEquals(listOf("request-1"), opened) }
    }

    @Test fun reviewRequiresExplicitDecisionAndShowsNoActivationOnReview() {
        val decisions = mutableListOf<Pair<Boolean, String>>()
        val busy = mutableStateOf(false)
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                ApprovalRequestContent(pending, true, false, false, busy.value, null,
                    onDecision = { approved, reason -> decisions.add(approved to reason) },
                    onCancel = {}, onActivate = {})
            }
        }
        compose.onNodeWithText("Requester").assertIsDisplayed()
        compose.onNodeWithText("Samsung S23").assertIsDisplayed()
        screenshot("review-light.png")
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, decisions.size) }
        compose.onNodeWithText("Reject").performClick()
        compose.onNodeWithText("Reason (optional)").performTextInput("Not this device")
        compose.onAllNodes(hasText("Reject request") and hasClickAction()).onFirst().performClick()
        compose.runOnIdle { assertEquals(listOf(false to "Not this device"), decisions) }
        compose.runOnIdle { busy.value = true }
        compose.onNodeWithText("Approve").assertIsNotEnabled()
    }

    @Test fun normalApprovedResultMatchesSelectionWithoutGrantingActivation() {
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                ApprovalRequestContent(pending.copy(status = ApprovalUiStatus.Approved,
                    description = "Admin selected your phone."), false, false, true, false, null,
                    onDecision = { _, _ -> }, onCancel = {}, onActivate = {})
            }
        }
        compose.onNodeWithText("Activation required").assertIsDisplayed()
        compose.onNodeWithText("Activate this phone").assertIsDisplayed()
        screenshot("result-light.png")
    }

    @Test fun activatedResultOnlyAppearsWhenVerifiedLocalSetupIsReady() {
        val activated = mutableStateOf(false)
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                ApprovalRequestContent(pending.copy(status = ApprovalUiStatus.Approved), false, false, true, false, null,
                    onDecision = { _, _ -> }, onCancel = {}, onActivate = {}, activationComplete = activated.value)
            }
        }
        compose.onNodeWithText("Primary phone ready").assertDoesNotExist()
        compose.onNodeWithText("Activate this phone").assertIsDisplayed()
        compose.runOnIdle { activated.value = true }
        compose.onNodeWithText("Primary phone ready").assertIsDisplayed()
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
    }

    @Test fun approvedResultAndBlockedResultHaveDifferentActivationActionsAtLargeText() {
        val item = mutableStateOf(pending.copy(status = ApprovalUiStatus.Approved))
        val activation = mutableStateOf(true)
        val clicked = mutableListOf<Unit>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                BikepartTheme(Appearance.Dark) {
                    Box(Modifier.width(320.dp)) {
                        ApprovalRequestContent(item.value, false, false, activation.value, false, null,
                            onDecision = { _, _ -> }, onCancel = {}, onActivate = { clicked.add(Unit) })
                    }
                }
            }
        }
        compose.onNodeWithText("Activation required").performScrollTo().assertIsDisplayed()
        screenshot("result-dark-large-text.png")
        compose.onNodeWithText("Activate this phone").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, clicked.size); item.value = pending.copy(status = ApprovalUiStatus.ApprovedBlocked); activation.value = false }
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
        compose.onNodeWithText("Approved · Action blocked").performScrollTo().assertIsDisplayed()
    }
}
