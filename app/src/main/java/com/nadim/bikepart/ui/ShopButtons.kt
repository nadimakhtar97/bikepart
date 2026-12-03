package com.nadim.bikepart.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun ShopPrimaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget), enabled = enabled) {
        Text(label)
    }
}

@Composable
internal fun ShopAppearanceIndicator(selected: Boolean, enabled: Boolean, interaction: MutableInteractionSource) {
    RadioButton(selected = selected, onClick = null, enabled = enabled, interactionSource = interaction)
}
