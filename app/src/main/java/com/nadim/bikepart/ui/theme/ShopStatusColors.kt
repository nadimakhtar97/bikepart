package com.nadim.bikepart.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** Semantic success and waiting tones complement the existing BikePart
 * primary action palette. Labels/icons always communicate the same state. */
internal data class ShopStatusColors(val container: Color, val content: Color)

@Composable
internal fun shopSuccessColors(): ShopStatusColors =
    if (MaterialTheme.colorScheme.surface.luminance() < .5f)
        ShopStatusColors(Color(0xFF164B2B), Color(0xFFB7F5C2))
    else ShopStatusColors(Color(0xFFD6ECD8), Color(0xFF154D23))

@Composable
internal fun shopWaitingColors(): ShopStatusColors =
    if (MaterialTheme.colorScheme.surface.luminance() < .5f)
        ShopStatusColors(Color(0xFF654B0B), Color(0xFFFFE2A2))
    else ShopStatusColors(Color(0xFFFFE7B3), Color(0xFF653D00))
