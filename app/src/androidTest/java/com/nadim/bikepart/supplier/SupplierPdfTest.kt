package com.nadim.bikepart.supplier

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.Room
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.reports.ReportsRoute
import com.nadim.bikepart.ui.reports.SupplierDialog
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SupplierPdfTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val capture get() = InstrumentationRegistry.getArguments().getString("supplierEvidence") == "true"

    private fun screenshot(name: String) {
        if (!capture) return
        compose.waitForIdle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val target = File(context.cacheDir, "$name.png")
        val image = automation.takeScreenshot()
        if (image == null) {
            // A software emulator may exceed UiAutomation's screenshot deadline.
            val descriptor = automation.executeShellCommand("screencap -p")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            check(android.graphics.BitmapFactory.decodeFile(target.path) != null)
        } else {
            target.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            image.recycle()
        }
    }

    @Test fun multipageAndReadOnlyChooser() {
        val names = listOf("Front brake pads", "Rear brake shoes", "Clutch cable", "Air filter element",
            "Drive chain kit", "Oil filter", "Front wheel bearing", "Throttle cable",
            "Rear shock absorber mounting bush", "Cylinder head cover gasket", "Spark plug",
            "Front fork oil seal", "Fuel tank cap", "Kick starter return spring",
            "Left handlebar switch assembly with headlamp dimmer and horn button",
            "Clutch friction plate set", "Rear brake pedal spring", "Speedometer cable")
        val models = listOf("Honda · Shine 125", "Hero · Splendor Plus", "Bajaj · Pulsar 150")
        val quantities = listOf(6, 4, 3, 8, 2, 10, 6, 4, 3, 2, 12, 8, 3, 6, 2, 5, 4, 3)
        val request = SupplierRequest(names.mapIndexed { i, name -> RequestLine(name, models[i % 3], quantities[i]) },
            LocalDate.of(2026, 6, 14))
        val pdf = runBlocking { createSupplierFile(context, request) }
        try {
            assertEquals(2, pdf.pages)
            assertEquals(91L, request.total)
            assertEquals("14 June 2026", pdf.preview.date)
            assertEquals(names.mapIndexed { i, name ->
                PreviewLine(i + 1, "$name. ${models[i % 3]}", quantities[i])
            }, pdf.preview.pages.flatten())
            repeat(pdf.pages) { page ->
                val bitmap = pdf.render(page)
                assertEquals(1190, bitmap.width)
                assertTrue(bitmap.getPixel(110, 320) != android.graphics.Color.WHITE)
                bitmap.recycle()
            }
            val chooser = pdf.chooser(context)
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("application/pdf", send.type)
            assertNull(send.component)
            assertNull(send.`package`)
            assertNull(send.getStringExtra(Intent.EXTRA_TEXT))
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags)
            val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
            assertEquals("content", uri.scheme)
            assertEquals("${context.packageName}.fileprovider", uri.authority)
            assertTrue(uri.path!!.startsWith("/supplier_requests/"))
            assertEquals(uri, send.clipData!!.getItemAt(0).uri)
            assertArrayEquals(pdf.file.readBytes(), context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
            if (capture) pdf.file.copyTo(File(context.cacheDir, "supplier-sample.pdf"), overwrite = true)
            pdf.file.setLastModified(System.currentTimeMillis() - REQUEST_TTL)
            assertThrows(IllegalStateException::class.java) { pdf.chooser(context) }
        } finally {
            pdf.file.delete()
        }
    }

    @Test fun longRowContinuesAndOverLimitFails() {
        val line = RequestLine("Brake pad ".repeat(750), "", Int.MAX_VALUE)
        val out = ByteArrayOutputStream()
        val pages = writeSupplierPdf(SupplierRequest(listOf(line), LocalDate.now()), out).pages
        assertTrue(pages.size > 1)
        val slices = pages.map { it.single() }
        assertTrue(slices.all { it.number == 1 })
        assertEquals(listOf(Int.MAX_VALUE), slices.mapNotNull { it.pieces })
        assertEquals(line.title, slices.joinToString("") { it.text })
        assertThrows(IllegalArgumentException::class.java) {
            writeSupplierPdf(SupplierRequest(List(3000) { RequestLine("Part $it", "", 1) }, LocalDate.now()), out)
        }
    }

    @Test fun inventoryActionFollowsReaderAndClosesOnRevocation() {
        val db = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        try {
            val reader = runBlocking {
                val shop = Shop.staged(context, db, context.cacheDir)
                val dao = db.dao()
                dao.insertCategory(CategoryRow("cat", "Brakes", "brakes", 0))
                dao.insertProduct(ProductRow("p", "private", "Brake pads", "cat", "", 450, 5, false, 0, false))
                dao.insertBalance(BalanceRow("p", 2))
                SalesReadSession(shop, ShopMembership("reader", ShopRole.Staff, setOf(ShopPermission.ReadSales)))
            }
            val current = mutableStateOf<SalesReadSession?>(reader)
            compose.setContent {
                BikepartTheme(Appearance.Light) {
                    ReportsRoute(current.value, { _, _ -> }, {}, {}, canShare = { it === current.value })
                }
            }
            compose.waitUntil(120_000) {
                compose.onAllNodesWithText(context.getString(com.nadim.bikepart.R.string.report_sales_amount))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasScrollToKeyAction()).performScrollToKey("supplier-request")
            compose.onNodeWithText("Prepare supplier PDF").performScrollTo()
            screenshot("supplier-entry")
            compose.onNodeWithText("Prepare supplier PDF").performClick()
            compose.onNodeWithText("Supplier request").assertExists()
            compose.runOnIdle { current.value = null }
            compose.onNodeWithText("Supplier request").assertDoesNotExist()
            compose.onNodeWithText("Prepare supplier PDF").assertDoesNotExist()
        } finally {
            db.close()
        }
    }

    @Test fun explicitSelectionPreviewAndRefresh() {
        val rows = listOf(
            Shortage("internal-a", "Front brake pads", "Honda · Shine 125", ShortageFilter.Out, 0),
            Shortage("internal-b", "Rear brake shoes", "Hero · Splendor Plus", ShortageFilter.Out, 0),
            Shortage("internal-c", "Clutch cable", "Bajaj · Pulsar 150", ShortageFilter.Low, 1),
        )
        val dark = mutableStateOf(false)
        val fresh = mutableStateOf(rows)
        val launches = mutableListOf<Intent>()
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, if (dark.value) 1.5f else 1f)) {
                BikepartTheme(if (dark.value) Appearance.Dark else Appearance.Light) {
                    SupplierDialog(rows, { fresh.value }, { launches += it }, {}, { true })
                }
            }
        }
        compose.onNodeWithText("Front brake pads").performClick()
        compose.onNodeWithText("Preview PDF · 1 part").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Requested pieces for Front brake pads").performTextInput("6")
        compose.onAllNodesWithText("Low stock")[0].performClick()
        compose.onNodeWithText("Keep editing").performClick()
        screenshot("supplier-selection")
        compose.runOnIdle { dark.value = true }
        screenshot("supplier-dark-large")
        compose.runOnIdle { dark.value = false }
        compose.onNodeWithText("Preview PDF · 1 part").performClick()
        compose.waitUntil(120_000) { compose.onAllNodes(hasText("Share PDF…") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        val description = hasContentDescription("Line 1. Front brake pads. Honda · Shine 125. 6 pieces", substring = true)
        compose.onNode(description and hasContentDescription("Page 1 of 1", substring = true)).assertExists()
        for (excluded in listOf("internal-a", "Rear brake shoes", "Clutch cable", "Out of stock")) {
            compose.onNode(hasContentDescription(excluded, substring = true)).assertDoesNotExist()
        }
        screenshot("supplier-preview")
        assertTrue(launches.isEmpty())
        compose.onNodeWithText("Share PDF…").performClick()
        compose.waitUntil(120_000) { launches.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(Intent.ACTION_CHOOSER, launches.single().action)
            fresh.value = rows.drop(1)
        }
        compose.onNodeWithText("Share PDF…").performClick()
        compose.waitUntil(120_000) {
            compose.onAllNodesWithText("Stock list changed", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(description).assertDoesNotExist()
        assertEquals(1, launches.size)
    }
}
