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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.ShopNavigationDisplay
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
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
}
