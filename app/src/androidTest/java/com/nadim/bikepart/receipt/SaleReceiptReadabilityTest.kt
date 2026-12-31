package com.nadim.bikepart.receipt

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ScrollState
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
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.SaleLine
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.sales.SaleReceipt
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SaleReceiptReadabilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun completeSavedLineIsReadableOnNarrowScreen() {
        val line = SaleLine("part", "sku", "Front hydraulic disc brake lever assembly with reservoir",
            "Brake components", "Black finish with adjustable reach and replacement mounting bracket",
            "Honda Shine 125 · Front right", 2, 1250, 10, 8, -2)
        val sale = Sale("sale", "cart", 1, "", 1_767_225_600_000L, 1, 2500, 3000, 500, listOf(line))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val supporting = listOf(line.category, line.fitment, line.description).joinToString(" · ")
        val meta = context.getString(R.string.pieces_2, indianNumber(line.quantity),
            indianNumber(line.quotedPriceRupees), indianNumber(line.totalRupees))
        val appearance = mutableStateOf(Appearance.Light)
        val fontScale = mutableStateOf(1f)
        lateinit var scroll: ScrollState
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale.value)) {
                BikepartTheme(appearance.value) {
                    Surface(Modifier.width(320.dp).height(650.dp)) {
                        scroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                            SaleReceipt(sale) {}
                        }
                    }
                }
            }
        }
        val fields = listOf(line.title, supporting, meta)
        for (theme in listOf(Appearance.Light, Appearance.Dark)) for (font in listOf(1f, 2f)) {
            compose.runOnIdle { appearance.value = theme; fontScale.value = font }
            for (field in fields) {
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(field, useUnmergedTree = true).performScrollTo()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                // Compose can round a single line's measured width down by a fraction of a
                // pixel. Check that every character is visible, with no ellipsis or clipping.
                assertTrue("Saved receipt text must not truncate at $theme / $font: $field",
                    layouts.isNotEmpty() && layouts.all { layout ->
                        !layout.didOverflowHeight &&
                            layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) == field.length &&
                            (0 until layout.lineCount).all { index ->
                                !layout.isLineEllipsized(index) &&
                                    layout.getLineLeft(index) >= -1f &&
                                    layout.getLineRight(index) <= layout.size.width + 1f
                            }
                    })
            }
            if (theme == Appearance.Dark && font == 2f || theme == Appearance.Light && font == 1f) {
                if (theme == Appearance.Dark) {
                    compose.runOnIdle { scroll.dispatchRawDelta(scroll.maxValue.toFloat()) }
                    compose.waitForIdle()
                    compose.onNodeWithText(meta, useUnmergedTree = true).assertIsDisplayed()
                }
                val name = if (theme == Appearance.Dark) "receipt-dark-large.png" else "receipt-light.png"
                File(context.getExternalFilesDir(null), name).outputStream().use {
                    compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }
}
