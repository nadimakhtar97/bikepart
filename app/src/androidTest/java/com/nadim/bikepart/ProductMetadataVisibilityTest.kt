package com.nadim.bikepart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CartLine
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.SaleLine
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.StockSyncOutboxRow
import com.nadim.bikepart.sync.OfflineSaleReview
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.carts.CartEditor
import com.nadim.bikepart.ui.carts.CartProductPicker
import com.nadim.bikepart.ui.products.ProductDetails
import com.nadim.bikepart.ui.products.ProductDetailActions
import com.nadim.bikepart.ui.receiving.StockArrivalForm
import com.nadim.bikepart.ui.sales.SaleReceipt
import com.nadim.bikepart.ui.scanner.BarcodeLinker
import com.nadim.bikepart.ui.scanner.barcodeTargetLabel
import com.nadim.bikepart.ui.settings.OfflineCheckoutControls
import com.nadim.bikepart.ui.stock.StockProductRow
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class ProductMetadataVisibilityTest(
    private val appearance: Appearance,
    private val fontScale: Float
) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}-{1}")
        fun configurations(): List<Array<Any>> =
            listOf(Appearance.Light, Appearance.Dark).flatMap { mode ->
                listOf(1f, 2f).map { scale -> arrayOf<Any>(mode, scale) }
            }
    }

    @get:Rule
    val compose = createComposeRule()
    private val product = Product(
        id = "internal-product-sentinel", sku = "SKU-SENTINEL-987654",
        title = "Workshop brake pad", categoryId = "brakes",
        description = "Rear brake replacement", priceRupees = 250, quantity = 5,
    )
    private val cart = Cart(
        "internal-cart-sentinel", 1, "Test customer", 0,
        listOf(CartLine(product.id, 1, 250))
    )
    private val shop = ShopSnapshot(
        categories = listOf(Category("brakes", "Brakes")),
        products = listOf(product),
        revision = 1,
        appearance = Appearance.Light,
        carts = listOf(cart),
        datasetId = "test-dataset",
    )

    private fun show(scrollable: Boolean = true, content: @Composable () -> Unit) {
        compose.setContent {
            BikepartTheme(appearance) {
                CompositionLocalProvider(
                    LocalShopMembership provides TestShopSession.admin,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    Surface(Modifier.fillMaxSize()) {
                        if (scrollable) Column(Modifier.verticalScroll(rememberScrollState())) { content() }
                        else content()
                    }
                }
            }
        }
    }

    private fun capture(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File(
            context.getExternalFilesDir(null),
            "metadata-$name-${appearance.name}-$fontScale.png"
        )
        file.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap()
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun assertNoProductIdentifiers() {
        for (value in listOf(product.sku, product.id)) {
            compose.onAllNodesWithText(value, substring = true, useUnmergedTree = true)
                .assertCountEquals(0)
            compose.onAllNodesWithContentDescription(
                value,
                substring = true,
                useUnmergedTree = true
            ).assertCountEquals(0)
        }
    }

    private fun showCatalog(stock: StockSyncOverview = StockSyncOverview()) {
        show(scrollable = true) {
            OfflineCheckoutControls(
                shop, stock, false, "test-phone-code",
                { _, _, _, _, _ -> }, {}, { _, _, _ -> }, { _, _, _ -> })
        }
    }

    @Test
    fun missingOfflineReviewProductUsesUnavailableLabel() {
        showCatalog(
            stock = StockSyncOverview(
                offlineSaleReviews = listOf(
                    OfflineSaleReview(
                        "test-receipt", "test-admin", "test-dataset",
                        """{"lines":[{"productId":"missing-product-id","quantity":1}],"totalRupees":250}"""
                    ),
                )
            )
        )
        compose.onNodeWithText("test-receipt", substring = true).performScrollTo()
            .assertIsDisplayed()
        compose.onAllNodesWithText("missing-product-id", substring = true, useUnmergedTree = true)
            .assertCountEquals(0)
        compose.onNodeWithText("Product unavailable", substring = true).assertExists()
    }

    @Test
    fun missingStockConflictProductUsesUnavailableLabel() {
        showCatalog(
            stock = StockSyncOverview(
                conflicts = listOf(
                    StockSyncOutboxRow(
                        "test-operation", "missing-product-id", "test-admin", "test-dataset",
                        "arrival", "{}", 1, conflict = "test conflict", remoteBalance = 0
                    ),
                )
            )
        )
        compose.onNodeWithText("test conflict", substring = true).performScrollTo()
            .assertIsDisplayed()
        compose.onAllNodesWithText("missing-product-id", substring = true, useUnmergedTree = true)
            .assertCountEquals(0)
        compose.onNodeWithText("Product unavailable", substring = true).assertExists()
    }

    @Test
    fun barcodeLinkResultsHideSkuButKeepBarcodeAndSelection() {
        show { BarcodeLinker(shop, "1234567890123", false, {}, {}, { _, _ -> }) }
        compose.onNodeWithText("1234567890123", substring = true).assertExists()
        compose.onNodeWithText(product.title, substring = true).performClick()
        assertNoProductIdentifiers()
    }

    @Test
    fun unavailableBarcodeTargetsDoNotExposeInternalIds() {
        show {
            Text(
                shop.barcodeTargetLabel(
                    BarcodeTarget(
                        BarcodeTargetKind.Product,
                        "missing-product-id"
                    )
                )
            )
            Text(
                shop.barcodeTargetLabel(
                    BarcodeTarget(
                        BarcodeTargetKind.Template,
                        "missing-template-id"
                    )
                )
            )
        }
        compose.onNodeWithText("missing-product-id").assertDoesNotExist()
        compose.onNodeWithText("missing-template-id").assertDoesNotExist()
        compose.onNodeWithText("Product unavailable").assertExists()
        compose.onNodeWithText("Template unavailable").assertExists()
    }

    @Test
    fun barcodeTargetLabelUsesTitleWithoutSku() {
        show { Text(shop.barcodeTargetLabel(BarcodeTarget(BarcodeTargetKind.Product, product.id))) }
        assertNoProductIdentifiers()
        compose.onNodeWithText(product.title).assertExists()
    }

    @Test
    fun receiptHidesProductIdentifiersButKeepsReceiptReferenceAndSnapshot() {
        val sale = Sale(
            "receipt-reference", cart.id, cart.number, "Test customer", 1_700_000_000_000L,
            1, 250, 300, 50,
            listOf(
                SaleLine(
                    product.id, product.sku, "Original sale title", "Original category",
                    "Original description", "Original fitment", 1, 250, 5, 4, -1
                )
            )
        )
        show { SaleReceipt(sale.copy(customerPhone = "+1 202 555 0100"), history = {}) }
        compose.onNodeWithText("Customer phone: +1 202 555 0100").assertExists()
        compose.onNodeWithText("Original sale title").assertExists()
        compose.onNodeWithText("Original description", substring = true).assertExists()
        compose.onNodeWithText(sale.id, substring = true).assertExists()
        assertNoProductIdentifiers()
    }

    @Test
    fun receivingHidesIdentifiersButKeepsCurrentStockAndFields() {
        show { StockArrivalForm(product, false, null, {}, { _, _, _ -> }) }
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithText("Current stock: 5 pieces").assertExists()
        assertNoProductIdentifiers()
    }

    @Test
    fun tappingPickerProductImmediatelyAddsOneWithoutQuantityForm() {
        val added = mutableListOf<Pair<String, String>>()
        show { CartProductPicker(shop, cart, false, null, { null }, {}, { id, count -> added.add(id to count) }) }
        compose.onNodeWithText(product.title).performScrollTo().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(listOf(product.id to "1"), added) }
        compose.onNodeWithText("Selected product").assertDoesNotExist()
        compose.onNodeWithContentDescription("Pieces to add").assertDoesNotExist()
    }

    @Test
    fun pickerDistinguishesSameNumberDraftsAndRechecksStock() {
        val local = cart.copy(originDeviceId = "local")
        val foreign = cart.copy(id = "second", originDeviceId = "remote")
        val target = mutableStateOf(local)
        val quantity = mutableStateOf(0L)
        val added = mutableListOf<Pair<String, String>>()
        show {
            val snapshot = shop.copy(localOriginDeviceId = "local", carts = listOf(local, foreign),
                products = listOf(product.copy(quantity = quantity.value)))
            CartProductPicker(snapshot, target.value, false, null, { null }, {}, { id, count -> added.add(id to count) })
        }
        compose.onNodeWithText("Draft 1 · Test customer").assertExists()
        compose.runOnIdle { target.value = foreign }
        compose.onNodeWithText("Draft 1 · Other phone · Test customer").assertExists()
        compose.onNodeWithText(product.title).performScrollTo().assertIsNotEnabled().performTouchInput { click() }
        compose.onNodeWithText("Out of stock").assertExists()
        compose.onNodeWithContentDescription("Pieces to add").assertDoesNotExist()
        compose.runOnIdle { quantity.value = 5 }
        compose.onNodeWithText(product.title).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { quantity.value = 0 }
        compose.onNodeWithText(product.title).performScrollTo().assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { org.junit.Assert.assertEquals(listOf(product.id to "1"), added) }
    }

    @Test
    fun cartPickerRowShowsCategoryWithoutSku() {
        show { CartProductPicker(shop, cart, false, null, { null }, {}, { _, _ -> }) }
        assertTrue(
            compose.onAllNodesWithText("Brakes", substring = true).fetchSemanticsNodes()
                .isNotEmpty()
        )
        compose.onNodeWithText("On hand: 5 pieces", substring = true).assertExists()
        assertNoProductIdentifiers()
    }

    @Test
    fun cartLineHidesIdentifiersButKeepsQuantityAndQuote() {
        show {
            CartEditor(
                shop, cart, CartDraft(cart), false, null,
                edit = {}, editPhone = {}, step = { _, _ -> }, add = {}, retry = {}, reload = {},
                removeProduct = {})
        }
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithContentDescription("Increase quantity of ${product.title}").assertExists()
        assertTrue(
            compose.onAllNodesWithText("₹250", substring = true).fetchSemanticsNodes().isNotEmpty()
        )
        assertNoProductIdentifiers()
        capture("cart")
    }

    @Test
    fun productDetailsHideIdentifiersButKeepDescriptionAndStock() {
        show {
            ProductDetailActions(product, false, onEdit = {})
            ProductDetails(shop, product, { null }, false, onCorrection = {}, onReceive = {}, onLabels = {})
        }
        compose.onNodeWithText(product.description).assertExists()
        compose.onNodeWithText("5 pieces").assertExists()
        assertNoProductIdentifiers()
        capture("details")
    }

    @Test
    fun stockRowHidesIdentifiersButKeepsBusinessSummary() {
        show { StockProductRow(shop, product, loadPhoto = { null }, onOpen = {}) }
        compose.onNodeWithText(product.title).assertExists()
        compose.onNodeWithText("Brakes", substring = true).assertExists()
        compose.onNodeWithText("₹250", substring = true).assertExists()
        assertNoProductIdentifiers()
        capture("stock")
    }
}
