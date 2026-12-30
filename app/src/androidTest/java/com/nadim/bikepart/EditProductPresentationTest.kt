package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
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
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.ui.catalog.ProductLookups
import com.nadim.bikepart.ui.products.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditProductPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun editFormKeepsSaveVisibleAndPhotoFirstAcrossWidthsAndThemes() {
        val width = mutableStateOf(412)
        val theme = mutableStateOf(Appearance.Light)
        val scale = mutableStateOf(1f)
        val member = mutableStateOf(TestShopSession.admin)
        val submissions = mutableListOf<ProductFormInput>()
        val fixturePhotos = mutableMapOf<PhotoReference, ByteArray>()
        fun samplePart(angle: Float): PhotoReference {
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
            val bytes = ByteArrayOutputStream().use { out -> image.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
            image.recycle()
            val photo = PhotoReference(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, bytes.size.toLong())
            fixturePhotos[photo] = bytes
            return photo
        }
        val photos = listOf(samplePart(0f), samplePart(-35f))
        val product = Product("lever", "BP-001042", "Front brake lever", "brakes", "For Honda Shine", 450, 40,
            attributes = mapOf("position" to AttributeValue.Choices(setOf("front"))),
            modelIds = setOf("model"), locationIds = setOf("shelf"), photo = photos.first(),
            additionalPhotos = photos.drop(1), buyingPriceRupees = 280)
        val shop = ShopSnapshot(listOf(Category("brakes", "Brakes")), listOf(product), 1, Appearance.Light,
            makes = listOf(MotorcycleMake("make", "Honda")), models = listOf(MotorcycleModel("model", "make", "Shine 125")),
            locations = listOf(StorageLocation("shelf", "Shelf A · Bin 03")),
            attributes = listOf(CategoryAttribute("position", "brakes", "Position", AttributeType.SingleChoice, false, "")),
            options = listOf(AttributeOption("front", "position", "Front")))
        compose.setContent {
            key(width.value, theme.value, scale.value, member.value) {
                BikepartTheme(theme.value) {
                    CompositionLocalProvider(LocalShopMembership provides member.value,
                        LocalDensity provides Density(LocalDensity.current.density, scale.value)) {
                        Box(Modifier.width(width.value.dp)) {
                            val form = ProductFormRouteContext(shop, product, false, null, rememberSaveableStateHolder(),
                                "edit-product", "edit", ProductLookups { _, _, _ -> }, { fixturePhotos[it] }, {}, {}, { mode, value ->
                                    assertEquals(ProductFormMode.Edit, mode); submissions += value
                                })
                            EditProductRoute(form)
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
            val photoSection = compose.onNodeWithText("Product photos (optional)")
            photoSection.assertIsDisplayed()
            val title = compose.onNodeWithContentDescription("Title (required)")
            assertTrue("Photo section must precede basic details", photoSection.getUnclippedBoundsInRoot().top < title.getUnclippedBoundsInRoot().top)
            if (dp == 412 && appearance == Appearance.Light && font == 1f) {
                compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Product photo", useUnmergedTree = true).fetchSemanticsNodes().size >= 2 }
                compose.onNodeWithContentDescription("Replace photo 1").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                compose.onNodeWithContentDescription("Remove photo 1").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                compose.onNodeWithText("Add photos").assertIsDisplayed()
                capture("edit-product-412-light-top.png")
            }
            val buy = compose.onNodeWithContentDescription("Buying price (whole rupees)").performScrollTo().assertIsDisplayed()
            val sell = compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().assertIsDisplayed()
            if (dp == 412 && font == 1f) {
                assertEquals("Prices should share one row", buy.getUnclippedBoundsInRoot().top, sell.getUnclippedBoundsInRoot().top)
            } else {
                assertTrue("Narrow or large text must stack prices", buy.getUnclippedBoundsInRoot().top < sell.getUnclippedBoundsInRoot().top)
            }
            compose.onNodeWithContentDescription("Opening stock (pieces)").assertDoesNotExist()
            compose.onNodeWithText("Selling price changes update this product's lines in every draft.").assertExists()
            buy.performScrollTo().performTextReplacement("280")
            sell.performScrollTo().performTextReplacement("460")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            if (dp == 412 && appearance == Appearance.Light && font == 1f) capture("edit-product-412-light-prices.png")
            compose.onNodeWithText("Fitment and locations").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Search locations").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Shelf A · Bin 03").performScrollTo().assertIsDisplayed()
            assertEquals("Save must stay fixed as the form scrolls", footer, save.getUnclippedBoundsInRoot())
            if (dp == 412 && appearance == Appearance.Light && font == 1f) capture("edit-product-412-light-lower.png")
            if (dp == 320 && appearance == Appearance.Dark && font == 2f) capture("edit-product-320-dark-large.png")
            save.assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertEquals(1, submissions.size)
                val value = submissions.single()
                assertEquals("Front brake lever", value.catalog.title)
                assertEquals("0", value.openingPieces)
                assertEquals("280", value.buyingPriceRupees)
                assertEquals("460", value.priceRupees)
                assertEquals("460", value.sellingPriceEditRupees)
                assertEquals(photos, value.photoDraft?.items?.map { it.reference })
                assertEquals(setOf("model"), value.catalog.modelIds)
                assertEquals(setOf("shelf"), value.locationIds)
            }
        }
        compose.runOnIdle {
            width.value = 412; theme.value = Appearance.Light; scale.value = 1f
            member.value = ShopMembership("test-owner", ShopRole.Owner, emptySet())
            submissions.clear()
        }
        compose.onNodeWithText("Product photos (optional)").assertDoesNotExist()
        compose.onNodeWithContentDescription("Buying price (whole rupees)").assertDoesNotExist()
        compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save product").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, submissions.size)
            assertEquals(null, submissions.single().sellingPriceEditRupees)
            assertEquals(null, submissions.single().photoDraft)
        }
    }
    @Test fun editSupportsRetiredCategoryMappingAndProductOnlyChoices() {
        val oldCategory = Category("old", "Old category", deleted = true)
        val activeCategory = Category("active", "Active category")
        val oldGrade = CategoryAttribute("old-grade", oldCategory.id, "Old grade", AttributeType.Text, false, "")
        val newGrade = CategoryAttribute("new-grade", activeCategory.id, "New grade", AttributeType.Text, false, "")
        val finish = CategoryAttribute("finish", oldCategory.id, "Finish", AttributeType.SingleChoice, false, "", productId = "part")
        val product = Product("part", "BP-42", "Sample part", oldCategory.id, "", 80, 5,
            attributes = mapOf(oldGrade.id to AttributeValue.Text("Grade A"), finish.id to AttributeValue.Choices(setOf("matt"))))
        val shop = mutableStateOf(ShopSnapshot(listOf(oldCategory, activeCategory), listOf(product), 1, Appearance.Light,
            attributes = listOf(oldGrade, newGrade, finish), options = listOf(AttributeOption("matt", finish.id, "Matt"))))
        val submissions = mutableListOf<ProductFormInput>()
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin) {
                    EditProductRoute(ProductFormRouteContext(shop.value, product, false, null,
                        rememberSaveableStateHolder(), "edit-category", "edit-category",
                        ProductLookups { definition, name, selected ->
                            assertEquals(finish.id, definition)
                            shop.value = shop.value.copy(options = shop.value.options + AttributeOption("gloss", definition, name))
                            selected("gloss")
                        }, { null }, {}, {}, { _, value -> submissions += value }))
                }
            }
        }
        compose.onNodeWithText("Old category").assertExists()
        compose.onNodeWithText("This category was deleted.", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save product").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(oldCategory.id, submissions.single().catalog.categoryId)
            assertEquals(product.attributes, submissions.single().catalog.attributes)
            submissions.clear()
        }
        compose.onNodeWithContentDescription("Search categories").performScrollTo().performTextInput("Active")
        compose.onNode(hasText(activeCategory.name) and hasClickAction() and !hasSetTextAction()).performClick()
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Category change").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(newGrade.name) and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithContentDescription("Search or add Finish option").performScrollTo().performTextInput("Gloss")
        compose.onNodeWithText("Add option").performScrollTo().performClick()
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Save product").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(activeCategory.id, submissions.single().catalog.categoryId)
            assertEquals(mapOf(oldGrade.id to newGrade.id), submissions.single().categoryMappings)
            assertEquals(AttributeValue.Choices(setOf("gloss")), submissions.single().catalog.attributes[finish.id])
            assertEquals(null, submissions.single().sellingPriceEditRupees)
        }
    }

}
