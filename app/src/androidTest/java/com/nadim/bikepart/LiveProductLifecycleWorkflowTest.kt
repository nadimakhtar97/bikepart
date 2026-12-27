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
class LiveProductLifecycleWorkflowTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun await(text: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun snapshot() = runBlocking { repository.currentShop().snapshot() }

    @Test fun twoDeletedCartLinesCanBeRemovedThroughTheRealCartRouteOneAtATime() {
        val name = "live-cart-lifecycle-${UUID.randomUUID()}.db"
        shopSession.databaseName = name
        val (first, second) = runBlocking {
            val shop = repository.currentShop()
            val category = shop.snapshot().categories.first().id
            val first = shop.createProduct("Synthetic deleted brake pad", category, "", "3", "80")
            val second = shop.createProduct("Synthetic deleted bolt", category, "", "3", "10")
            val cart = shop.createCart()
            shop.saveCart(cart, 0, "Synthetic unavailable lines", mapOf(first to "1", second to "1"))
            shop.deleteProduct(first, TestShopSession.admin)
            shop.deleteProduct(second, TestShopSession.admin)
            first to second
        }
        val label = snapshot().carts.single().name
        try { ActivityScenario.launch(MainActivity::class.java).use {
            await("New draft")
            compose.onNode(hasText("Sales") and SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performClick()
            await(label)
            compose.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
            await("This product was deleted. Remove it from this draft or replace it before checkout.")
            compose.onNodeWithContentDescription("Remove Synthetic deleted brake pad").performScrollTo().performClick()
            compose.waitUntil(15_000) { snapshot().carts.single().lines.size == 1 }
            assertEquals(second, snapshot().carts.single().lines.single().productId)
            compose.onNodeWithContentDescription("Remove Synthetic deleted bolt").performScrollTo().performClick()
            compose.waitUntil(15_000) { snapshot().carts.single().lines.isEmpty() }
            assertEquals(setOf(first, second), snapshot().products.map { it.id }.toSet())
            assertTrue(snapshot().products.all { it.quantity == 3L && it.deleted })
        } } finally { runBlocking { repository.close() }; context.deleteDatabase(name) }
    }

    @Test fun confirmedDeleteAndAdminRestoreUseRealRoomWithoutChangingStockCartOrReceipt() {
        val name = "live-lifecycle-workflow-${UUID.randomUUID()}.db"
        shopSession.databaseName = name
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
            await("New draft")
            compose.onNodeWithText("Stock").performClick()
            await("Synthetic retained brake pad")
            compose.onNode(hasText("Synthetic retained brake pad") and hasClickAction()).performScrollTo().performClick()
            await("Delete product")
            compose.onNodeWithText("Delete product").performScrollTo().performClick()
            compose.onNode(hasText("Delete product") and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(15_000) { snapshot().products.single().deleted }
            await("Restore product")
            assertEquals(original.products.single().copy(deleted = true), snapshot().products.single())
            assertEquals(original.carts, snapshot().carts)
            assertEquals(receipt, runBlocking { repository.currentShop().receipt(cartId) })
            compose.onNodeWithText("Restore product").performScrollTo().assertIsDisplayed()
            val image = File(context.getExternalFilesDir(null), "live-product-deleted-workflow.png")
            image.outputStream().use { stream -> compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, stream) }
            compose.onNodeWithText("Restore product").performClick()
            compose.waitUntil(15_000) { !snapshot().products.single().deleted }
            assertEquals(original.products.single(), snapshot().products.single())
            assertEquals(productId, snapshot().products.single().id)
            assertEquals(original.carts, snapshot().carts)
            assertEquals(receipt, runBlocking { repository.currentShop().receipt(cartId) })
        } } finally { runBlocking { repository.close() }; context.deleteDatabase(name) }
    }
}
