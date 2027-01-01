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
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class CartWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun await(text: String) {
        try {
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("Waiting for $text\n${compose.onRoot().printToString()}", error)
        }
    }
    private fun click(text: String) {
        val target = if (text == "Sales") {
            hasText(text) and SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)
        } else (hasText(text) or hasContentDescription(text)) and hasClickAction()
        val node = compose.onNode(target)
        compose.waitUntil(15_000) { compose.onAllNodes(target).fetchSemanticsNodes().size == 1 }
        if (text !in listOf("Sales", "Home", "Back", "New sale") &&
            (text != "Add items" || !node.isDisplayed())) node.performScrollTo()
        node.performClick()
    }
    private fun snapshot() = runBlocking { Shop.open(context).use { it.snapshot() } }
    private fun returnToDrafts() {
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        click("Back"); await("New sale")
    }
    private fun deleteCurrentDraftFromList(cartId: String) {
        returnToDrafts()
        val saved = snapshot().carts.single { it.id == cartId }
        // Daily labels can repeat; scope the menu to this fixture’s uniquely named customer.
        val menu = hasContentDescription("Actions for Draft ${saved.displayNumber}") and
            hasAnyAncestor(hasText(saved.customer))
        compose.onNode(menu).performScrollTo().performClick()
        compose.onNodeWithText("Delete draft").performClick()
    }
    private fun waitSaved(customer: String) { compose.waitUntil(15_000) { snapshot().carts.any { it.customer == customer } } }
    private fun label(customer: String) { compose.onNodeWithContentDescription("Customer label (optional)").performScrollTo().performTextReplacement(customer); waitSaved(customer); await("Saved on this phone") }
    private fun addProduct(title: String, pieces: String) {
        click("Add items")
        val search = compose.onNodeWithContentDescription("Search products for draft")
        search.performTextInput(title)
        search.performImeAction()
        compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
        await("Customer label")
        await("Saved on this phone")
        repeat(pieces.toInt() - 1) {
            compose.onNodeWithContentDescription("Increase quantity of $title").performScrollTo().performClick()
        }
        await("Saved on this phone")
    }

    private fun capture(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        compose.waitForIdle()
        android.os.SystemClock.sleep(300)
        instrumentation.waitForIdleSync()
        val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
        instrumentation.uiAutomation.takeScreenshot().let { bitmap -> file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
        instrumentation.uiAutomation.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/$name.png")
            .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    }

    @Test fun oneTapPickerAddsOneToSameDraftAndRejectsAnotherAtStockLimit() {
        grantNotificationPermission()
        val token = System.nanoTime().toString()
        val title = "One tap product $token"
        val zeroTitle = "One tap zero stock $token"
        val otherTitle = "One tap unauthorized $token"
        val customer = "Synthetic picker $token"
        val product = runBlocking {
            Shop.open(context).use { shop ->
                val category = shop.snapshot().categories.first().id
                shop.createProduct(zeroTitle, category, "", "0", "80")
                shop.createProduct(otherTitle, category, "", "1", "80")
                shop.createProduct(title, category, "", "2", "80")
            }
        }
        var draftId: String? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await("New sale"); click("New sale"); label(customer)
                val draft = snapshot().carts.single { it.customer == customer }
                draftId = draft.id
                fun current() = snapshot().carts.single { it.id == draft.id }
                fun search(text: String) {
                    click("Add items")
                    val search = compose.onNodeWithContentDescription("Search products for draft")
                    search.performTextReplacement(text)
                    search.performImeAction()
                }
                search(zeroTitle)
                compose.onNode(hasText(zeroTitle) and !hasSetTextAction()).performScrollTo().assertIsNotEnabled().performTouchInput { click() }
                assertTrue(current().lines.isEmpty())
                click("Back")
                await("Customer label")
                search(title)
                val row = compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction()).performScrollTo()
                // Two queued taps using the same semantics callback before recomposition.
                val tap = requireNotNull(row.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
                compose.runOnIdle { tap(); tap() }
                await("Customer label")
                await("Saved on this phone")
                compose.waitUntil(15_000) { current().lines.singleOrNull()?.quantity == 1L }
                assertEquals(80L, current().lines.single().quotedPriceRupees)
                search(title)
                compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction())
                    .performScrollTo().performClick()
                await("Saved draft total: ₹160")
                assertEquals(2L, current().lines.single().quantity)
                assertEquals(80L, current().lines.single().quotedPriceRupees)
                search(title)
                compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction())
                    .performScrollTo().performClick()
                await("You can add up to 0 more pieces")
                compose.onNodeWithContentDescription("Search products for draft").assertTextContains(title)
                compose.onNodeWithText("Selected product").assertDoesNotExist()
                compose.onNodeWithContentDescription("Pieces to add").assertDoesNotExist()
                assertEquals(2L, current().lines.single().quantity)
                assertEquals(2L, snapshot().products.single { it.id == product }.quantity)
                click("Back"); await("Saved draft total: ₹160")
                assertEquals(draft.id, current().id)
                // Revocation closes the actual picker before an available item can be added.
                search(otherTitle)
                compose.onNode(hasText(otherTitle) and hasClickAction() and !hasSetTextAction()).assertIsEnabled()
                val actor = requireNotNull(shopSession.actorUid())
                scenario.onActivity {
                    val member = com.nadim.bikepart.sync.ShopMembership(actor, com.nadim.bikepart.sync.ShopRole.Staff, emptySet())
                    shopSession.setTestAccess(com.nadim.bikepart.sync.ShopAccess(actor, member,
                        com.nadim.bikepart.sync.ShopAccess.Status.Offline))
                }
                compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Search products for draft")
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() }
                assertEquals(2L, current().lines.single().quantity)
            }
        } finally {
            runBlocking {
                Shop.open(context).use { shop ->
                    shop.snapshot().carts.find { it.id == draftId }?.let { shop.discardCart(it.id, it.editVersion) }
                }
            }
        }
    }

    @Test fun completedCustomerSuggestsContactAndDiscardedDraftDoesNotChangeIt() {
        grantNotificationPermission()
        val token = System.nanoTime().toString()
        val title = "Synthetic contact bolt $token"
        val name = "Synthetic customer $token"
        val address = "Synthetic shop lane $token"
        // Reserved fictional NANP number range, not a real customer.
        val number = "120255501" + token.takeLast(2)
        runBlocking { Shop.open(context).use {
            it.createProduct(title, it.snapshot().categories.first().id, "", "2", "80")
        } }
        var draftId: String? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                await("New sale"); click("New sale")
                label(name)
                compose.onNodeWithContentDescription("Customer phone (optional)").performScrollTo()
                    .performTextReplacement("+$number")
                val addressField = compose.onNodeWithContentDescription("Customer address (optional)")
                addressField.performScrollTo().performTextReplacement(address)
                compose.waitUntil(15_000) { snapshot().carts.any { it.customer == name && it.customerAddress == address } }
                await("Saved on this phone")
                addProduct(title, "1")
                compose.onNodeWithText("Checkout").performClick(); await("Cash received (₹)")
                click("Exact amount"); click("Complete cash sale"); await("Receipt saved on this phone")
                click("Back"); await("New sale"); click("New sale")
                compose.onNodeWithContentDescription("Customer phone (optional)").performScrollTo()
                    .performTextReplacement(number.takeLast(7))
                await(name)
                compose.onNode(hasText(name) and hasClickAction()).performScrollTo().performClick()
                compose.onNodeWithContentDescription("Customer label (optional)").assertTextContains(name)
                compose.onNodeWithContentDescription("Customer phone (optional)").assertTextContains("+$number")
                addressField.assertTextContains(address)
                compose.waitUntil(15_000) { snapshot().carts.any { it.customer == name && it.customerAddress == address } }
                draftId = snapshot().carts.single { it.customer == name && it.customerAddress == address }.id
                addressField.performScrollTo().performTextReplacement("Unsold draft address")
                compose.waitUntil(15_000) { snapshot().carts.single { it.id == draftId }.customerAddress == "Unsold draft address" }
                await("Saved on this phone")
                deleteCurrentDraftFromList(requireNotNull(draftId))
                compose.onNode(hasText("Delete") and hasClickAction()).performClick()
                await("New sale")
                compose.waitUntil(15_000) { snapshot().carts.none { it.id == draftId } }
                draftId = null
                click("New sale")
                compose.onNodeWithContentDescription("Customer phone (optional)").performScrollTo()
                    .performTextReplacement(number.takeLast(7))
                await(name)
                compose.onNode(hasText(name) and hasClickAction()).performScrollTo().performClick()
                addressField.assertTextContains(address)
                compose.waitUntil(15_000) { snapshot().carts.any { it.customer == name && it.customerAddress == address } }
                draftId = snapshot().carts.single { it.customer == name && it.customerAddress == address }.id
            }
        } finally {
            runBlocking {
                Shop.open(context).use { shop ->
                    val existing = shop.snapshot().carts.find { it.id == draftId }
                    if (existing != null) shop.discardCart(existing.id, existing.editVersion)
                }
            }
        }
    }

    @Test fun rapidStepsRemoveOnlyTheSelectedProductAndKeepCheckoutReachable() {
        grantNotificationPermission()
        val token = System.nanoTime()
        val id = runBlocking {
            Shop.open(context).use { shop ->
                val category = shop.snapshot().categories.first().id
                val pad = shop.createProduct("Brake pad $token", category, "", "5", "200")
                val bolt = shop.createProduct("Mounting bolt $token", category, "", "2", "10")
                val id = shop.createCart()
                shop.saveCart(id, 0, "", mapOf(pad to "3", bolt to "1"))
                id
            }
        }
        fun cart() = snapshot().carts.single { it.id == id }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: ShopViewModel
                scenario.onActivity { model = androidx.lifecycle.ViewModelProvider(it)[ShopViewModel::class.java] }
                await("Sales")
                click("Sales")
                click("Draft ${cart().displayNumber}")
                await("Customer phone")
                compose.onNodeWithContentDescription("Decrease quantity of Mounting bolt $token")
                    .performScrollTo().performClick()
                await("1 item · 3 pieces")
                val increase = compose.onNodeWithContentDescription("Increase quantity of Brake pad $token")
                increase.performScrollTo().performClick().performClick()
                await("1 item · 5 pieces")
                await("₹200 per piece")
                await("Item total: ₹1,000")
                await("Saved draft total: ₹1,000")
                capture("cart-editor")
                assertEquals(5L, cart().lines.single().quantity)
                increase.performScrollTo().assertIsNotEnabled()
                val productId = cart().lines.single().productId
                compose.runOnIdle {
                    repeat(10) { model.stepCart(productId, 1) }
                    assertEquals("5", model.cartDraft.value?.quantities?.get(productId))
                }
                await("Saved on this phone")
                compose.onNodeWithText("Changes not saved").assertDoesNotExist()
                compose.onNodeWithText("Checkout").assertIsEnabled().performClick()
                await("Cash received (₹)")
            }
        } finally {
            runBlocking { Shop.open(context).use { it.discardCart(id, cart().editVersion) } }
        }
    }

    @Test fun cashierSwitchesAutosavedCartsRepricesLinesAndRecoversStaleEdits() {
        val token = System.nanoTime().toString()
        val title = "Counter bolt $token"
        val customer = "Ravi $token"
        val secondCustomer = "Meena $token"
        val product = runBlocking { Shop.open(context).use { it.createProduct(title, it.snapshot().categories.first().id, "", "5", "80") } }
        var scenario: ActivityScenario<MainActivity>? = null
        val cartIds = mutableSetOf<String>()
        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("New sale"); click("New sale")
            await("Customer label")
            val preview = snapshot().carts.maxBy { it.number }
            await("Draft ${preview.displayNumber}")
            click("Back"); await("New sale"); click("New sale")
            await("Customer label")
            await("Draft ${preview.displayNumber}")
            assertTrue(snapshot().carts.none { it.id == preview.id })
            label(customer)
            val first = snapshot().carts.single { it.customer == customer }; cartIds += first.id
            val phone = compose.onNodeWithContentDescription("Customer phone (optional)")
            phone.performScrollTo().performTextReplacement("+1 202 555 0100")
            compose.waitUntil(15_000) { snapshot().carts.single { it.id == first.id }.customerPhone == "+1 202 555 0100" }
            await("Saved on this phone")
            addProduct(title, "2")
            compose.onNodeWithText("On hand: 5 pieces").assertDoesNotExist()
            compose.onNodeWithContentDescription("Increase quantity of $title").performScrollTo().performClick()
            await("Saved draft total: ₹240")
            compose.onNodeWithContentDescription("Increase quantity of $title").performScrollTo().performClick()
            await("Saved draft total: ₹320")
            compose.onNodeWithContentDescription("Decrease quantity of $title").performScrollTo().performClick()
            await("Saved draft total: ₹240")
            returnToDrafts()
            click("New sale"); await("Customer label"); label(secondCustomer)
            val second = snapshot().carts.single { it.customer == secondCustomer }; cartIds += second.id
            addProduct(title, "1")
            compose.onNodeWithText("Other drafts: 3 pieces").assertDoesNotExist()
            returnToDrafts(); click(customer)
            phone.assertTextContains("+1 202 555 0100").performScrollTo().performTextClearance()
            compose.waitUntil(15_000) { snapshot().carts.single { it.id == first.id }.customerPhone.isEmpty() }
            await("Saved on this phone")
            runBlocking { Shop.open(context).use { it.setSellingPrice(product, "95") } }
            repeat(2) { compose.onNodeWithContentDescription("Increase quantity of $title").performScrollTo().performClick() }
            await("This draft changed on another phone. Your typed changes are kept. Retry saving them over the saved draft, or reload the saved draft.")
            click("Reload saved draft"); await("Saved draft total: ₹285")
            repeat(2) { compose.onNodeWithContentDescription("Increase quantity of $title").performScrollTo().performClick() }
            await("Saved draft total: ₹475")
            scenario.recreate(); await("Saved draft total: ₹475")
            scenario.close()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("Sales"); click("Sales"); click(customer)
            await("Saved draft total: ₹475")
            compose.onNodeWithContentDescription("Customer label (optional)").assertTextContains(customer)
            runBlocking { Shop.open(context).use { shop ->
                val current = shop.snapshot().carts.single { it.id == first.id }
                shop.saveCart(current.id, current.editVersion, "Changed elsewhere $token", current.lines.associate { it.productId to it.quantity.toString() })
            } }
            compose.onNodeWithContentDescription("Customer label (optional)").performScrollTo().performTextReplacement("Stale $token")
            await("This draft changed on another phone. Your typed changes are kept. Retry saving them over the saved draft, or reload the saved draft.")
            assertEquals("Changed elsewhere $token", snapshot().carts.single { it.id == first.id }.customer)
            click("Reload saved draft"); await("Saved on this phone")
            compose.onNodeWithContentDescription("Customer label (optional)").assertTextContains("Changed elsewhere $token")
            compose.onNodeWithText("Remove line").assertDoesNotExist()
            repeat(4) { compose.onNodeWithContentDescription("Decrease quantity of $title").performScrollTo().performClick() }
            await("Saved draft total: ₹95")
            compose.onNodeWithContentDescription("Decrease quantity of $title").performScrollTo().performClick()
            await("No items in this draft. Add an item to begin.")
            addProduct(title, "2"); await("Saved draft total: ₹190")
            repeat(2) { compose.onNodeWithContentDescription("Decrease quantity of $title").performScrollTo().performClick() }
            await("No items in this draft. Add an item to begin.")
            assertEquals(0L, snapshot().carts.single { it.id == first.id }.totalRupees)
            await("Saved on this phone")
            deleteCurrentDraftFromList(first.id)
            compose.onNode(hasText("Delete") and hasClickAction()).performClick()
            compose.waitUntil(15_000) { snapshot().carts.none { it.id == first.id } }
            click(secondCustomer); await("Saved draft total: ₹95")
            assertEquals(5L, snapshot().products.single { it.id == product }.quantity)
            // Hold the real writer lock so typing during a commit is deterministic.
            val storage = ShopStorage(context, "shop.db")
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(storage.database(storage.active)).path, null, 0).use { writer ->
                writer.beginTransactionNonExclusive()
                try {
                    compose.onNodeWithContentDescription("Customer label (optional)").performScrollTo().performClick().performTextReplacement("$secondCustomer paused")
                    await("Saving draft…")
                    compose.onNodeWithContentDescription("Customer label (optional)").performTextReplacement("$secondCustomer queued ")
                } finally { writer.endTransaction() }
            }
            waitSaved("$secondCustomer queued")
            await("Saved on this phone")
            compose.onNodeWithContentDescription("Customer label (optional)").assertIsFocused().assertTextContains("$secondCustomer queued ")
            compose.onNodeWithContentDescription("Customer label (optional)").performTextInput("urgent")
            click("Back"); await("New sale")
            assertEquals("$secondCustomer queued urgent", snapshot().carts.single { it.id == second.id }.customer)
        } finally {
            scenario?.close()
            runBlocking { Shop.open(context).use { shop -> shop.snapshot().carts.filter { it.id in cartIds }.forEach { shop.discardCart(it.id, it.editVersion) } } }
        }
    }

    @Test fun cartScreensRemainUsableAcrossThemesAndTwoHundredPercentText() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val keyboardSetting = "show_ime_with_hard_keyboard"
        val originalKeyboard = Settings.Secure.getString(context.contentResolver, keyboardSetting)
        val originalScale = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        val token = System.nanoTime().toString()
        val title = "Stainless motorcycle flanged bolt with an exceptionally long product title $token"
        lateinit var id: String
        lateinit var cart: Cart
        lateinit var empty: Cart
        val appearance = runBlocking { Shop.open(context).use { shop ->
            val original = shop.snapshot().appearance
            id = shop.createProduct(title, shop.snapshot().categories.first().id, "", "1", Long.MAX_VALUE.toString())
            val cartId = shop.createCart()
            shop.saveCart(cartId, 0, "Workshop customer with a long optional label $token", mapOf(id to "1"))
            cart = shop.snapshot().carts.single { it.id == cartId }
            val emptyId = shop.createCart(); empty = shop.snapshot().carts.single { it.id == emptyId }
            original
        } }
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            shell("settings put secure $keyboardSetting 1")
            for (scale in listOf(1f, 2f)) for (mode in listOf(Appearance.Light, Appearance.Dark)) {
                scenario?.close(); shell("settings put system font_scale $scale")
                runBlocking { Shop.open(context).use { it.setAppearance(mode) } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                await("Sales"); click("Sales"); await("Draft ${cart.displayNumber}")
                compose.onNodeWithText("Draft ${cart.displayNumber}").performScrollTo().assertHeightIsAtLeast(48.dp)
                capture("carts-list-${mode.name}-$scale")
                click("Draft ${cart.displayNumber}"); await("Customer label")
                capture("carts-label-${mode.name}-$scale")
                compose.onNodeWithContentDescription("Customer phone (optional)").performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasText("Checkout") and hasAnyAncestor(hasScrollAction()))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Add items").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Checkout").performScrollTo().assertIsDisplayed()
                capture("cart-keyboard-${mode.name}-$scale")
                // The stock-cap workflow now disables Plus before an invalid write.
                // A real tap must not change the saved draft or display a fake save error.
                val plus = compose.onNodeWithContentDescription("Increase quantity of $title")
                plus.performScrollTo().assertHeightIsAtLeast(48.dp).assertIsNotEnabled()
                plus.performTouchInput { click() }
                assertEquals(1L, snapshot().carts.single { it.id == cart.id }.lines.single().quantity)
                compose.onNodeWithText("Changes not saved").assertDoesNotExist()
                capture("carts-cap-keyboard-${mode.name}-$scale")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                await("Saved on this phone")
                val savedTotal = "Saved draft total: ₹92,23,37,20,36,85,47,75,807"
                compose.onAllNodesWithText(savedTotal).assertCountEquals(1)
                compose.onNodeWithText(savedTotal).assertIsDisplayed()
                compose.onNodeWithContentDescription("Increase quantity of $title").performScrollTo()
                capture("carts-total-${mode.name}-$scale")
                returnToDrafts(); click("Draft ${empty.displayNumber}")
                await("No items in this draft. Add an item to begin.")
                capture("carts-empty-${mode.name}-$scale")
            }
        } finally {
            scenario?.close()
            shell("settings put system font_scale $originalScale")
            if (originalKeyboard == null) shell("settings delete secure $keyboardSetting")
            else shell("settings put secure $keyboardSetting $originalKeyboard")
            runBlocking { Shop.open(context).use { shop ->
                shop.setAppearance(appearance)
                shop.snapshot().carts.filter { it.id in setOf(cart.id, empty.id) }.forEach { shop.discardCart(it.id, it.editVersion) }
            } }
        }
    }
}
