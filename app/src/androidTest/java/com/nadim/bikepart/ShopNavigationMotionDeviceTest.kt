package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.findViewTreeNavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.ProductHistoryKind
import com.nadim.bikepart.ui.ShopNavigationDisplay
import com.nadim.bikepart.ui.ShopPredictiveDialog
import com.nadim.bikepart.ui.rememberShopLocalBackPreview
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ShopNavigationMotionDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun oneLiveDestinationDuringMotionAndSameRouteUpdatesDoNotReenter() {
        val stack = mutableStateListOf<Screen>(Screen.Home)
        var count by mutableStateOf(1)
        var entered = 0
        var disposed = 0
        compose.setContent {
            BikepartTheme {
                ShopNavigationDisplay(stack, onBack = { stack.removeLastOrNull() }, modifier = Modifier.fillMaxSize()) { key ->
                    DisposableEffect(key) { entered++; onDispose { disposed++ } }
                    Box(Modifier.fillMaxSize().testTag("route-${key}")) { Text("$key $count") }
                }
            }
        }
        compose.onNodeWithText("Home 1").assertIsDisplayed()
        compose.runOnIdle { count = 2 }
        compose.onNodeWithText("Home 2").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, entered); assertEquals(0, disposed) }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { stack.add(Screen.Detail) }
        compose.mainClock.advanceTimeBy(32)
        compose.onNodeWithTag("route-Home").assertDoesNotExist()
        compose.onNodeWithTag("route-Detail").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Detail 2").assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { assertEquals(2, entered); assertEquals(1, disposed); stack.removeLastOrNull() }
        compose.onNodeWithText("Home 2").assertIsDisplayed()
        compose.runOnIdle { assertEquals(3, entered); assertEquals(2, disposed) }
    }

    @Test fun savedStateSurvivesPushPopAndRecreation() {
        val restoration = StateRestorationTester(compose)
        val stack = mutableStateListOf<Screen>(Screen.Stock)
        var initial = "saved query"
        restoration.setContent {
            BikepartTheme {
                ShopNavigationDisplay(stack, onBack = { stack.removeLastOrNull() }) { key ->
                    if (key == Screen.Stock) Text(rememberSaveable { initial }) else Text("Details")
                }
            }
        }
        compose.onNodeWithText("saved query").assertIsDisplayed()
        compose.runOnIdle { initial = "unexpected reset"; stack.add(Screen.Detail) }
        compose.onNodeWithText("Details").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Details").assertIsDisplayed()
        compose.runOnIdle { stack.removeLastOrNull() }
        compose.onNodeWithText("saved query").assertIsDisplayed()
    }

    @Test fun predictiveProgressCancellationAndCommitDoNotComposePreviousLiveRoute() {
        val stack = mutableStateListOf<Screen>(Screen.Stock, Screen.Detail)
        lateinit var input: DirectNavigationEventInput
        var commits = 0
        compose.setContent {
            val owner = rememberNavigationEventDispatcherOwner(parent = null)
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                DisposableEffect(owner) {
                    input = DirectNavigationEventInput()
                    owner.navigationEventDispatcher.addInput(input)
                    onDispose { owner.navigationEventDispatcher.removeInput(input) }
                }
                BikepartTheme {
                    ShopNavigationDisplay(stack, onBack = { commits++; stack.removeLastOrNull() }) { key -> Text(key.toString()) }
                }
            }
        }
        compose.onNodeWithText("Detail").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_LEFT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_LEFT, 0.6f))
        }
        compose.mainClock.advanceTimeBy(80)
        compose.onNodeWithText("Detail").assertExists()
        compose.onNodeWithText("Stock").assertDoesNotExist()
        compose.runOnIdle { input.backCancelled() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Detail").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, commits)
            assertEquals(listOf(Screen.Stock, Screen.Detail), stack.toList())
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_RIGHT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_RIGHT, 0.7f))
            input.backCompleted()
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Stock").assertIsDisplayed()
        compose.onNodeWithText("Detail").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, commits) }
    }
    @Test fun predictiveBackMovesEveryNestedRouteIncludingSnapWorkflows() {
        val nested = listOf(
            Screen.Detail, Screen.Scan, Screen.Create, Screen.Edit, Screen.TemplateForm,
            Screen.Cart, Screen.CartProducts, Screen.Checkout, Screen.Receipt,
            Screen.Labels, Screen.Backups, Screen.GoogleAccount, Screen.DeveloperOption,
            Screen.SyncStatus, Screen.Approvals, Screen.ApprovalRequest("synthetic"), Screen.Arrival, Screen.Correction, Screen.Categories,
            Screen.CategoryDetail("sample"), Screen.Fields, Screen.FindingLookups,
            Screen.Reports, Screen.Sales, Screen.ReceiveProducts, Screen.CatalogSearch,
            Screen.ArchivedProducts, Screen.AppearanceSettings, Screen.Templates, Screen.TemplateDetail,
            Screen.ProductHistory("sample", ProductHistoryKind.Corrections),
            Screen.ProductHistory("sample", ProductHistoryKind.Arrivals),
            Screen.ProductHistory("sample", ProductHistoryKind.Sales),
            Screen.SalesForRange("2026-01-01", "2026-02-01"),
        )
        val stack = mutableStateListOf<Screen>(Screen.Stock, nested.first())
        lateinit var input: DirectNavigationEventInput
        var commits = 0
        compose.setContent {
            val owner = rememberNavigationEventDispatcherOwner(parent = null)
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                DisposableEffect(owner) {
                    input = DirectNavigationEventInput()
                    owner.navigationEventDispatcher.addInput(input)
                    onDispose { owner.navigationEventDispatcher.removeInput(input) }
                }
                BikepartTheme {
                    ShopNavigationDisplay(stack, onBack = { commits++; stack.removeLastOrNull() },
                        modifier = Modifier.fillMaxSize()) { key ->
                        Box(Modifier.fillMaxSize().testTag("surface")) { Text(key.toString()) }
                    }
                }
            }
        }
        for (route in nested) {
            compose.runOnIdle { stack[1] = route }
            compose.onNodeWithText(route.toString()).assertIsDisplayed()
            val initialWidth = compose.onNodeWithTag("surface").getBoundsInRoot().let { it.right - it.left }
            compose.mainClock.autoAdvance = false
            compose.runOnIdle {
                input.backStarted(NavigationEvent(NavigationEvent.EDGE_LEFT, 0f))
                input.backProgressed(NavigationEvent(NavigationEvent.EDGE_LEFT, 0.7f))
            }
            compose.mainClock.advanceTimeBy(100)
            val previewWidth = compose.onNodeWithTag("surface").getBoundsInRoot().let { it.right - it.left }
            assertTrue("$route must shrink with predictive progress: $previewWidth < $initialWidth",
                previewWidth < initialWidth)
            compose.onNodeWithText("Stock").assertDoesNotExist()
            compose.runOnIdle { input.backCancelled() }
            compose.mainClock.advanceTimeBy(1_000)
            compose.mainClock.autoAdvance = true
            compose.onNodeWithText(route.toString()).assertIsDisplayed()
            assertEquals(initialWidth, compose.onNodeWithTag("surface").getBoundsInRoot().let { it.right - it.left })
            compose.runOnIdle { assertEquals(0, commits) }
        }
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_RIGHT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_RIGHT, 0.8f))
            input.backCompleted()
        }
        compose.onNodeWithText("Stock").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, commits) }
    }

    @Test fun staleGestureAndBusyStateCannotPopANewRoute() {
        val stack = mutableStateListOf<Screen>(Screen.Stock, Screen.Cart)
        var busy by mutableStateOf(false)
        var motionAllowed by mutableStateOf(true)
        lateinit var input: DirectNavigationEventInput
        var commits = 0
        compose.setContent {
            val owner = rememberNavigationEventDispatcherOwner(parent = null)
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                DisposableEffect(owner) {
                    input = DirectNavigationEventInput()
                    owner.navigationEventDispatcher.addInput(input)
                    onDispose { owner.navigationEventDispatcher.removeInput(input) }
                }
                BikepartTheme {
                    ShopNavigationDisplay(stack, onBack = { commits++; stack.removeLastOrNull() },
                        modifier = Modifier.fillMaxSize(), motionAllowed = motionAllowed, backBlocked = busy) { screen ->
                        Box(Modifier.fillMaxSize().testTag("surface")) { Text(screen.toString()) }
                    }
                }
            }
        }
        compose.onNodeWithText("Cart").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_LEFT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_LEFT, .6f))
        }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle { stack[1] = Screen.Receipt }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { input.backCompleted() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Receipt").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, commits); busy = true }
        compose.mainClock.advanceTimeBy(64)
        val bounds = compose.onNodeWithTag("surface").getBoundsInRoot()
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_RIGHT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_RIGHT, .8f))
        }
        compose.mainClock.advanceTimeBy(64)
        assertEquals(bounds, compose.onNodeWithTag("surface").getBoundsInRoot())
        compose.runOnIdle { input.backCompleted() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Receipt").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, commits); busy = false; motionAllowed = false }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_RIGHT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_RIGHT, .8f))
        }
        compose.mainClock.advanceTimeBy(64)
        assertEquals(bounds, compose.onNodeWithTag("surface").getBoundsInRoot())
        compose.runOnIdle { input.backCompleted() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Stock").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, commits) }
    }

    @Test fun localSelectionConsumesBackBeforeRootAndCancellationKeepsSelection() {
        val stack = mutableStateListOf<Screen>(Screen.Carts)
        var selected by mutableStateOf(true)
        var roots = 0
        lateinit var input: DirectNavigationEventInput
        compose.setContent {
            val owner = rememberNavigationEventDispatcherOwner(parent = null)
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                DisposableEffect(owner) {
                    input = DirectNavigationEventInput()
                    owner.navigationEventDispatcher.addInput(input)
                    onDispose { owner.navigationEventDispatcher.removeInput(input) }
                }
                BikepartTheme {
                    ShopNavigationDisplay(stack, onBack = { error("Root is not a stack pop") }, rootBack = { roots++ }) {
                        rememberShopLocalBackPreview(selected) { selected = false }
                        Text(if (selected) "Selected" else "Drafts")
                    }
                }
            }
        }
        compose.onNodeWithText("Selected").assertIsDisplayed()
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_LEFT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_LEFT, .6f))
            input.backCancelled()
        }
        compose.onNodeWithText("Selected").assertIsDisplayed()
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_RIGHT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_RIGHT, .6f))
            input.backCompleted()
        }
        compose.onNodeWithText("Drafts").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, roots); input.backCompleted() }
        compose.runOnIdle { assertEquals(1, roots) }
    }

    @Test fun fullscreenDialogOwnsBackWithoutPoppingUnderlyingRoute() {
        val stack = mutableStateListOf<Screen>(Screen.Stock, Screen.Detail)
        var dialog by mutableStateOf(true)
        var dismissals = 0
        var routePops = 0
        lateinit var input: DirectNavigationEventInput
        compose.setContent {
            BikepartTheme {
                ShopNavigationDisplay(stack, onBack = { routePops++; stack.removeLastOrNull() }) {
                    Text(it.toString())
                    if (dialog) ShopPredictiveDialog(
                        onDismissRequest = { dismissals++; dialog = false },
                        properties = DialogProperties(usePlatformDefaultWidth = false),
                    ) {
                        val owner = requireNotNull(LocalView.current.findViewTreeNavigationEventDispatcherOwner())
                        DisposableEffect(owner) {
                            input = DirectNavigationEventInput()
                            owner.navigationEventDispatcher.addInput(input)
                            onDispose { owner.navigationEventDispatcher.removeInput(input) }
                        }
                        Box(Modifier.fillMaxSize().testTag("dialog-surface")) { Text("Photo preview") }
                    }
                }
            }
        }
        compose.onNodeWithText("Photo preview").assertIsDisplayed()
        val original = compose.onNodeWithTag("dialog-surface").getBoundsInRoot()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_LEFT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_LEFT, .7f))
        }
        compose.mainClock.advanceTimeBy(64)
        val preview = compose.onNodeWithTag("dialog-surface").getBoundsInRoot()
        assertTrue("Fullscreen dialog should shrink during Back", preview.right - preview.left < original.right - original.left)
        compose.runOnIdle { input.backCancelled() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Photo preview").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, dismissals); assertEquals(0, routePops) }
        compose.runOnIdle { input.backCompleted() }
        compose.onNodeWithText("Photo preview").assertDoesNotExist()
        compose.onNodeWithText("Detail").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, dismissals); assertEquals(0, routePops) }
    }

}
