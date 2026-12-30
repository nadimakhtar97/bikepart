package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.catalog.ProductLookups
import com.nadim.bikepart.ui.products.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NewProductPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun createFormKeepsSaveVisibleAndPhotoFirstAcrossWidthsAndThemes() {
        val width = mutableStateOf(412)
        val theme = mutableStateOf(Appearance.Light)
        val scale = mutableStateOf(1f)
        val submissions = mutableListOf<ProductFormInput>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixtureFiles = mutableListOf<File>()
        fun samplePart(angle: Float): String {
            val image = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.drawColor(0xffe8e6e3.toInt())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.rotate(angle, 128f, 128f)
            paint.color = 0xff2a2e31.toInt()
            canvas.drawRoundRect(21f, 78f, 74f, 153f, 16f, 16f, paint)
            val lever = Path().apply {
                moveTo(55f, 126f); cubicTo(104f, 117f, 156f, 168f, 226f, 130f)
                lineTo(237f, 153f); cubicTo(154f, 199f, 102f, 145f, 54f, 152f); close()
            }
            canvas.drawPath(lever, paint); canvas.drawCircle(231f, 141f, 15f, paint)
            paint.color = 0xffbabdc0.toInt(); canvas.drawCircle(48f, 116f, 11f, paint)
            paint.color = 0xff55575b.toInt(); canvas.drawCircle(48f, 116f, 6f, paint)
            val file = File.createTempFile("gallery_mock_", ".img", File(context.filesDir, CAMERA_DRAFT_DIRECTORY).apply { mkdirs() })
            fixtureFiles += file
            try { file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            finally { image.recycle() }
            return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file).toString()
        }
        val photoUris = listOf(samplePart(0f), samplePart(-35f))
        val catalog = CatalogDraft("Front brake lever", "brakes", "For Honda Shine",
            attributes = mapOf("position" to AttributeValue.Choices(setOf("front"))), modelIds = setOf("model"))
        val recovered = CameraRecoveryDraft("synthetic", ProductFormMode.Create, "", null, null,
            CameraFormState(catalog.encode(), "40", "450", "280", null, true, false, emptyMap(), setOf("shelf"),
                photoUris, false, null), null, null, 0, "synthetic")
        val shop = ShopSnapshot(listOf(Category("brakes", "Brakes")), emptyList(), 1, Appearance.Light,
            makes = listOf(MotorcycleMake("make", "Honda")), models = listOf(MotorcycleModel("model", "make", "Shine 125")),
            locations = listOf(StorageLocation("shelf", "Shelf A · Bin 03")),
            attributes = listOf(CategoryAttribute("position", "brakes", "Position", AttributeType.SingleChoice, false, "")),
            options = listOf(AttributeOption("front", "position", "Front")))
        compose.setContent {
            key(width.value, theme.value, scale.value) {
                BikepartTheme(theme.value) {
                    CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin,
                        LocalDensity provides Density(LocalDensity.current.density, scale.value)) {
                        Box(Modifier.width(width.value.dp)) {
                            val form = ProductFormRouteContext(shop, null, false, null, rememberSaveableStateHolder(),
                                "new-product", "create", ProductLookups { _, _, _ -> }, { null }, {}, {}, { _, value -> submissions += value },
                                recoveredCameraDraft = recovered)
                            CreateProductRoute(form, null)
                        }
                    }
                }
            }
        }
        fun capture(name: String) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            try { File(context.getExternalFilesDir(null), name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            finally { bitmap.recycle() }
        }
        for (dp in listOf(412, 320)) for (appearance in listOf(Appearance.Light, Appearance.Dark)) for (font in listOf(1f, 2f)) {
            compose.runOnIdle { width.value = dp; theme.value = appearance; scale.value = font; submissions.clear() }
            val save = compose.onNodeWithText("Save product")
            save.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            val footer = save.getUnclippedBoundsInRoot()
            val photos = compose.onNodeWithText("Product photos (optional)")
            photos.assertIsDisplayed()
            val title = compose.onNodeWithContentDescription("Title (required)")
            assertTrue("Photo section must precede basic details", photos.getUnclippedBoundsInRoot().top < title.getUnclippedBoundsInRoot().top)
            if (dp == 412 && appearance == Appearance.Light && font == 1f) {
                compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Product photo").fetchSemanticsNodes().size >= 2 }
                capture("new-product-412-light-top.png")
            }
            val buy = compose.onNodeWithContentDescription("Buying price (whole rupees)").performScrollTo().assertIsDisplayed()
            val sell = compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().assertIsDisplayed()
            if (dp == 412 && font == 1f) {
                assertEquals("Prices should share one row", buy.getUnclippedBoundsInRoot().top, sell.getUnclippedBoundsInRoot().top)
            } else {
                assertTrue("Narrow or large text must stack prices", buy.getUnclippedBoundsInRoot().top < sell.getUnclippedBoundsInRoot().top)
            }
            compose.onNodeWithContentDescription("Opening stock (pieces)").performScrollTo().performTextReplacement("40")
            buy.performScrollTo().performTextReplacement("280")
            sell.performScrollTo().performTextReplacement("450")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            if (dp == 412 && appearance == Appearance.Light && font == 1f) capture("new-product-412-light-prices.png")
            compose.onNodeWithText("Fitment and locations").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Search locations").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Shelf A · Bin 03").performScrollTo().assertIsDisplayed()
            assertEquals("Save must stay fixed as the form scrolls", footer, save.getUnclippedBoundsInRoot())
            if (dp == 412 && appearance == Appearance.Light && font == 1f) capture("new-product-412-light-lower.png")
            if (dp == 320 && appearance == Appearance.Dark && font == 2f) capture("new-product-320-dark-large.png")
            save.assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertEquals(1, submissions.size)
                val value = submissions.single()
                assertEquals("Front brake lever", value.catalog.title)
                assertEquals("40", value.openingPieces)
                assertEquals("280", value.buyingPriceRupees)
                assertEquals("450", value.priceRupees)
                assertEquals(photoUris, value.photoUris)
                assertEquals(setOf("model"), value.catalog.modelIds)
                assertEquals(setOf("shelf"), value.locationIds)
            }
        }
        fixtureFiles.forEach { it.delete() }
    }
}
