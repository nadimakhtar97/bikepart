package com.nadim.bikepart.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource

private val LocalShopListGroup = staticCompositionLocalOf { false }
private val LocalShopListGroupDividers = staticCompositionLocalOf { false }

/** A single quiet surface for a collection, without a card around every row. */
@Composable
internal fun ShopListGroup(
    modifier: Modifier = Modifier,
    showDividers: Boolean = true,
    shape: Shape = MaterialTheme.shapes.medium,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier.fillMaxWidth(), shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        CompositionLocalProvider(
            LocalShopListGroup provides true,
            LocalShopListGroupDividers provides showDividers,
        ) {
            Column(Modifier
                .fillMaxWidth()
                .padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(if (showDividers) 0.dp else 4.dp),
                content = content
            )
        }
    }
}

/** A shared Material list row with space for shop-specific metadata and actions. */
@Composable
internal fun ShopListRow(title: String, modifier: Modifier = Modifier, supporting: String? = null,
    meta: String? = null, icon: Int? = null, leading: (@Composable () -> Unit)? = null,
    status: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null, enabled: Boolean = true, actionLabel: String? = null,
                         showChevron: Boolean = false, dividerAbove: Boolean = false,
                         selected: Boolean? = null, role: Role? = null, minHeight: Dp = 64.dp,
                         containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow
) {
    val metaStyle = MaterialTheme.typography.titleMedium
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val rowColor = when {
        selected == true -> MaterialTheme.colorScheme.secondaryContainer
        LocalShopListGroup.current -> Color.Transparent
        else -> containerColor
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val metaMax = (maxWidth - 96.dp).coerceAtLeast(48.dp) * 0.45f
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
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        bottomStatus?.let { slot ->
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) { slot() }
                        }
                        bottomMeta?.let {
                            Text(
                                it,
                                style = metaStyle,
                                maxLines = 2,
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        trailingMeta?.let {
                            Text(
                                it,
                                style = metaStyle,
                                maxLines = 2,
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
        Column(Modifier.fillMaxWidth()) {
            if (dividerAbove && LocalShopListGroupDividers.current) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
            ListItem(
                headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.heightIn(min = minHeight)
                    .then(if (onClick != null) Modifier.clickable(
                        enabled = enabled,
                        onClickLabel = actionLabel,
                        role = role,
                        onClick = onClick,
                    ) else Modifier)
                    .semantics {
                        actionLabel?.let { contentDescription = it }
                        selected?.let { this.selected = it }
                        role?.let { this.role = it }
                    },
                supportingContent = if (supporting != null || bottomContent != null) {
                    {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (supporting != null) Text(supporting, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            bottomContent?.invoke()
                        }
                    }
                } else null,
                leadingContent = leading ?: icon?.let { { ShopIconTile(it) } },
                trailingContent = trailingContent,
                colors = ListItemDefaults.colors(containerColor = rowColor),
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
    val onClick: () -> Unit,
)

@Composable
internal fun ShopOverflowMenu(
    label: String,
    actions: List<ShopMenuAction>,
    enabled: Boolean = true,
    triggerColor: Color? = null,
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
                DropdownMenuItem(
                    text = { Text(action.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    enabled = enabled && action.enabled,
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
