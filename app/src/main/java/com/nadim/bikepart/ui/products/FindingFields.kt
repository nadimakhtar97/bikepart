package com.nadim.bikepart.ui.products

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.catalog.LookupSelector
import com.nadim.bikepart.ui.components.SelectedLookupChips
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection

internal val idSetSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })

@Composable
internal fun FindingFields(shop: ShopSnapshot, product: Product?, models: Set<String>, locations: Set<String>, busy: Boolean,
                           error: ShopError?,
                           assigned: Boolean,
                           useDropdown: Boolean,
                           onAssigned: (Boolean) -> Unit,
                           onModels: (Set<String>) -> Unit,
                           onLocations: (Set<String>) -> Unit,
                           showLocations: Boolean = true
) {
    var make by rememberSaveable { mutableStateOf("") }
    val fitmentError = error?.takeIf { it.field == ProductField.Fitment }
    val fitmentHint = remember { BringIntoViewRequester() }
    LaunchedEffect(fitmentError) {
        if (fitmentError != null) fitmentHint.bringIntoView()
    }
    ShopSection(stringResource(R.string.finding_fitment_only)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(false, true).forEachIndexed { index, assign ->
                val name = stringResource(
                    if (assign) R.string.finding_assigned_fitment else R.string.finding_unknown_fitment
                )
                SegmentedButton(
                    selected = assigned == assign,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = ShopSpacing.touchTarget).semantics { contentDescription = name },
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                    contentPadding = PaddingValues(horizontal = ShopSpacing.small, vertical = ShopSpacing.small),
                    onClick = {
                        if (!assign && useDropdown) make = ""
                        onAssigned(assign)
                        if (!assign) onModels(emptySet())
                    },
                ) {
                    Text(stringResource(if (assign) R.string.finding_assigned else R.string.finding_unknown))
                }
            }
        }
        if (assigned) {
            Text(stringResource(R.string.finding_select_model_note), style = MaterialTheme.typography.bodyMedium)
            LookupSelector(
                label = stringResource(R.string.finding_search_make),
                addLabel = stringResource(R.string.finding_add_make),
                options = shop.makes.filter { !it.retired }.map { it.id to it.name },
                selected = setOf(make),
                busy = busy,
                onSelect = { make = it },
                onCreate = null,
                emptyMessage = stringResource(R.string.finding_no_matching_make),
                useDropdown = useDropdown,
                onDropdownRemove = { make = "" },
                dropdownSingleChoice = true,
            )
            val selectedModels = shop.models.filter { it.id in models }.map { model ->
                val parent = shop.makes.single { it.id == model.makeId }
                val retired = if (parent.retired || model.retired) stringResource(R.string.retired_suffix) else ""
                model.id to (parent.name + " · " + model.name + retired)
            }
            if (make.isNotEmpty()) key(make) {
                LookupSelector(
                    label = stringResource(R.string.finding_search_model),
                    addLabel = stringResource(R.string.finding_add_model),
                    options = shop.models.filter { it.makeId == make && !it.retired && shop.makes.any { parent -> parent.id == make && !parent.retired } }
                        .map { it.id to it.name },
                    selected = models,
                    busy = busy,
                    onSelect = { onModels(if (it in models) models - it else models + it) },
                    onCreate = null,
                    emptyMessage = stringResource(R.string.finding_no_matching_model),
                    useDropdown = useDropdown,
                    dropdownSelectedOptions = selectedModels,
                )
            }
            if (useDropdown) {
                if (make.isEmpty()) SelectedLookupChips(selectedModels, busy) { onModels(models - it) }
            } else {
                if (selectedModels.isNotEmpty()) ShopListGroup {
                    selectedModels.forEachIndexed { index, (id, label) ->
                        ShopListRow(
                            label,
                            trailing = {
                                ShopSecondaryButton(
                                    enabled = !busy,
                                    onClick = { onModels(models - id) },
                                    modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
                                ) { Text(stringResource(R.string.remove)) }
                            },
                            position = ShopListPosition(index, selectedModels.size),
                            minHeight = 56.dp
                        )
                    }
                }
            }
            if (models.isEmpty()) {
                Text(
                    text = fitmentError?.message ?: stringResource(R.string.finding_choose_model_note),
                    color = if (fitmentError != null) MaterialTheme.colorScheme.error else LocalContentColor.current,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.bringIntoViewRequester(fitmentHint).semantics {
                        if (fitmentError != null) liveRegion = LiveRegionMode.Polite
                    },
                )
            }
        }
    }
    if (showLocations) {
        ShopSection(stringResource(R.string.finding_locations)) {
            Text(stringResource(R.string.finding_locations_note), style = MaterialTheme.typography.bodyMedium)
            LookupSelector(
                label = stringResource(R.string.finding_search_location),
                addLabel = stringResource(R.string.finding_add_location),
                options = shop.locations.filter { !it.retired || it.id in locations && it.id in product?.locationIds.orEmpty() }
                    .map { it.id to (if (it.retired) stringResource(R.string.retired_suffix_2, it.name) else it.name) },
                selected = locations,
                busy = busy,
                onSelect = { onLocations(if (it in locations) locations - it else locations + it) },
                onCreate = null,
                emptyMessage = stringResource(R.string.finding_no_matching_location),
                useDropdown = useDropdown,
            )
        }
    }
}
