package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopStorage
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class CartEditorMenuRemovalWorkflowTest : VerifiedActivityTest() {
    override val fixtureDatabase = "draft-menu-${UUID.randomUUID()}.db"
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun snapshot() = runBlocking { Shop.open(context, fixtureDatabase).use { it.snapshot() } }
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label) or hasContentDescription(label)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun click(label: String, scroll: Boolean = false) {
        await(label)
        val matcher = (hasText(label) or hasContentDescription(label)) and hasClickAction() and !hasSetTextAction()
        val node = compose.onNode(matcher)
        if (scroll && !node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }
    private fun waitForBackEnabled() {
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("Back") and isEnabled()).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    }
    private fun back() {
        waitForBackEnabled()
        compose.onNodeWithContentDescription("Back").assertIsEnabled().performClick()
    }
    private fun assertNoEditorMenu() {
        compose.onNodeWithContentDescription("Draft actions").assertDoesNotExist()
        compose.onNodeWithText("Save and return to drafts").assertDoesNotExist()
        compose.onNodeWithText("Delete draft").assertDoesNotExist()
    }
    private fun awaitDrafts() { await("New sale"); compose.onNodeWithContentDescription("Customer label (optional)").assertDoesNotExist() }

    private fun capture(label: String) {
        compose.waitForIdle()
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(350)
        val file = java.io.File(context.getExternalFilesDir(null), "draft-menu-$label.png")
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        instrumentation.uiAutomation.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/draft-menu-$label.png")
            .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    }

    @Test fun untouchedNewDraftUsesBothBackPathsWithoutConsumingNumberOrLeavingDraft() {
        grantNotificationPermission()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("New sale"); click("New sale"); await("Customer label (optional)")
            assertNoEditorMenu()
            capture("empty")
            val preview = snapshot().carts.single()
            back(); awaitDrafts()
            compose.waitUntil(15_000) { snapshot().carts.isEmpty() }
            click("New sale"); await("Customer label (optional)")
            assertEquals(preview.displayNumber, snapshot().carts.single().displayNumber)
            assertNotEquals(preview.id, snapshot().carts.single().id)
            androidx.test.espresso.Espresso.pressBack(); awaitDrafts()
            compose.waitUntil(15_000) { snapshot().carts.isEmpty() }
        }
    }

    @Test fun meaningfulDraftSavesCustomerAndQuantitiesThroughBackAndListDeletionStillConfirms() {
        grantNotificationPermission()
        val title = "Synthetic draft bolt"
        val customer = "Synthetic customer-only draft"
        val id = runBlocking { Shop.open(context, fixtureDatabase).use { shop ->
            shop.createProduct(title, shop.snapshot().categories.first().id, "", "5", "80")
        } }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("New sale"); click("New sale"); await("Customer label (optional)")
            compose.onNodeWithContentDescription("Customer label (optional)").performScrollTo().performTextReplacement(customer)
            compose.onNodeWithContentDescription("Customer phone (optional)").performScrollTo().performTextReplacement("+1 202 555 0100")
            compose.onNodeWithContentDescription("Customer address (optional)").performScrollTo().performTextReplacement("Synthetic workshop address")
            back(); awaitDrafts()
            val saved = snapshot().carts.single()
            assertEquals(customer, saved.customer)
            assertEquals("+1 202 555 0100", saved.customerPhone)
            assertEquals("Synthetic workshop address", saved.customerAddress)
            assertTrue(saved.lines.isEmpty())
            click(customer, scroll = true); await("Customer label (optional)")
            assertNoEditorMenu()
            capture("customer")
            click("Add items", scroll = true); await("Search products for draft")
            compose.onNodeWithContentDescription("Search products for draft").performTextReplacement(title)
            compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            await("Customer label (optional)"); await("Saved on this phone")
            compose.onNodeWithContentDescription("Increase quantity of $title").performScrollTo().performClick()
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            waitForBackEnabled()
            androidx.test.espresso.Espresso.pressBack(); awaitDrafts()
            val updated = snapshot().carts.single()
            assertEquals(saved.id, updated.id)
            assertEquals(customer, updated.customer)
            assertEquals(saved.customerPhone, updated.customerPhone)
            assertEquals(saved.customerAddress, updated.customerAddress)
            assertEquals(id, updated.lines.single().productId)
            assertEquals(2L, updated.lines.single().quantity)
            assertEquals(5L, snapshot().products.single { it.id == id }.quantity)
            click("Actions for Draft ${updated.displayNumber}", scroll = true); click("Delete draft")
            await("Delete 1 draft?"); capture("list-confirmation"); click("Cancel")
            assertEquals(updated, snapshot().carts.single())
            click("Actions for Draft ${updated.displayNumber}", scroll = true); click("Delete draft")
            compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(15_000) { snapshot().carts.isEmpty() }
            assertEquals(5L, snapshot().products.single { it.id == id }.quantity)
        }
    }

    @Test fun failedFlushKeepsTypedDraftAndBackRetriesWithoutNavigationUntilSuccessful() {
        grantNotificationPermission()
        val original = "Saved synthetic customer"
        val edited = "Buffered synthetic customer"
        val cartId = runBlocking { Shop.open(context, fixtureDatabase).use { shop ->
            shop.createCart().also { shop.saveCart(it, 0, original, emptyMap()) }
        } }
        val storage = ShopStorage(context, fixtureDatabase)
        val database = context.getDatabasePath(storage.database(storage.active)).path
        fun trigger(enabled: Boolean) {
            SQLiteDatabase.openDatabase(database, null, 0).use { sql ->
                if (enabled) sql.execSQL("CREATE TRIGGER fail_synthetic_draft_save BEFORE UPDATE ON carts BEGIN SELECT RAISE(ABORT, 'fixture blocked draft save'); END")
                else sql.execSQL("DROP TRIGGER IF EXISTS fail_synthetic_draft_save")
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                await("Sales"); compose.onNode(hasText("Sales") and SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performClick()
                click(original, scroll = true); await("Customer label (optional)")
                trigger(true)
                compose.onNodeWithContentDescription("Customer label (optional)").performScrollTo().performTextReplacement(edited)
                await("Changes not saved")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                back(); await("Changes not saved")
                compose.onNodeWithContentDescription("Customer label (optional)").assertTextContains(edited)
                assertEquals(original, snapshot().carts.single { it.id == cartId }.customer)
                androidx.test.espresso.Espresso.pressBack(); await("Changes not saved")
                compose.onNodeWithContentDescription("Customer label (optional)").assertTextContains(edited)
                assertEquals(original, snapshot().carts.single().customer)
                trigger(false)
                back(); awaitDrafts()
                assertEquals(edited, snapshot().carts.single { it.id == cartId }.customer)
            }
        } finally { trigger(false) }
    }
}
