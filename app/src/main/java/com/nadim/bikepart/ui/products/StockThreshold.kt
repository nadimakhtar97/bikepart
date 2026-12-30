package com.nadim.bikepart.ui.products

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keep the standard product card read-only and compact until an authorized editor expands the threshold. */
@Composable
internal fun ProductThresholdRow(product: Product, busy: Boolean, error: ShopError?,
    onChange: () -> Unit, save: (String) -> Unit) {
    var expanded by rememberSaveable(product.id) { mutableStateOf(false) }
    val threshold = effectiveLowStockThreshold(product.lowStockThreshold)
    val label = stringResource(R.string.threshold_section)
    val expandedLabel = stringResource(R.string.product_threshold_expanded)
    val collapsedLabel = stringResource(R.string.product_threshold_collapsed)
    val value = if (threshold == 1L) stringResource(R.string.product_single_piece)
        else stringResource(R.string.pieces, indianNumber(threshold))
    Row(Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget)
        .clickable(enabled = !busy, role = Role.Button) { expanded = !expanded }
        .semantics { stateDescription = if (expanded) expandedLabel else collapsedLabel },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
        DetailField(label, value, R.drawable.ic_notifications, Modifier.weight(1f))
        Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, modifier = Modifier.size(20.dp))
    }
    if (expanded) ThresholdForm(product, busy, error, onChange, save)
}

@Composable
internal fun ThresholdForm(product: Product, busy: Boolean, error: ShopError?, onChange: () -> Unit, save: (String) -> Unit) {
    val threshold = effectiveLowStockThreshold(product.lowStockThreshold)
    var pieces by rememberSaveable(product.id, product.lowStockThreshold) { mutableStateOf(threshold.toString()) }
    val focusError = remember { BringIntoViewRequester() }
    LaunchedEffect(error) { if (error?.field == ProductField.LowStockThreshold) focusError.bringIntoView() }
    Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(thresholdLabel(threshold),
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Text(stringResource(R.string.threshold_note), style = MaterialTheme.typography.bodyMedium)
        ShopTextField(
            pieces,
            { pieces = it; onChange() },
            stringResource(R.string.threshold_field_label),
            enabled = !busy,
            error = error?.takeIf { it.field == ProductField.LowStockThreshold }?.message,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.bringIntoViewRequester(focusError)
        )

        ShopPrimaryButton(stringResource(R.string.threshold_save), enabled = !busy, onClick = {
            save(pieces)
            // A repeated reset may leave the stored value unchanged.
            if (threshold == 1L && pieces.trim().all { it == '0' }) pieces = threshold.toString()
        })
    }
}

@Composable
internal fun thresholdLabel(threshold: Long): String =
    if (threshold == 1L) stringResource(R.string.threshold_one)
    else stringResource(R.string.threshold_value, indianNumber(threshold))
