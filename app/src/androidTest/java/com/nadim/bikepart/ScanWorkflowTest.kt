package com.nadim.bikepart

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.ui.ShopApp
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class ScanWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun grantUnrelatedNotificationPermission() = grantNotificationPermission()

    private fun awaitSearch(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
    }
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private var frame: ((String) -> Unit)? = null
    private var failure: ((String) -> Unit)? = null
    private fun await(text: String) {
        // Font-scale changes can recreate the activity between launch and its
        // first attached Compose root. Wait for that root, without swallowing
        // any other UI-test exception or treating a missing screen as a pass.
        try {
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasText(text) or hasContentDescription(text))
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val tree = runCatching { compose.onRoot().printToString() }.getOrDefault("No Compose root attached")
            throw AssertionError("Waiting for $text\n$tree", e)
        }
    }
    private fun click(text: String) {
        val matcher = (hasText(text) or hasContentDescription(text)) and hasClickAction()
        // Navigation 3 transitions may commit after the initiating tap.
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        val node = compose.onNode(matcher)
        if (text == "Save product") node.scrollProductSaveIntoView()
        else if (text !in listOf("Back", "Stock", "Home", "More", "Sales", "Scan stock") &&
            !node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }
    private fun snapshot() = runBlocking { Shop.open(context).use { it.snapshot() } }
    private fun launch() = ActivityScenario.launch(MainActivity::class.java).also { scenario ->
        scenario.onActivity { activity -> activity.setContent { ShopApp(camera = { result, failed ->
            SideEffect { frame = result; failure = failed }
            Text("Substituted camera transport")
        }) } }
    }
    private fun scanCode(id: String, template: Boolean, external: Boolean): String {
        if (!external) return if (template) ItemQr.template(snapshot().datasetId, id) else ItemQr.product(snapshot().datasetId, id)
        return "000$id".also { code -> runBlocking { Shop.open(context).use {
            it.linkBarcode(code, BarcodeTarget(if (template) BarcodeTargetKind.Template else BarcodeTargetKind.Product, id))
        } } }
    }
    private fun emit(payload: String) { compose.runOnIdle { requireNotNull(frame)(payload) } }

    @Test
    fun scannedProductHidesIdentifiersWithoutChangingStock() {
        val title = "Scanned metadata pad ${System.nanoTime()}"
        val id = runBlocking {
            Shop.open(context).use { shop ->
                shop.createProduct(
                    title,
                    shop.snapshot().categories.first().id,
                    "Rear brake pad",
                    "5",
                    "250"
                )
            }
        }
        val before = snapshot()
        val product = before.products.single { it.id == id }
        launch().use {
            awaitSearch("Scan stock"); click("Scan stock")
            await("Substituted camera transport")
            emit(ItemQr.product(before.datasetId, id))
            await(title); await("On hand: 5 pieces")
            compose.onAllNodesWithText(product.sku, substring = true, useUnmergedTree = true)
                .assertCountEquals(0)
            compose.onAllNodesWithText(id, substring = true, useUnmergedTree = true)
                .assertCountEquals(0)
            compose.onAllNodesWithContentDescription(
                product.sku,
                substring = true,
                useUnmergedTree = true
            ).assertCountEquals(0)
            assertEquals(before, snapshot())
        }
    }

    @Test fun staffLinkExactExternalBarcodeThenCancelAndConfirmReassignment() {
        org.junit.Assume.assumeTrue("Template reassignment regression build", BuildConfig.PRODUCT_TEMPLATES_ENABLED)
        val token = System.nanoTime()
        val title = "Alias bolt $token"
        val templateTitle = "Alias template $token"
        val code = "000$token"
        val id = runBlocking { Shop.open(context).use { shop ->
            val category = shop.snapshot().categories.first().id
            shop.saveTemplate(CatalogDraft(templateTitle, category))
            shop.createProduct(title, category, "", "4", "80")
        } }
        launch().use {
            awaitSearch("Scan stock"); click("Scan stock")
            await("Substituted camera transport"); emit(code)
            val before = snapshot()
            await("Unknown barcode. Use manual search or explicitly link it.")
            click("Link barcode"); compose.onNodeWithContentDescription("Find barcode target").performTextInput(title)
            click("Product: $title"); click("Save barcode link")
            await("Scanned product")
            val linked = snapshot()
            assertEquals(before.revision + 1, linked.revision)
            assertEquals(id, linked.barcodeAliases.single { it.code == code }.target.id)
            click("Link barcode"); compose.onNodeWithContentDescription("Find barcode target").performTextReplacement(templateTitle)
            click("Template: $templateTitle"); click("Cancel barcode link")
            assertEquals(linked, snapshot())
            click("Link barcode"); compose.onNodeWithContentDescription("Find barcode target").performTextReplacement(templateTitle)
            click("Template: $templateTitle"); click("Confirm reassignment")
            await("Use template details")
            val reassigned = snapshot()
            assertEquals(linked.revision + 1, reassigned.revision)
            val assignment = runBlocking {
                Shop.open(context).use { it.observeBarcodeHistory(code).first().rows.last() }
            }
            assertEquals(id, assignment.previousTarget?.id)
            click("Use template details")
            compose.onNodeWithText("Title (required)").assertTextContains(templateTitle)
            assertEquals(reassigned, snapshot())
        }
        val reopened = snapshot()
        launch().use {
            awaitSearch("Scan stock"); click("Scan stock")
            await("Substituted camera transport"); emit(code); await("Use template details")
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Barcode history · revision", substring = true).fetchSemanticsNodes().size == 2
            }
            assertEquals(reopened, snapshot())
        }
    }

    @Test fun scannerPagesExactAssignmentsInRevisionOrder() {
        val token = System.nanoTime()
        val code = "00Pad$token"
        val revisions = runBlocking {
            Shop.open(context).use { shop ->
                val category = shop.snapshot().categories.first().id
                val product = BarcodeTarget(BarcodeTargetKind.Product, shop.createProduct("Page pad $token", category, "", "3", "80"))
                val template = BarcodeTarget(BarcodeTargetKind.Template, shop.saveTemplate(CatalogDraft("Page template $token", category)))
                shop.linkBarcode("00pad$token", product)
                shop.linkBarcode("Pad$token", product)
                shop.linkBarcode(code, product, namespace = "other")
                var previous: Long? = null
                List(22) { index ->
                    shop.linkBarcode(code, if (index % 2 == 0) product else template, expectedAssignmentRevision = previous)
                    shop.snapshot().barcodeAliases.single { it.namespace == "external" && it.code == code }.revision
                        .also { previous = it }
                }
            }
        }
        fun row(revision: Long) = "Barcode history · revision $revision:"
        launch().use {
            awaitSearch("Scan stock")
            click("Scan stock")
            await("Substituted camera transport"); emit(code)
            await("Newer assignments")
            compose.onAllNodesWithText("Barcode history · revision", substring = true).assertCountEquals(20)
            compose.onNodeWithText(row(revisions.first()), substring = true).assertExists()
            compose.onNodeWithText(row(revisions[19]), substring = true).assertExists()
            compose.onNodeWithText(row(revisions[20]), substring = true).assertDoesNotExist()
            click("Newer assignments")
            await("Older assignments")
            compose.onAllNodesWithText("Barcode history · revision", substring = true).assertCountEquals(2)
            compose.onNodeWithText(row(revisions[20]), substring = true).assertExists()
            compose.onNodeWithText(row(revisions[21]), substring = true).assertExists()
            click("Older assignments")
            await("Newer assignments")
            compose.onNodeWithText(row(revisions.first()), substring = true).assertExists()
        }
    }

    @Test fun inactiveExternalAliasesKeepManualFallbackWithoutWrites() {
        val token = System.nanoTime()
        val codes = runBlocking { Shop.open(context).use { shop ->
            val category = shop.snapshot().categories.first().id
            val product = shop.createProduct("Archived alias $token", category, "", "0", "80")
            val template = shop.saveTemplate(CatalogDraft("Retired alias $token", category))
            val productCode = "000$product"
            val templateCode = "000$template"
            shop.linkBarcode(productCode, BarcodeTarget(BarcodeTargetKind.Product, product))
            shop.linkBarcode(templateCode, BarcodeTarget(BarcodeTargetKind.Template, template))
            shop.archiveProduct(product); shop.retireTemplate(template)
            listOf(productCode, templateCode)
        } }
        val before = snapshot()
        launch().use {
            await("Receive stock"); click("Receive stock"); click("Scan for receiving")
            await("Substituted camera transport"); emit(codes.first())
            await("Product is unknown or inactive. Use manual search.")
            compose.onAllNodesWithText("Enter quantity and cost").assertCountEquals(0)
            click("Resume scanning"); await("Substituted camera transport"); emit(codes.last())
            await("Template is unknown or inactive. Use manual search.")
            click("Manual search"); awaitSearch("Search products manually")
            assertEquals(before, snapshot())
        }
    }

    @Test fun realCameraPermissionDenialKeepsManualSearchAvailable() {
        val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(command: String) { automation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
        // Revoking a granted permission kills the instrumented process. Prepare denial
        // before starting the runner; an already-granted installation skips this check.
        org.junit.Assume.assumeFalse("Revoke camera permission before starting instrumentation to test denial", granted)
        shell("pm clear-permission-flags ${context.packageName} android.permission.CAMERA user-set user-fixed")
        val before = snapshot()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                click("Scan stock")
                compose.waitUntil(15_000) { automation.rootInActiveWindow?.findAccessibilityNodeInfosByViewId("com.android.permissioncontroller:id/permission_deny_button")?.isNotEmpty() == true }
                automation.rootInActiveWindow.findAccessibilityNodeInfosByViewId("com.android.permissioncontroller:id/permission_deny_button").first().performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                await("Camera permission denied. Use manual search or resume to try again.")
                click("Manual search"); awaitSearch("Search products manually")
                assertEquals(before, snapshot())
            }
        } finally {
            shell("pm clear-permission-flags ${context.packageName} android.permission.CAMERA user-set user-fixed")
        }
    }

    @Test fun manualFallbackCanReachTemplatesBeyondTheFirstPage() {
        org.junit.Assume.assumeTrue("Template pagination regression build", BuildConfig.PRODUCT_TEMPLATES_ENABLED)
        val prefix = "Paged scan template ${System.nanoTime()}"
        runBlocking { Shop.open(context).use { shop ->
            val category = shop.snapshot().categories.first().id
            repeat(31) { shop.saveTemplate(CatalogDraft("$prefix $it", category)) }
        } }
        val before = snapshot()
        val last = before.templates.filter { it.catalog.title.startsWith(prefix) }.last()
        launch().use {
            click("Scan stock"); await("Substituted camera transport"); click("Manual search")
            compose.onNodeWithContentDescription("Search products manually").performTextInput(prefix)
            compose.onAllNodesWithText("Use template: ${last.catalog.title}").assertCountEquals(0)
            click("Show more results")
            click("Use template: ${last.catalog.title}")
            compose.onNodeWithText("Title (required)").assertTextContains(last.catalog.title)
            assertEquals(before, snapshot())
        }
    }

    @Test fun saleRequiresQuantityAndIgnoresRepeatedAndStaleCameraFrames() = saleScan(false)
    @Test fun externalAliasesRequireSaleQuantityAndRestrictTemplates() = saleScan(true)
    private fun saleScan(external: Boolean) {
        val token = System.nanoTime()
        val id = runBlocking { Shop.open(context).use { it.createProduct("Scan bolt $token", it.snapshot().categories.first().id, "", "4", "80") } }
        val payload = scanCode(id, false, external)
        val templateId = runBlocking { Shop.open(context).use { it.saveTemplate(CatalogDraft("Sale-restricted template $token", it.snapshot().categories.first().id)) } }
        val templatePayload = scanCode(templateId, true, external)
        val priorCartIds = snapshot().carts.map { it.id }.toSet()
        var cartId: String? = null
        val scenario = launch()
        try {
            await("New sale"); click("New sale"); await("Add items")
            cartId = snapshot().carts.single { it.id !in priorCartIds }.id
            click("Add items")
            click("Scan for sale"); await("Scan Barcode")
            await("Substituted camera transport")
            val before = snapshot()
            val staleFrame = frame!!
            emit(payload); emit(payload)
            await("Recognition paused")
            assertEquals(before, snapshot())
            click("Add to draft"); await("Item quantity must be a positive whole number within the supported limit")
            assertEquals(before, snapshot())
            compose.onNodeWithContentDescription("Pieces to add").performScrollTo().performTextReplacement("5")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            click("Add to draft"); await("You can add up to 4 more pieces")
            assertEquals(before, snapshot())
            compose.onNodeWithContentDescription("Pieces to add").performScrollTo().performTextReplacement("3")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            click("Add to draft"); await("Saved on this phone")
            val after = snapshot()
            val cart = after.carts.single { it.lines.any { line -> line.productId == id } }; cartId = cart.id
            assertEquals(3L, cart.lines.single().quantity)
            assertEquals(4L, after.products.single { it.id == id }.quantity)
            compose.runOnIdle { staleFrame(payload) }
            assertEquals(after, snapshot())
            click("Add items"); click("Scan for sale")
            await("Recognition paused")
            click("Resume scanning"); await("Substituted camera transport")
            emit("bikepart:2:bad"); await("Unsupported or malformed shop QR. Use manual search.")
            emit(payload)
            compose.onAllNodesWithText("Pieces to add").assertCountEquals(0)
            click("Resume scanning"); await("Substituted camera transport"); emit(templatePayload)
            await(if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) "Template codes only prefill new products. They cannot be sold or received." else "Product templates are currently disabled. Use manual search or scan a product.")
            compose.onAllNodesWithText("Add to draft").assertCountEquals(0)
            click("Resume scanning"); await("Substituted camera transport"); emit(payload)
            await("Pieces to add")
            click("Manual search"); awaitSearch("Search products for draft")
        } finally {
            scenario.close()
            runBlocking { Shop.open(context).use { shop -> shop.snapshot().carts.filter { it.id == cartId }.forEach { shop.discardCart(it.id, it.editVersion) } } }
        }
    }

    @Test fun newProductAndEditDetailsSaveBuyingPriceBesideSellingPrice() {
        val title = "Buying price bolt ${System.nanoTime()}"
        val buying = compose.onNode(hasContentDescription("Buying price (whole rupees)") and hasSetTextAction())
        val selling = compose.onNode(hasContentDescription("Selling price (whole rupees)") and hasSetTextAction())
        launch().use {
            await("Add product")
            click("Add product")
            compose.onNodeWithText("Title (required)").performTextInput(title)
            compose.onNodeWithContentDescription("Search categories").performScrollTo().performTextInput("Bolts")
            compose.onNode(hasText("Bolts") and !hasSetTextAction(), useUnmergedTree = true).performClick()
            compose.onNode(hasContentDescription("Opening stock (pieces)") and hasSetTextAction())
                .performScrollTo().performTextReplacement("4")
            buying.performScrollTo().assertIsDisplayed().assertTextContains("0").performTextReplacement("45")
            selling.performScrollTo().assertIsDisplayed().performTextReplacement("80")
            click("Save product")
            await("Buying price"); compose.onNode(hasText("₹45") and hasAnyAncestor(hasTestTag("detailBuyingPrice")), useUnmergedTree = true).assertExists()
            compose.clickProductDetailAction("Edit details")
            buying.performScrollTo().assertIsDisplayed().assertTextContains("45").performTextReplacement("0")
            selling.performScrollTo().assertTextContains("80")
            val before = snapshot()
            click("Save product")
            await("Buying price"); compose.onNode(hasText("₹0") and hasAnyAncestor(hasTestTag("detailBuyingPrice")), useUnmergedTree = true).assertExists()
            val after = snapshot()
            val product = after.products.single { it.title == title }
            assertEquals(0L, product.buyingPriceRupees)
            assertEquals(80L, product.priceRupees)
            assertEquals(45L, after.openings.getValue(product.id).buyingPriceRupees)
            assertEquals(before.revision + 1, after.revision)
        }
    }

    @Test fun receivingScanSelectsProductAndOnlySaveCommitsArrival() = receivingScan(false)
    @Test fun externalAliasReceivingRequiresExplicitArrivalSave() = receivingScan(true)
    private fun receivingScan(external: Boolean) {
        val token = System.nanoTime()
        val title = "Received washer $token"
        val id = runBlocking { Shop.open(context).use { it.createProduct(title, it.snapshot().categories.first().id, "", "2", "80", buyingPriceRupees = "20") } }
        val payload = scanCode(id, false, external)
        val scenario = launch()
        try {
            await("Receive stock"); click("Receive stock"); click("Scan for receiving")
            await("Substituted camera transport")
            val before = snapshot()
            emit(payload); emit(payload)
            await("Enter quantity and cost"); assertEquals(before, snapshot())
            click("Enter quantity and cost"); await("Received pieces")
            assertEquals(before, snapshot())
            compose.onNodeWithText("Received pieces").performScrollTo().performTextReplacement("3")
            compose.onNodeWithContentDescription("Buying price (whole rupees)").performScrollTo()
                .assertIsDisplayed().assertTextContains("20").performTextReplacement("25")
            compose.onNode(hasContentDescription("Selling price (whole rupees)") and hasSetTextAction())
                .performScrollTo().assertIsDisplayed().assertTextContains("80").performTextReplacement("95")
            click("Save arrival"); await("Product details")
            compose.clickProductDetailAction("Stock arrival history")
            await("Received 3 pieces · ₹25 per piece")
            val after = snapshot()
            assertEquals(before.revision + 1, after.revision)
            val received = after.products.single { it.id == id }
            assertEquals(5L, received.quantity)
            assertEquals(25L, received.buyingPriceRupees)
            assertEquals(95L, received.priceRupees)
            assertEquals(25L, runBlocking { Shop.open(context).use { it.observeArrivalHistory(id).first().rows.single().unitCostRupees } })
            scenario.close()
            ActivityScenario.launch(MainActivity::class.java).use { reopened ->
                await("Stock")
                compose.onNode(hasText("Stock") and hasClickAction()).performClick()
                compose.onNodeWithContentDescription("Search products").performScrollTo().performTextInput(title)
                compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
                await("Product details")
                compose.clickProductDetailAction("Stock arrival history")
                await("Received 3 pieces · ₹25 per piece")
                reopened.recreate(); await("Received 3 pieces · ₹25 per piece")
            }
            assertEquals(after, snapshot())
        } finally { scenario.close() }
    }

    @Test fun creationOffersExplicitExistingCopyAndTemplateChoicesWithManualFallbacks() = catalogScan(false)
    @Test fun externalAliasesRouteCatalogCopiesAndRejectTemplateArrivals() = catalogScan(true)
    private fun catalogScan(external: Boolean) {
        val token = System.nanoTime()
        val title = "Catalog nut $token"
        lateinit var id: String
        lateinit var templateId: String
        runBlocking { Shop.open(context).use { shop ->
            val category = shop.snapshot().categories.first().id
            id = shop.createProduct(title, category, "Shop description", "2", "80")
            templateId = shop.saveTemplate(CatalogDraft("Template nut $token", category, "Template description"))
        } }
        val productQr = scanCode(id, false, external)
        val templateQr = scanCode(templateId, true, external)
        val before = snapshot()
        val scenario = launch()
        try {
            click("Scan stock"); await("Substituted camera transport")
            compose.runOnIdle { failure!!("Camera permission denied. Use manual search or resume to try again.") }
            await("Recognition paused"); click("Manual search"); awaitSearch("Search products manually")
            compose.onAllNodesWithText("Continue new product").assertCountEquals(0)
            click("Back"); await("Scan Barcode")
            click("Back"); await("Add product")
            // Catalog lookup and new-product creation are deliberately separate entry points.
            click("Add product"); await("Title (required)")
            compose.onNodeWithText("Title (required)").performScrollTo().assert(
                SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText,
                    androidx.compose.ui.text.AnnotatedString("")))
            click("Back"); await("Scan stock")
            assertEquals(before, snapshot())
            click("Scan stock"); await("Substituted camera transport")
            emit(productQr); await("Open existing"); click("Open existing"); await("Shop description")
            assertEquals(before, snapshot())
            click("Back"); await("Scan Barcode"); click("Resume scanning")
            await("Substituted camera transport"); emit(productQr)
            click("Copy catalog details"); await("Catalog details only. Enter stock, prices and locations separately for each new product.")
            compose.onNodeWithText("Title (required)").assertTextContains(title)
            compose.onNodeWithText("Opening stock (pieces)").performScrollTo().assertTextEquals("Opening stock (pieces)", "")
            assertEquals(before, snapshot())
            click("Back"); await("Scan Barcode"); click("Resume scanning")
            await("Substituted camera transport"); emit(templateQr)
            if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) {
                click("Use template details"); await("Title (required)")
                compose.onNodeWithText("Title (required)").assertTextContains("Template nut $token")
                click("Back"); await("Scan Barcode")
            } else {
                await("Product templates are currently disabled. Use manual search or scan a product.")
                compose.onAllNodesWithText("Use template details").assertCountEquals(0)
            }
            assertEquals(before, snapshot())
            click("Back"); await("Receive stock"); click("Receive stock"); click("Scan for receiving")
            await("Substituted camera transport"); emit(templateQr)
            await(if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) "Template codes only prefill new products. They cannot be sold or received." else "Product templates are currently disabled. Use manual search or scan a product.")
            compose.onAllNodesWithText("Enter quantity and cost").assertCountEquals(0)
            click("Resume scanning"); await("Substituted camera transport")
            val staleFrame = requireNotNull(frame)
            click("Manual search"); awaitSearch("Search products manually")
            compose.runOnIdle { staleFrame(productQr) }
            assertEquals(before, snapshot())
            click("Back"); await("Substituted camera transport")
            compose.runOnIdle { failure!!("Recognition failed. Use manual search or resume to try again.") }
            click("Manual search"); awaitSearch("Search products manually")
            compose.onNodeWithContentDescription("Search products manually").performTextInput(title)
            compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            await("Received pieces"); assertEquals(before, snapshot())
        } finally { scenario.close() }
    }

    @Test fun scannerAndReceivingRemainUsableAcrossThemesAndLargeText() {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val originalScale = android.provider.Settings.System.getFloat(context.contentResolver, android.provider.Settings.System.FONT_SCALE, 1f)
        val originalAppearance = snapshot().appearance
        val token = System.nanoTime()
        val id = runBlocking { Shop.open(context).use { it.createProduct("Stainless motorcycle flanged bolt with an exceptionally long shared bin label $token", it.snapshot().categories.first().id, "", "0", Long.MAX_VALUE.toString()) } }
        val payload = scanCode(id, false, true)
        val templateTitle = "Long replacement template for stainless motorcycle flanged bolts $token"
        runBlocking { Shop.open(context).use { it.saveTemplate(CatalogDraft(templateTitle, it.snapshot().categories.first().id)) } }
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        fun capture(name: String) {
            compose.waitForIdle()
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            shell("cp ${file.absolutePath} /data/local/tmp/$name.png")
        }
        try {
            for (scale in listOf(1f, 2f)) for (appearance in listOf(Appearance.Light, Appearance.Dark)) {
                shell("settings put system font_scale $scale")
                runBlocking { Shop.open(context).use { it.setAppearance(appearance) } }
                val before = snapshot()
                launch().use {
                    click("Scan stock")
                    await("Substituted camera transport"); emit(payload)
                    compose.onNodeWithText("Open existing").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    capture("scan-catalog-${appearance.name}-$scale")
                    compose.onNodeWithText("Copy catalog details").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    click("Link barcode")
                    compose.onNodeWithContentDescription("Find barcode target").performScrollTo().performTextInput("No barcode target $token")
                    compose.onNodeWithContentDescription("Find barcode target").performScrollTo().assertIsDisplayed()
                    capture("barcode-keyboard-${appearance.name}-$scale")
                    androidx.test.espresso.Espresso.closeSoftKeyboard()
                    val empty = if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) "No active targets found. Use manual search to create a product or template first." else "No active products found. Use manual search to find or create a product first."
                    await(empty)
                    compose.onNodeWithText(empty).performScrollTo().assertIsDisplayed()
                    capture("barcode-empty-${appearance.name}-$scale")
                    compose.onNodeWithContentDescription("Find barcode target").performScrollTo().performTextReplacement("Stainless motorcycle flanged bolt with an exceptionally long shared bin label $token")
                    androidx.test.espresso.Espresso.closeSoftKeyboard()
                    await("Product: Stainless motorcycle flanged bolt with an exceptionally long shared bin label $token")
                    compose.onNodeWithText("Product: Stainless motorcycle flanged bolt with an exceptionally long shared bin label $token").performScrollTo().performClick()
                    compose.onNodeWithText("Product: Stainless motorcycle flanged bolt with an exceptionally long shared bin label $token").assertIsSelected()
                    androidx.test.espresso.Espresso.closeSoftKeyboard()
                    compose.onNodeWithText("Save barcode link").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    capture("barcode-link-${appearance.name}-$scale")
                    compose.onNodeWithContentDescription("Find barcode target").performScrollTo().performTextReplacement(templateTitle)
                    androidx.test.espresso.Espresso.closeSoftKeyboard()
                    if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) {
                        await("Template: $templateTitle")
                        compose.onNodeWithText("Template: $templateTitle").performScrollTo().performClick()
                        androidx.test.espresso.Espresso.closeSoftKeyboard()
                        compose.onNodeWithText("Confirm reassignment").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                        capture("barcode-conflict-${appearance.name}-$scale")
                    } else compose.onNodeWithText("Template: $templateTitle").assertDoesNotExist()
                    click("Cancel barcode link")
                    click("Manual search"); awaitSearch("Search products manually")
                    compose.onNodeWithContentDescription("Search products manually").performTextInput("No matching scan $token")
                    await("No matching products")
                    compose.onNodeWithText("No matching products").assertExists()
                    click("Back"); await("Scan Barcode"); click("Back"); await("Receive stock"); click("Receive stock"); click("Scan for receiving")
                    await("Substituted camera transport"); emit(payload); click("Enter quantity and cost")
                    compose.onNodeWithText("Received pieces").performScrollTo().performClick().performTextInput("0")
                    compose.onNodeWithContentDescription("Buying price (whole rupees)").performScrollTo().performTextReplacement("2")
                    click("Save arrival"); await("Enter a positive whole-piece quantity")
                    compose.onNodeWithText("Save arrival").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    capture("scan-arrival-${appearance.name}-$scale")
                    assertEquals(before, snapshot())
                }
            }
        } finally {
            shell("settings put system font_scale $originalScale")
            runBlocking { Shop.open(context).use { it.setAppearance(originalAppearance) } }
        }
    }
}
