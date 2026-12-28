package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.Shop
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class CategoryInactiveWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun snapshot() = runBlocking { Shop.open(context).use { it.snapshot() } }
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label) or hasContentDescription(label))
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun click(label: String, dialog: Boolean = false) {
        val matching = (hasText(label) or hasContentDescription(label)) and hasClickAction()
        val target = if (dialog) matching and hasAnyAncestor(isDialog()) else matching
        compose.waitUntil(20_000) { compose.onAllNodes(target).fetchSemanticsNodes().size == 1 }
        val node = compose.onNode(target)
        if (!dialog && label != "More") node.performScrollTo()
        node.performClick()
    }

    @Test fun categoryRetirementRequiresConfirmationAndRetainsSavedValues() {
        grantNotificationPermission()
        val token = System.nanoTime()
        val categoryName = "Synthetic category $token"
        lateinit var field: String
        lateinit var front: String
        lateinit var back: String
        lateinit var product: String
        runBlocking { Shop.open(context).use { shop ->
            val category = shop.createCategory(categoryName)
            field = shop.createAttribute(category, "Position", AttributeType.SingleChoice, required = true)
            front = shop.createOption(field, "Front")
            back = shop.createOption(field, "Back")
            product = shop.createProduct("Synthetic pad $token", category, "", "1", "80",
                attributes = mapOf(field to AttributeValue.Choices(setOf(front))))
        } }
        val before = snapshot()
        val noChoiceWarning = "No active options. New products in this category cannot be saved until you add an option or make this field optional or inactive."
        val lastChoiceWarning = "This is the last active option. New products in this category cannot be saved until you add an option or make this field optional or inactive."
        ActivityScenario.launch(MainActivity::class.java).use {
            await("More"); click("More"); click("Manage categories and fields")
            click(categoryName); await("Category details")
            click("Front")
            compose.onNodeWithText("Mark Front inactive?").assertIsDisplayed()
            compose.onNodeWithText("Saved option values stay on existing products. This option will no longer be available for new selections.").assertIsDisplayed()
            compose.onAllNodesWithText(lastChoiceWarning).assertCountEquals(0)
            assertEquals(before, snapshot())
            click("Cancel", dialog = true); assertEquals(before, snapshot())
            click("Front"); click("Mark inactive", dialog = true)
            compose.waitUntil(20_000) { snapshot().options.single { it.id == front }.retired }
            val first = snapshot()
            assertEquals(before.products.single { it.id == product }, first.products.single { it.id == product })
            assertEquals(before.revision + 1, first.revision)
            click("Mark Back inactive")
            compose.onNodeWithText("Mark Back inactive?").assertIsDisplayed()
            compose.onNodeWithText(lastChoiceWarning).assertIsDisplayed()
            click("Cancel", dialog = true); assertEquals(first, snapshot())
            click("Mark Back inactive"); click("Mark inactive", dialog = true)
            compose.waitUntil(20_000) { snapshot().options.single { it.id == back }.retired }
            await(noChoiceWarning)
            compose.onNodeWithText(noChoiceWarning).performScrollTo().assertIsDisplayed()
            val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            val screenshot = java.io.File(context.getExternalFilesDir(null), "category-required-no-options.png")
            instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
                screenshot.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            instrumentation.uiAutomation.executeShellCommand("cp ${screenshot.absolutePath} /data/local/tmp/category-required-no-options.png")
                .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
            val second = snapshot()
            assertEquals(first.revision + 1, second.revision)
            assertEquals(before.products.single { it.id == product }, second.products.single { it.id == product })
            click("Mark field inactive")
            compose.onNodeWithText("Mark Position inactive?").assertIsDisplayed()
            compose.onNodeWithText("Saved field values stay on existing products. This field will no longer be available for new entries.").assertIsDisplayed()
            click("Cancel", dialog = true); assertEquals(second, snapshot())
            click("Mark field inactive"); click("Mark inactive", dialog = true)
            compose.waitUntil(20_000) { snapshot().attributes.single { it.id == field }.retired }
            compose.onAllNodesWithText(noChoiceWarning).assertCountEquals(0)
            val after = snapshot()
            assertEquals(second.revision + 1, after.revision)
            assertEquals(before.products.single { it.id == product }, after.products.single { it.id == product })
        }
    }
}
