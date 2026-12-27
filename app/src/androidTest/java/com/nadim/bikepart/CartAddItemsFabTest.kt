package com.nadim.bikepart

import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.carts.CartRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real CartRoute: long content must not hide the Add items entry point. */
class CartAddItemsFabTest {
    @get:Rule val compose = createComposeRule()

    private val products = (1..9).map { number ->
        Product("synthetic-item-$number", "SYN-$number", "Synthetic part $number", "category",
            "", priceRupees = 20, quantity = 5)
    }
    private val cart = Cart("synthetic-draft", 1, "Test customer", 0,
        products.map { CartLine(it.id, 1, 20) }, originDeviceId = "local")
    private val shop = ShopSnapshot(categories = listOf(Category("category", "Parts")),
        products = products, carts = listOf(cart), revision = 0,
        appearance = Appearance.Light, datasetId = "synthetic", localOriginDeviceId = "local")

    private fun verify(scale: Float, appearance: Appearance) {
        val busy = mutableStateOf(false)
        val draft = mutableStateOf(CartDraft(cart))
        var adds = 0
        var checkouts = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                BikepartTheme(appearance) {
                    Box(Modifier.size(320.dp, 650.dp)) {
                        CartRoute(shop, draft.value, busy.value, null, {}, {}, { _, _ -> },
                            pause = {}, addProduct = { adds++ }, retry = {}, reload = {},
                            checkout = { checkouts++ }, discard = {}, removeProduct = {})
                    }
                }
            }
        }
        val addMatcher = hasText("Add items") and hasClickAction()
        val add = compose.onNode(addMatcher)
        val checkout = compose.onNode(hasText("Checkout") and hasClickAction())
        compose.onAllNodes(addMatcher).assertCountEquals(1)
        add.assertIsDisplayed().assertIsEnabled()
        checkout.assertIsDisplayed()
        val originalBounds = add.fetchSemanticsNode().boundsInRoot
        assertTrue("Add action above Checkout", originalBounds.bottom <= checkout.fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithContentDescription("Customer label (optional)").performScrollTo().assertIsDisplayed()
        add.assertIsDisplayed()
        assertEquals("Fixed when content scrolls", originalBounds, add.fetchSemanticsNode().boundsInRoot)
        add.performClick()
        compose.runOnIdle { assertEquals(1, adds) }
        compose.runOnIdle { busy.value = true }
        add.assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, adds); busy.value = false; draft.value = draft.value.copy(dirty = true) }
        add.assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, adds); draft.value = draft.value.copy(dirty = false) }
        add.assertIsEnabled()
        checkout.performClick()
        compose.runOnIdle { assertEquals(1, checkouts) }
    }

    @Test fun keyboardOpenAtLargeTextKeepsTheActionsReachable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val resolver = instrumentation.targetContext.contentResolver
        val setting = "show_ime_with_hard_keyboard"
        val previous = Settings.Secure.getString(resolver, setting)
        fun shell(command: String) {
            instrumentation.uiAutomation.executeShellCommand(command).use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
            }
        }
        val draft = mutableStateOf(CartDraft(cart))
        try {
            shell("settings put secure $setting 1")
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    BikepartTheme(Appearance.Dark) {
                        Box(Modifier.size(320.dp, 650.dp)) {
                            CartRoute(shop, draft.value, false, null, {},
                                editPhone = { draft.value = draft.value.copy(phone = it) },
                                step = { _, _ -> }, pause = {}, addProduct = {}, retry = {},
                                reload = {}, checkout = {}, discard = {}, removeProduct = {})
                        }
                    }
                }
            }
            val phone = compose.onNodeWithContentDescription("Customer phone (optional)")
            phone.performScrollTo().performClick().performTextInput("12")
            // This is the existing keyboard-open fallback: both actions move into the
            // inset-adjusted scroll region, leaving space for the active input.
            val checkout = hasText("Checkout") and hasClickAction()
            compose.waitUntil(10_000) {
                compose.onAllNodes(checkout and hasAnyAncestor(hasScrollAction()))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            val add = hasText("Add items") and hasClickAction()
            compose.onAllNodes(add).assertCountEquals(1)
            compose.onNode(add).performScrollTo().assertIsDisplayed()
            compose.onNode(checkout).performScrollTo().assertIsDisplayed()
            shell("input keyevent 4")
        } finally {
            if (previous == null) shell("settings delete secure $setting")
            else shell("settings put secure $setting $previous")
        }
    }

    @Test fun addItemsStaysAboveCheckoutWhileScrolling() = verify(1f, Appearance.Light)
    @Test fun addItemsStaysAccessibleAtTwoHundredPercentText() = verify(2f, Appearance.Dark)
}
