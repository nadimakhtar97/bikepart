package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.products.ProductDetailRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ProductDetailsPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())

    private fun picture(color: Int): Pair<PhotoReference, ByteArray> {
        val bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
        val bytes = try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
        return PhotoReference(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, bytes.size.toLong()) to bytes
    }

    @Test fun dailyActionsGalleryAndMenuRemainUsableAcrossWidthsThemesAndLargeText() {
        val images = mapOf(picture(android.graphics.Color.BLUE), picture(android.graphics.Color.GREEN))
        val part = Product("p", "PRIVATE-SKU", "Front brake pad assembly", "c", "Ceramic replacement pads",
            650, 20, modelIds = setOf("model"), locationIds = setOf("shelf"),
            photo = images.keys.first(), additionalPhotos = images.keys.drop(1), buyingPriceRupees = 400)
        val shop = ShopSnapshot(listOf(Category("c", "Brakes")), listOf(part), 1, Appearance.Light,
            makes = listOf(MotorcycleMake("make", "Honda")), models = listOf(MotorcycleModel("model", "make", "Shine")),
            locations = listOf(StorageLocation("shelf", "Shelf A2")), datasetId = "synthetic")
        val width = mutableStateOf(360)
        val appearance = mutableStateOf(Appearance.Light)
        val scale = mutableStateOf(1f)
        val actions = mutableListOf<String>()
        val history = StockHistoryReader(MutableStateFlow(null), MutableStateFlow(ShopAccess()))
        compose.setContent {
            key(width.value, appearance.value, scale.value) {
                BikepartTheme(appearance.value) {
                    CompositionLocalProvider(
                        LocalShopMembership provides admin,
                        LocalDensity provides Density(LocalDensity.current.density, scale.value),
                    ) {
                        Box(Modifier.width(width.value.dp)) {
                            ProductDetailRoute(shop, part, null, false, null, { images[it] }, history,
                                onEdit = { actions += "edit" }, onManageFields = { actions += "fields" },
                                onCopy = { actions += "copy" }, onMakeTemplate = { actions += "template" },
                                onCorrection = { actions += it.name }, onArchive = { actions += "archive" },
                                onReceive = { actions += "receive" }, onLabels = { actions += "labels" },
                                onChange = {}, onThresholdSave = { actions += "threshold:$it" },
                                onDelete = { actions += "delete" })
                        }
                    }
                }
            }
        }
        for (dp in listOf(320, 412)) for (theme in listOf(Appearance.Light, Appearance.Dark)) for (font in listOf(1f, 2f)) {
            compose.runOnIdle { width.value = dp; appearance.value = theme; scale.value = font; actions.clear() }
            compose.onNodeWithText(part.title).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Selling price: ₹650").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("20 pieces").assertExists()
            compose.onNodeWithTag("productDetailsGallery").performScrollTo().assertIsDisplayed()
            if ((dp == 320 && theme == Appearance.Light && font == 1f) ||
                (dp == 412 && theme == Appearance.Dark && font == 2f)
            ) {
                compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Product photo", substring = true).fetchSemanticsNodes().isNotEmpty() }
                val context = ApplicationProvider.getApplicationContext<Context>()
                val screenshot = File(context.getExternalFilesDir(null), "product-details-$dp-${theme.name}-$font.png")
                val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
                try { screenshot.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                finally { bitmap.recycle() }
            }
            compose.onAllNodesWithContentDescription("View photo 1", useUnmergedTree = true).assertCountEquals(1)
            compose.onNodeWithTag("productDetailsGallery").performTouchInput { swipeLeft() }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("2 / 2").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("View photo 2").performClick()
            compose.onNodeWithTag("photoPager").assertIsDisplayed()
            compose.onNodeWithContentDescription("Delete photo").assertDoesNotExist()
            compose.onNodeWithContentDescription("Close").performClick()

            fun click(label: String) = compose.onNodeWithText(label).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
            click("Receive stock")
            click("Correct stock")
            click("Record physical count")
            click("Correct stock")
            click("Record damage")
            click("Correct stock")
            click("Record loss")
            click("Preview product labels")
            compose.onNodeWithText("Honda · Shine").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Location: Shelf A2").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(part.description).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Low-stock alert").performScrollTo().assertIsDisplayed()
            click("Save threshold")
            compose.onNodeWithText("Edit details").assertDoesNotExist()
            val captureEvidence = (dp == 320 && theme == Appearance.Light && font == 1f) ||
                (dp == 412 && theme == Appearance.Dark && font == 2f)
            if (captureEvidence) {
                compose.onNodeWithContentDescription("More product actions").performClick()
                capture("menu-$dp-${theme.name}-$font")
                compose.onNodeWithText("Edit details").performScrollTo().performClick()
            } else compose.clickProductDetailAction("Edit details")
            val menuLabels = listOf("Copy catalog details") +
                (if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) listOf("Create template from product") else emptyList()) + "Manage product fields"
            for (label in menuLabels) {
                compose.onNodeWithContentDescription("More product actions").assertWidthIsAtLeast(48.dp).performClick()
                if (!BuildConfig.PRODUCT_TEMPLATES_ENABLED) compose.onNodeWithText("Create template from product").assertDoesNotExist()
                compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
            }
            compose.clickProductDetailAction("Archive product")
            compose.onNodeWithText("Archive product?").assertIsDisplayed()
            if (captureEvidence) capture("archive-$dp-${theme.name}-$font")
            compose.onNodeWithText("Cancel").performClick()
            compose.runOnIdle { assertTrue("archive" !in actions) }
            compose.confirmProductLifecycleAction("Archive product")
            compose.clickProductDetailAction("Delete product")
            compose.onNodeWithText("Delete product?").assertIsDisplayed()
            if (captureEvidence) capture("delete-$dp-${theme.name}-$font")
            compose.onNodeWithText("Cancel").performClick()
            compose.runOnIdle { assertTrue("delete" !in actions) }
            compose.clickProductDetailAction("Delete product")
            compose.onNode(hasText("Delete product") and hasAnyAncestor(isDialog())).performClick()
            compose.runOnIdle {
                assertEquals(listOf("receive", "PhysicalCount", "Damage", "Loss", "labels", "threshold:1", "edit",
                    "copy") + (if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) listOf("template") else emptyList()) +
                    listOf("fields", "archive", "delete"), actions)
            }
        }
    }

    private fun capture(label: String) {
        compose.waitForIdle()
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(350)
        val file = File(instrumentation.targetContext.getExternalFilesDir(null), "product-overflow-$label.png")
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        instrumentation.uiAutomation.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/product-overflow-$label.png")
            .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    }

    @Test fun permissionsKeepIndependentMutationsAndPrivatePhotosHidden() {
        val image = picture(android.graphics.Color.BLUE)
        val part = Product("p", "PRIVATE-SKU", "Part", "c", "", 650, 2, photo = image.first, buyingPriceRupees = 400)
        val shop = ShopSnapshot(listOf(Category("c", "Brakes")), listOf(part), 1, Appearance.Light)
        val member = mutableStateOf(ShopMembership("staff", ShopRole.Staff, setOf(ShopPermission.ReceiveStock)))
        val history = StockHistoryReader(MutableStateFlow(null), MutableStateFlow(ShopAccess()))
        val privateLoads = java.util.concurrent.atomic.AtomicInteger()
        val busy = mutableStateOf(false)
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                CompositionLocalProvider(LocalShopMembership provides member.value) {
                    ProductDetailRoute(shop, part, null, busy.value, null, { privateLoads.incrementAndGet(); image.second }, history,
                        onEdit = {}, onManageFields = {}, onCopy = {}, onMakeTemplate = {}, onCorrection = {},
                        onArchive = {}, onReceive = {}, onLabels = {}, onChange = {}, onThresholdSave = {})
                }
            }
        }
        compose.onNodeWithText("Receive stock").performScrollTo().assertIsEnabled()
        compose.onNodeWithText("Correct stock").assertDoesNotExist()
        compose.onNodeWithText("Preview product labels").assertDoesNotExist()
        compose.onNodeWithText("Edit details").assertDoesNotExist()
        compose.onNodeWithContentDescription("More product actions").assertDoesNotExist()
        compose.onNodeWithTag("productDetailsGallery").assertDoesNotExist()
        compose.onNodeWithText("Buying price: ₹400").assertDoesNotExist()
        compose.runOnIdle { member.value = member.value.copy(permissions = setOf(ShopPermission.CorrectStock)) }
        compose.onNodeWithText("Receive stock").assertDoesNotExist()
        compose.onNodeWithText("Correct stock").performScrollTo().assertIsEnabled()
        compose.runOnIdle { member.value = member.value.copy(permissions = setOf(ShopPermission.EditProducts)) }
        compose.onNodeWithText("Correct stock").assertDoesNotExist()
        compose.onNodeWithText("Edit details").assertDoesNotExist()
        compose.onNodeWithContentDescription("More product actions").assertIsEnabled().performClick()
        compose.onNodeWithText("Preview product labels").assertDoesNotExist()
        compose.onNodeWithText("Edit details").assertIsEnabled()
        compose.onNodeWithText("Archive product").performScrollTo().assertIsEnabled()
        compose.onNodeWithText("Delete product").performScrollTo().assertIsEnabled()
        compose.runOnIdle { busy.value = true }
        compose.onNodeWithContentDescription("More product actions").assertIsNotEnabled()
        compose.onNodeWithText("Delete product").assertIsNotEnabled()
        androidx.test.espresso.Espresso.pressBack()
        compose.runOnIdle { assertEquals(0, privateLoads.get()) }
    }

    @Test fun collapsedHistoryKeepsPaginationAndPermissionBoundaries() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shop = runBlocking { Shop.open(context, "details-history-${System.nanoTime()}.db") }
        try {
            val snapshot = runBlocking {
                val category = shop.snapshot().categories.first().id
                val id = shop.createProduct("History part", category, "", "20", "650")
                repeat(21) { shop.correctStock("correction-$it", id, CorrectionKind.PhysicalCount, "20", "Correction reason $it") }
                repeat(21) { shop.receiveStock("arrival-$it", id, "1", (10 + it).toString()) }
                val cart = shop.createCart()
                shop.saveCart(cart, 0, "", mapOf(id to "1"))
                val saved = shop.snapshot().carts.single { it.id == cart }
                shop.checkout(saved.id, saved.editVersion, "650")
                shop.snapshot()
            }
            val part = snapshot.products.single { it.title == "History part" }
            val member = mutableStateOf(admin)
            val access = MutableStateFlow(ShopAccess(admin.uid, admin, ShopAccess.Status.Verified))
            val history = StockHistoryReader(MutableStateFlow(shop), access)
            val session = mutableStateOf(SalesReadSession(shop, admin))
            compose.setContent {
                BikepartTheme(Appearance.Light) {
                    CompositionLocalProvider(LocalShopMembership provides member.value) {
                        ProductDetailRoute(snapshot, part, session.value, false, null, { null }, history,
                            onEdit = {}, onManageFields = {}, onCopy = {}, onMakeTemplate = {}, onCorrection = {},
                            onArchive = {}, onReceive = {}, onLabels = {}, onChange = {}, onThresholdSave = {})
                    }
                }
            }
            fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
            fun await(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
            val correction = compose.onNodeWithText("Stock correction history")
            correction.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Collapsed"))
            compose.onNodeWithText("Correction reason 20").assertDoesNotExist()
            tap("Stock correction history")
            correction.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Expanded"))
            await("Correction reason 20")
            tap("Older corrections")
            await("Correction reason 0")
            tap("Stock correction history")
            compose.onNodeWithText("Correction reason 0").assertDoesNotExist()
            tap("Stock correction history")
            await("Correction reason 0")
            tap("Newer corrections")
            await("Correction reason 20")
            tap("Stock correction history")
            tap("Stock arrival history")
            await("Received 1 pieces · ₹30 per piece")
            tap("Older arrivals")
            await("Received 1 pieces · ₹10 per piece")
            tap("Stock arrival history")
            tap("Stock arrival history")
            await("Received 1 pieces · ₹10 per piece")
            tap("Stock arrival history")
            tap("Sale stock history")
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Cash sale · Sale", substring = true).fetchSemanticsNodes().isNotEmpty() }
            val staff = ShopMembership("staff", ShopRole.Staff, emptySet())
            compose.runOnIdle { member.value = staff; access.value = ShopAccess(staff.uid, staff, ShopAccess.Status.Verified) }
            compose.onNodeWithText("Stock correction history").assertDoesNotExist()
            compose.onNodeWithText("Stock arrival history").assertDoesNotExist()
            compose.onNodeWithText("Sale stock history").assertDoesNotExist()
            compose.onAllNodesWithText("Cash sale · Sale", substring = true).assertCountEquals(0)
            val reader = staff.copy(permissions = setOf(ShopPermission.ReadSales))
            compose.runOnIdle {
                member.value = reader
                access.value = ShopAccess(reader.uid, reader, ShopAccess.Status.Verified)
                session.value = SalesReadSession(shop, reader)
            }
            compose.onNodeWithText("Stock correction history").assertDoesNotExist()
            compose.onNodeWithText("Stock arrival history").assertDoesNotExist()
            tap("Sale stock history")
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Cash sale · Sale", substring = true).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle {
                member.value = staff
                access.value = ShopAccess(staff.uid, staff, ShopAccess.Status.Verified)
            }
            compose.waitForIdle()
        } finally { shop.close() }
    }
}
