package com.nadim.bikepart.ui.components

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconVector

/** Secondary actions share the same touch target and wrapping behavior as the primary action. */
@Composable
internal fun ShopSecondaryButton(onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, shape: Shape? = null,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(), content: @Composable RowScope.() -> Unit) {
    // Expressive outlined button: shapes morph on press. A custom shape keeps the
    // legacy overload so existing callers passing `shape` keep working unchanged.
    if (shape != null) {
        OutlinedButton(onClick, modifier.heightIn(min = ShopSpacing.touchTarget), enabled, shape, colors, content = content)
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = ShopSpacing.touchTarget),
            enabled = enabled,
            shapes = ButtonDefaults.shapes(),
            colors = colors,
            content = content,
        )
    }
}

@Composable
internal fun ShopIconActionButton(
    label: String,
    icon: Int,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(ShopSpacing.touchTarget)) {
        Icon(shopIconVector(icon), contentDescription = label)
    }
}

@Composable
internal fun ShopBackButton(onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(ShopSpacing.touchTarget)) {
        Icon(
            imageVector = shopIconVector(com.nadim.bikepart.R.drawable.ic_arrow_back),
            contentDescription = stringResource(R.string.back),
        )
    }
}

@Composable
internal fun ShopChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    // Chips are 32dp containers; the 48dp touch target comes from
    // minimum-interactive-component-size, not a forced container height.
    // Selected chips show the spec check icon unless the caller supplies
    // its own leading icon (explicit `leading` always wins).
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leading ?: if (selected) {
            {
                Icon(
                    shopIconVector(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                )
            }
        } else {
            null
        },
        trailingIcon = trailing,
        shapes = FilterChipDefaults.shapes(),
    )
}
