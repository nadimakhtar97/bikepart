package com.nadim.bikepart.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource

/**
 * Shared layout primitives for the shop screens. They use Material 3
 * semantic color roles while giving every screen the same page grid, row rhythm
 * and trailing alignment.
 */

@Composable
internal fun ShopPageHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(modifier
        .fillMaxWidth()
        .padding(vertical = ShopSpacing.small), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun ShopSectionHeader(title: String, supporting: String? = null, modifier: Modifier = Modifier,
    actionLabel: String? = null, onAction: (() -> Unit)? = null, actionEnabled: Boolean = true) {
    FlowRow(modifier
        .fillMaxWidth()
        .padding(top = ShopSpacing.small),
        horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small),
        verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
        Column(Modifier
            .weight(1f)
            .widthIn(min = 160.dp), verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (supporting != null) Text(supporting, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (actionLabel != null && onAction != null) TextButton(onClick = onAction, enabled = actionEnabled,
            modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(actionLabel) }
    }
}

/** Equal columns at ordinary text sizes; full-width tiles when labels need room. */
@Composable
internal fun ShopTileGrid(content: @Composable (Modifier) -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 320.dp && fontScale < 1.5f) 2 else 1
        // Round down in pixels so two tiles and their gap never wrap by one pixel.
        val tileWidth = with(LocalDensity.current) {
            ((constraints.maxWidth - ShopSpacing.medium.roundToPx() * (columns - 1)) / columns).toDp()
        }
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
            horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
            content(Modifier.width(tileWidth))
        }
    }
}

/** A tonal surface for grouped forms and settings. */
@Composable
internal fun ShopGroup(title: String? = null, modifier: Modifier = Modifier,
    spacing: Dp = ShopSpacing.medium, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier
            .fillMaxWidth()
            .padding(ShopSpacing.content),
            verticalArrangement = Arrangement.spacedBy(spacing)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

/** Kept for the feature screens that have not moved to ShopGroup yet. */
@Composable
internal fun ShopSection(title: String, content: @Composable ColumnScope.() -> Unit) = ShopGroup(title, content = content)

@Composable
internal fun ShopIconTile(icon: Int, modifier: Modifier = Modifier, size: Dp = 40.dp,
                          container: Color = MaterialTheme.colorScheme.primaryContainer,
                          contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer
) {
    // shapes.medium is the default 12dp corner scale token (was a hardcoded radius).
    Surface(modifier.size(size), shape = MaterialTheme.shapes.medium, color = container) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = null, tint = contentColor,
                modifier = Modifier.size(if (size >= 40.dp) 22.dp else 18.dp))
        }
    }
}

@Composable
internal fun ShopStatCard(label: String, value: String, icon: Int, modifier: Modifier = Modifier,
    enabled: Boolean = true, onClick: (() -> Unit)? = null) {
    val content: @Composable ColumnScope.() -> Unit = {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            Icon(
                painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp))
            Text(
                label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(value, style = MaterialTheme.typography.headlineSmall)
    }
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    val cardColors = CardDefaults.cardColors(containerColor = containerColor)
    val cardModifier = modifier.heightIn(min = ShopSpacing.tileMinHeight)
    if (onClick != null) Card(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.medium,
        colors = cardColors,
        modifier = cardModifier) {
        Column(Modifier
            .fillMaxWidth()
            .padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small), content = content)
    } else Card(shape = MaterialTheme.shapes.medium, colors = cardColors,
        modifier = cardModifier) {
        Column(Modifier
            .fillMaxWidth()
            .padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small), content = content)
    }
}

@Composable
internal fun ShopActionTile(label: String, icon: Int, modifier: Modifier = Modifier, enabled: Boolean = true,
    primary: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container = if (primary) colors.primary else colors.secondaryContainer
    val content = if (primary) colors.onPrimary else colors.onSecondaryContainer
    Card(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        modifier = modifier.heightIn(min = ShopSpacing.tileMinHeight)) {
        Column(Modifier
            .fillMaxWidth()
            .padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
            Text(label, style = MaterialTheme.typography.titleSmall, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
