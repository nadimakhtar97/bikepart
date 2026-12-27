package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CartLine
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.carts.CartsRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CartListTest {
    @get:Rule val compose = createComposeRule()
    private val named = Cart("a", 1, "Ravi", 4, listOf(CartLine("x", 2, 10), CartLine("y", 5, 20)))
    private val unnamed = Cart("b", 2, "", 7, listOf(CartLine("x", 3, 10)))
    private val third = Cart("c", 3, "Workshop", 2, listOf(CartLine("y", 1, 20)))
    private val carts = mutableStateOf(listOf(named, unnamed, third))
    private val opened = mutableListOf<String>()
    private val deleted = mutableListOf<Map<String, Long>>()
    private var startedSales = 0
    private var historyCompositions = 0

    private val canReadSales = mutableStateOf(false)

    private fun show(appearance: Appearance = Appearance.Light, scale: Float = 1f) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                BikepartTheme(appearance) {
                    Box(Modifier.width(320.dp)) {
                        CartsRoute(
                            ShopSnapshot(emptyList(), emptyList(), 1, appearance, carts = carts.value),
                            busy = false,
                            completedContent = if (canReadSales.value) {
                                {
                                    SideEffect { historyCompositions++ }
                                    var search by rememberSaveable { mutableStateOf("") }
                                    Column {
                                        Text("Receipt history")
                                        OutlinedTextField(search, { search = it }, label = { Text("Receipt search") })
                                    }
                                }
                            } else null,
                            onNewCart = { startedSales++ },
                            onOpenCart = { opened.add(it) },
                            onDeleteCarts = { versions ->
                                deleted.add(versions)
                                carts.value = carts.value.filterNot { it.id in versions }
                            },
                        )
                    }
                }
            }
        }
    }

    private fun node(text: String) = compose.onNodeWithText(text)

    @Test fun newSaleStartsExistingDraftActionWithoutRenamingSavedDrafts() {
        canReadSales.value = true
        show()
        node("Drafts").assertIsSelected()
        node("Draft 2").assertIsDisplayed()
        node("New draft").assertDoesNotExist()
        node("New sale").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, startedSales)
            assertEquals(emptyList<String>(), opened)
        }
        node("Drafts").assertIsSelected()
        node("Draft 2").assertIsDisplayed()
    }

    @Test fun swipeAndTapShareSelectionAndPreserveHistorySearch() {
        canReadSales.value = true
        show()
        val pages = compose.onNodeWithTag("sales-pages")
        node("Drafts").assertIsSelected()
        compose.runOnIdle { assertEquals(0, historyCompositions) }
        pages.performTouchInput { swipeLeft() }
        node("Completed").assertIsSelected()
        node("Receipt history").assertIsDisplayed()
        node("New sale").assertDoesNotExist()
        node("Receipt search").performTextReplacement("Ravi")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        pages.performTouchInput { swipeRight() }
        node("Drafts").assertIsSelected()
        node("New sale").assertIsDisplayed()
        node("Completed").performClick()
        node("Completed").assertIsSelected()
        node("Receipt search").assertTextContains("Ravi")
        node("Drafts").performClick()
        node("Drafts").assertIsSelected()
        node("Draft 2").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, startedSales); assertEquals(emptyList<String>(), opened) }
    }

    @Test fun swipeCannotRevealHistoryWithoutAccessOrWhileSelectingDrafts() {
        show()
        val pages = compose.onNodeWithTag("sales-pages")
        pages.performTouchInput { swipeLeft() }
        node("Receipt history").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, historyCompositions) }
        node("New sale").assertIsDisplayed()
        compose.runOnIdle { canReadSales.value = true }
        node("Completed").performClick()
        node("Receipt history").assertIsDisplayed()
        compose.runOnIdle { canReadSales.value = false }
        node("Completed").assertDoesNotExist()
        node("Receipt history").assertDoesNotExist()
        val previous = compose.runOnIdle { historyCompositions }
        pages.performTouchInput { swipeLeft() }
        node("Receipt history").assertDoesNotExist()
        compose.runOnIdle { assertEquals(previous, historyCompositions); canReadSales.value = true }
        node("Drafts").assertIsSelected()
        node("Ravi").performTouchInput { longClick() }
        pages.performTouchInput { swipeLeft() }
        node("Receipt history").assertDoesNotExist()
        node("1 selected").assertIsDisplayed()
        pressBack()
        node("Drafts").assertIsSelected()
        node("New sale").assertIsDisplayed()
    }

    @Test fun losingHistoryAccessReturnsToDraftsAndSelectionOwnsBack() {
        show()
        node("Completed").assertDoesNotExist()
        compose.runOnIdle { canReadSales.value = true }
        node("Completed").performClick()
        node("Receipt history").assertIsDisplayed()
        node("Ravi").assertDoesNotExist()
        compose.runOnIdle { canReadSales.value = false }
        node("Completed").assertDoesNotExist()
        node("Receipt history").assertDoesNotExist()
        node("New sale").assertIsDisplayed()
        compose.runOnIdle { canReadSales.value = true }
        node("Drafts").assertIsSelected()
        node("Ravi").performTouchInput { longClick() }
        node("Completed").assertDoesNotExist()
        pressBack()
        node("Drafts").assertIsSelected()
        node("New sale").assertIsDisplayed()
    }

    @Test fun overflowDeleteRequiresConfirmationAndTargetsOneDraft() {
        show()
        compose.onNodeWithContentDescription("Actions for Draft 1").performClick()
        node("Delete draft").performClick()
        node("Cancel").performClick()
        compose.runOnIdle { assertEquals(emptyList<Any>(), deleted) }
        compose.onNodeWithContentDescription("Actions for Draft 1").performClick()
        node("Delete draft").performClick()
        node("Delete").performClick()
        compose.runOnIdle { assertEquals(listOf(mapOf("a" to 4L)), deleted) }
        node("Draft 2").assertExists()
    }

    @Test fun savedRowsOpenOnTapAndOnlyConfirmedSelectionIsRemoved() {
        show()
        node("Ravi").assertTextContains("Draft 1").assertTextContains("2 items \u00b7 7 pieces")
            .assertTextContains("Draft total\n\u20b9120").performTouchInput { click() }
        node("Draft 2").assertTextContains("1 item \u00b7 3 pieces")
        node("Workshop").assertTextContains("1 item \u00b7 1 piece")
        node("Select").assertDoesNotExist()
        node("Unfinished").assertDoesNotExist()
        node("Ravi").performTouchInput { longClick() }
        node("Ravi").assertIsSelected()
        node("New sale").assertDoesNotExist()
        node("Draft 2").performClick().assertIsSelected()
        node("Workshop").performClick().assertIsSelected().performClick().assertIsNotSelected()
        node("2 selected").assertIsDisplayed()
        node("Delete selected").performClick()
        node("Delete 2 drafts?").assertIsDisplayed()
        pressBack()
        node("Cancel").performClick()
        node("New sale").assertIsDisplayed()
        assertEquals(emptyList<Any>(), deleted)
        node("Draft 2").performTouchInput { longClick() }
        node("Ravi").performClick()
        node("Delete selected").performClick()
        node("Delete").performClick()
        node("Workshop").assertIsDisplayed()
        node("Draft 1").assertDoesNotExist()
        node("Draft 2").assertDoesNotExist()
        assertEquals(listOf("a"), opened)
        assertEquals(listOf(mapOf("a" to 4L, "b" to 7L)), deleted)
    }

    @Test fun accessibleSelectionPinsActionsAtDoubleTextSize() {
        carts.value = (1L..40L).map { named.copy(id = "id$it", number = it, displayNumber = it, customer = "Long workshop customer name $it") }
        show(Appearance.Dark, 2f)
        val last = node("Draft 40").performScrollTo()
        assertEquals("Select draft", last.fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)
        last.performSemanticsAction(SemanticsActions.OnLongClick)
        node("Draft 1").performScrollTo()
        node("1 selected").assertIsDisplayed()
        node("Cancel").assertIsDisplayed()
        node("Delete selected").assertIsDisplayed().performClick()
        node("Delete 1 draft?").assertIsDisplayed()
        compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        pressBack()
        node("New sale").assertIsDisplayed()
        assertEquals(emptyList<Any>(), deleted)
    }

    @Test fun confirmationKeepsOriginalVersionAndLastDeletionShowsEmptyState() {
        carts.value = listOf(named)
        show()
        node("Ravi").performTouchInput { longClick() }
        node("Delete selected").performClick()
        compose.runOnIdle { carts.value = listOf(named.copy(editVersion = 5)) }
        node("Delete").performClick()
        node("No drafts").assertIsDisplayed()
        assertEquals(listOf(mapOf("a" to 4L)), deleted)
    }
}
