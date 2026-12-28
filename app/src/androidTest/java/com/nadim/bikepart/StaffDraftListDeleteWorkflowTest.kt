package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class StaffDraftListDeleteWorkflowTest : VerifiedActivityTest() {
    override val fixtureDatabase = "draft-delete-staff-${UUID.randomUUID()}.db"
    override fun fixtureMembership(uid: String) = ShopMembership(uid, ShopRole.Staff, setOf(ShopPermission.Checkout))
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun snapshot() = runBlocking { Shop.open(context, fixtureDatabase).use { it.snapshot() } }
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label) or hasContentDescription(label)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun openDelete(number: Long) {
        val action = compose.onNodeWithContentDescription("Actions for Draft $number")
        action.performScrollTo().performClick()
        compose.onNodeWithText("Delete draft").performClick()
        await("Delete 1 draft?")
    }
    private fun confirmDelete() = compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()

    @Test fun checkoutStaffRetainsIntentionalListDeleteAndVersionAndRevocationGuards() {
        grantNotificationPermission()
        val actor = requireNotNull(shopSession.actorUid())
        val (product, first, second) = runBlocking { Shop.open(context, fixtureDatabase).use { shop ->
            val product = shop.createProduct("Synthetic Staff draft bolt", shop.snapshot().categories.first().id, "", "5", "80")
            val first = shop.createCart(actor).also { shop.saveCart(it, 0, "First staff draft", mapOf(product to "1"), actorUid = actor) }
            val second = shop.createCart(actor).also { shop.saveCart(it, 0, "Second staff draft", emptyMap(), actorUid = actor) }
            Triple(product, first, second)
        } }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("Sales"); compose.onNode(hasText("Sales") and SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performClick()
            await("First staff draft")
            val firstDraft = snapshot().carts.single { it.id == first }
            openDelete(firstDraft.displayNumber)
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(firstDraft, snapshot().carts.single { it.id == first })
            openDelete(firstDraft.displayNumber); confirmDelete()
            compose.waitUntil(15_000) { snapshot().carts.none { it.id == first } }
            assertEquals(5L, snapshot().products.single { it.id == product }.quantity)
            val secondDraft = snapshot().carts.single { it.id == second }
            openDelete(secondDraft.displayNumber)
            // The confirmation carries the originally captured editVersion, not a new one.
            runBlocking { Shop.open(context, fixtureDatabase).use { shop ->
                shop.saveCart(second, secondDraft.editVersion, "Concurrent staff draft update", emptyMap(), actorUid = actor)
            } }
            confirmDelete()
            await("This draft changed. Reload the saved draft before editing again.")
            val changed = snapshot().carts.single { it.id == second }
            assertEquals("Concurrent staff draft update", changed.customer)
            openDelete(changed.displayNumber)
            scenario.onActivity { shopSession.setTestAccess(ShopAccess(actor, ShopMembership(actor, ShopRole.Staff, emptySet()), ShopAccess.Status.Offline)) }
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Delete 1 draft?").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() }
            compose.onNodeWithContentDescription("Actions for Draft ${changed.displayNumber}").assertDoesNotExist()
            assertEquals(changed, snapshot().carts.single { it.id == second })
            assertEquals(5L, snapshot().products.single { it.id == product }.quantity)
        }
    }
}
