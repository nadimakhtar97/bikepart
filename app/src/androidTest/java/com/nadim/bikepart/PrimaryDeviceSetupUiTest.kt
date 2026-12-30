package com.nadim.bikepart

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.settings.SyncStatusRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PrimaryDeviceSetupUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun ownerRegistersAndActivatesWhileOnlyAdminCanSelectWithoutSkuAllocation() {
        val owner = ShopMembership("owner", ShopRole.Owner, emptySet())
        val member = mutableStateOf(owner)
        val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "shop", "dataset", "epoch", 0L)
        val code = "a".repeat(64)
        val unconfigured = PrimaryAuthorityStatus("unconfigured", null, null, null)
        val state = mutableStateOf(PrimaryDeviceSetupState(scope, null, false, unconfigured, false, false))
        val online = mutableStateOf(true)
        var enrolled = 0
        var selected: String? = null
        var activated = 0
        val shop = ShopSnapshot(emptyList(), emptyList(), 0L, Appearance.Light)
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                CompositionLocalProvider(LocalShopMembership provides member.value) {
                    SyncStatusRoute(shop, StockSyncOverview(), ProductPhotoSyncStatus.Ready, false, "old-code",
                        { _, _, _, _, _ -> error("Legacy allocation must be hidden") }, {}, { _, _, _ -> }, { _, _, _ -> },
                        primaryCheckoutEnabled = true, primarySetup = state.value, primarySetupVerifiedAccess = online.value,
                        onEnrollPrimaryDevice = { enrolled++ }, onSelectPrimaryDevice = { selected = it }, onActivatePrimaryDevice = { activated++ })
                }
            }
        }
        compose.onNodeWithText("Primary checkout phone").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Offline checkout stock").assertDoesNotExist()
        compose.onNodeWithText("Register this phone").performScrollTo().performClick()
        assertEquals(1, enrolled)
        compose.onNodeWithText("Select primary phone").assertDoesNotExist()
        compose.runOnIdle { member.value = ShopMembership("stock-staff", ShopRole.Staff, setOf(ShopPermission.ReceiveStock)) }
        compose.onNodeWithText("Register this phone").performScrollTo().performClick()
        assertEquals(2, enrolled)
        compose.onNodeWithText("Select primary phone").assertDoesNotExist()
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
        compose.runOnIdle { member.value = ShopMembership("reader", ShopRole.Staff, setOf(ShopPermission.ReadSales)) }
        compose.onNodeWithText("Register this phone").assertDoesNotExist()
        compose.runOnIdle { member.value = owner }
        compose.runOnIdle { state.value = state.value.copy(deviceCode = code, enrollmentVerified = true) }
        compose.onNodeWithText("Copy phone code").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { member.value = TestShopSession.admin }
        compose.onNodeWithText("Use this phone").performScrollTo().performClick()
        compose.onNodeWithText("Select primary phone").performScrollTo().performClick()
        compose.onNodeWithText("Confirm selection").performClick()
        assertEquals(code, selected)
        compose.runOnIdle {
            member.value = owner
            state.value = state.value.copy(remote = PrimaryAuthorityStatus("preparing", code, 1, 0))
        }
        compose.onNodeWithText("Activate this phone").performScrollTo().performClick()
        assertEquals(1, activated)
        compose.runOnIdle {
            state.value = state.value.copy(remote = null, localReady = true, localGrantPresent = true)
            online.value = false
        }
        compose.onNodeWithText("Primary phone ready").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Activate this phone").assertDoesNotExist()
        compose.onNodeWithText("Select primary phone").assertDoesNotExist()
        compose.onNodeWithText("Offline checkout stock").assertDoesNotExist()
    }
}
