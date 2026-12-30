package com.nadim.bikepart

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.carts.CartRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class CartDraftPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val product = Product("synthetic-pad", "PAD-01", "Test Brakepad", "brakes", "", priceRupees = 200, quantity = 5)
    private val cart = Cart("synthetic-draft", 1, "", 0, listOf(CartLine(product.id, 1, 200)), originDeviceId = "local")
    private val shop = ShopSnapshot(categories = listOf(Category("brakes", "Brakes")), products = listOf(product),
        carts = listOf(cart), revision = 0, appearance = Appearance.Dark, datasetId = "synthetic", localOriginDeviceId = "local")
    private val draft = mutableStateOf(CartDraft(cart))
    private val busy = mutableStateOf(false)
    private var steps = 0
    private var adds = 0
    private var checkouts = 0

    private fun render(width: Int, scale: Float, mode: Appearance) {
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val deviceDensity = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(deviceDensity * maxWidth.value / width, scale)) {
                    BikepartTheme(mode) {
                        CartRoute(shop, draft.value, busy.value, null, { draft.value = draft.value.copy(customer = it) },
                            editPhone = { draft.value = draft.value.copy(phone = it) }, step = { _, delta -> steps += delta },
                            addProduct = { adds++ }, retry = {}, reload = {}, checkout = { checkouts++ },
                            editAddress = { draft.value = draft.value.copy(address = it) }, removeProduct = {})
                    }
                }
            }
        }
    }

    private fun capture(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), "$name.png")
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun compactDarkDraftMatchesApprovedHierarchy() {
        render(412, 1f, Appearance.Dark)
        val header = compose.onNodeWithText("Customer details")
        header.assertIsDisplayed()
        val saved = compose.onNodeWithText("Saved on this phone")
        val items = compose.onNodeWithText("Items")
        assertTrue(saved.fetchSemanticsNode().boundsInRoot.bottom <= items.fetchSemanticsNode().boundsInRoot.top)
        capture("draft-modern-dark")
        val quantity = compose.onNodeWithContentDescription("Increase quantity of Test Brakepad")
        // SegmentedListItem merges the line's text into its card semantics. Inspect
        // the actual amount node, not the merged card bounding box.
        val total = compose.onNodeWithText("Item total: ₹200", useUnmergedTree = true)
        val amountBounds = total.fetchSemanticsNode().boundsInRoot
        val stepBounds = compose.onNodeWithContentDescription("Increase quantity of Test Brakepad", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Item total $amountBounds sits beside stepper $stepBounds", amountBounds.left >= stepBounds.right)
        assertTrue("Amount and stepper share a row", amountBounds.top < stepBounds.bottom && amountBounds.bottom > stepBounds.top)
        compose.onNodeWithContentDescription("Customer label (optional)").assertIsDisplayed()
        compose.onNodeWithContentDescription("Customer phone (optional)").assertIsDisplayed()
        compose.onNodeWithContentDescription("Customer address (optional)").assertIsDisplayed()
        val add = compose.onNode(hasText("Add items") and hasClickAction())
        val checkout = compose.onNode(hasText("Checkout") and hasClickAction())
        assertTrue(add.fetchSemanticsNode().boundsInRoot.bottom <= checkout.fetchSemanticsNode().boundsInRoot.top)
        quantity.performClick()
        add.performClick()
        checkout.performClick()
        compose.runOnIdle { assertEquals(1, steps); assertEquals(1, adds); assertEquals(1, checkouts); busy.value = true }
        compose.onNodeWithText("Saving draft…").assertIsDisplayed()
        saved.assertDoesNotExist()
        add.assertIsNotEnabled()
        checkout.assertIsNotEnabled()
    }

    @Test fun lightNormalTextShowsAllFieldsAndActions() {
        render(412, 1f, Appearance.Light)
        compose.onNodeWithText("Customer details").assertIsDisplayed()
        compose.onNodeWithContentDescription("Customer address (optional)").assertIsDisplayed()
        compose.onNodeWithText("Saved draft total: ₹200").assertIsDisplayed()
        capture("draft-modern-light")
    }

    @Test fun narrowLargeTextKeepsTotalsActionsAndCustomerInputsReachable() {
        render(320, 2f, Appearance.Dark)
        compose.onNodeWithText("Item total: ₹200").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Increase quantity of Test Brakepad").performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription("Customer address (optional)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Saved draft total: ₹200").assertIsDisplayed()
        compose.onNode(hasText("Add items") and hasClickAction()).assertIsDisplayed()
        compose.onNode(hasText("Checkout") and hasClickAction()).assertIsDisplayed()
        capture("draft-modern-large")
    }
}
