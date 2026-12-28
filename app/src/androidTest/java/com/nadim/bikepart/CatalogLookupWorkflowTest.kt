package com.nadim.bikepart

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.ui.ShopApp
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class CatalogLookupWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private var frame: ((String) -> Unit)? = null
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label) or hasContentDescription(label))
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun click(label: String) {
        val target = (hasText(label) or hasContentDescription(label)) and hasClickAction()
        compose.waitUntil(20_000) { compose.onAllNodes(target).fetchSemanticsNodes().size == 1 }
        val node = compose.onNode(target)
        if (label !in listOf("Back", "Manual search")) node.performScrollTo()
        node.performClick()
    }
    private fun snapshot() = runBlocking { Shop.open(context).use { it.snapshot() } }

    @Test fun lookupHasNoContinueButtonAndPreservesNavigationAndSelection() {
        grantNotificationPermission()
        val productTitle = "Lookup sample nut ${System.nanoTime()}"
        val templateTitle = "Lookup sample template ${System.nanoTime()}"
        runBlocking { Shop.open(context).use { shop ->
            val category = shop.snapshot().categories.first().id
            shop.createProduct(productTitle, category, "Synthetic lookup description", "2", "80")
            shop.saveTemplate(CatalogDraft(templateTitle, category))
        } }
        val before = snapshot()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { ShopApp(camera = { result, _ ->
                SideEffect { frame = result }
                Text("Substituted camera transport")
            }) } }
            await("Scan stock")
            compose.onNodeWithContentDescription("Scan stock").performClick()
            await("Substituted camera transport")
            click("Manual search"); await("Find catalog details")
            compose.onAllNodesWithText("Continue new product").assertCountEquals(0)
            compose.onNodeWithContentDescription("Search products manually").assertIsDisplayed()
            compose.onNodeWithContentDescription("Scan catalog details").assertIsDisplayed()
            click("Back"); await("Scan Barcode")
            click("Back"); await("Add product")
            click("Add product"); await("Title (required)")
            click("Back"); await("Scan stock")
            assertEquals(before, snapshot())
            compose.onNodeWithContentDescription("Scan stock").performClick()
            await("Substituted camera transport")
            click("Manual search"); await("Find catalog details")
            compose.onNodeWithContentDescription("Search products manually").performTextInput(productTitle)
            compose.onNode(hasText(productTitle) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            await("Synthetic lookup description")
            assertEquals(before, snapshot())
            click("Back"); await("Find catalog details")
            compose.onNodeWithContentDescription("Search products manually").performTextReplacement(templateTitle)
            if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) {
                click("Use template: $templateTitle"); await("Title (required)")
                compose.onNodeWithText("Title (required)").assertTextContains(templateTitle)
            } else {
                compose.onNodeWithText("No matching products").assertExists()
                compose.onAllNodesWithContentDescription("Use template: $templateTitle").assertCountEquals(0)
            }
            assertEquals(before, snapshot())
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { ShopApp(camera = { result, _ ->
                SideEffect { frame = result }
                Text("Substituted camera transport")
            }) } }
            await("Scan stock")
            compose.onNodeWithContentDescription("Scan stock").performClick()
            await("Substituted camera transport")
            click("Manual search"); await("Find catalog details")
            compose.onNodeWithContentDescription("Scan catalog details").performClick()
            await("Substituted camera transport")
            val product = before.products.single { it.title == productTitle }
            compose.runOnIdle { requireNotNull(frame)(ItemQr.product(before.datasetId, product.id)) }
            await("Open existing"); click("Open existing"); await("Synthetic lookup description")
            assertEquals(before, snapshot())
        }
    }
}
