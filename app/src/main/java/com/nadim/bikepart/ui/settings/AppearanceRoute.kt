package com.nadim.bikepart.ui.settings

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopSectionHeader

@Composable
internal fun AppearanceRoute(
    appearance: Appearance,
    busy: Boolean,
    onAppearance: (Appearance) -> Unit,
) {
    val title = stringResource(R.string.more_appearance)
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = title, showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            AppearanceSettings(appearance, busy, onAppearance)
        }
    }
}

@Composable
private fun AppearanceSettings(
    appearance: Appearance,
    busy: Boolean,
    onAppearance: (Appearance) -> Unit,
) {
    ShopSectionHeader(stringResource(R.string.more_theme_mode))
    ShopGroup(spacing = ShopSpacing.small) {
        ShopListGroup(Modifier.selectableGroup()) {
            Appearance.entries.forEachIndexed { index, mode ->
                ShopListRow(
                    title = stringResource(mode.label),
                    position = ShopListPosition(index, Appearance.entries.size),
                    selected = appearance == mode,
                    meta = if (appearance == mode) stringResource(R.string.settings_selected) else null,
                    enabled = !busy,
                    role = Role.RadioButton,
                    onClick = { onAppearance(mode) },
                    leading = { RadioButton(selected = appearance == mode, onClick = null, enabled = !busy) },
                )
            }
        }
        Text(stringResource(R.string.more_appearance_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
