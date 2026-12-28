package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider


import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Post-change full-app verification: navigation → ViewModel → real transactional Room. */
@HiltAndroidTest
class LiveProductLifecycleWorkflowTest : VerifiedActivityTest() {
    override val fixtureDatabase = "live-lifecycle-${UUID.randomUUID()}.db"
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun await(text: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun snapshot() = runBlocking { repository.currentShop().snapshot() }

    @Test fun twoDeletedCartLinesCanBeRemovedThroughTheRealCartRouteOneAtATime() {
        grantNotificationPermission()
        val name = fixtureDatabase
        val (first, second) = runBlocking {
            val shop = repository.currentShop()
            val category = shop.snapshot().categories.first().id
            val first = shop.createProduct("Synthetic deleted brake pad", category, "", "3", "80")
            val second = shop.createProduct("Synthetic deleted bolt", category, "", "3", "10")
            val cart = shop.createCart()
            shop.saveCart(cart, 0, "Synthetic unavailable lines", mapOf(first to "1", second to "1"))
            val member = fixtureMembership(requireNotNull(shopSession.actorUid()))
            shop.deleteProduct(first, member)
            shop.deleteProduct(second, member)
            first to second
        }
        val label = snapshot().carts.single().customer
        try { ActivityScenario.launch(MainActivity::class.java).use {
            await("New sale")
            compose.onNode(hasText("Sales") and SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performClick()
            await(label)
            compose.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
            await("This product was deleted. Remove it from this draft or replace it before checkout.")
            compose.onNodeWithContentDescription("Actions for Synthetic deleted brake pad").performScrollTo().performClick()
            compose.onNodeWithText("Remove product").performClick()
            compose.waitUntil(15_000) { snapshot().carts.single().lines.size == 1 }
            assertEquals(second, snapshot().carts.single().lines.single().productId)
            compose.onNodeWithContentDescription("Actions for Synthetic deleted bolt").performScrollTo().performClick()
            compose.onNodeWithText("Remove product").performClick()
            compose.waitUntil(15_000) { snapshot().carts.single().lines.isEmpty() }
            assertEquals(setOf(first, second), snapshot().products.map { it.id }.toSet())
            assertTrue(snapshot().products.all { it.quantity == 3L && it.deleted })
        } } finally { runBlocking { repository.close() }; context.deleteDatabase(name) }
    }

    @Test fun confirmedDeleteAndAdminRestoreUseRealRoomWithoutChangingStockCartOrReceipt() {
        grantNotificationPermission()
        val name = fixtureDatabase
        val (productId, receipt, original) = runBlocking {
            val shop = repository.currentShop()
            val id = shop.createProduct("Synthetic retained brake pad", shop.snapshot().categories.first().id, "Workshop replacement", "3", "80")
            val sold = shop.createCart()
            shop.saveCart(sold, 0, "Synthetic receipt", mapOf(id to "1"))
            val receipt = shop.checkoutNew(sold, 1, "80")
            val cart = shop.createCart()
            shop.saveCart(cart, 0, "Synthetic retained draft", mapOf(id to "1"))
            Triple(id, receipt, shop.snapshot())
        }
        val cartId = receipt.cartId
        try { ActivityScenario.launch(MainActivity::class.java).use {
            await("Stock")
            compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            await("Synthetic retained brake pad")
            compose.onNode(hasText("Synthetic retained brake pad") and hasClickAction()).performScrollTo().performClick()
            compose.clickProductDetailAction("Delete product")
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(original, snapshot())
            compose.confirmProductLifecycleAction("Delete product")
            compose.waitUntil(15_000) { snapshot().products.single().deleted }
            await("Deleted product")
            assertEquals(original.products.single().copy(deleted = true), snapshot().products.single())
            assertEquals(original.carts, snapshot().carts)
            assertEquals(receipt, runBlocking { repository.currentShop().receipt(cartId) })
            compose.onNodeWithContentDescription("More product actions").assertIsDisplayed()
            val image = File(context.getExternalFilesDir(null), "live-product-deleted-workflow.png")
            image.outputStream().use { stream -> compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, stream) }
            compose.confirmProductLifecycleAction("Restore product")
            compose.waitUntil(15_000) { !snapshot().products.single().deleted }
            assertEquals(original.products.single(), snapshot().products.single())
            assertEquals(productId, snapshot().products.single().id)
            assertEquals(original.carts, snapshot().carts)
            assertEquals(receipt, runBlocking { repository.currentShop().receipt(cartId) })
        } } finally { runBlocking { repository.close() }; context.deleteDatabase(name) }
    }
}
