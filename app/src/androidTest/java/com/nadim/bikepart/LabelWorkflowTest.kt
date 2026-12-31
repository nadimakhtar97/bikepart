package com.nadim.bikepart

import dagger.hilt.android.testing.HiltAndroidTest
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import androidx.activity.compose.setContent
import android.provider.Settings
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.printing.*
import com.nadim.bikepart.ui.ShopApp
import com.nadim.bikepart.ui.labels.renderProductLabel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class LabelWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    @Before fun grantUnrelatedNotificationPermission() = grantNotificationPermission()
    private fun snapshot() = runBlocking { Shop.open(context).use { it.snapshot() } }
    private fun await(text: String) {
        // The real activity can briefly detach its root during configuration recreation.
        compose.waitUntil(15_000) {
            try { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
            catch (e: IllegalStateException) {
                if (e.message?.startsWith("No compose hierarchies found") == true) false else throw e
            }
        }
    }
    private fun hideCopyKeyboard() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
        fun visible(): Boolean {
            var shown = false
            instrumentation.runOnMainSync {
                val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).singleOrNull()
                shown = activity?.window?.decorView?.let {
                    androidx.core.view.ViewCompat.getRootWindowInsets(it)?.isVisible(ime)
                } == true
            }
            return shown
        }
        instrumentation.runOnMainSync {
            val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).singleOrNull()
            activity?.window?.let { window ->
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).hide(ime)
            }
        }
        compose.waitUntil(10_000) { !visible() }
    }

    private fun click(text: String) {
        if (text == "Review labels") hideCopyKeyboard()
        await(text)
        val node = compose.onNode(hasText(text) and hasClickAction() and !hasSetTextAction())
        if (text == "Save product") node.scrollProductSaveIntoView()
        else if (text !in setOf("Stock", "Review labels", "Print confirmed labels", "Use on this phone")) node.performScrollTo()
        node.performClick()
    }
    private fun confirmPhysicalSetup() {
        compose.waitUntil(15_000) {
            compose.onAllNodes(isToggleable() and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNode(isToggleable()).performScrollTo().performClick()
    }

    /** Capture only the synthetic Debug workflow. Keep the same extraction path as the long-title suite. */
    private fun captureLabel(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        compose.waitForIdle()
        android.os.SystemClock.sleep(300)
        val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
        val image = instrumentation.uiAutomation.takeScreenshot()
        try {
            file.outputStream().use { check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
        instrumentation.uiAutomation.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/$name.png")
            .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    }

    private fun open(title: String, capture: String? = null) {
        await("Stock")
        compose.onNodeWithText("More").performClick()
        click("Printer and labels")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("Use on this phone").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Selected on this phone").fetchSemanticsNodes().isNotEmpty()
        }
        if (capture != null) captureLabel("$capture-printer")
        if (compose.onAllNodesWithText("Use on this phone").fetchSemanticsNodes().isNotEmpty()) {
            click("Use on this phone")
        }
        await("Selected on this phone")
        if (capture != null) {
            compose.onNodeWithText("Label default").performScrollTo()
            captureLabel("$capture-printer-default")
        }
        androidx.test.espresso.Espresso.pressBack()
        await("Stock"); click("Stock")
        compose.onNodeWithContentDescription("Search products").performTextReplacement(title)
        click(title); click("Preview labels"); await("Label copies")
    }

    @Test fun permissionCallbacksNeverSendAndUiTransportFailureRequiresExplicitRemainingCopies() {
        val journal = DevicePrintJournal(context)
        journal.clear()
        val title = "Brake pads ${System.nanoTime().toString().takeLast(5)}"
        runBlocking { Shop.open(context).use { shop -> shop.createProduct(title, shop.snapshot().categories.first().id, "", "12", "80") } }
        val initial = snapshot()
        val product = initial.products.single { it.title == title }
        val media = LabelMedia.SharedBin
        val preview = renderProductLabel(initial.labelContent(product), ItemQr.product(initial.datasetId, product.id), media, null)
        val expected = TsplLabel.encode(media, preview)
        preview.recycle()
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        var permitted = false
        var fail = true
        val usb = object : LabelUsbAccess {
            override val permissionAction = "${context.packageName}.TEST_USB_PERMISSION"
            override fun connect(): LabelConnection? = if (!permitted) null else object : LabelConnection {
                override fun send(bytes: ByteArray) {
                    assertArrayEquals(expected, bytes)
                    attempts.incrementAndGet()
                    if (fail) throw java.io.IOException("Timed out after partial output")
                }
                override fun close() { }
            }
        }
        fun confirm() { await("Print confirmed labels"); confirmPhysicalSetup(); click("Print confirmed labels") }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { ShopApp(labelUsb = { _, _ -> usb }) } }
                open(title, "label-short")
                click("Shared bin")
                compose.onNodeWithText("Label copies").performScrollTo().performTextReplacement("3")
                hideCopyKeyboard()
                compose.onNodeWithText("Label preview").performScrollTo()
                captureLabel("label-short-edit")
                click("Review labels"); confirm()
                await("USB permission requested. Nothing has been sent. Confirm printing again after allowing access.")
                context.sendBroadcast(Intent(usb.permissionAction).setPackage(context.packageName).putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                await("USB permission denied. No labels sent. Allow USB access to print.")
                assertEquals(0, attempts.get())
                permitted = true
                context.sendBroadcast(Intent(usb.permissionAction).setPackage(context.packageName).putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, true))
                await("USB access granted. Confirm media and copies, then tap Print confirmed labels.")
                assertEquals(0, attempts.get())
                compose.onNodeWithText("Print confirmed labels").assertIsNotEnabled()
                confirm()
                try {
                    await("USB transport failed after 0 copies sent. Output may be partial. Inspect labels and power-cycle the printer before selecting remaining copies.")
                } catch (e: Throwable) {
                    throw AssertionError("attempts=${attempts.get()}, pending=${journal.pending()}, tree=\n${compose.onRoot().printToString()}", e)
                }
                await("Before printing again")
                compose.onNodeWithText("Inspect previous output").performScrollTo()
                captureLabel("label-interrupted")
                compose.onNodeWithText("I inspected output and reset the printer").performScrollTo()
                captureLabel("label-inspection")
                assertEquals(1, attempts.get())
                compose.onNodeWithText("Print confirmed labels").assertIsNotEnabled()
                context.sendBroadcast(Intent(usb.permissionAction).setPackage(context.packageName).putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, true))
                compose.waitForIdle()
                compose.onNodeWithText("Print confirmed labels").assertIsNotEnabled()
                assertEquals(1, attempts.get())
                click("I inspected output and reset the printer")
                await("Label copies")
                compose.onNodeWithText("Label copies").performScrollTo().performTextReplacement("2")
                click("Review labels")
                await("Shared bin · 2 copies")
                compose.onNodeWithText("Print confirmed labels").assertIsNotEnabled()
                compose.onNodeWithText("Shared bin · 2 copies").performScrollTo()
                captureLabel("label-manual-review")
                fail = false
                confirm()
                await("2 copies sent over USB; physical output is unconfirmed. Inspect labels before printing again.")
                assertEquals(3, attempts.get())
                assertEquals(initial, snapshot())
            }
        } finally { journal.clear() }
    }

    @Test fun uncertainUsbOutputSurvivesRecreationAndRequiresNewRemainingCopiesWithoutStockWrites() {
        val journal = DevicePrintJournal(context)
        journal.clear()
        val title = "USB label ${System.nanoTime()}"
        runBlocking { Shop.open(context).use { shop -> shop.createProduct(title, shop.snapshot().categories.first().id, "", "12", "80") } }
        val initial = snapshot()
        try {
            LabelPrinter(journal).send("Previous SKU · 3 copies", 3, byteArrayOf(1), CopyTransport { throw java.io.IOException("Disconnected") }) { false }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                open(title); click("Review labels")
                await("Previous SKU · 3 copies")
                compose.onNodeWithText("Print confirmed labels").assertIsNotEnabled()
                scenario.recreate(); await("Previous SKU · 3 copies")
                compose.onNodeWithText("Previous SKU · 3 copies").performScrollTo().assertIsDisplayed()
                click("I inspected output and reset the printer")
                await("Label copies")
                compose.onNodeWithText("Print confirmed labels").assertDoesNotExist()
                compose.onNodeWithText("Label copies").performScrollTo().assert(
                    SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText,
                        androidx.compose.ui.text.AnnotatedString("")))
                click("Review labels")
                compose.onNodeWithText("Print confirmed labels").assertDoesNotExist()
                compose.onNodeWithText("Label copies").performScrollTo().performTextReplacement("2")
                click("Review labels"); await("Print confirmed labels")
                compose.onNodeWithText("Print confirmed labels").assertIsNotEnabled()
                confirmPhysicalSetup()
                click("Print confirmed labels")
                compose.waitUntil(15_000) {
                    compose.onAllNodes(hasText("Connect exactly one TE244", substring = true) or
                        hasText("This phone does not support USB host/OTG.")).fetchSemanticsNodes().isNotEmpty()
                }
                assertNull(journal.pending()) // No USB device: nothing was submitted.
                assertEquals(initial, snapshot())
            }
        } finally { journal.clear() }
    }

    @Test fun staffChooseProfilesValidateCopiesAndRepreviewStableIdentityAfterCatalogEdits() {
        val title = "Label bolt ${System.nanoTime()}"
        val id = runBlocking { Shop.open(context).use { shop ->
            shop.createProduct(title, shop.snapshot().categories.first().id, "", "12", "80")
        } }
        val initial = snapshot()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            open(title)
            for (invalid in listOf("0", "101", "-1", "1.5", "", "9223372036854775808")) {
                compose.onNodeWithText("Label copies").performScrollTo().performTextReplacement(invalid)
                click("Review labels")
                compose.onNodeWithText("Print confirmed labels").assertDoesNotExist()
                assertEquals(initial, snapshot())
            }
            compose.onNodeWithText("Label copies").performScrollTo().performTextReplacement("3")
            click("Package"); click("Review labels")
            compose.onNodeWithContentDescription("Product label for $title").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("SKU: ${initial.products.single { it.id == id }.sku}").assertDoesNotExist()
            assertEquals(initial, snapshot())
            confirmPhysicalSetup()
            click("Edit")
            compose.onNodeWithContentDescription("Increase label copies").performScrollTo().performClick()
            click("Review labels")
            compose.onNodeWithText("Print confirmed labels").assertIsNotEnabled()
            confirmPhysicalSetup()
            click("Edit")
            compose.onNodeWithContentDescription("Decrease label copies").performScrollTo().performClick()
            click("Shared bin"); click("Review labels")
            compose.onNodeWithText("Shared bin · 3 copies").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Print confirmed labels").assertIsNotEnabled()
            click("Edit")
            if (initial.labelPreferences != LabelPreferences(LabelMedia.SharedBin, 3)) click("Save label preferences")
            compose.waitUntil(15_000) { snapshot().labelPreferences == LabelPreferences(LabelMedia.SharedBin, 3) }
            val saved = snapshot()
            assertEquals(initial.copy(revision = initial.revision + if (initial.labelPreferences == saved.labelPreferences) 0 else 1, labelPreferences = saved.labelPreferences), saved)
            scenario.recreate(); await("Label copies")
            compose.onNodeWithText("Label copies").assertTextContains("3")
            compose.onNodeWithText("Shared bin").assertIsSelected()
            val renamed = "$title renamed with a much longer product title"
            compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
            compose.clickProductDetailAction("Edit details")
            compose.onNodeWithText("Title (required)").performScrollTo().performTextReplacement(renamed)
            click("Save product"); await("Preview labels"); await(renamed)
            click("Preview labels"); click("Review labels")
            compose.onNodeWithContentDescription("Product label for $renamed").performScrollTo().assertIsDisplayed()
            assertEquals(12L, snapshot().products.single { it.id == id }.quantity)
        }
        val renamed = snapshot().products.single { it.id == id }.title
        ActivityScenario.launch(MainActivity::class.java).use {
            open(renamed)
            compose.onNodeWithText("Label copies").assertTextContains("3")
            click("Review labels")
            compose.onNodeWithContentDescription("Product label for $renamed").performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun bothProfilesRemainReadableInLightDarkAndDoubleSystemText() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val originalScale = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        val original = snapshot().appearance
        val title = "Stainless motorcycle flanged mounting bolt with an exceptionally long replacement product title ${System.nanoTime()}"
        val id = runBlocking { Shop.open(context).use { shop -> shop.createProduct(title, shop.snapshot().categories.first().id, "", "12", "80") } }
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        try {
            for (scale in listOf(1f, 2f)) for (mode in listOf(Appearance.Light, Appearance.Dark)) {
                shell("settings put system font_scale $scale")
                runBlocking { Shop.open(context).use { it.setAppearance(mode) } }
                ActivityScenario.launch(MainActivity::class.java).use {
                    open(title, "label-${mode.name}-$scale")
                    compose.waitForIdle()
                    val settingsName = "label-settings-${mode.name}-$scale"
                    val settingsFile = java.io.File(context.getExternalFilesDir(null), "$settingsName.png")
                    instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
                        settingsFile.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        bitmap.recycle()
                    }
                    shell("cp ${settingsFile.absolutePath} /data/local/tmp/$settingsName.png")
                    for (media in LabelMedia.entries) {
                        click(if (media == LabelMedia.Package) "Package" else "Shared bin"); click("Review labels")
                        compose.onNodeWithText(if (media == LabelMedia.Package) "50 × 30 mm" else "70 × 40 mm").assertExists()
                        compose.onNodeWithContentDescription("Product label for $title").performScrollTo().assertIsDisplayed()
                        compose.waitForIdle(); android.os.SystemClock.sleep(300)
                        val name = "label-${media.name}-${mode.name}-$scale"
                        val file = java.io.File(context.getExternalFilesDir(null), "$name.png")
                        instrumentation.uiAutomation.takeScreenshot().let { bitmap -> file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
                        shell("cp ${file.absolutePath} /data/local/tmp/$name.png")
                        compose.onNodeWithText("Print confirmed labels").assertIsNotEnabled()
                        compose.onNode(isToggleable()).performScrollTo()
                        val controls = java.io.File(context.getExternalFilesDir(null), "$name-usb.png")
                        instrumentation.uiAutomation.takeScreenshot().let { bitmap -> controls.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
                        shell("cp ${controls.absolutePath} /data/local/tmp/$name-usb.png")
                        click("Edit")
                        compose.onNodeWithText("SKU: ${snapshot().products.single { it.id == id }.sku}").assertDoesNotExist()
                    }
                }
            }
        } finally {
            shell("settings put system font_scale $originalScale")
            runBlocking { Shop.open(context).use { it.setAppearance(original) } }
        }
    }
}
