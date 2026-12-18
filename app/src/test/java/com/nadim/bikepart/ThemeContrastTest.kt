package com.nadim.bikepart

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.nadim.bikepart.ui.theme.BikepartDarkColors
import com.nadim.bikepart.ui.theme.BikepartLightColors
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {
    @Test fun lightSchemeMeetsContrast() = assertContrast(BikepartLightColors)

    @Test fun darkSchemeMeetsContrast() = assertContrast(BikepartDarkColors)

    private fun assertContrast(colors: ColorScheme) = with(colors) {
        val textPairs = mapOf(
            "primary" to (onPrimary to primary),
            "primary container" to (onPrimaryContainer to primaryContainer),
            "secondary" to (onSecondary to secondary),
            "secondary container" to (onSecondaryContainer to secondaryContainer),
            "tertiary" to (onTertiary to tertiary),
            "tertiary container" to (onTertiaryContainer to tertiaryContainer),
            "error" to (onError to error),
            "error container" to (onErrorContainer to errorContainer),
            "surface" to (onSurface to surface),
            "counter title and amount" to (onSurface to surfaceContainer),
            "counter metadata" to (onSurfaceVariant to surfaceContainer),
            "supporting text" to (onSurfaceVariant to surfaceContainerLow),
            "surface variant" to (onSurfaceVariant to surfaceVariant),
            "inverse surface" to (inverseOnSurface to inverseSurface),
            "primary text" to (primary to surface),
            "primary text on grouped surface" to (primary to surfaceContainerLow),
            // ShopStatusChip / ShopStatusIconTile tone pairings (ShopFeedbackControls.kt).
            "status neutral" to (onSurfaceVariant to surfaceContainerHighest),
            "status accent" to (onSecondaryContainer to secondaryContainer),
            "status warning" to (onSecondaryFixedVariant to secondaryFixed),
            "status danger" to (onErrorContainer to errorContainer),
            "status success" to (onTertiaryContainer to tertiaryContainer),
        )
        for ((name, pair) in textPairs) {
            assertPair(name, pair.first, pair.second, 4.5)
        }
        assertPair("field outline", outline, surface, 3.0)
        assertPair("field outline on grouped surface", outline, surfaceContainerLow, 3.0)
    }

    private fun assertPair(name: String, foreground: Color, background: Color, minimum: Double) {
        val first = foreground.luminance()
        val second = background.luminance()
        val ratio = (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
        assertTrue("$name contrast was $ratio, expected at least $minimum", ratio >= minimum)
    }
}
