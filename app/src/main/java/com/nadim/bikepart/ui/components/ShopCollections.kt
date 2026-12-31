package com.nadim.bikepart.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource

internal data class ShopListPosition(val index: Int, val count: Int) {
    @Composable
    fun shapes(): ListItemShapes = ListItemDefaults.segmentedShapes(index, count)

    companion object {
        val Single = ShopListPosition(0, 1)
    }
}

@Composable
internal fun ShopListGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        content = content,
    )
}

@Composable
private fun shopSegmentedListColors() = ListItemDefaults.segmentedColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainer,
)

@Composable
internal fun ShopListPanel(
    position: ShopListPosition,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    SegmentedListItem(
        shapes = position.shapes(),
        modifier = Modifier.fillMaxWidth(),
        colors = shopSegmentedListColors(),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            if (title != null) Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

/** A Material Expressive list row with space for shop-specific metadata and actions. */
@Composable
internal fun ShopListRow(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    meta: String? = null,
    icon: Int? = null,
    leading: (@Composable () -> Unit)? = null,
    status: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    actionLabel: String? = null,
    showChevron: Boolean = false,
    position: ShopListPosition = ShopListPosition.Single,
    selected: Boolean? = null,
    role: Role? = null,
    // Two-line list row minimum (Expressive list specs); rows grow with content.
    minHeight: Dp = 64.dp,
    longClickLabel: String? = null,
    metaMaxLines: Int = 2,
    counterRow: Boolean = false,
    emphasizeMeta: Boolean = false,
    wrapText: Boolean = false,
    accessibilityState: String? = null,
    clickActionLabel: String? = null,
) {
    val metaStyle = if (emphasizeMeta) {
        MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    } else MaterialTheme.typography.titleMedium
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Trailing meta keeps at most 45% of the row (ui-guidelines); the
        // 96dp reserves leading+padding space before that budget is measured.
        val metaMax = (maxWidth - ShopSpacing.touchTarget * 2).coerceAtLeast(ShopSpacing.touchTarget) * 0.45f
        val stackedMeta = meta != null && (density.fontScale >= 1.5f ||
                measurer.measure(meta, metaStyle, maxLines = 1, softWrap = false).size.width > with(
            density
        ) { metaMax.toPx() })
        val bottomStatus = status
        val bottomMeta = meta.takeIf { stackedMeta }
        val bottomContent: (@Composable () -> Unit)? =
            if (bottomStatus != null || bottomMeta != null) {
                {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)
                    ) {
                        bottomStatus?.let { slot ->
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(ShopSpacing.tiny),
                                verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)
                            ) { slot() }
                        }
                        bottomMeta?.let {
                            Text(
                                it,
                                style = metaStyle,
                                maxLines = metaMaxLines,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            } else null
        val trailingMeta = meta.takeIf { !stackedMeta }
        val trailingContent: (@Composable () -> Unit)? =
            if (trailingMeta != null || trailing != null || showChevron) {
                {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)
                    ) {
                        trailingMeta?.let {
                            Text(
                                it,
                                style = metaStyle,
                                maxLines = metaMaxLines,
                                textAlign = TextAlign.End,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = metaMax)
                            )
                        }
                        trailing?.invoke()
                        if (showChevron) Icon(
                            painterResource(com.nadim.bikepart.R.drawable.ic_chevron_right),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else null
        val rowModifier = Modifier.fillMaxWidth()
            .heightIn(min = minHeight)
            .semantics {
                actionLabel?.let {
                    // Counter rows need the merged price, quantity and location read aloud.
                    if (!counterRow) contentDescription = it
                }
                // A selectable row can label its action without replacing the
                // readable date, revision and count with a generic description.
                (clickActionLabel ?: actionLabel)?.let {
                    if (onClick != null) onClick(label = it, action = null)
                }
                longClickLabel?.let { onLongClick(label = it, action = null) }
                role?.let { this.role = it }
                accessibilityState?.let { stateDescription = it }
            }
        val shapes = position.shapes()
        val colors = shopSegmentedListColors()
        val label: @Composable () -> Unit = {
            if (counterRow) Text(title, style = MaterialTheme.typography.titleMedium)
            else Text(title, maxLines = if (wrapText) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        }
        val leadingContent = leading ?: icon?.let { { ShopIconTile(it) } }
        val supportingContent: (@Composable () -> Unit)? =
            if (supporting != null || bottomContent != null) {
                {
                    Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
                        if (supporting != null) Text(
                            supporting,
                            maxLines = if (counterRow || wrapText) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        bottomContent?.invoke()
                    }
                }
            } else null
        when {
            onClick == null -> SegmentedListItem(
                shapes = shapes, modifier = rowModifier, enabled = enabled, colors = colors,
                leadingContent = leadingContent, supportingContent = supportingContent,
                trailingContent = trailingContent, content = label,
            )
            selected != null -> SegmentedListItem(
                selected = selected, onClick = onClick, onLongClick = onLongClick,
                shapes = shapes, modifier = rowModifier, enabled = enabled, colors = colors,
                leadingContent = leadingContent, supportingContent = supportingContent,
                trailingContent = trailingContent, content = label,
            )
            else -> SegmentedListItem(
                onClick = onClick, onLongClick = onLongClick,
                shapes = shapes, modifier = rowModifier, enabled = enabled, colors = colors,
                leadingContent = leadingContent, supportingContent = supportingContent,
                trailingContent = trailingContent, content = label,
            )
        }
    }
}

/** Outlined form input using the shared Material theme. */
@Composable
internal fun ShopTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supporting: String? = null,
    error: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions(),
    contentDescription: String = label,
    singleLine: Boolean = true,
    leadingIcon: Int? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth().semantics {
            this.contentDescription = contentDescription
            if (error != null) error(error)
        },
        enabled = enabled,
        label = { Text(label) },
        leadingIcon = leadingIcon?.let { icon -> { Icon(painterResource(icon), contentDescription = null) } },
        supportingText = supporting?.let { { Text(it) } },
        isError = error != null,
        keyboardOptions = keyboardOptions,
        singleLine = singleLine,
    )
}

internal data class ShopMenuAction(
    val label: String,
    val icon: Int,
    val enabled: Boolean = true,
    val dividerBefore: Boolean = false,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
internal fun ShopOverflowMenu(
    label: String,
    actions: List<ShopMenuAction>,
    enabled: Boolean = true,
    triggerColor: Color? = null,
    wrapText: Boolean = false,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box {
        val icon = com.nadim.bikepart.R.drawable.ic_more_vert
        if (triggerColor == null) {
            ShopIconActionButton(label, icon, enabled) { expanded = true }
        } else {
            IconButton(
                onClick = { expanded = true },
                enabled = enabled,
                modifier = Modifier.sizeIn(minWidth = ShopSpacing.touchTarget, minHeight = ShopSpacing.touchTarget),
                colors = IconButtonDefaults.iconButtonColors(contentColor = triggerColor),
            ) {
                Icon(painterResource(icon), contentDescription = label)
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            actions.forEach { action ->
                if (action.dividerBefore) HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(action.label, maxLines = if (wrapText) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis) },
                    enabled = enabled && action.enabled,
                    colors = if (action.destructive) MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error,
                        leadingIconColor = MaterialTheme.colorScheme.error) else MenuDefaults.itemColors(),
                    leadingIcon = { Icon(painterResource(action.icon), contentDescription = null) },
                    onClick = {
                        expanded = false
                        action.onClick()
                    },
                )
            }
        }
    }
}
