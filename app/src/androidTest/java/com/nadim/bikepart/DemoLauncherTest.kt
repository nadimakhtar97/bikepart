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

    private fun verifyDemoBuilds() = with(compose) {
        onNodeWithText("PR Test Builds").performScrollTo().assertIsDisplayed()
        onNodeWithText("Sign in with Google").assertDoesNotExist()
        onNodeWithText("Check build").assertIsNotEnabled()
        onNodeWithContentDescription("Pull request number").performScrollTo().performTextInput("251")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        onNodeWithText("Check build").performScrollTo().assertIsEnabled()
        onNodeWithText("Open PR checks in GitHub").performScrollTo().assertIsDisplayed()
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
            compose.onNodeWithText("More").performClick()
            verifyDemoBuilds()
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

    @Test fun salesTabsKeepSearchAcrossRecreationAndReceiptBack() {
        shopSession.setTestAccess(com.nadim.bikepart.sync.ShopAccess())
        val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        ActivityScenario.launch<android.app.Activity>(intent).use { scenario ->
            compose.onNodeWithText("Open demo shop").performClick()
            await("Quick actions")
            compose.onNode(hasText("Sales") and hasClickAction()).performClick()
            await("Drafts")
            compose.onNodeWithText("Drafts").assertIsSelected()
            compose.onNodeWithText("Completed").performClick()
            compose.onNode(hasText("Sales") and hasClickAction()).assertIsSelected()
            compose.onNodeWithText("New sale").assertDoesNotExist()
            val search = compose.onNodeWithContentDescription("Search receipts or customer")
            search.performTextInput("cash")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNodeWithText("Completed").performClick()
            compose.onNodeWithText("Drafts").performClick()
            compose.onNodeWithText("Completed").performClick()
            search.assertTextContains("cash")
            scenario.recreate()
            await("Completed")
            compose.onNodeWithText("Completed").assertIsSelected()
            search.assertTextContains("cash")
            await("cash customer")
            compose.onNodeWithText("cash customer", substring = true).performScrollTo().performClick()
            await("Receipt saved on this phone")
            androidx.test.espresso.Espresso.pressBack()
            await("Completed")
            compose.onNodeWithText("Completed").assertIsSelected()
            search.assertTextContains("cash")
        }
    }

    @Test fun adminToolsUseOnlySampleStockAndMedia() {
        shopSession.setTestAccess(com.nadim.bikepart.sync.ShopAccess())
        val auth = FirebaseAuth.getInstance()
        assertNull(auth.currentUser)
        val before = runBlocking { Shop.open(context).use { it.snapshot() to it.salesForTest() } }
        val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        ActivityScenario.launch<android.app.Activity>(intent).use {
            verifyAdminTools()
        }
        assertNull(auth.currentUser)
        assertEquals(before, runBlocking { Shop.open(context).use { it.snapshot() to it.salesForTest() } })
    }

    private fun verifyAdminTools() = with(compose) {
        onNodeWithText("Admin").performClick()
        onNodeWithText("Open demo shop").performClick()
        await("Offline demo · Admin")
        onNodeWithText("Fitment and locations").performScrollTo().performClick()
        await("Road 125")
        onNodeWithContentDescription("Back").performClick()
        onNodeWithText("Categories").performScrollTo().performClick()
        onNodeWithText("Category name").performScrollTo().performTextReplacement("Demo gears")
        onNodeWithText("Add category").performScrollTo().performClick()
        val category = hasText("Demo gears") and hasClickAction() and isEnabled() and !hasSetTextAction()
        waitUntil(15_000) { onAllNodes(category).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Demo gears").performScrollTo().performClick()
        await("Category details")
        onNodeWithContentDescription("Back").performClick()
        onNodeWithContentDescription("Back").performClick()
        onNodeWithText("New product").performScrollTo().performClick()
        onNodeWithText("Use sample image").performScrollTo().performClick()
        onNodeWithText("Buying price (whole rupees)").performScrollTo().performTextReplacement("80")
        onNodeWithText("Title (required)").performScrollTo().performTextReplacement("Demo sprocket")
        onNodeWithText("Search categories").performScrollTo().performClick()
        onNodeWithContentDescription("Search categories").performTextInput("gears")
        onNodeWithText("Demo gears").performClick()
        onNodeWithText("Manage Demo", substring = true).performScrollTo().performClick()
        await("Category details")
        onNodeWithContentDescription("Back").performClick()
        onNodeWithText("Demo sprocket").assertExists()
        onNodeWithText("Opening stock (pieces)").performScrollTo().performTextReplacement("3")
        onNodeWithText("Selling price (whole rupees)").performScrollTo().performTextReplacement("120")
        onNodeWithText("Assigned fitment").performScrollTo().performClick()
        onNodeWithText("Search motorcycle makes").performScrollTo().performClick()
        onNodeWithText(" Motorcycles", substring = true).performClick()
        onNodeWithText("Search models").performScrollTo().performClick()
        onNodeWithText("Road 125").performClick()
        onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
        await("Current stock: 3 pieces")
        onNodeWithText("Sample image for this visit").assertExists()
        onNodeWithText("Edit details").performScrollTo().performClick()
        onNodeWithText("Road 125", substring = true).assertExists()
        onNodeWithText("Buying price (whole rupees)").assertTextContains("80")
        onNodeWithText("Use sample image").assertIsSelected()
        onNodeWithText("Title (required)").performScrollTo().performTextReplacement("Demo sprocket XL")
        onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
        await("Demo sprocket XL")
        await("Current stock: 3 pieces")
        onNodeWithText("Receive stock").performScrollTo().performClick()
        onNodeWithText("Received pieces").performScrollTo().performTextReplacement("2")
        onNodeWithText("Save arrival").performScrollTo().performClick()
        await("Current stock: 5 pieces")
        onNodeWithText("Physical count").performScrollTo().performClick()
        onNodeWithText("Counted pieces").performScrollTo().performTextReplacement("4")
        onNodeWithText("Reason").performScrollTo().performTextReplacement("Demo recount")
        onNodeWithText("Save correction").performScrollTo().performClick()
        await("Current stock: 4 pieces")
        onNodeWithContentDescription("Back").performClick()
        onNodeWithText("More").performScrollTo().performClick()
        onNodeWithText("Appearance").assertExists()
        verifyDemoBuilds()
        onNodeWithContentDescription("Back").performScrollTo().performClick()
        onNodeWithText("Exit demo").performClick()
        await("Open demo shop")
    }
}
