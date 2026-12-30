package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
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

class ShopReducedMotionDeviceTest {
    // Same framework context used by Android when animator duration scale is zero.
    @get:Rule val compose = createComposeRule(effectContext = object : MotionDurationScale {
        override val scaleFactor = 0f
    })

    @Test fun reducedMotionDoesNotPreviewButStillCancelsAndCommits() {
        val stack = mutableStateListOf<Screen>(Screen.Stock, Screen.Edit)
        var commits = 0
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
                    ShopNavigationDisplay(stack, onBack = { commits++; stack.removeLastOrNull() },
                        modifier = Modifier.fillMaxSize()) { screen ->
                        Box(Modifier.fillMaxSize().testTag("surface")) { Text(screen.toString()) }
                    }
                }
            }
        }
        compose.onNodeWithText("Edit").assertIsDisplayed()
        val original = compose.onNodeWithTag("surface").getBoundsInRoot()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_LEFT, 0f))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_LEFT, .8f))
        }
        compose.mainClock.advanceTimeBy(80)
        assertEquals(original, compose.onNodeWithTag("surface").getBoundsInRoot())
        compose.runOnIdle { input.backCancelled() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Edit").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, commits)
            input.backCompleted()
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Stock").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, commits) }
    }
}
