package com.nadim.bikepart

import dagger.hilt.android.testing.HiltAndroidTest
import android.content.Context
import android.provider.Settings
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class CheckoutWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun allowNotifications() = grantNotificationPermission()
    private fun await(text: String) {
        try {
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
        } catch (failure: ComposeTimeoutException) {
            val tree = runCatching { compose.onRoot().printToString() }.getOrDefault("No Compose root")
            throw AssertionError("Waiting for $text\n$tree", failure)
        }
    }
    private fun click(text: String) {
        val target = if (text == "Sales") {
            hasText(text) and SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)
        } else (hasText(text) or hasContentDescription(text)) and hasClickAction()
        compose.waitUntil(15_000) {
            compose.onAllNodes(target and isEnabled()).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1
        }
        val node = compose.onNode(target)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsEnabled().performClick()
    }
    private fun snapshot() = runBlocking { Shop.open(context).use { it.snapshot() } }
    private fun receipt(cartId: String) = runBlocking { Shop.open(context).use { it.receipt(cartId) } }

    @Test fun completedCheckoutBackReturnsToDraftsAndHistoryBackReturnsToHistory() {
        val title = "Receipt navigation ${System.nanoTime()}"
        val (product, carts) = runBlocking { Shop.open(context).use { shop ->
            val productId = shop.createProduct(title, shop.snapshot().categories.first().id, "", "2", "80")
            val ids = List(2) {
                shop.createCart().also { id -> shop.saveCart(id, 0, "", mapOf(productId to "1")) }
            }
            productId to ids.map { id -> shop.snapshot().carts.single { it.id == id } }
        } }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("Sales"); click("Sales")
            carts.forEachIndexed { index, cart ->
                click("Draft ${cart.displayNumber}")
                click("Checkout"); await("Cash received (₹)")
                click("Exact amount"); await("Change: ₹0")
                click("Complete cash sale"); await("Receipt saved on this phone")
                val sale = requireNotNull(receipt(cart.id))
                if (index == 0) {
                    scenario.recreate(); await("Receipt saved on this phone")
                    click("Back")
                } else androidx.test.espresso.Espresso.pressBack()
                await("New sale")
                compose.onNodeWithText("Receipt saved on this phone").assertDoesNotExist()
                assertEquals(sale, receipt(cart.id))
                assertEquals(1L - index, snapshot().products.single { it.id == product }.quantity)
            }
            click("More"); click("Sales history")
            val label = "Open receipt · Sale ${requireNotNull(receipt(carts.first().id)).displayNumber}"
            click(label); await("Receipt saved on this phone")
            click("Back")
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Receipt saved on this phone").assertDoesNotExist()
        }
        runBlocking { Shop.open(context).use { shop ->
            carts.forEach { cart -> assertEquals(1, shop.salesForTest().count { it.cartId == cart.id }) }
        } }
    }

    @Test fun lostResponseAfterCommitRecoversReceiptBeforeCheckoutAcknowledgement() {
        val cart = runBlocking { Shop.open(context).use { shop ->
            val product = shop.createProduct("Interrupted checkout ${System.nanoTime()}", shop.snapshot().categories.first().id, "", "1", "80")
            val id = shop.createCart()
            shop.saveCart(id, 0, "Interrupted customer", mapOf(product to "1"))
            shop.snapshot().carts.single { it.id == id }
        } }
        val acknowledged = java.util.concurrent.atomic.AtomicBoolean(false)
        var scenario: ActivityScenario<MainActivity>? = ActivityScenario.launch(MainActivity::class.java)
        try {
            await("Sales"); click("Sales"); click("Draft ${cart.displayNumber}"); click("Checkout"); await("Cash received (₹)")
            scenario!!.recreate(); await("Cash received (₹)")
            runBlocking { Shop.open(context).use { it.saveCart(cart.id, cart.editVersion, "Changed while reviewing", cart.lines.associate { line -> line.productId to line.quantity.toString() }) } }
            click("Exact amount"); click("Complete cash sale")
            await("This draft changed. Reload the saved draft before editing again.")
            assertNull(receipt(cart.id))
            click("Back"); await("Customer label")
            // The fixture writes through a separate Room instance. A fresh activity reads
            // that saved version; Back alone need not observe an out-of-band fixture write.
            scenario!!.close()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("Sales"); click("Sales"); click("Draft ${cart.displayNumber}")
            await("Changed while reviewing"); click("Checkout"); await("Cash received (₹)")
            // Use the existing app write boundary to lose the response after real commit,
            // before write() refreshes state or invokes its success callback.
            scenario!!.onActivity { activity ->
                androidx.lifecycle.ViewModelProvider(activity)[ShopViewModel::class.java].write({
                    checkout(cart.id, cart.editVersion + 1, "100")
                    throw java.io.IOException("Lost checkout response after commit")
                }, { acknowledged.set(true) })
            }
            await("Receipt saved on this phone")
            assertFalse(acknowledged.get())
            compose.onNodeWithText("Could not save. Try again.").assertDoesNotExist()
            val sale = requireNotNull(receipt(cart.id))
            assertEquals(20L, sale.changeRupees)
            assertEquals(0L, snapshot().products.single { it.id == cart.lines.single().productId }.quantity)
            scenario!!.recreate(); await("Receipt saved on this phone")
            scenario!!.close(); scenario = null
            runBlocking { Shop.open(context).use { reopened ->
                assertEquals(sale, reopened.checkout(cart.id, cart.editVersion, "100"))
                assertEquals(1, reopened.salesForTest().count { it.cartId == cart.id })
            } }
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("More"); click("More"); click("Sales history"); click("Open receipt · Sale ${requireNotNull(receipt(cart.id)).displayNumber}")
            await("Receipt saved on this phone")
            assertEquals(sale, requireNotNull(receipt(cart.id)))
        } finally {
            scenario?.close()
            runBlocking { Shop.open(context).use { shop -> shop.snapshot().carts.find { it.id == cart.id }?.let { shop.discardCart(it.id, it.editVersion) } } }
        }
    }

    @Test fun draftShowsSavedStockReductionsEvenWhenAnItemWasRemoved() {
        val title = "Synthetic reduced pad ${System.nanoTime()}"
        val removedTitle = "Synthetic removed cable ${System.nanoTime()}"
        val cart = runBlocking { Shop.open(context).use { shop ->
            val category = shop.snapshot().categories.first().id
            val reduced = shop.createProduct(title, category, "", "3", "80")
            val removed = shop.createProduct(removedTitle, category, "", "1", "50")
            val id = shop.createCart()
            shop.saveCart(id, 0, "", mapOf(reduced to "3", removed to "1"))
            shop.correctStock("reduce-$id", reduced, CorrectionKind.PhysicalCount, "1", "Counted one")
            shop.correctStock("remove-$id", removed, CorrectionKind.PhysicalCount, "0", "Counted none")
            shop.snapshot().carts.single { it.id == id }
        } }
        try {
            assertEquals(2, cart.stockReductions.size)
            assertEquals(1L, cart.lines.single().quantity)
            assertEquals(80L, cart.totalRupees)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await("Sales"); click("Sales"); click("Draft ${cart.displayNumber}")
                val reducedNotice = "$title reduced to 1 piece because stock changed"
                val removedNotice = "$removedTitle reduced to 0 pieces because stock changed"
                await(reducedNotice)
                compose.onNodeWithText(reducedNotice).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText(removedNotice).performScrollTo().assertIsDisplayed()
                scenario.recreate(); await(reducedNotice); await(removedNotice)
                assertNull(receipt(cart.id))
                assertEquals(cart, snapshot().carts.single { it.id == cart.id })
            }
        } finally {
            runBlocking { Shop.open(context).use { shop ->
                shop.snapshot().carts.find { it.id == cart.id }?.let { shop.discardCart(it.id, it.editVersion) }
            } }
        }
    }

    @Test fun cashierFlushesPendingEditsShowsStockReductionAndReopensTheSameReceipt() {
        val title = "Checkout bolt ${System.nanoTime()}"
        val pair = runBlocking { Shop.open(context).use { shop ->
            val product = shop.createProduct(title, shop.snapshot().categories.first().id, "Historical detail", "2", "80")
            val id = shop.createCart()
            shop.saveCart(id, 0, "", mapOf(product to "2"))
            shop.correctStock("count-$id", product, CorrectionKind.PhysicalCount, "1", "Counted one")
            product to shop.snapshot().carts.single { it.id == id }
        } }
        val (product, cart) = pair
        var scenario: ActivityScenario<MainActivity>? = ActivityScenario.launch(MainActivity::class.java)
        try {
            await("Sales"); click("Sales"); click("Draft ${cart.displayNumber}")
            await("$title reduced to 1 piece because stock changed")
            compose.onNodeWithContentDescription("Customer label (optional)").performScrollTo().performTextReplacement("Ravi at checkout")
            // Entry must flush this draft, even before the autosave debounce fires.
            click("Checkout"); await("Cash received (₹)")
            assertEquals("Ravi at checkout", snapshot().carts.single { it.id == cart.id }.customer)
            click("Complete cash sale"); await("Cash received must be a nonnegative whole number")
            compose.onNodeWithContentDescription("Cash received (₹)").performTextReplacement("79")
            val shortCash = "Cash received must cover the whole draft total"
            // The field explains the problem before the cashier attempts to finish.
            await(shortCash)
            compose.onNodeWithText(shortCash).performScrollTo().assertIsDisplayed()
            assertNull(receipt(cart.id))
            click("Exact amount"); await("Change: ₹0")
            compose.onNodeWithText(shortCash).assertDoesNotExist()
            compose.onNodeWithContentDescription("Cash received (₹)").performScrollTo().performTextReplacement("100")
            await("Change: ₹20"); click("Complete cash sale"); await("Receipt saved on this phone")
            val sale = requireNotNull(receipt(cart.id))
            assertEquals(0L, snapshot().products.single { it.id == product }.quantity)
            compose.onNodeWithText("Cash received: ₹100").performScrollTo().assertIsDisplayed()
            scenario!!.recreate(); await("Receipt saved on this phone")
            scenario!!.close(); scenario = null
            runBlocking { Shop.open(context).use { it.editProduct(product, "Renamed $title", it.snapshot().categories.first().id, "Changed detail") } }
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("More"); click("More"); click("Sales history"); click("Open receipt · Sale ${requireNotNull(receipt(cart.id)).displayNumber}")
            await("Receipt saved on this phone")
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Historical detail", substring = true).performScrollTo().assertIsDisplayed()
            assertEquals("Historical detail", sale.lines.single().description)
            assertEquals(sale, requireNotNull(receipt(cart.id)))
        } finally {
            scenario?.close()
            runBlocking { Shop.open(context).use { shop -> shop.snapshot().carts.find { it.id == cart.id }?.let { shop.discardCart(it.id, it.editVersion) } } }
        }
    }

    @Test fun checkoutAndReceiptsRemainUsableAcrossThemesAndLargeText() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val originalScale = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        val originalAppearance = snapshot().appearance
        val title = "Stainless motorcycle flanged bolt with an exceptionally long title ${System.nanoTime()}"
        val cart = runBlocking { Shop.open(context).use { shop ->
            val product = shop.createProduct(title, shop.snapshot().categories.first().id, "Retained historical description", "1", Long.MAX_VALUE.toString())
            val id = shop.createCart()
            shop.saveCart(id, 0, "A customer with a very long workshop label", mapOf(product to "1"))
            shop.snapshot().carts.single { it.id == id }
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
            for (scale in listOf(1f, 2f)) for (mode in listOf(Appearance.Light, Appearance.Dark)) {
                scenario?.close(); shell("settings put system font_scale $scale")
                runBlocking { Shop.open(context).use { it.setAppearance(mode) } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                await("Sales"); click("Sales"); click("Draft ${cart.displayNumber}"); click("Checkout")
                await("Cash received (₹)")
                compose.onNodeWithText("Draft total: ₹92,23,37,20,36,85,47,75,807").performScrollTo().assertIsDisplayed()
                capture("checkout-total-${mode.name}-$scale")
                compose.onNodeWithContentDescription("Cash received (₹)").performScrollTo().performClick().performTextReplacement("0")
                click("Complete cash sale"); await("Cash received must cover the whole draft total")
                compose.onNodeWithText("Cash received must cover the whole draft total").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("shop-error-snackbar").assertDoesNotExist()
                capture("checkout-error-${mode.name}-$scale")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                val exactAmount = compose.onNodeWithText("Exact amount")
                compose.waitUntil(15_000) { compose.onAllNodes(hasText("Exact amount") and isEnabled()).fetchSemanticsNodes().size == 1 }
                exactAmount.performScrollTo().assertHeightIsAtLeast(48.dp).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click() }
                await("Change: ₹0")
                compose.onNodeWithContentDescription("Cash received (₹)").assertTextContains(Long.MAX_VALUE.toString())
                capture("checkout-exact-${mode.name}-$scale")
                click("Back"); click("Back")
            }
            click("Draft ${cart.displayNumber}"); click("Checkout"); click("Exact amount"); click("Complete cash sale"); await("Receipt saved on this phone")
            for (scale in listOf(1f, 2f)) for (mode in listOf(Appearance.Light, Appearance.Dark)) {
                scenario?.close(); shell("settings put system font_scale $scale")
                runBlocking { Shop.open(context).use { it.setAppearance(mode) } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                await("More"); click("More"); click("Sales history"); click("Open receipt · Sale ${requireNotNull(receipt(cart.id)).displayNumber}"); await("Receipt saved on this phone")
                capture("receipt-top-${mode.name}-$scale")
                compose.onNodeWithText("Total: ₹92,23,37,20,36,85,47,75,807").performScrollTo().assertIsDisplayed()
                capture("receipt-total-${mode.name}-$scale")
                compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
                capture("receipt-line-${mode.name}-$scale")
            }
        } finally {
            scenario?.close(); shell("settings put system font_scale $originalScale")
            runBlocking { Shop.open(context).use { shop ->
                shop.setAppearance(originalAppearance)
                shop.snapshot().carts.find { it.id == cart.id }?.let { shop.discardCart(it.id, it.editVersion) }
            } }
        }
    }
}
