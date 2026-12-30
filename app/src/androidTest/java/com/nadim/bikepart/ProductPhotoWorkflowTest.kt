package com.nadim.bikepart

import dagger.hilt.android.testing.HiltAndroidTest
import android.app.Activity
import android.app.Instrumentation.ActivityResult
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.Shop
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

@HiltAndroidTest
class ProductPhotoWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun allowNotifications() = grantNotificationPermission()

    @Test fun detailsSwipesReadOnlyAndEditDeletesOnlyOnSave() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val title = "Gallery ${System.nanoTime()}"
        fun image(color: Int): PhotoChange.Import {
            val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            val bytes = java.io.ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                output.toByteArray()
            }
            bitmap.recycle()
            return PhotoChange.Import { bytes.inputStream() }
        }
        val before = runBlocking { Shop.open(context).use { shop ->
            val id = shop.createFromCatalog(
                com.nadim.bikepart.shop.CatalogDraft(title, shop.snapshot().categories.first().id), "1", "50",
                photo = image(android.graphics.Color.RED), additionalPhotos = listOf(image(android.graphics.Color.GREEN), image(android.graphics.Color.BLUE)),
            )
            shop.snapshot().products.single { it.id == id }
        } }
        fun saved() = runBlocking { Shop.open(context).use { shop -> shop.snapshot().products.single { it.id == before.id } } }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Stock")
            click("Stock")
            click(title)
            await("Product details")
            await("1 / 3")
            compose.onNodeWithTag("productDetailsGallery").performScrollTo().performTouchInput {
                swipeLeft(startX = width * 0.75f, endX = width * 0.25f, durationMillis = 400)
            }
            await("2 / 3")
            clickDescription("View photo 2")
            await("2 / 3")
            compose.onNodeWithContentDescription("Delete photo").assertDoesNotExist()
            compose.onNodeWithTag("photoPager").performTouchInput { swipeLeft() }
            await("3 / 3")
            compose.onNodeWithTag("photoPager").performTouchInput { swipeRight() }
            await("2 / 3")
            compose.onNodeWithContentDescription("Close").performClick()
            openPhotoEditor()
            clickDescription("View photo 2")
            clickViewerDelete()
            await("2 / 2")
            assertEquals(before, saved())
            androidx.test.espresso.Espresso.pressBack()
            click("Save product")
            await("Product details")
            assertEquals(before.photo, saved().photo)
            assertEquals(before.additionalPhotos.drop(1), saved().additionalPhotos)
            openPhotoEditor()
            clickDescription("View photo 1")
            repeat(2) { clickViewerDelete() }
            awaitDescription("No product photo")
            androidx.test.espresso.Espresso.pressBack()
            await("Product details")
            assertEquals(before.additionalPhotos.drop(1), saved().additionalPhotos)
            openPhotoEditor()
            clickDescription("View photo 2")
            await("2 / 2")
        }
    }

    @Test fun undecodablePhotosAndRemovalStayUsableAcrossThemesAndFontScales() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val originalScale = android.provider.Settings.System.getFloat(context.contentResolver, android.provider.Settings.System.FONT_SCALE, 1f)
        val originalAppearance = runBlocking { Shop.open(context).use { it.snapshot().appearance } }
        val title = "Workshop replacement assembly with a long staff supplied identification ${System.nanoTime()}"
        val id = runBlocking { Shop.open(context).use { shop ->
            shop.createProduct(title, shop.snapshot().categories.first().id, "Photo decoding must not hide the product", "12", Long.MAX_VALUE.toString())
        } }
        var scenario: ActivityScenario<MainActivity>? = null
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        fun screenshot(name: String) {
            val file = File(context.getExternalFilesDir(null), "$name.png")
            file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        try {
            for (scale in listOf(1f, 2f)) for (mode in listOf(Appearance.Light, Appearance.Dark)) {
                scenario?.close()
                shell("settings put system font_scale $scale")
                val before = runBlocking { Shop.open(context).use { shop ->
                    shop.setAppearance(mode)
                    val product = shop.snapshot().products.single { it.id == id }
                    shop.editProduct(id, title, product.categoryId, product.description, photo = PhotoChange.Import { "undecodable".byteInputStream() })
                    shop.snapshot()
                } }
                scenario = ActivityScenario.launch(MainActivity::class.java)
                await("Stock")
                click("Stock")
                click(title)
                awaitDescription("Photo unavailable")
                compose.onNodeWithText("12 pieces").assertExists()
                compose.onNodeWithText("₹92,23,37,20,36,85,47,75,807").assertExists()
                screenshot("photo-fallback-${mode.name}-$scale")
                runBlocking { Shop.open(context).use { assertEquals(before, it.snapshot()) } }
                openPhotoEditor()
                compose.onNodeWithContentDescription("Photo unavailable").performScrollTo()
                    .assertHeightIsAtLeast(48.dp)
                compose.onNodeWithContentDescription("Remove photo 1").performScrollTo()
                    .assertHeightIsAtLeast(48.dp)
                compose.onNodeWithContentDescription("Replace photo 1").performScrollTo()
                    .assertHeightIsAtLeast(48.dp)
                screenshot("photo-controls-${mode.name}-$scale")
                clickDescription("Remove photo 1")
                awaitDescription("No product photo")
                compose.onNodeWithText("Add photos").performScrollTo().assertHeightIsAtLeast(48.dp)
                screenshot("photo-empty-${mode.name}-$scale")
                click("Save product")
                await("Product details")
                awaitDescription("No product photo")
            }
        } finally {
            scenario?.close()
            shell("settings put system font_scale $originalScale")
            runBlocking { Shop.open(context).use { it.setAppearance(originalAppearance) } }
        }
    }

    @Test fun adminCanSelectReplaceRemoveAndReopenOwnedPhotos() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val title = "Photographed workshop part ${System.nanoTime()}"
        // Synthetic picker transport fixture, never bundled as shop content.
        val source = File(context.cacheDir, "$title.png")
        val additional = File(context.cacheDir, "$title-additional.png")
        val replacement = File(context.cacheDir, "$title-replacement.png")
        val uri = Uri.fromFile(source)
        val bitmap = Bitmap.createBitmap(20, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GRAY) }
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.eraseColor(android.graphics.Color.LTGRAY)
        additional.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.eraseColor(android.graphics.Color.DKGRAY)
        replacement.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        Intents.init()
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            val selection = Intent().apply {
                clipData = ClipData.newRawUri("Product photos", uri).apply {
                    addItem(ClipData.Item(Uri.fromFile(additional)))
                }
            }
            Intents.intending(hasAction(MediaStore.ACTION_PICK_IMAGES)).respondWith(ActivityResult(Activity.RESULT_OK, selection))
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("Add product")
            click("Add product")
            compose.onNodeWithText("Title (required)").performTextInput(title)
            compose.onNodeWithContentDescription("Search categories").performScrollTo().performTextInput("Bolts")
            compose.onNode(hasText("Bolts") and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            compose.onNode(hasContentDescription("Selling price (whole rupees)") and hasSetTextAction()).performScrollTo().performTextInput("80")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            click("Choose from gallery")
            awaitDescription("Product photo")
            scenario.recreate()
            click("Save product")
            await("Product details")
            val saved = runBlocking { Shop.open(context).use { it.snapshot().products.single { it.title == title } } }
            val first = saved.photo!!
            val second = saved.additionalPhotos.single()
            assertTrue(source.delete())
            assertTrue(additional.delete())
            scenario.close()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("Stock")
            click("Stock")
            click(title)
            await("1 / 2")
            awaitDescription("Product photo")
            openPhotoEditor()
            awaitDescription("Product photo")
            Intents.intending(hasAction(MediaStore.ACTION_PICK_IMAGES)).respondWith(ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(replacement))))
            clickDescription("Replace photo 2")
            compose.onNode(hasText("Choose from gallery") and hasAnyAncestor(isDialog())).performClick()
            clickDescription("View photo 2")
            await("2 / 2")
            clickViewerDelete()
            await("1 / 1")
            compose.onNodeWithContentDescription("Close").performClick()
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            click("Add photos")
            compose.onNode(hasText("Choose from gallery") and hasAnyAncestor(isDialog())).performClick()
            clickDescription("View photo 2")
            await("2 / 2")
            compose.onNodeWithContentDescription("Close").performClick()
            androidx.test.espresso.Espresso.pressBack()
            await("Product details")
            openPhotoEditor()
            clickDescription("Replace photo 1")
            compose.onNode(hasText("Choose from gallery") and hasAnyAncestor(isDialog())).performClick()
            awaitDescription("Product photo")
            click("Save product")
            await("Product details")
            runBlocking { Shop.open(context).use { shop -> assertNotEquals(first, shop.snapshot().products.single { it.title == title }.photo) } }
            assertTrue(replacement.delete())
            openPhotoEditor()
            clickDescription("Remove photo 1")
            click("Save product")
            await("Product details")
            runBlocking { Shop.open(context).use { shop ->
                val remaining = shop.snapshot().products.single { it.title == title }
                assertEquals(second, remaining.photo)
                assertTrue(remaining.additionalPhotos.isEmpty())
                assertNotNull(shop.readPhoto(second))
                assertNotNull(shop.readPhoto(first))
            } }
        } finally {
            scenario?.close()
            Intents.release()
            source.delete()
            additional.delete()
            replacement.delete()
        }
    }

    @Test fun adminCanTakePhotoOnTheSpotForProduct() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val title = "Camera captured workshop part ${System.nanoTime()}"
        Intents.init()
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, android.Manifest.permission.CAMERA,
            )
            val capture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.CYAN) }
            Intents.intending(hasAction(MediaStore.ACTION_IMAGE_CAPTURE)).respondWith(
                ActivityResult(Activity.RESULT_OK, Intent().putExtra("data", capture)),
            )
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("Add product")
            click("Add product")
            compose.onNodeWithText("Title (required)").performTextInput(title)
            compose.onNodeWithContentDescription("Search categories").performScrollTo().performTextInput("Bolts")
            compose.onNode(hasText("Bolts") and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            compose.onNode(hasContentDescription("Selling price (whole rupees)") and hasSetTextAction()).performScrollTo().performTextInput("120")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            click("Take photo")
            awaitDescription("Product photo")
            scenario.recreate()
            click("Save product")
            await("Product details")
            runBlocking { Shop.open(context).use { shop ->
                val product = shop.snapshot().products.single { it.title == title }
                assertNotNull(product.photo)
            } }
        } finally {
            scenario?.close()
            Intents.release()
        }
    }

    private fun click(text: String) {
        val node = compose.onNodeWithText(text)
        if (text == "Save product") node.scrollProductSaveIntoView()
        else if (text !in listOf("Stock", "Home", "More", "Back")) node.performScrollTo()
        node.performClick()
    }
    private fun openPhotoEditor() {
        compose.clickProductDetailAction("Edit details")
        await("Add photos")
        // The thumbnails have their own horizontal LazyRow; scroll the outer form first.
        compose.onNodeWithText("Add photos").performScrollTo().assertIsDisplayed()
    }
    private fun clickViewerDelete() {
        awaitDescription("Delete photo")
        compose.onNodeWithContentDescription("Delete photo").assertIsDisplayed().performClick()
    }
    private fun clickDescription(text: String) {
        val node = compose.onNodeWithContentDescription(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun await(text: String) {
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("Waiting for $text\n${compose.onRoot().printToString()}", error)
        }
    }
    private fun awaitDescription(text: String) {
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("Waiting for description $text\n${compose.onRoot().printToString()}", error)
        }
    }
}
