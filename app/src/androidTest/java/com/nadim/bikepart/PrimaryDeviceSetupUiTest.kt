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
    @Test fun normalReplacementRequiresAdminConfirmationAndAConfirmedRetiredState() {
        val member = mutableStateOf(ShopMembership("owner", ShopRole.Owner, emptySet()))
        val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "shop", "dataset", "epoch", 0L)
        val oldCode = "a".repeat(64)
        val newCode = "b".repeat(64)
        val active = PrimaryAuthorityStatus("active", oldCode, 1L, 52L)
        val state = mutableStateOf(PrimaryDeviceSetupState(scope, newCode, true, active, false, false))
        val online = mutableStateOf(true)
        val blocked = mutableStateOf<String?>(null)
        var drain: PrimaryAuthorityStatus? = null
        var selected: String? = null
        val shop = ShopSnapshot(emptyList(), emptyList(), 0L, Appearance.Light)
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                CompositionLocalProvider(LocalShopMembership provides member.value) {
                    SyncStatusRoute(shop, StockSyncOverview(), ProductPhotoSyncStatus.Ready, false, "old-code",
                        { _, _, _, _, _ -> error("Legacy allocation must be hidden") }, {}, { _, _, _ -> }, { _, _, _ -> },
                        primaryCheckoutEnabled = true, primarySetup = state.value, primarySetupVerifiedAccess = online.value,
                        onDrainPrimaryDevice = { drain = it }, onSelectPrimaryDevice = { selected = it },
                        primarySetupBlockedReason = blocked.value)
                }
            }
        }
        compose.onNodeWithText("Replace primary phone").assertDoesNotExist()
        compose.onNodeWithText("Select primary phone").assertDoesNotExist()
        compose.runOnIdle { member.value = TestShopSession.admin }
        compose.onNodeWithText("Replace primary phone").performScrollTo().performClick()
        compose.onNodeWithText("Start closing old phone").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(null, drain)
        compose.onNodeWithText("Replace primary phone").performScrollTo().performClick()
        compose.onNodeWithText("Start closing old phone").performClick()
        assertEquals(active, drain)
        compose.runOnIdle {
            state.value = state.value.copy(remote = active.copy(state = "draining"))
            blocked.value = "original-actor-required"
        }
        compose.onNodeWithText("Closing the old primary phone").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sign back in on the old phone with the user who created the pending stock work.", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Select primary phone").assertDoesNotExist()
        compose.onNodeWithText("Replace primary phone").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(remote = active.copy(state = "retired")) }
        compose.onNodeWithText("Old primary phone closed").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { online.value = false }
        compose.onNodeWithText("Select primary phone").assertDoesNotExist()
        compose.runOnIdle { online.value = true }
        compose.onNodeWithText("Use this phone").performScrollTo().performClick()
        compose.onNodeWithText("Select primary phone").performScrollTo().performClick()
        compose.onNodeWithText("Confirm selection").performClick()
        assertEquals(newCode, selected)
    }

    @Test fun lostRecoveryRequiresBothAcknowledgementsAndOnlyVerifiedAdminCanEnterCounts() {
        val owner = ShopMembership("owner", ShopRole.Owner, emptySet())
        val admin = TestShopSession.admin
        val member = mutableStateOf(owner)
        val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "shop", "dataset", "epoch", 0L)
        val code = "a".repeat(64)
        val active = PrimaryAuthorityStatus("active", code, 1L, 12L)
        val state = mutableStateOf(PrimaryDeviceSetupState(scope, "b".repeat(64), true, active, false, false))
        val online = mutableStateOf(true)
        val recovery = mutableStateOf<PrimaryLostRecoveryUiState?>(null)
        var action: PrimaryLostRecoveryAction? = null
        val shop = ShopSnapshot(emptyList(), emptyList(), 0L, Appearance.Light)
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                CompositionLocalProvider(LocalShopMembership provides member.value) {
                    SyncStatusRoute(shop, StockSyncOverview(), ProductPhotoSyncStatus.Ready, false, "old-code",
                        { _, _, _, _, _ -> error("Legacy allocation must be hidden") }, {}, { _, _, _ -> }, { _, _, _ -> },
                        primaryCheckoutEnabled = true, primarySetup = state.value, primarySetupVerifiedAccess = online.value,
                        lostRecovery = recovery.value, onLostRecovery = { action = it })
                }
            }
        }
        compose.onNodeWithText("Recover lost phone").assertDoesNotExist()
        compose.runOnIdle { member.value = admin }
        compose.onNodeWithText("Recover lost phone").performScrollTo().performClick()
        compose.onNodeWithText("Confirm recovery").assertIsNotEnabled()
        compose.onAllNodes(isToggleable()).onFirst().performClick()
        compose.onNodeWithText("Confirm recovery").assertIsNotEnabled()
        compose.onAllNodes(isToggleable()).onLast().performClick()
        compose.onNodeWithText("Confirm recovery").assertIsEnabled().performClick()
        assertEquals(PrimaryLostRecoveryAction.Declare(active, true, true), action)
        val id = java.util.UUID.randomUUID().toString()
        val product = PrimaryLostCountProduct(id, "Synthetic retained stock", 5L, false, true, null, null)
        val status = PrimaryLostRecoveryStatus(java.util.UUID.randomUUID().toString(), 1L, "counting", 12L, 0L, 0L, null, 0L, 0L)
        compose.runOnIdle {
            state.value = state.value.copy(remote = active.copy(state = "recovery-required"))
            recovery.value = PrimaryLostRecoveryUiState(scope, admin.uid, status, PrimaryLostCountPage(listOf(product), id, true))
        }
        compose.onNodeWithText("Select primary phone").assertDoesNotExist()
        compose.onNodeWithText("Last server quantity: 5").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save entered counts").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Physical count for Synthetic retained stock").performScrollTo().performTextInput("4")
        compose.onNodeWithText("Save entered counts").performScrollTo().performClick()
        val record = action as PrimaryLostRecoveryAction.Record
        assertEquals(id, record.counts.single().productId)
        assertEquals(4L, record.counts.single().quantity)
        assertEquals(null, record.counts.single().expectedCountVersion)
        compose.runOnIdle { recovery.value = recovery.value?.copy(uncertainCounts = record.counts) }
        compose.onNodeWithText("Retry exact counts").performScrollTo().performClick()
        assertEquals(PrimaryLostRecoveryAction.RetryCounts, action)
        compose.runOnIdle { online.value = false }
        compose.onNodeWithText("Retry exact counts").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { member.value = owner }
        compose.onNodeWithText("Lost primary phone recovery").assertDoesNotExist()
    }

}
