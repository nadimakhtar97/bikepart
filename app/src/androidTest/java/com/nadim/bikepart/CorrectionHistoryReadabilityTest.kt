package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import java.io.File
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.StockCorrection
import com.nadim.bikepart.ui.corrections.CorrectionHistory
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CorrectionHistoryReadabilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun savedCorrectionReasonIsReadableAtNormalAndLargeText() {
        val reason = "Two damaged brake pads found behind shelf A during the evening physical count; packaging torn during unloading."
        val correction = StockCorrection("correction", "part", CorrectionKind.Damage,
            2, reason, 10, 8, -2, 1_767_225_600_000, 1)
        val appearance = mutableStateOf(Appearance.Light)
        val fontScale = mutableStateOf(1f)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale.value)) {
                BikepartTheme(appearance.value) {
                    Box(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                        CorrectionHistory(listOf(correction))
                    }
                }
            }
        }
        for (theme in listOf(Appearance.Light, Appearance.Dark)) for (font in listOf(1f, 2f)) {
            compose.runOnIdle { appearance.value = theme; fontScale.value = font }
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(reason, useUnmergedTree = true).performScrollTo()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("Correction reason must be fully readable at $theme and $font font scale",
                layouts.isNotEmpty() && layouts.all { !it.hasVisualOverflow })
            compose.onNodeWithText("10 → 8 pieces", useUnmergedTree = true).assertExists()
            if (theme == Appearance.Dark && font == 2f) {
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                File(context.getExternalFilesDir(null), "correction-history-readable.png").outputStream().use {
                    compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }
}
