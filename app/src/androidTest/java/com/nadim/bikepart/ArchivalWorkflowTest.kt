package com.nadim.bikepart

import android.content.Context
import android.provider.Settings
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Shop
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class ArchivalWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()

    private fun awaitSearch(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
    }
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun await(text: String) { compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
    private fun click(text: String) {
        val matcher = (hasText(text) or hasContentDescription(text)) and hasClickAction() and !hasSetTextAction()
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onNode(matcher)
        if (text in listOf("Stock", "More", "Back")) node.performClick() else node.performScrollTo().performClick()
    }

    @Test fun archivalRemainsReadableAcrossThemesAndLargeText() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val originalScale = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        val originalAppearance = runBlocking { Shop.open(context).use { it.snapshot().appearance } }
        val title = "Stainless motorcycle flanged bolt with an exceptionally long archived title ${System.nanoTime()}"
        val product = runBlocking { Shop.open(context).use { shop ->
            shop.createProduct(title, shop.snapshot().categories.first().id, "Retained archived description", "0", Long.MAX_VALUE.toString())
        } }
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        fun capture(name: String) {
            compose.waitForIdle(); android.os.SystemClock.sleep(300); instrumentation.waitForIdleSync()
            val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
            instrumentation.uiAutomation.takeScreenshot().let { bitmap -> file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
            shell("cp ${file.absolutePath} /data/local/tmp/$name.png")
        }
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            runBlocking { Shop.open(context).use { it.archiveProduct(product) } }
            for (scale in listOf(1f, 2f)) for (mode in listOf(Appearance.Light, Appearance.Dark)) {
                scenario?.close(); shell("settings put system font_scale $scale")
                runBlocking { Shop.open(context).use { it.setAppearance(mode) } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                await("More"); click("More"); click("Inactive products")
                awaitSearch("Search inactive products")
                compose.onNodeWithContentDescription("Search inactive products").performTextReplacement("No archived match ${System.nanoTime()}")
                compose.onNodeWithText("No matching inactive products").performScrollTo().assertIsDisplayed()
                capture("archive-empty-${mode.name}-$scale")
                compose.onNodeWithContentDescription("Search inactive products").performTextReplacement(title)
                compose.onNode(hasText(title) and !hasSetTextAction()).performScrollTo().assertIsDisplayed()
                capture("archive-list-${mode.name}-$scale")
                click(title); await("Inactive product")
                capture("archive-detail-${mode.name}-$scale")
                compose.onNodeWithText("Selling price: ₹92,23,37,20,36,85,47,75,807").performScrollTo().assertIsDisplayed()
                capture("archive-price-${mode.name}-$scale")
                compose.onNodeWithText("Retained archived description").performScrollTo().assertIsDisplayed()
                compose.onAllNodesWithText("SKU:", substring = true, useUnmergedTree = true)
                    .assertCountEquals(0)
                compose.onNodeWithText("Edit details").assertDoesNotExist()
                click("Preview product labels"); await("Label copies")
                click("Back"); await("Inactive product")
            }
        } finally {
            scenario?.close(); shell("settings put system font_scale $originalScale")
            runBlocking { Shop.open(context).use { it.setAppearance(originalAppearance) } }
        }
    }

    @Test fun staffSeeStockBlockerAndReopenArchivedDetailsAndHistory() {
        val title = "Archival bolt ${System.nanoTime()}"
        val product = runBlocking { Shop.open(context).use { shop ->
            shop.createProduct(title, shop.snapshot().categories.first().id, "Original archival detail", "1", "80")
        } }
        var scenario: ActivityScenario<MainActivity>? = ActivityScenario.launch(MainActivity::class.java)
        try {
            await("Stock"); click("Stock")
            compose.onNodeWithContentDescription("Search products").performTextReplacement(title)
            await(title); click(title)
            compose.confirmProductLifecycleAction("Archive product")
            await("Cannot archive while stock remains. Stock must be zero.")
            runBlocking { Shop.open(context).use { shop ->
                val id = shop.createCart()
                shop.addCartProduct(id, 0, product, "1")
                shop.correctStock("archive-ui-$product", product, CorrectionKind.PhysicalCount, "0", "No pieces remain")
            } }
            compose.confirmProductLifecycleAction("Archive product"); await("Inactive product")
            compose.onNodeWithText("Edit details").assertDoesNotExist()
            compose.onNodeWithText("Archive product").assertDoesNotExist()
            compose.onNodeWithText("Original archival detail").performScrollTo().assertIsDisplayed()
            scenario!!.recreate(); await("Inactive product")
            click("Back"); click("Stock")
            compose.onNodeWithText(title).assertDoesNotExist()
            scenario!!.close(); scenario = ActivityScenario.launch(MainActivity::class.java)
            await("More"); click("More"); click("Inactive products"); await(title); click(title)
            await("Inactive product")
            click("Stock correction history")
            compose.onNodeWithText("No pieces remain", substring = true).performScrollTo().assertIsDisplayed()
            runBlocking { Shop.open(context).use { assertTrue(it.snapshot().products.single { row -> row.id == product }.archived) } }
        } finally {
            scenario?.close()
            runBlocking { Shop.open(context).use { shop ->
                shop.snapshot().carts.filter { it.stockReductions.containsKey(product) }
                    .forEach { shop.discardCart(it.id, it.editVersion) }
            } }
        }
    }
}
