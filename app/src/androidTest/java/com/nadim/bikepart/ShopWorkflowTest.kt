package com.nadim.bikepart

import android.content.Context
import android.provider.Settings
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class ShopWorkflowTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var scenario: ActivityScenario<MainActivity>
    @Before fun launchApp() { scenario = ActivityScenario.launch(MainActivity::class.java) }
    @After fun closeApp() { scenario.close() }

    @Test fun addingAndRetiringLocationUpdatesTheOpenScreen() {
        val name = "Test shelf ${System.nanoTime()}"
        compose.waitUntil(15_000) { compose.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("More") and hasClickAction()).performClick()
        compose.onNodeWithText("Manage fitment and locations").performScrollTo().performClick()
        val add = compose.onNode(hasText("Add location") and hasClickAction())
        add.performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNode(hasText("Add location") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()

        val retire = "Mark option inactive: $name"
        compose.waitUntil(5_000) { compose.onAllNodesWithText(retire).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(retire).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("$name (inactive)").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(retire).assertDoesNotExist()
    }

    @Test fun stockCorrectionsValidatePersistAndRemainUsableAcrossAppearances() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val originalScale = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        var originalAppearance = com.nadim.bikepart.shop.Appearance.System
        val title = "Stock correction workshop bolt with a long descriptive product title " + System.nanoTime()
        var productId = ""
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        fun await(text: String) {
            try { compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
            catch (failure: AssertionError) { throw AssertionError("Waiting for $text\n" + compose.onRoot().printToString(), failure) }
        }
        fun scrollToDisplayed(text: String): SemanticsNodeInteraction {
            val node = compose.onNodeWithText(text)
            // Keyboard insets can still be animating after text input. Scroll against
            // the settled viewport before asserting that the actual target is visible.
            compose.waitUntil(5_000) {
                if (text == "Save product") node.scrollProductSaveIntoView() else node.performScrollTo()
                node.isDisplayed()
            }
            return node
        }
        fun click(text: String) {
            scrollToDisplayed(text).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
        }
        fun capture(name: String) {
            val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
            instrumentation.uiAutomation.takeScreenshot().let { bitmap -> file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
            shell("cp ${file.absolutePath} /data/local/tmp/$name.png")
        }
        kotlinx.coroutines.runBlocking { com.nadim.bikepart.shop.Shop.open(context).use {
            originalAppearance = it.snapshot().appearance
            productId = it.createProduct(title, it.snapshot().categories.first().id, "", "12", Long.MAX_VALUE.toString())
        } }
        try {
            for (scale in listOf(1f, 2f)) for (mode in listOf(com.nadim.bikepart.shop.Appearance.Light, com.nadim.bikepart.shop.Appearance.Dark)) {
                scenario.close()
                shell("settings put system font_scale $scale")
                kotlinx.coroutines.runBlocking { com.nadim.bikepart.shop.Shop.open(context).use { it.setAppearance(mode) } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                await("Stock")
                compose.onNodeWithText("Stock").performClick()
                await(title); click(title)
                compose.onNodeWithText("₹92,23,37,20,36,85,47,75,807").performScrollTo().assertIsDisplayed()
                click("Correct stock")
                click("Record physical count")
                click("Save correction")
                await("Correction quantity must be a nonnegative whole number")
                compose.onNodeWithText("Counted pieces").performScrollTo().performTextInput("12")
                click("Save correction")
                await("Explain why this stock correction is needed")
                compose.onNodeWithText("Reason").performScrollTo().performTextInput("All shelves counted and unchanged")
                capture("correction-keyboard-${mode.name.lowercase()}-$scale")
                scrollToDisplayed("Save correction").assertHeightIsAtLeast(48.dp)
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                scenario.recreate()
                compose.onNodeWithText("Reason").performScrollTo().assertTextContains("All shelves counted and unchanged")
                compose.onNodeWithText("Save correction").performScrollTo()
                capture("correction-${mode.name.lowercase()}-$scale")
                click("Save correction")
                await("Stock correction history")
                val collapsed = hasText("Stock correction history") and SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Collapsed",
                )
                if (compose.onAllNodes(collapsed).fetchSemanticsNodes().isNotEmpty()) {
                    compose.onNode(collapsed).performScrollTo().performClick()
                }
                await("No stock change · counted 12 pieces")
                compose.onAllNodesWithText("No stock change · counted 12 pieces").onFirst().performScrollTo().assertIsDisplayed()
                capture("correction-history-${mode.name.lowercase()}-$scale")
            }
            for (kind in listOf("damage", "loss")) {
                click("Correct stock")
                click("Record $kind")
                compose.onNodeWithText("Pieces to remove").performTextInput("0")
                compose.onNodeWithText("Reason").performTextInput("Workshop $kind")
                click("Save correction"); await("Enter a positive whole quantity to remove")
                compose.onNodeWithText("Pieces to remove").performScrollTo().performTextReplacement("2")
                click("Save correction"); await("Stock correction history")
            }
            compose.onNodeWithText("8 pieces").performScrollTo().assertIsDisplayed()
            compose.onNode(hasText("12 pcs") and hasAnyAncestor(hasTestTag("detailOpeningStock")), useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            scenario.close()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("Stock"); compose.onNodeWithText("Stock").performClick(); await(title); click(title)
            compose.onNodeWithText("8 pieces").performScrollTo().assertIsDisplayed()
            kotlinx.coroutines.runBlocking { com.nadim.bikepart.shop.Shop.open(context).use {
                org.junit.Assert.assertEquals(6, it.correctionHistory(productId).size)
                org.junit.Assert.assertEquals(8L, it.snapshot().products.single { product -> product.id == productId }.quantity)
            } }
        } finally {
            shell("settings put system font_scale $originalScale")
            kotlinx.coroutines.runBlocking { com.nadim.bikepart.shop.Shop.open(context).use { it.setAppearance(originalAppearance) } }
        }
    }

    @Test fun findingSelectorsValidateAndRemainReadableAcrossThemesAndFontScales() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val original = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        val suffix = System.nanoTime().toString()
        val make = "Workshop motorcycle manufacturer with a long staff supplied name $suffix"
        val model = "Replacement assembly model with extended description $suffix"
        val location = "Upper storage shelf beside the workshop service counter $suffix"
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        kotlinx.coroutines.runBlocking {
            com.nadim.bikepart.shop.Shop.open(context).use {
                val parent = it.createMake(make)
                it.createModel(parent, model)
                it.createLocation(location)
            }
        }
        try {
            for (scale in listOf(1f, 2f)) for (mode in listOf(com.nadim.bikepart.shop.Appearance.Light, com.nadim.bikepart.shop.Appearance.Dark)) {
                scenario.close()
                shell("settings put system font_scale $scale")
                kotlinx.coroutines.runBlocking { com.nadim.bikepart.shop.Shop.open(context).use { it.setAppearance(mode) } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Add product").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Add product").performClick()
                compose.onNodeWithText("Assigned fitment").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
                compose.onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Choose at least one motorcycle model").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("Search motorcycle makes").performScrollTo().performTextInput(suffix)
                compose.onNodeWithText(make).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
                compose.onNodeWithContentDescription("Search models").performScrollTo().performTextInput(suffix)
                compose.onNodeWithText(model).assertHeightIsAtLeast(48.dp).performClick()
                scenario.recreate()
                val fitmentName = "fitment-${mode.name.lowercase()}-$scale"
                compose.onNodeWithContentDescription("Search motorcycle makes").performScrollTo()
                java.io.File(context.getExternalFilesDir(null), "$fitmentName.png").let { file ->
                    instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
                        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        bitmap.recycle()
                    }
                    shell("cp ${file.absolutePath} /data/local/tmp/$fitmentName.png")
                }
                compose.onNodeWithContentDescription("Search locations").performScrollTo().performTextInput(suffix)
                compose.onNodeWithText(location).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
                val name = "finding-${mode.name.lowercase()}-$scale"
                val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
                instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
                    file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
                shell("cp ${file.absolutePath} /data/local/tmp/$name.png")
            }
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("More").performClick()
            compose.onNodeWithText("Manage fitment and locations").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Find make, model or location").performTextInput(suffix)
            compose.onNodeWithText("Mark option inactive: $make").performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("$make (inactive)").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Mark option inactive: $location").performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("$location (inactive)").fetchSemanticsNodes().isNotEmpty() }
        } finally { shell("settings put system font_scale $original") }
    }

    @Test fun fitmentAndLocationsSurviveDraftCancellationAndDurableReopen() {
        val suffix = System.nanoTime().toString()
        val make = "Workshop make $suffix"
        val title = "Fitment product $suffix"
        fun await(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        fun click(text: String) {
            val node = compose.onNodeWithText(text, useUnmergedTree = true)
            if (text == "Save product") node.scrollProductSaveIntoView()
            else if (text !in listOf("Back", "Stock")) node.performScrollTo()
            node.performClick()
        }
        fun add(label: String, button: String, name: String) {
            compose.onNodeWithContentDescription(label).performScrollTo().performTextInput(name)
            click(button)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(name) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        }
        await("Add product")
        click("Add product")
        click("Assigned fitment")
        add("Search or add make", "Add make", make)
        add("Search or add model", "Add model", "Model A $suffix")
        add("Search or add model", "Add model", "Model B $suffix")
        add("Search or add location", "Add location", "Shelf A $suffix")
        add("Search or add location", "Add location", "Shelf B $suffix")
        click("Back")
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await("Add product")
        click("Add product")
        compose.onNodeWithText("Title (required)").performTextInput(title)
        click("Bolts")
        click("Assigned fitment")
        click(make)
        for (name in listOf("Model A $suffix", "Model B $suffix", "Shelf A $suffix", "Shelf B $suffix")) click(name)
        compose.onNodeWithText("Opening stock (pieces)").performScrollTo().performTextReplacement("12")
        compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().performTextInput("80")
        click("Save product")
        await("12 pieces")
        compose.onNodeWithText("$make · Model A $suffix").performScrollTo().assertExists()
        compose.clickProductDetailAction("Edit details")
        click("Unknown fitment")
        click("Shelf B $suffix")
        click("Save product")
        await("Unknown fitment")
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await("Stock")
        click("Stock")
        click(title)
        compose.onNodeWithText("Unknown fitment").performScrollTo().assertExists()
        compose.onNodeWithText("Shelf A $suffix").performScrollTo().assertExists()
        compose.onNodeWithText("Shelf B $suffix").assertDoesNotExist()
        compose.onNodeWithText("12 pieces").performScrollTo().assertExists()
    }

    @Test fun evolutionScreensRemainReadableInBothThemesAtNormalAndDoubleFontScale() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val original = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        val title = "Evolution visual ${System.nanoTime()}"
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        fun screenshot(name: String) {
            val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
            file.outputStream().buffered().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            shell("cp ${file.absolutePath} /data/local/tmp/$name.png")
        }
        scenario.close()
        kotlinx.coroutines.runBlocking {
            com.nadim.bikepart.shop.Shop.open(context).use { shop ->
                val source = shop.createCategory("Visual source ${System.nanoTime()}")
                val target = shop.createCategory("Visual target ${System.nanoTime()}")
                val old = shop.createAttribute(source, "Original diameter", com.nadim.bikepart.shop.AttributeType.Decimal, unit = "mm")
                val id = shop.createProduct(title, source, "", "12", "9223372036854775807", attributes = mapOf(old to com.nadim.bikepart.shop.AttributeValue.Decimal("008.00")))
                shop.editProduct(id, title, target, "")
                shop.createCustomAttribute(id, "Workshop specification for unusual replacement parts", com.nadim.bikepart.shop.AttributeType.Text)
            }
        }
        try {
            for (scale in listOf("1.0", "2.0")) for (mode in com.nadim.bikepart.shop.Appearance.entries.filter { it != com.nadim.bikepart.shop.Appearance.System }) {
                shell("settings put system font_scale $scale")
                kotlinx.coroutines.runBlocking { com.nadim.bikepart.shop.Shop.open(context).use { it.setAppearance(mode) } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Stock").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Stock").performClick()
                compose.onNodeWithText(title).performScrollTo().performClick()
                compose.onNodeWithText("Historical attributes").performScrollTo().assertExists()
                compose.onNodeWithText("Original diameter: 008.00 mm").performScrollTo().assertExists()
                screenshot("evolution-history-${mode.name.lowercase()}-$scale")
                compose.onNodeWithContentDescription("More product actions").performClick()
                compose.onNodeWithText("Manage product fields").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
                compose.onNodeWithText("Manage custom Workshop specification for unusual replacement parts").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
                compose.onNodeWithText("Category field name").performScrollTo().performTextReplacement("Workshop specification for unusual replacement parts")
                compose.onNodeWithText("Promote to category").performScrollTo().assertHeightIsAtLeast(48.dp)
                screenshot("evolution-manage-${mode.name.lowercase()}-$scale")
                scenario.close()
            }
        } finally {
            shell("settings put system font_scale $original")
        }
    }

    @Test fun staffCanPromoteCustomFieldsResolveCollisionsAndCompleteRequiredEdits() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val title = "Evolution part ${System.nanoTime()}"
        fun activate(label: String) {
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            (if (label == "Save product") compose.onNodeWithText(label).scrollProductSaveIntoView() else compose.onNodeWithText(label).performScrollTo()).assertIsEnabled()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
        }
        fun awaitLabel(label: String) {
            try {
                compose.waitUntil(10_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            } catch (failure: Exception) {
                throw AssertionError(compose.onRoot().printToString(), failure)
            }
        }
        scenario.close()
        kotlinx.coroutines.runBlocking {
            com.nadim.bikepart.shop.Shop.open(context).use { shop ->
                val category = shop.createCategory("Evolution ${System.nanoTime()}")
                shop.createProduct(title, category, "", "12", "80")
                shop.createAttribute(category, "Finish", com.nadim.bikepart.shop.AttributeType.Text)
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Stock").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Stock").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(title).performScrollTo().performClick()
        compose.onNodeWithContentDescription("More product actions").performClick()
        compose.onNodeWithText("Manage product fields").performClick()
        compose.onNodeWithText("Add product custom field").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Field name").performScrollTo().performTextInput("Finish")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Create field") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        activate("Create field")
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Create field").fetchSemanticsNodes().isEmpty() }
        } catch (failure: AssertionError) {
            throw AssertionError(compose.onRoot().printToString(), failure)
        }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.clickProductDetailAction("Edit details")
        compose.onNodeWithText("Finish (optional) · product only").performScrollTo().performTextInput("Special")
        activate("Save product")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Finish: Special").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("More product actions").performClick()
        compose.onNodeWithText("Manage product fields").performClick()
        compose.onNodeWithText("Manage custom Finish").performScrollTo().performClick()
        compose.onNodeWithText("Replace field type").performScrollTo().performClick()
        compose.onNodeWithText("Promote to category").assertDoesNotExist()
        compose.onNodeWithText("Replace field type").performScrollTo().performClick()
        activate("Promote to category")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("That category field already exists.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Category field name").assert(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Error))
        compose.onNodeWithText("Category field name").performScrollTo().performTextReplacement("Special finish")
        activate("Promote to category")
        awaitLabel("Manage Special finish")
        activate("Make required")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Make optional").fetchSemanticsNodes().isNotEmpty() }
        activate("Mark field inactive")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Category field · Text · inactive").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Manage Finish").performScrollTo().performClick()
        activate("Make required")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Make optional").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Special finish (inactive): Special").performScrollTo().assertExists()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Catalog incomplete", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("12 pieces").performScrollTo().assertExists()
        compose.clickProductDetailAction("Edit details")
        activate("Save product")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Finish: Required").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Finish (required)").performScrollTo().performTextInput("Zinc")
        activate("Save product")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Finish: Zinc").fetchSemanticsNodes().isNotEmpty() }
        scenario.recreate()
        compose.onNodeWithText("Special finish (inactive): Special").performScrollTo().assertExists()
    }

    @Test fun labelledControlsAndValidationRemainUsableInBothThemesAtDoubleTextSize() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val original = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        fun screenshot(name: String) {
            val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
            file.outputStream().buffered().use { output ->
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
            }
        }
        try {
            shell("settings put system font_scale 2.0")
            scenario.recreate()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() }
            for (mode in listOf("Light", "Dark")) {
                compose.onNodeWithText("More").performClick()
                compose.onNodeWithText("Appearance").performClick()
                compose.onNodeWithText(mode).performScrollTo().assertIsDisplayed().performClick()
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(mode) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(mode).assertIsSelected()
                screenshot("appearance-${mode.lowercase()}-200")
                androidx.test.espresso.Espresso.pressBack()
                compose.onNodeWithText("Appearance").assertIsDisplayed()
                compose.onNodeWithText("Home", useUnmergedTree = true).performClick()
                compose.onNodeWithText("Add product").assertHeightIsAtLeast(48.dp).performClick()
                compose.onNodeWithText("Title (required)").assertExists()
                screenshot("form-${mode.lowercase()}-200")
                compose.onNodeWithText("Save product").scrollProductSaveIntoView().assertHeightIsAtLeast(48.dp).performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Enter a product title").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Title (required)").performScrollTo().performTextInput("Validation $mode")
                compose.onNodeWithContentDescription("Search categories").performScrollTo().performTextInput("Bolts")
                compose.onNode(hasText("Bolts") and !hasSetTextAction(), useUnmergedTree = true).performScrollTo().performClick()
                compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().performTextInput("1.5")
                compose.onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
                try { compose.waitUntil(10_000) { compose.onAllNodesWithText("Selling price must be a nonnegative whole number").fetchSemanticsNodes().isNotEmpty() } } catch (failure: Exception) { compose.onRoot().printToLog("ValidationFailure"); throw failure }
                compose.onNodeWithContentDescription("Back").performClick()
                compose.onNodeWithText("Sales").performClick()
                compose.onNodeWithText("No drafts").assertExists()
            }
            compose.onNodeWithText("More").performClick()
            compose.onNodeWithText("Appearance").performClick()
            compose.onNodeWithText("System").performScrollTo().performClick()
        } finally { shell("settings put system font_scale $original") }
    }

    @Test fun typedFieldsRemainReadableInBothThemesAtNormalAndDoubleTextSize() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val original = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        val category = "Visual fields " + System.nanoTime()
        kotlinx.coroutines.runBlocking {
            com.nadim.bikepart.shop.Shop.open(context).use { shop ->
                val id = shop.createCategory(category)
                shop.createAttribute(id, "Bottle volume", com.nadim.bikepart.shop.AttributeType.Decimal, unit = "ml", required = true)
                shop.createAttribute(id, "Viscosity grade", com.nadim.bikepart.shop.AttributeType.Text)
                val choice = shop.createAttribute(id, "Compatible positions", com.nadim.bikepart.shop.AttributeType.MultipleChoice)
                shop.createOption(choice, "Front and rear replacement assemblies with extended workshop description")
            }
        }
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        try {
            for (scale in listOf(1f, 2f)) for (mode in listOf(com.nadim.bikepart.shop.Appearance.Light, com.nadim.bikepart.shop.Appearance.Dark)) {
                scenario.close()
                shell("settings put system font_scale " + scale)
                kotlinx.coroutines.runBlocking { com.nadim.bikepart.shop.Shop.open(context).use { it.setAppearance(mode) } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Add product").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Add product").performClick()
                compose.onNodeWithContentDescription("Search categories").performTextInput(category.dropLast(1))
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNode(hasText(category) and !hasSetTextAction(), useUnmergedTree = true).performScrollTo().performClick()
                compose.onNodeWithText("Bottle volume (ml) (required)").performScrollTo().performTextInput("0.123456789012")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNodeWithText("Viscosity grade (optional)").performScrollTo().assertIsDisplayed()
                val file = java.io.File(context.getExternalFilesDir(null), "typed-fields-" + mode.name.lowercase() + "-" + scale + ".png")
                instrumentation.uiAutomation.takeScreenshot().let { bitmap -> file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
                compose.onNodeWithText("Front and rear replacement assemblies with extended workshop description").assertDoesNotExist()
                compose.onNodeWithContentDescription("Search Compatible positions options").performScrollTo().performTextInput("workshop")
                compose.onNodeWithText("Front and rear replacement assemblies with extended workshop description").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
                compose.onNodeWithText("Save product").scrollProductSaveIntoView().assertHeightIsAtLeast(48.dp).performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Enter a product title").fetchSemanticsNodes().isNotEmpty() }
            }
        } finally { shell("settings put system font_scale " + original) }
    }

    @Test fun typedControlsAndExistingOptionsPersistThroughEditing() {
        val category = "Typed parts " + System.nanoTime()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scenario.close()
        kotlinx.coroutines.runBlocking {
            com.nadim.bikepart.shop.Shop.open(context).use { shop ->
                val id = shop.createCategory(category)
                shop.createAttribute(id, "Grade", com.nadim.bikepart.shop.AttributeType.Text)
                shop.createAttribute(id, "Size", com.nadim.bikepart.shop.AttributeType.Decimal)
                val shade = shop.createAttribute(id, "Shade", com.nadim.bikepart.shop.AttributeType.SingleChoice)
                shop.createOption(shade, "Black")
                val treatments = shop.createAttribute(id, "Treatments", com.nadim.bikepart.shop.AttributeType.MultipleChoice)
                shop.createOption(treatments, "Zinc")
                shop.createOption(treatments, "Oil")
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Add product").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add product").performClick()
        compose.onNodeWithText("Title (required)").performTextInput(category + " product")
        compose.onNodeWithContentDescription("Search categories").performTextInput(category.dropLast(1))
        compose.onNode(hasText(category) and !hasSetTextAction(), useUnmergedTree = true).performScrollTo().performClick()
        compose.onNodeWithText("Grade (optional)").performScrollTo().performTextInput("SAE 10W-40")
        compose.onNodeWithText("Size (optional)").performScrollTo().performTextInput("10.2500")
        for ((field, choice) in listOf("Shade" to "Black", "Treatments" to "Zinc", "Treatments" to "Oil")) {
            compose.onNodeWithContentDescription("Search $field options").performScrollTo().performTextReplacement(choice)
            compose.onNode(hasText(choice) and !hasSetTextAction(), useUnmergedTree = true).performScrollTo().performClick()
        }
        compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().performTextInput("80")
        scenario.recreate()
        compose.onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Grade: SAE 10W-40").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Size: 10.2500").performScrollTo().assertExists()
        compose.onNodeWithText("Shade: Black").performScrollTo().assertExists()
        compose.onNodeWithText("Treatments: Oil, Zinc").performScrollTo().assertExists()
        compose.clickProductDetailAction("Edit details")
        compose.onNodeWithText("Size (optional)").performScrollTo().performTextReplacement("2.500")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Save product").scrollProductSaveIntoView().assertIsEnabled().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Size: 2.500").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Grade: SAE 10W-40").assertExists()
    }

    @Test fun requiredDecimalSurvivesCancellingItsProductDraft() {
        val category = "Hardware " + System.nanoTime()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scenario.close()
        kotlinx.coroutines.runBlocking {
            com.nadim.bikepart.shop.Shop.open(context).use { it.createCategory(category) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Add product").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add product").performClick()
        val categorySearch = compose.onNodeWithContentDescription("Search categories")
        categorySearch.performTextInput("Missing $category")
        compose.onNodeWithText("No matching categories.", substring = true).assertExists()
        compose.onNodeWithText("Add category “Missing $category”").assertDoesNotExist()
        categorySearch.performTextReplacement(category)
        compose.onNode(hasText(category) and !hasSetTextAction(), useUnmergedTree = true).performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(category).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Add field") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add field").performScrollTo().performClick()
        compose.onNodeWithText("Field name").performScrollTo().performTextInput("Diameter")
        compose.onNodeWithText("Decimal number", useUnmergedTree = true).performScrollTo().performClick()
        compose.onNodeWithText("Unit label").performScrollTo().performTextInput("mm")
        compose.onNodeWithText("Required field").performScrollTo().performClick()
        compose.onNodeWithText("Create field").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Diameter (mm) (required)").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Back").performClick()
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Add product").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add product").performClick()
        compose.onNodeWithText("Title (required)").performTextInput("Precision bolt")
        compose.onNodeWithContentDescription("Search categories").performTextInput(category.dropLast(1))
        compose.onNode(hasText(category) and !hasSetTextAction(), useUnmergedTree = true).performScrollTo().performClick()
        compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().performTextInput("25")
        compose.onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Diameter: Required").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Diameter (mm) (required)").performScrollTo().performTextInput("0.123456789012")
        compose.onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Diameter: 0.123456789012 mm").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("0 pieces").assertExists()
    }

    @Test fun createEditAndReopenProductThroughTheApp() {
        val title = "Stainless steel hex bolt M8 x 30 for the workshop's replacement fastener bins ${System.nanoTime()}"
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Add product").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add product").performClick()
        compose.onNodeWithText("Title (required)").performTextInput(title)
        compose.onNodeWithContentDescription("Search categories").performScrollTo().performTextInput("Bolts")
        compose.onNode(hasText("Bolts") and !hasSetTextAction(), useUnmergedTree = true)
            .performScrollTo().performClick()
        compose.onNodeWithContentDescription("Opening stock (pieces)").performScrollTo().performTextReplacement("12")
        compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().performTextInput("9223372036854775807")
        compose.onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("12 pieces").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("₹92,23,37,20,36,85,47,75,807").performScrollTo().assertIsDisplayed()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalSku = kotlinx.coroutines.runBlocking {
            com.nadim.bikepart.shop.Shop.open(context).use {
                it.snapshot().products.single { p -> p.title == title }.sku
            }
        }
        compose.clickProductDetailAction("Edit details")
        compose.onNodeWithText("Description").performScrollTo().performTextInput("Zinc finish")
        compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().performTextReplacement("180")
        compose.onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Zinc finish").fetchSemanticsNodes().isNotEmpty() }
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Stock").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Stock").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(title).performScrollTo().performClick()
        compose.onAllNodesWithText(originalSku, substring = true, useUnmergedTree = true)
            .assertCountEquals(0)
        kotlinx.coroutines.runBlocking {
            com.nadim.bikepart.shop.Shop.open(context).use {
                org.junit.Assert.assertEquals(
                    originalSku,
                    it.snapshot().products.single { p -> p.title == title }.sku
                )
            }
        }
        compose.onNodeWithText("Zinc finish").assertExists()
        compose.onNodeWithText("12 pieces").assertExists()
        compose.onNodeWithText("₹180").performScrollTo().assertIsDisplayed()
    }
}
