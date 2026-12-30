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
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.ui.ShopApp
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

abstract class ProductTemplatesDisabledBase : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private var frame: ((String) -> Unit)? = null
    private fun snapshot() = runBlocking { Shop.open(context).use { it.snapshot() } }
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label) or hasContentDescription(label))
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun click(label: String) {
        val target = (hasText(label) or hasContentDescription(label)) and hasClickAction()
        compose.waitUntil(20_000) { compose.onAllNodes(target).fetchSemanticsNodes().size == 1 }
        val node = compose.onNode(target)
        if (label == "Save product") node.scrollProductSaveIntoView()
        else if (label !in listOf("More", "Home", "Back", "Manual search", "Scan stock", "More product actions")) node.performScrollTo()
        node.performClick()
    }
    @Test fun disabledTemplatesDoNotBlockNormalProductActions() {
        org.junit.Assume.assumeFalse("Normal disabled-feature build required", BuildConfig.PRODUCT_TEMPLATES_ENABLED)
        grantNotificationPermission()
        val token = System.nanoTime()
        val templateTitle = "Retained template $token"
        val productTitle = "Ordinary product $token"
        val alias = "000$token"
        lateinit var templateId: String
        lateinit var productId: String
        runBlocking { Shop.open(context).use { shop ->
            val category = shop.snapshot().categories.first().id
            templateId = shop.saveTemplate(CatalogDraft(templateTitle, category))
            shop.linkBarcode(alias, BarcodeTarget(BarcodeTargetKind.Template, templateId))
            productId = shop.createProduct(productTitle, category, "Ordinary product description", "2", "80")
        } }
        val before = snapshot()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { ShopApp(camera = { result, _ ->
                SideEffect { frame = result }; Text("Substituted camera transport")
            }) } }
            await("More"); click("More"); await("Shop")
            compose.onAllNodesWithText("Product templates").assertCountEquals(0)
            click("Home"); await("Scan stock"); click("Scan stock"); await("Substituted camera transport")
            click("Manual search"); await("Find catalog details")
            compose.onNodeWithContentDescription("Search products manually").performTextInput(templateTitle)
            compose.onAllNodesWithContentDescription("Use template: $templateTitle").assertCountEquals(0)
            compose.onNodeWithContentDescription("Search products manually").performTextReplacement(productTitle)
            compose.onNode(hasText(productTitle) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            await("Ordinary product description"); click("More product actions")
            compose.onAllNodesWithText("Create template from product").assertCountEquals(0)
            click("Copy catalog details"); await("Title (required)")
            compose.onNodeWithText("Title (required)").assertTextContains(productTitle)
            compose.onNodeWithText("Title (required)").performTextReplacement("Copied product $token")
            compose.onNodeWithText("Opening stock (pieces)").performScrollTo().performTextReplacement("1")
            compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().performTextReplacement("90")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            click("Save product"); await("Product details")
            compose.waitUntil(20_000) { snapshot().products.any { it.title == "Copied product $token" } }
            assertEquals(1L, snapshot().products.single { it.title == "Copied product $token" }.quantity)
            assertEquals(90L, snapshot().products.single { it.title == "Copied product $token" }.priceRupees)
            assertEquals(before.templates, snapshot().templates)
            assertEquals(before.products.single { it.id == productId }, snapshot().products.single { it.id == productId })
        }
        val afterProduct = snapshot()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { ShopApp(camera = { result, _ ->
                SideEffect { frame = result }; Text("Substituted camera transport")
            }) } }
            await("Scan stock"); click("Scan stock"); await("Substituted camera transport")
            compose.runOnIdle { requireNotNull(frame)(ItemQr.template(before.datasetId, templateId)) }
            await("Product templates are currently disabled. Use manual search or scan a product.")
            compose.onAllNodesWithText("Use template details").assertCountEquals(0)
            click("Resume scanning"); await("Substituted camera transport")
            compose.runOnIdle { requireNotNull(frame)(alias) }
            await("Product templates are currently disabled. Use manual search or scan a product.")
            click("Link barcode")
            compose.onNodeWithContentDescription("Find barcode target").performTextInput(templateTitle)
            await("No active products found. Use manual search to find or create a product first.")
            compose.onAllNodesWithText("Template: $templateTitle").assertCountEquals(0)
            compose.onAllNodesWithText("Confirm reassignment").assertCountEquals(0)
            compose.onNodeWithContentDescription("Find barcode target").performTextReplacement(productTitle)
            click("Product: $productTitle"); await("Confirm reassignment")
            click("Cancel barcode link"); assertEquals(afterProduct, snapshot())
            click("Resume scanning"); await("Substituted camera transport")
            compose.runOnIdle { requireNotNull(frame)(ItemQr.product(before.datasetId, productId)) }
            await("Open existing"); click("Open existing"); await("Ordinary product description")
            assertEquals(afterProduct, snapshot())
        }
    }
}

@HiltAndroidTest
class ProductTemplatesDisabledWorkflowTest : ProductTemplatesDisabledBase()

@HiltAndroidTest
class ProductTemplatesDisabledStaffWorkflowTest : ProductTemplatesDisabledBase() {
    override fun fixtureMembership(uid: String) = ShopMembership(uid, ShopRole.Staff,
        setOf(ShopPermission.EditProducts, ShopPermission.ReceiveStock))
}
