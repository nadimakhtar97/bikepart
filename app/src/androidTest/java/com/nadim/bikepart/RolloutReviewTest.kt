package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import com.nadim.bikepart.ui.scanner.*
import com.nadim.bikepart.ui.labels.LabelPreview
import com.nadim.bikepart.ui.reports.ReportsRoute
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.sync.ShopAccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.nadim.bikepart.sync.ShopRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.catalog.*
import com.nadim.bikepart.ui.carts.*
import com.nadim.bikepart.ui.checkout.*
import com.nadim.bikepart.ui.corrections.*
import com.nadim.bikepart.ui.home.*
import com.nadim.bikepart.ui.products.*
import com.nadim.bikepart.ui.receiving.*
import com.nadim.bikepart.ui.sales.*
import com.nadim.bikepart.ui.settings.*
import com.nadim.bikepart.ui.templates.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import org.junit.Rule
import org.junit.Test

class RolloutReviewTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = "rollout-${java.util.UUID.randomUUID()}.db"
    private var salesShop: Shop? = null

    @After fun closeSales() {
        salesShop?.close()
        context.deleteDatabase(database)
    }

    @Test fun staffDraftRestoresFitmentAndDescriptionWithSaveOutsideScroll() {
        val restoration = StateRestorationTester(compose)
        var busy by mutableStateOf(false)
        var saved: ProductFormInput? = null
        restoration.setContent {
            CompositionLocalProvider(
                LocalShopMembership provides TestShopSession.admin.copy(role = ShopRole.Staff),
                LocalDensity provides Density(LocalDensity.current.density, 2f),
            ) {
                BikepartTheme(Appearance.Light) {
                    Box(Modifier.width(360.dp).imePadding()) {
                        val form = ProductFormRouteContext(
                            ShopSnapshot(listOf(Category("parts", "Brakes")), emptyList(), 1, Appearance.Light),
                            null, busy, null, rememberSaveableStateHolder(), "draft", "new",
                            ProductLookups { _, _, _ -> }, { null }, {}, {}, { _, input -> saved = input },
                        )
                        CreateProductRoute(form, CatalogDraft("Brake disc", "parts"))
                    }
                }
            }
        }
        val save = compose.onNodeWithText("Save product")
        save.assertIsDisplayed().assert(!hasAnyAncestor(hasScrollAction()))
        compose.onNodeWithText("Buying price (whole rupees)").assertDoesNotExist()
        compose.onNodeWithText("Add photos").assertDoesNotExist()
        val price = compose.onNodeWithText("Selling price (whole rupees)")
        val description = compose.onNodeWithText("Description (optional)")
        assertTrue(price.getUnclippedBoundsInRoot().bottom <= description.getUnclippedBoundsInRoot().top)
        compose.onNodeWithText("Opening stock (pieces)").performScrollTo().performTextReplacement("3")
        price.performScrollTo().performTextReplacement("75")
        description.performScrollTo().performClick().performTextInput("Synthetic disc")
        save.assertIsDisplayed()
        val unknown = compose.onNodeWithContentDescription("Unknown fitment")
        val assigned = compose.onNodeWithContentDescription("Assigned fitment")
        unknown.assertIsSelected().assertHeightIsAtLeast(48.dp)
        assigned.performScrollTo().assertIsNotSelected().assertHeightIsAtLeast(48.dp).performClick()
        restoration.emulateSavedInstanceStateRestore()
        assigned.assertIsSelected()
        unknown.assertIsNotSelected()
        save.assertIsDisplayed().performClick()
        compose.onNodeWithText("Choose at least one motorcycle model").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(null, saved) }
        unknown.performScrollTo().performClick()
        compose.onNodeWithText("Locations").performScrollTo().assertIsDisplayed()
        save.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals("Synthetic disc", saved?.catalog?.description)
            assertEquals(emptySet<String>(), saved?.catalog?.modelIds)
            assertEquals("75", saved?.priceRupees)
            busy = true
        }
        compose.onNodeWithText("Saving…").assertIsNotEnabled()
        assigned.assertIsNotEnabled()
        unknown.assertIsNotEnabled()
    }

    @Test fun createProductFitmentAndPhotoVariants() {
        val bitmap = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint().apply {
            color = android.graphics.Color.GRAY
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 14f
        }
        android.graphics.Canvas(bitmap).drawCircle(48f, 48f, 34f, paint)
        val bytes = java.io.ByteArrayOutputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        bitmap.recycle()
        val catalog = CatalogDraft("Brake disc", "parts", modelIds = setOf("touring"),
            photo = PhotoReference(LocalBackup.hash(bytes), bytes.size.toLong()))
        var width by mutableIntStateOf(360)
        var theme by mutableStateOf(Appearance.Light)
        var prefilled by mutableStateOf(false)
        compose.setContent {
            val shop = ShopSnapshot(listOf(Category("parts", "Brakes")), emptyList(), 1, theme,
                makes = listOf(MotorcycleMake("make", "Sample")),
                models = listOf(MotorcycleModel("touring", "make", "Touring")))
            CompositionLocalProvider(
                LocalShopMembership provides TestShopSession.admin,
                LocalDensity provides Density(LocalDensity.current.density, if (width == 360) 1f else 1.5f),
            ) {
                BikepartTheme(theme) {
                    Box(Modifier.width(width.dp)) {
                        key(width, theme, prefilled) {
                            val form = ProductFormRouteContext(shop, null, false, null,
                                rememberSaveableStateHolder(), "form", "route", ProductLookups { _, _, _ -> },
                                { bytes }, {}, {}, { _, _ -> })
                            CreateProductRoute(form, catalog.takeIf { prefilled })
                        }
                    }
                }
            }
        }
        fun capture(variant: String) {
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            File(context.getExternalFilesDir(null), "route-9-$variant-$width-$theme.png").outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        for (dp in listOf(360, 412)) for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            compose.runOnIdle { width = dp; theme = mode; prefilled = false }
            val save = compose.onNodeWithText("Save product").assertIsDisplayed()
            val actionTop = save.getUnclippedBoundsInRoot().top
            compose.onNodeWithContentDescription("Assigned fitment").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Assigned fitment").assertIsSelected()
            compose.onNodeWithText("Select at least one motorcycle model. Compatibility is assigned by staff.")
                .performScrollTo().assertIsDisplayed()
            capture("assigned")
            compose.runOnIdle { prefilled = true }
            compose.onNodeWithText("Sample · Touring").performScrollTo().assertIsDisplayed()
            capture("model")
            compose.onNodeWithContentDescription("Remove photo 1").performScrollTo().assertHasClickAction()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithContentDescription("Product photo").fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithContentDescription("Product photo").assertIsDisplayed()
            assertEquals(actionTop, save.assertIsDisplayed().getUnclippedBoundsInRoot().top)
            capture("photo")
        }
    }

    @Test fun syntheticRouteCaptures() {
        val session = runBlocking {
            val shop = Shop.open(context, database)
            salesShop = shop
            val id = shop.createProduct("Brake pads", shop.snapshot().categories.first().id, "", "6", "650")
            val draft = shop.createCart()
            shop.saveCart(draft, 0, "", mapOf(id to "2"))
            shop.checkoutNew(draft, 1, "1500")
            SalesReadSession(shop, TestShopSession.admin)
        }
        val history = BarcodeHistoryReader(MutableStateFlow(null), MutableStateFlow(ShopAccess()))
        val product = Product("part", "sample", "Front brake pads", "parts", "Ceramic pads", 650, 20)
        val template = ProductTemplate("template", CatalogDraft("Brake pads", "parts"), false)
        val cart = Cart("draft", 1, "", 2, listOf(CartLine("part", 2, 650)))
        val sale = Sale("sample", "draft", 1, "", 1700000000000L, 1, 1300, 1500, 200,
            listOf(SaleLine("part", "sample", product.title, "Brakes", "", "", 2, 650, 20, 18, -2)))
        var frame by mutableIntStateOf(1)
        var width by mutableIntStateOf(360)
        var theme by mutableStateOf(Appearance.Light)
        var scale by mutableFloatStateOf(1f)
        compose.setContent {
            val shop = remember(theme) {
                ShopSnapshot(listOf(Category("parts", "Brakes")), listOf(product), 1, theme,
                    templates = listOf(template), carts = listOf(cart))
            }
            CompositionLocalProvider(
                LocalShopMembership provides TestShopSession.admin,
                LocalDensity provides Density(LocalDensity.current.density, scale),
            ) {
                BikepartTheme(theme) {
                    Box(Modifier.width(width.dp).imePadding()) {
                        key(frame, theme, width, scale) {
                            val form = ProductFormRouteContext(shop, product.takeIf { frame == 4 }, false, null,
                                rememberSaveableStateHolder(), "form", "route", ProductLookups { _, _, _ -> },
                                { null }, {}, {}, { _, _ -> })
                            when (frame) {
                                1 -> HomeRoute(shop, emptyList(), false, {}, {}, {}, {}, {}, {}, {})
                                4 -> EditProductRoute(form)
                                5 -> CatalogFieldsRoute(shop, product, false, null, {},
                                    CatalogActions({ _, _ -> }, { _, _ -> }, {}, {}, { _, _ -> }, { _, _, _ -> }))
                                6 -> CorrectionRoute(product, "count", CorrectionKind.PhysicalCount, false, null, {}, { _, _ -> })
                                7 -> ShopRouteColumn {
                                    LabelPreview(shop, product, false, null, {}, { _, _ -> error("No USB") },
                                        { error("No printer") }, { _, _ -> })
                                }
                                8 -> ArrivalRoute(product, "arrival", false, null, {}, { _, _, _ -> })
                                9 -> CreateProductRoute(form, null)
                                10 -> ScanRoute(shop, ScanPurpose.Receiving, false, null, { _, _ -> },
                                    {}, {}, { _, _ -> }, {}, {}, {}, null, history, { _, _, _, _ -> })
                                11 -> CatalogSearchRoute(shop, false, { null }, {}, {}, {}, {})
                                12 -> CartsRoute(shop, false, {}, {}, {}, onCompleted = {})
                                13 -> CartRoute(shop, CartDraft(cart), false, null, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {})
                                14 -> CartProductsRoute(shop, CartDraft(cart), false, null, { null }, {}, {}, { _, _ -> })
                                15 -> CheckoutRoute(shop, cart, null, false, null, {}, { _, _ -> }, {})
                                16 -> ReceiveProductsRoute(shop, false, { null }, {}, {}, {}, {})
                                17 -> MoreRoute(shop, false, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
                                18 -> AppearanceRoute(theme, false, {})
                                20 -> SyncStatusRoute(shop, StockSyncOverview(), ProductPhotoSyncStatus.Ready,
                                    false, "", { _, _, _, _, _ -> }, {}, { _, _, _ -> }, { _, _, _ -> })
                                21 -> DeveloperOptionRoute(false, {})
                                23 -> CategoriesRoute(shop, false, {}, { _, _ -> }, {})
                                24 -> CategoryDetailRoute(shop, "parts", false, null, {},
                                    CategoryFieldActions({ _, _ -> }, { _, _, _ -> }, {}, {}, { _, _ -> }, { _, _, _ -> }))
                                25 -> FindingLookupsRoute(shop, false, {}, {}, {}, {}, { _, _ -> }, {})
                                26 -> ArchivedProductsRoute(shop, { null }, {})
                                27 -> SalesRoute(session, onOpenReceipt = {})
                                29 -> ReportsRoute(session, { _, _ -> }, {}, {})
                                28 -> ReceiptRoute(sale, true, {})
                                30 -> TemplateListRoute(shop, false, {}, {}, {})
                                31 -> TemplateDetailRoute(shop, template, false, { null }, {}, {}, {})
                                32 -> TemplateFormRoute(form, null, false)
                            }
                        }
                    }
                }
            }
        }

        val screens = listOf(1,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,20,21,23,24,25,26,27,28,29,30,31,32)
        for (dp in listOf(360,412)) for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            for (id in screens) {
                compose.runOnIdle {
                    frame = id
                    width = dp
                    theme = mode
                    scale = if (dp == 360) 1f else 1.5f
                }
                compose.waitForIdle()
                if (id == 27 || id == 29) compose.waitUntil(15_000) {
                    compose.onAllNodesWithText("1,300", substring = true).fetchSemanticsNodes().isNotEmpty()
                }
                File(context.getExternalFilesDir(null), "route-$id-$dp-$mode.png").outputStream().use {
                    compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }
}
