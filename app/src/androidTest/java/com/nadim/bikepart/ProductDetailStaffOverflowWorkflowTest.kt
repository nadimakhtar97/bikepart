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
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class ProductDetailStaffOverflowWorkflowTest : VerifiedActivityTest() {
    override val fixtureDatabase = "product-menu-staff-${UUID.randomUUID()}.db"
    override fun fixtureMembership(uid: String) = ShopMembership(uid, ShopRole.Staff, setOf(ShopPermission.EditProducts))
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun snapshot() = runBlocking { Shop.open(context, fixtureDatabase).use { it.snapshot() } }
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label) or hasContentDescription(label)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    @Test fun editingStaffCanReachMenuButRevocationDismissesDeletionAndKeepsProduct() {
        grantNotificationPermission()
        val title = "Synthetic Staff bolt"
        runBlocking { Shop.open(context, fixtureDatabase).use { shop ->
            shop.createProduct(title, shop.snapshot().categories.first().id, "Synthetic details", "1", "80")
        } }
        val prior = snapshot()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("Stock"); compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            compose.onNodeWithContentDescription("Search products").performTextReplacement(title)
            await(title); compose.onNode(hasText(title) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            await("More product actions")
            compose.onNodeWithText("Edit details").assertDoesNotExist()
            compose.clickProductDetailAction("Edit details")
            await("Title (required)")
            compose.onNodeWithContentDescription("Back").performClick()
            await("More product actions")
            compose.clickProductDetailAction("Archive product")
            await("Archive product?")
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(prior, snapshot())
            compose.clickProductDetailAction("Delete product")
            await("Delete product?")
            val actor = requireNotNull(shopSession.actorUid())
            scenario.onActivity { shopSession.setTestAccess(ShopAccess(actor,
                ShopMembership(actor, ShopRole.Staff, emptySet()), ShopAccess.Status.Offline)) }
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Delete product?").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() }
            compose.onNodeWithContentDescription("More product actions").assertDoesNotExist()
            assertEquals(prior, snapshot())
        }
    }
}
