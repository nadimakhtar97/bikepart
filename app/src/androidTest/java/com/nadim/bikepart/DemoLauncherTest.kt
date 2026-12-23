package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.shop.Shop
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class DemoLauncherTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun await(label: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun emulatorOptionStillRequiresSignIn() {
        assertNull("Use a fresh signed-out Debug install", FirebaseAuth.getInstance().currentUser)
        shopSession.setTestAccess(com.nadim.bikepart.sync.ShopAccess())
        val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        ActivityScenario.launch<android.app.Activity>(intent).use {
            compose.onNodeWithText("Open emulator mode").performClick()
            await("Sign in with Google")
            compose.onNodeWithText("Sign in with Google").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Quick actions").assertDoesNotExist()
            androidx.test.espresso.Espresso.pressBack()
            await("Open demo shop")
        }
    }

    @Test fun signedOutLauncherKeepsSalesAndStockInTheDemo() {
        shopSession.setTestAccess(com.nadim.bikepart.sync.ShopAccess())
        val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        assertEquals("com.nadim.bikepart.demo.DemoLauncherActivity", intent.component?.className)
        val auth = FirebaseAuth.getInstance()
        assertNull("Use a fresh signed-out Debug install", auth.currentUser)
        val before = runBlocking { Shop.open(context).use { it.snapshot() to it.salesForTest() } }
        ActivityScenario.launch<android.app.Activity>(intent).use { scenario ->
            compose.onNodeWithText("Sign in with Google").assertDoesNotExist()
            compose.onNodeWithText("Open demo shop").performClick()
            await("Quick actions")
            compose.onNodeWithText("Offline demo · Staff").assertIsDisplayed()
            compose.onNodeWithText("Stock").performClick()
            compose.onNodeWithContentDescription("Search products").performTextInput("brake")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            await("brake pads")
            compose.onNodeWithText("brake pads", substring = true).performScrollTo().performClick()
            await("Product details")
            compose.onNodeWithText("Edit details").assertDoesNotExist()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithContentDescription("Search products").assertTextContains("brake")
            compose.onNode(hasText("Sales") and hasClickAction()).performClick()
            compose.onNodeWithText("pending customer", substring = true).performScrollTo().performClick()
            compose.onNodeWithText("Checkout").performClick()
            compose.onNodeWithText("Exact amount").performScrollTo().performClick()
            compose.onNodeWithText("Complete cash sale").performScrollTo().performClick()
            await("Receipt saved on this phone")
            scenario.recreate()
            await("Receipt saved on this phone")
            compose.onNodeWithText("Exit demo").performClick()
            await("Open demo shop")
            compose.onNodeWithText("Open demo shop").performClick()
            await("Quick actions")
            compose.onNode(hasText("Sales") and hasClickAction()).performClick()
            compose.onNodeWithText("pending customer", substring = true).assertExists()
        }
        assertNull(auth.currentUser)
        assertEquals(before, runBlocking { Shop.open(context).use { it.snapshot() to it.salesForTest() } })
    }
}
