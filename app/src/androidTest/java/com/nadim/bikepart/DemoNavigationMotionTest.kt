package com.nadim.bikepart

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Debug Demo uses the same Navigation 3 motion boundary as the shop, but only
 * synthetic Room sample data. No account, network, or live workspace. */
@HiltAndroidTest
class DemoNavigationMotionTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun sameTabSearchAndDetailsBackStayContinuous() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        ActivityScenario.launch<Activity>(intent).use { scenario ->
            compose.onNodeWithText("Open demo shop").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Quick actions").fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            val search = compose.onNodeWithContentDescription("Search products")
            search.performTextInput("brake")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            search.assertTextContains("brake")
            compose.onNodeWithText("brake pads", substring = true).performScrollTo().performClick()
            compose.onAllNodesWithText("Product details").onFirst().assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            search.assertTextContains("brake")
            compose.onNodeWithText("brake pads", substring = true).performScrollTo().performClick()
            androidx.test.espresso.Espresso.pressBack()
            search.assertTextContains("brake")
            scenario.recreate()
            search.assertTextContains("brake")
        }
    }
    @Test fun realSystemEdgeGestureCancelsAndCommitsWithoutLosingStockSearch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val navMode = context.resources.getIdentifier("config_navBarInteractionMode", "integer", "android")
        assumeTrue("Requires an emulator/device in gesture navigation mode",
            navMode != 0 && context.resources.getInteger(navMode) == 2)
        val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        ActivityScenario.launch<Activity>(intent).use { scenario ->
            compose.onNodeWithText("Open demo shop").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Quick actions").fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            val search = compose.onNodeWithContentDescription("Search products")
            search.performTextInput("brake")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNodeWithText("brake pads", substring = true).performScrollTo().performClick()
            compose.onAllNodesWithText("Product details").onFirst().assertIsDisplayed()
            var width = 0
            var height = 0
            scenario.onActivity { activity ->
                val display = activity.windowManager.currentWindowMetrics.bounds
                width = display.width()
                height = display.height()
            }
            val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            fun gesture(fromRight: Boolean, cancel: Boolean) {
                val startX = if (fromRight) width - 2f else 2f
                val direction = if (fromRight) -1 else 1
                val y = height * .52f
                val down = SystemClock.uptimeMillis()
                fun send(action: Int, x: Float) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
                }
                send(MotionEvent.ACTION_DOWN, startX)
                repeat(12) { index ->
                    SystemClock.sleep(24)
                    send(MotionEvent.ACTION_MOVE, startX + direction * width * .32f * (index + 1) / 12f)
                }
                SystemClock.sleep(80)
                send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, startX + direction * width * .32f)
            }
            gesture(fromRight = false, cancel = true)
            compose.onAllNodesWithText("Product details").onFirst().assertIsDisplayed()
            gesture(fromRight = true, cancel = false)
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Search products").fetchSemanticsNodes().isNotEmpty() }
            search.assertTextContains("brake")
        }
    }

}
