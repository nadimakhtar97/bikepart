package com.nadim.bikepart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.BarcodeAlias
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.scanner.BarcodeLinker
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BarcodeTargetReadabilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun reassignmentChoicesShowTheirDistinctNamesAndRetainConfirmation() {
        val category = Category("brakes", "Replacement motorcycle hydraulic brake components")
        val prefix = "Hydraulic brake lever assembly with mounting bracket for Honda Shine 125"
        val front = Product("front", "TEST-F", "$prefix · Front right", category.id, "", 1200, 5)
        val rear = Product("rear", "TEST-R", "$prefix · Rear left", category.id, "", 1200, 5)
        val oldTarget = BarcodeTarget(BarcodeTargetKind.Product, front.id)
        val newTarget = BarcodeTarget(BarcodeTargetKind.Product, rear.id)
        val code = "1234567890123"
        val shop = ShopSnapshot(listOf(category), listOf(front, rear), 8L, Appearance.Light,
            barcodeAliases = listOf(BarcodeAlias("external", code, oldTarget, 7L)))
        val appearance = mutableStateOf(Appearance.Light)
        val scale = mutableStateOf(1f)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val labels = listOf(front, rear).map { context.getString(R.string.product, it.title) }
        val confirmations = mutableListOf<Pair<BarcodeTarget, Long?>>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale.value)) {
                BikepartTheme(appearance.value) {
                    Surface(Modifier.width(320.dp).height(650.dp)) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            BarcodeLinker(shop, code, false, {}, {}, { target, revision ->
                                confirmations += target to revision
                            })
                        }
                    }
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(labels.first()).fetchSemanticsNodes().isNotEmpty() }
        for (theme in listOf(Appearance.Light, Appearance.Dark)) for (font in listOf(1f, 2f)) {
            compose.runOnIdle { appearance.value = theme; scale.value = font }
            for (label in labels) {
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertTrue("Barcode target identity must be fully readable at $theme/$font: $label",
                    layouts.isNotEmpty() && layouts.all { layout ->
                        !layout.didOverflowHeight &&
                            layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) == label.length &&
                            (0 until layout.lineCount).all { line ->
                                !layout.isLineEllipsized(line) &&
                                    layout.getLineLeft(line) >= -1f &&
                                    layout.getLineRight(line) <= layout.size.width + 1f
                            }
                    })
            }
            if (theme == Appearance.Dark && font == 2f) {
                File(context.getExternalFilesDir(null), "barcode-target-dark-large.png").outputStream().use {
                    compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
        compose.onNodeWithText(labels.last()).performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertTrue(confirmations.isEmpty()) }
        compose.onNodeWithText(context.getString(R.string.barcode_confirm_reassignment)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(newTarget to 7L), confirmations) }
    }

    @Test fun pagedTargetsKeepProductOrderAndExistingTemplateGate() {
        val category = Category("synthetic-parts", "Synthetic parts")
        val products = List(31) { i -> Product("p$i", "SKU-$i", "Bolt $i", category.id, "", 10, 1) }
        val template = com.nadim.bikepart.shop.ProductTemplate("t1", com.nadim.bikepart.shop.CatalogDraft("Synthetic template", category.id), false)
        val shop = ShopSnapshot(listOf(category), products, 1L, Appearance.Light, templates = listOf(template))
        val confirmations = mutableListOf<BarcodeTarget>()
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    BarcodeLinker(shop, "synthetic123", false, {}, {}, { target, _ -> confirmations += target })
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Product: Bolt 0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Product: Bolt 30").assertDoesNotExist()
        compose.onNodeWithText("Show more barcode targets").performScrollTo().performClick()
        compose.onNodeWithText("Product: Bolt 30").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Save barcode link").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(BarcodeTarget(BarcodeTargetKind.Product, "p30")), confirmations) }
        if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) {
            compose.onNodeWithText("Template: Synthetic template").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithText("Save barcode link").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(BarcodeTarget(BarcodeTargetKind.Template, "t1"), confirmations.last()) }
        } else compose.onNodeWithText("Template: Synthetic template").assertDoesNotExist()
    }
}
