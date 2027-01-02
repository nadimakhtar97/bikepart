package com.nadim.bikepart

import dagger.hilt.android.testing.HiltAndroidTest
import android.content.Context
import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class SearchWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @org.junit.Before fun prepareStockSearch() = grantNotificationPermission()

    @Test fun homeSearchAndScanKeepTheSubmittedQuery() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val token = System.nanoTime().toString()
        val title = "Home search product $token"
        runBlocking {
            Shop.open(context).use { shop ->
                val category = shop.createCategory("Home search category $token")
                shop.createProduct(title, category, "", "1", "100")
            }
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
            context.packageName, android.Manifest.permission.CAMERA,
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val search = compose.onNodeWithContentDescription("Search products")
            compose.waitUntil(15_000) {
                compose.onAllNodesWithContentDescription("Search products").fetchSemanticsNodes().size == 1
            }
            search.performTextInput(token)
            compose.onNodeWithContentDescription("Scan stock")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("Scan Barcode").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Scan Barcode").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            search.assertTextContains(token).performClick()
            search.performImeAction()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("1 matching product").fetchSemanticsNodes().isNotEmpty()
            }
            search.assertTextContains(token)
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("1 piece", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("₹100", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

            search.performClick().assertIsFocused()
            compose.onNodeWithContentDescription("Finish editing search").performClick()
            search.assertIsNotFocused().assertTextContains(token)
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()

            scenario.recreate()
            search.assertTextContains(token)
            compose.onNodeWithText("Clear search and filters").performScrollTo().performClick()
            search.assert(
                SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.EditableText,
                    androidx.compose.ui.text.AnnotatedString(""),
                )
            )
        }
    }

    @Test fun staffSearchFilterSetAndClearThresholdsAcrossThemesAndLargeText() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val originalScale = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        val token = System.nanoTime().toString()
        val title = "Workshop flanged stainless bolt with a very long description $token"
        val categoryName = "Search parts $token"
        val makeName = "Workshop make $token"
        val locationName = "Workshop shelf $token"
        lateinit var id: String
        lateinit var sku: String
        val originalAppearance = runBlocking { Shop.open(context).use { shop ->
            val appearance = shop.snapshot().appearance
            val category = shop.createCategory(categoryName)
            val diameter = shop.createAttribute(category, "Diameter", AttributeType.Decimal, unit = "mm")
            val make = shop.createMake(makeName)
            val model = shop.createModel(make, "Touring")
            val location = shop.createLocation(locationName)
            val rearBin = shop.createLocation("X rear bin $token")
            val upperBin = shop.createLocation("Y upper bin $token")
            id = shop.createProduct(title, category, "Zinc special $token", "5", Long.MAX_VALUE.toString(),
                attributes = mapOf(diameter to AttributeValue.Decimal("008.00")), modelIds = setOf(model),
                locationIds = setOf(location, rearBin, upperBin))
            sku = shop.snapshot().products.single { it.id == id }.sku
            shop.createProduct("Empty companion $token", shop.createCategory("Other $token"), "Zinc special $token", "0", "80")
            appearance
        } }
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        fun await(text: String) {
            try { compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
            catch (failure: Throwable) { throw AssertionError("Waiting for $text\n" + compose.onAllNodes(isRoot()).onFirst().printToString(), failure) }
        }
        fun awaitSearch(label: String) {
            if (label == "Search products") {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() ||
                        compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty()
                }
                if (compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isEmpty()) {
                    compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
                }
            }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
            }
        }
        fun click(text: String) {
            val action = compose.onNode(hasText(text) and hasClickAction() and !hasSetTextAction())
            if (text == title) {
                val row = compose.onNodeWithText(text, useUnmergedTree = true)
                if (compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()) {
                    compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
                }
                row.performScrollTo()
            } else {
                action.performScrollTo()
            }
            action.performSemanticsAction(SemanticsActions.OnClick) { it() }
        }
        fun choose(label: String, choice: String) {
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            click("$label: Any")
            awaitSearch("Find $label")
            compose.onNodeWithContentDescription("Find $label").performTextInput(choice)
            compose.onNode(hasText(choice) and hasAnyAncestor(isDialog()) and hasClickAction() and !hasSetTextAction()).performClick()
        }
        fun capture(name: String) {
            val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
            instrumentation.uiAutomation.takeScreenshot().let { bitmap -> file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
            shell("cp ${file.absolutePath} /data/local/tmp/$name.png")
        }
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            for (scale in listOf(1f, 2f)) for (appearance in listOf(Appearance.Light, Appearance.Dark)) {
                scenario?.close()
                shell("settings put system font_scale $scale")
                runBlocking { Shop.open(context).use { it.setAppearance(appearance); it.setLowStockThreshold(id, "") } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                await("Stock"); compose.onNodeWithText("Stock").performClick()
                awaitSearch("Search products")
                val search = compose.onNodeWithContentDescription("Search products")
                search.performTextInput(token)
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                await("2 matching products")
                compose.onNodeWithText("All categories").assertDoesNotExist()
                compose.onNodeWithContentDescription("Scan stock").assertHasClickAction()
                for (label in listOf("All stock", "In stock", "Low stock", "Out of stock")) {
                    compose.onAllNodesWithText(label).onFirst().performScrollTo().assertIsDisplayed().assertHasClickAction()
                }
                click("Sort: Catalog order")
                compose.onNodeWithText("Catalog order").assertIsSelected()
                compose.onNodeWithText("Fewest pieces first").performClick()
                await("Sort: Fewest pieces first")
                await("2 matching products")
                val rows = compose.onAllNodes(hasClickAction() and hasText(token, substring = true) and !hasSetTextAction())
                rows.onFirst().assertTextContains("Empty companion $token")
                capture("search-controls-${appearance.name.lowercase()}-$scale")
                compose.onNodeWithText("More filters").performScrollTo().assertHeightIsAtLeast(48.dp)
                click("More filters")
                choose("Category", categoryName)
                click("Show results")
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Catalog filters").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithText("Category: $categoryName").performScrollTo().assertIsDisplayed()
                await("1 matching product")
                compose.onNodeWithText("Sort: Fewest pieces first").assertExists()
                click("More filters")
                compose.onNode(hasText("Category: $categoryName") and hasClickAction()).performScrollTo().performClick()
                click("Any Category")
                click("Show results")
                await("2 matching products")
                compose.onNodeWithText("Category: $categoryName").assertDoesNotExist()
                search.performScrollTo().performTextReplacement("$token 8.000")
                await("1 matching product")
                compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNodeWithText("Locations: $locationName · X rear bin $token + 1 more", useUnmergedTree = true)
                    .performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Fits: $makeName Touring", useUnmergedTree = true)
                    .performScrollTo().assertIsDisplayed()
                compose.onNodeWithText(sku, substring = true, useUnmergedTree = true).assertDoesNotExist()
                capture("search-row-${appearance.name.lowercase()}-$scale")
                click("More filters")
                choose("Category", categoryName)
                choose("Make", makeName)
                choose("Model", "$makeName · Touring")
                choose("Location", locationName)
                choose("Decimal field", "Diameter · mm · $categoryName")
                awaitSearch("Exact decimal value")
                compose.onNodeWithContentDescription("Exact decimal value").performTextInput("1e3")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                androidx.test.espresso.Espresso.pressBack()
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Catalog filters").fetchSemanticsNodes().isEmpty() }
                await("Enter a plain exact decimal, without grouping or exponent")
                click("More filters")
                awaitSearch("Exact decimal value")
                compose.onNodeWithContentDescription("Exact decimal value").performScrollTo().performTextReplacement("8.000")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                click("Show results")
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Catalog filters").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
                click(title)
                click("Low-stock alert")
                await("Low-stock threshold")
                await("Threshold: 1 piece")
                val threshold = compose.onNodeWithContentDescription("Low-stock threshold")
                val showsOne = SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.EditableText,
                    androidx.compose.ui.text.AnnotatedString("1"),
                )
                threshold.performScrollTo().assert(showsOne).performTextReplacement("-1")
                click("Save threshold"); await("Low-stock threshold must be a nonnegative whole number")
                compose.onNodeWithContentDescription("Low-stock threshold").performScrollTo().performTextReplacement("5")
                compose.onNodeWithText("Save threshold").performScrollTo().assertHeightIsAtLeast(48.dp)
                capture("threshold-keyboard-${appearance.name.lowercase()}-$scale")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                click("Save threshold")
                await("Threshold: 5 pieces")
                compose.onNodeWithText("Low stock").performScrollTo().assertIsDisplayed()
                capture("threshold-saved-${appearance.name.lowercase()}-$scale")
                compose.onNodeWithContentDescription("Back").performClick()
                await("Sort: Fewest pieces first")
                compose.onNodeWithContentDescription("Search products").assertTextContains("$token 8.000")
                // The summary combines all active filters in one text node.
                compose.onNode(
                    hasText("Category: $categoryName", substring = true) and
                        hasText("Make: $makeName", substring = true) and
                        hasText("Model: Touring", substring = true) and
                        hasText("Location: $locationName", substring = true) and
                        hasText("Diameter: 8.000", substring = true),
                ).performScrollTo().assertIsDisplayed()
                await("1 matching product")
                compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
                scenario.close()
                scenario = ActivityScenario.launch(MainActivity::class.java)
                await("Stock attention")
                compose.onNodeWithText("Low stock: ", substring = true).performScrollTo().performClick()
                awaitSearch("Search products")
                compose.onNodeWithContentDescription("Search products").performScrollTo().performTextInput(token)
                await("1 matching product")
                compose.onAllNodesWithText("Out of stock").onFirst().performScrollTo().performClick()
                await("1 matching product")
                // At double font scale the keyboard can hide the only row.
                // Scroll the lazy owner to the admitted result, not an uncomposed node.
                compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
                compose.onNodeWithText("Empty companion $token").assertIsDisplayed()
                compose.onNodeWithText("Home").performClick()
                compose.onNodeWithText("Low stock: ", substring = true).performScrollTo().performClick()
                awaitSearch("Search products")
                compose.onAllNodesWithText("Low stock").onFirst().assertIsSelected()
                compose.onNodeWithContentDescription("Search products").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
                compose.onNodeWithContentDescription("Search products").performScrollTo().performTextInput(token)
                await("1 matching product"); click(title)
                click("Low-stock alert")
                compose.onNodeWithContentDescription("Low-stock threshold").performScrollTo().performTextClearance()
                click("Save threshold"); await("Threshold: 1 piece")
                threshold.assert(showsOne)
                compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("Back") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("Back").performClick(); awaitSearch("Search products")
                click("Clear search and filters")
                compose.onNodeWithContentDescription("Search products").performScrollTo().performTextInput(token)
                compose.onAllNodesWithText("Out of stock").onFirst().performScrollTo().performClick()
                await("1 matching product")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
                compose.onNodeWithText("Empty companion $token").assertIsDisplayed()
                compose.onNodeWithText("₹80", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("0 pieces", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("No location assigned", useUnmergedTree = true).assertDoesNotExist()
                compose.onNodeWithText("Unknown fitment", useUnmergedTree = true).assertDoesNotExist()
                compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
                compose.onNodeWithContentDescription("Search products").performScrollTo().performTextReplacement("no-such-part-$token")
                await("0 matching products")
                await("No matching products")
                compose.onNodeWithText("No matching products").performScrollTo().assertIsDisplayed()
                capture("search-empty-${appearance.name.lowercase()}-$scale")
            }
            runBlocking { Shop.open(context).use { shop ->
                val product = shop.snapshot().products.single { it.id == id }
                assertNull(product.lowStockThreshold); assertEquals(5L, product.quantity)
            } }
        } finally {
            scenario?.close()
            shell("settings put system font_scale $originalScale")
            runBlocking { Shop.open(context).use { it.setAppearance(originalAppearance) } }
        }
    }
}
