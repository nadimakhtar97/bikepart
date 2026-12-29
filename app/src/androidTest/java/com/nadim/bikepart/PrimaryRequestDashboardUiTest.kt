package com.nadim.bikepart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.sync.PrimaryRequestCount
import com.nadim.bikepart.sync.PrimaryRequestDashboard
import com.nadim.bikepart.sync.PrimaryRequestDashboardItem
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.settings.PrimaryRequestsCard
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PrimaryRequestDashboardUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun requestCountsSeparateLocalProcessingAndRemoteCancellationWaitsForProof() {
        val member = ShopMembership("owner", ShopRole.Owner, emptySet())
        val pending = PrimaryRequestDashboardItem("synthetic-request-123456", "cart", "checkout", "outgoing", "pending", null, 42L, null)
        val incoming = PrimaryRequestDashboardItem("synthetic-request-654321", "part", "arrival", "incoming", "local-movement", null, null, "Brake pad")
        val dashboard = mutableStateOf(PrimaryRequestDashboard(member, "dataset", true,
            listOf(PrimaryRequestCount("checkout", "outgoing", "pending", 25L),
                PrimaryRequestCount("checkout", "outgoing", "confirmed", 1L),
                PrimaryRequestCount("arrival", "incoming", "local-movement", 1L)), listOf(pending, incoming)))
        val verified = mutableStateOf(false)
        var cancelled: PrimaryRequestDashboardItem? = null
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PrimaryRequestsCard(dashboard.value, verified.value, false) { cancelled = it }
                }
            }
        }
        compose.onNodeWithText("Waiting: 25").assertExists()
        compose.onAllNodesWithText("Processing: 1").assertCountEquals(2)
        compose.onNodeWithText("Cart 42").assertExists()
        compose.onNodeWithText("Saved by primary; syncing").assertExists()
        val cancel = compose.onNodeWithText("Cancel request")
        cancel.performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { verified.value = true }
        cancel.assertIsEnabled().performClick()
        compose.onNodeWithText("Cancel this request?").assertIsDisplayed()
        compose.onNode(hasText("Cancel request") and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(pending, cancelled); dashboard.value = dashboard.value.copy(recent = listOf(pending.copy(state = "claimed"), incoming)) }
        compose.onNodeWithText("Cancel request").assertDoesNotExist()
    }
}
