package com.nadim.bikepart.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShopNavigationMotionTest {
    @Test fun hierarchyMovesInOppositeDirectionsAndPeersUseQuietFade() {
        assertEquals(ShopRouteMotion.Forward, shopRouteMotion(Screen.Stock, Screen.Detail, popping = false))
        assertEquals(ShopRouteMotion.Back, shopRouteMotion(Screen.Detail, Screen.Stock, popping = true))
        assertEquals(ShopRouteMotion.Peer, shopRouteMotion(Screen.Home, Screen.Stock, popping = false))
        assertEquals(ShopRouteMotion.Peer, shopRouteMotion(Screen.More, Screen.Home, popping = false))
    }

    @Test fun sameIdentityAndUnsafeWorkflowBoundariesDoNotAnimate() {
        assertEquals(ShopRouteMotion.Snap, shopRouteMotion(Screen.Stock, Screen.Stock, popping = false))
        for (sensitive in listOf(Screen.Scan, Screen.Create, Screen.Edit, Screen.TemplateForm,
            Screen.Cart, Screen.CartProducts, Screen.Checkout, Screen.Receipt, Screen.Labels,
            Screen.Backups, Screen.GoogleAccount, Screen.DeveloperOption)) {
            assertEquals(ShopRouteMotion.Snap, shopRouteMotion(Screen.Home, sensitive, popping = false))
            assertEquals(ShopRouteMotion.Snap, shopRouteMotion(sensitive, Screen.Home, popping = true))
        }
    }

    @Test fun approvalRoutesNeverAnimateProtectedRequestBetweenDestinations() {
        assertEquals(ShopRouteMotion.Snap, shopRouteMotion(Screen.More, Screen.Approvals, popping = false))
        assertEquals(ShopRouteMotion.Snap, shopRouteMotion(Screen.Approvals, Screen.ApprovalRequest("synthetic"), popping = false))
        assertEquals(ShopRouteMotion.Snap, shopRouteMotion(Screen.ApprovalRequest("synthetic"), Screen.Approvals, popping = true))
    }

    @Test fun selectedPrimaryTabTapIsNotAReEntryButExplicitSearchCanStillNavigate() {
        assertFalse(shouldSelectPrimaryTab(Screen.Stock, Screen.Stock, Screen.Stock))
        assertTrue(shouldSelectPrimaryTab(Screen.Home, Screen.Home, Screen.Stock))
        assertTrue(shouldSelectPrimaryTab(Screen.Detail, Screen.Stock, Screen.Stock))
    }
}
