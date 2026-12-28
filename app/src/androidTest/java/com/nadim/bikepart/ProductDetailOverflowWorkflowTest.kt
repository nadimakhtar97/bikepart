package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class ProductDetailOverflowWorkflowTest : VerifiedActivityTest() {
    override val fixtureDatabase = "product-overflow-${UUID.randomUUID()}.db"
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label) or hasContentDescription(label)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun click(label: String) {
        await(label)
        compose.onNode((hasText(label) or hasContentDescription(label)) and hasClickAction()).performClick()
    }
    @Test fun productManagementLivesOnlyInOverflowAndArchiveCancelDoesNotWrite() {
        grantNotificationPermission()
        val title = "Synthetic brake pad assembly"
        val id = runBlocking { Shop.open(context, fixtureDatabase).use { shop ->
            shop.createProduct(title, shop.snapshot().categories.first().id, "Synthetic archive description", "0", "250")
        } }
        val before = runBlocking { Shop.open(context, fixtureDatabase).use { it.snapshot() } }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Stock"); click("Stock")
            compose.onNodeWithContentDescription("Search products").performTextReplacement(title)
            await(title); compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            await("More product actions")
            compose.onNodeWithText("Edit details").assertDoesNotExist()
            compose.onNodeWithText("Archive product").assertDoesNotExist()
            compose.onNodeWithText("Delete product").assertDoesNotExist()
            click("More product actions")
            compose.onNodeWithText("Edit details").assertIsDisplayed()
            compose.onNodeWithText("Create template from product").assertDoesNotExist()
            click("Archive product")
            await("Archive product?")
            compose.onNodeWithText("Requires zero stock and no drafts. Identity, details, stock history and receipts remain readable.").assertExists()
            assertEquals(before, runBlocking { Shop.open(context, fixtureDatabase).use { it.snapshot() } })
            click("Cancel")
            assertEquals(before, runBlocking { Shop.open(context, fixtureDatabase).use { it.snapshot() } })
            click("More product actions"); click("Archive product")
            compose.onNode(hasText("Archive product") and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(15_000) { runBlocking { Shop.open(context, fixtureDatabase).use { db -> db.snapshot().products.single { it.id == id }.archived } } }
            await("Inactive product")
            compose.onNodeWithText("Synthetic archive description").performScrollTo().assertExists()
            compose.onNodeWithContentDescription("More product actions").assertDoesNotExist()
        }
    }
    @Test fun actualMenuAndLifecycleDialogsHandleSystemLargeTextAndDarkTheme() {
        grantNotificationPermission()
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val oldScale = android.provider.Settings.System.getFloat(context.contentResolver, android.provider.Settings.System.FONT_SCALE, 1f)
        val title = "Synthetic motorcycle replacement bolt"
        val oldAppearance = runBlocking { Shop.open(context, fixtureDatabase).use { shop ->
            val old = shop.snapshot().appearance
            shop.createProduct(title, shop.snapshot().categories.first().id, "Retained product details", "1", "80")
            shop.setAppearance(com.nadim.bikepart.shop.Appearance.Dark)
            old
        } }
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        fun capture(label: String) {
            compose.waitForIdle(); instrumentation.waitForIdleSync(); android.os.SystemClock.sleep(400)
            val file = java.io.File(context.getExternalFilesDir(null), "product-overflow-system-$label.png")
            instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
                file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            shell("cp ${file.absolutePath} /data/local/tmp/product-overflow-system-$label.png")
        }
        try {
            shell("settings put system font_scale 2.0")
            ActivityScenario.launch(MainActivity::class.java).use {
                await("Stock"); click("Stock")
                compose.onNodeWithContentDescription("Search products").performTextReplacement(title)
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                await(title); compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
                await("More product actions")
                compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
                capture("details")
                click("More product actions")
                compose.onNodeWithText("Archive product").performScrollTo().assertIsDisplayed()
                capture("menu")
                compose.onNodeWithText("Archive product").performClick()
                await("Archive product?"); capture("archive"); click("Cancel")
                compose.clickProductDetailAction("Delete product")
                await("Delete product?"); capture("delete"); click("Cancel")
                compose.onNodeWithText("Stock correction history").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Archive unused product").assertDoesNotExist()
                compose.onNodeWithText("Product availability").assertDoesNotExist()
                capture("history")
            }
        } finally {
            shell("settings put system font_scale $oldScale")
            runBlocking { Shop.open(context, fixtureDatabase).use { it.setAppearance(oldAppearance) } }
        }
    }

}
