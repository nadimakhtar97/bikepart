package com.nadim.bikepart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CartLine
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.carts.CartEditor
import com.nadim.bikepart.ui.products.ArchivedProducts
import com.nadim.bikepart.ui.products.ArchivedProductsRoute
import com.nadim.bikepart.ui.products.ProductDetails
import com.nadim.bikepart.ui.products.ProductDetailActions
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Rendering contracts only; application/Room lifecycle verification is separate. */
@RunWith(Parameterized::class)
class LiveProductLifecycleUiTest(
    private val appearance: Appearance,
    private val fontScale: Float,
) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}-{1}")
        fun configurations(): List<Array<Any>> =
            listOf(Appearance.Light, Appearance.Dark).flatMap { mode ->
                listOf(1f, 2f).map { scale -> arrayOf<Any>(mode, scale) }
            }
    }

    @get:Rule val compose = createComposeRule()

    private val product = Product(
        id = "lifecycle-brake-pad", sku = "LIFECYCLE-001",
        title = "Workshop motorcycle rear brake replacement pad",
        categoryId = "brakes", description = "Retained description after deletion",
        priceRupees = 250, quantity = 5, deleted = true,
    )
    private val cart = Cart(
        "lifecycle-cart", 1, "Sample customer", 0,
        listOf(CartLine(product.id, 1, 250)),
    )
    private val shop = ShopSnapshot(
        categories = listOf(Category("brakes", "Brakes")), products = listOf(product),
        revision = 1, appearance = Appearance.Light, carts = listOf(cart),
        datasetId = "lifecycle-ui-fixture",
    )
    private val admin = ShopMembership("sample-admin", ShopRole.Admin, emptySet())

    private fun show(member: ShopMembership = admin, content: @Composable () -> Unit) {
        compose.setContent {
            BikepartTheme(appearance) {
                CompositionLocalProvider(
                    LocalShopMembership provides member,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.verticalScroll(rememberScrollState())) { content() }
                    }
                }
            }
        }
    }

    private fun showDetails(member: ShopMembership = admin, item: Product = product) {
        show(member) {
            ProductDetailActions(item, false, onEdit = {})
            ProductDetails(
                shop = shop.copy(products = listOf(item)), product = item,
                loadPhoto = { null }, busy = false,
                onCorrection = {},
                onReceive = {}, onLabels = {},
            )
        }
    }

    @Test fun deletedDetailRetainsDescriptionButHasNoEditOrReceiveActions() {
        showDetails()
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithText("Edit details").assertDoesNotExist()
        compose.onNodeWithText("Receive stock").assertDoesNotExist()
        compose.onNodeWithText("Manage fields for this product").assertDoesNotExist()
        compose.onNodeWithText("Archive product").assertDoesNotExist()
        compose.onNodeWithText("Deleted product").assertExists()
        compose.onNodeWithText(product.description).performScrollTo().assertIsDisplayed()
    }

    @Test fun adminCanReachExplicitRestoreOnDeletedDetail() {
        showDetails()
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithContentDescription("More product actions").performClick()
        compose.onNodeWithText("Restore product").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun ownerWithAllPermissionsCannotRestoreDeletedProduct() {
        showDetails(ShopMembership("sample-owner", ShopRole.Owner, ShopPermission.entries.toSet()))
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithText("Restore product").assertDoesNotExist()
        compose.onNodeWithText("Edit details").assertDoesNotExist()
    }

    @Test fun staffWithAllPermissionsCannotRestoreDeletedProduct() {
        showDetails(ShopMembership("sample-staff", ShopRole.Staff, ShopPermission.entries.toSet()))
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithText("Restore product").assertDoesNotExist()
        compose.onNodeWithText("Edit details").assertDoesNotExist()
    }

    @Test fun deletedCartLineRemainsVisibleButQuantityCannotBeEdited() {
        show {
            CartEditor(
                shop, cart, CartDraft(cart), false, null,
                edit = {}, editPhone = {}, step = { _, _ -> }, retry = {}, reload = {},
                removeProduct = {},
            )
        }
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithContentDescription("Increase quantity of ${product.title}")
            .performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(
            "This product was deleted. Remove it from this draft or replace it before checkout."
        ).performScrollTo().assertIsDisplayed()
    }

    @Test fun deletedCartLineCanStillBeExplicitlyRemoved() {
        var removed: String? = null
        show {
            CartEditor(
                shop, cart, CartDraft(cart), false, null,
                edit = {}, editPhone = {}, step = { id, delta -> if (delta == -1) removed = id }, retry = {}, reload = {},
                removeProduct = {},
            )
        }
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithContentDescription("Decrease quantity of ${product.title}").performScrollTo()
            .assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(product.id, removed) }
    }

    @Test fun deletedProductsAreReachableAlongsideArchivedProducts() {
        var opened: String? = null
        show { ArchivedProducts(shop, { null }) { opened = it } }
        val search = compose.onNodeWithContentDescription("Search inactive products")
        compose.onNodeWithText("Inactive products (1)").assertExists()
        search.performScrollTo().performTextReplacement("No such part")
        awaitText("No matching inactive products")
        compose.onNodeWithText("No matching inactive products").performScrollTo().assertIsDisplayed()
        search.performScrollTo().performTextReplacement("")
        compose.onNodeWithText(product.title).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(product.id, opened) }
        compose.onNodeWithText("Deleted product", substring = true).assertExists()
    }

    private fun awaitText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun archiveRouteSearchesBeyondFirstPageAndOpensRefreshedMatch() {
        val others = List(1000) { product.copy(id = "p$it", sku = "SKU-$it", title = "Pad $it") }
        val target = product.copy(title = "Rear sprocket", archived = true, deleted = false)
        val snapshot = mutableStateOf(shop.copy(products = others + target))
        var opened: String? = null
        compose.setContent {
            BikepartTheme(appearance) {
                ArchivedProductsRoute(snapshot.value, { null }) { opened = it }
            }
        }
        val search = compose.onNodeWithContentDescription("Search inactive products")
        search.performTextReplacement("pad")
        search.performTextReplacement("  ＬＩＦＥＣＹＣＬＥ-001 ")
        awaitText(target.title)
        val replacement = target.copy(id = "replacement", title = "New sprocket")
        compose.runOnIdle {
            snapshot.value = shop.copy(products = others + target.copy(archived = false, sku = "ACTIVE") + replacement)
        }
        awaitText(replacement.title)
        compose.onNodeWithText(target.title).assertDoesNotExist()
        compose.onNodeWithText(replacement.title).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(replacement.id, opened) }
    }

    @Test fun activeProductDeletionRequiresConfirmation() {
        showDetails(item = product.copy(deleted = false))
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithContentDescription("More product actions").performClick()
        compose.onNodeWithText("Delete product").assertIsEnabled().performClick()
        compose.onNodeWithText("Delete product?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        compose.onNodeWithText("Delete product?").assertDoesNotExist()
        compose.onNodeWithContentDescription("More product actions").performClick()
        compose.onNodeWithText("Edit details").assertExists()
    }
}
