package com.nadim.bikepart.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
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
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.ShopSpacing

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
    ShopSection(if (showLocations) stringResource(R.string.title_fitment_locations) else stringResource(R.string.finding_fitment_only)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            ShopChoiceChip(
                label = stringResource(R.string.finding_unknown_fitment),
                selected = !assigned,
                enabled = !busy,
                onClick = {
                    if (useDropdown) make = ""
                    onAssigned(false)
                    onModels(emptySet())
                })
            ShopChoiceChip(
                label = stringResource(R.string.finding_assigned_fitment),
                selected = assigned,
                enabled = !busy,
                onClick = { onAssigned(true) })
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
        if (showLocations) {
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

@Composable
internal fun FindingSummary(shop: ShopSnapshot, product: Product) {
    ShopSection(stringResource(R.string.finding_fitment_locations)) {
        Text(if (product.modelIds.isEmpty()) stringResource(R.string.fitment_unknown) else stringResource(R.string.fitment_assigned), style = MaterialTheme.typography.bodyMedium)
        val assignedRows = buildList {
            shop.models.filter { it.id in product.modelIds }.forEach { model ->
                val make = shop.makes.single { it.id == model.makeId }
                add(make.name + " · " + model.name + if (make.retired || model.retired) stringResource(R.string.retired_suffix) else "")
            }
            shop.locations.filter { it.id in product.locationIds }.forEach {
                add(
                    stringResource(
                        if (it.retired) R.string.location_retired else R.string.location,
                        it.name
                    )
                )
            }
        }
        if (assignedRows.isNotEmpty()) ShopListGroup {
            assignedRows.forEachIndexed { index, label ->
                ShopListRow(label, position = ShopListPosition(index, assignedRows.size), minHeight = 56.dp)
            }
        }
        if (product.locationIds.isEmpty()) Text(stringResource(R.string.no_finding_locations_assigned), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun FindingLookupSettings(
    shop: ShopSnapshot,
    busy: Boolean,
    retireMake: (String) -> Unit,
    retireModel: (String) -> Unit,
    retireLocation: (String) -> Unit,
    createMake: (String) -> Unit,
    createModel: (String, String) -> Unit,
    createLocation: (String) -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var addingMake by rememberSaveable { mutableStateOf(false) }
    var addingModel by rememberSaveable { mutableStateOf(false) }
    var addingLocation by rememberSaveable { mutableStateOf(false) }
    Text(stringResource(R.string.finding_retired_names_note), style = MaterialTheme.typography.bodyMedium)
    ShopSearchField(search, { search = it }, stringResource(R.string.finding_find_lookup), enabled = !busy)
    fun matches(name: String) = LookupNames.key(name).contains(LookupNames.key(search))
    ShopSection(stringResource(R.string.finding_motorcycle_makes)) {
        ShopSecondaryButton(
            onClick = { addingMake = true },
            enabled = !busy,
            modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
        ) { Text(stringResource(R.string.finding_create_make)) }
        val makes = shop.makes.filter { matches(it.name) }
        if (makes.isNotEmpty()) ShopListGroup {
            makes.forEachIndexed { index, make ->
                LookupRetirement(
                    make.name,
                    make.retired,
                    busy,
                    position = ShopListPosition(index, makes.size)
                ) { retireMake(make.id) }
            }
        }
        if (shop.makes.isEmpty()) Text(stringResource(R.string.finding_no_makes), style = MaterialTheme.typography.bodyMedium)
        if (addingMake) LookupNameDialog(
            title = stringResource(R.string.finding_create_make),
            fieldLabel = stringResource(R.string.finding_motorcycle_make_name),
            createLabel = stringResource(R.string.finding_create_make),
            busy = busy,
            onDismiss = { addingMake = false },
            onCreate = { createMake(it); search = ""; addingMake = false },
        )
    }
    ShopSection(stringResource(R.string.finding_motorcycle_models)) {
        val activeMakes = shop.makes.filter { !it.retired }
        ShopSecondaryButton(
            onClick = { addingModel = true },
            enabled = !busy && activeMakes.isNotEmpty(),
            modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
        ) { Text(stringResource(R.string.finding_create_model)) }
        if (activeMakes.isEmpty()) Text(
            stringResource(R.string.finding_create_model_make_required),
            style = MaterialTheme.typography.bodyMedium
        )
        val models = shop.models.mapNotNull { model ->
            val label = shop.makes.single { it.id == model.makeId }.name + " · " + model.name
            label.takeIf { matches(it) }?.let { it to model }
        }
        if (models.isNotEmpty()) ShopListGroup {
            models.forEachIndexed { index, (label, model) ->
                LookupRetirement(
                    label,
                    model.retired,
                    busy,
                    position = ShopListPosition(index, models.size)
                ) { retireModel(model.id) }
            }
        }
        if (shop.models.isEmpty()) Text(stringResource(R.string.finding_no_models), style = MaterialTheme.typography.bodyMedium)
        if (addingModel) CreateModelDialog(
            makes = activeMakes,
            busy = busy,
            onDismiss = { addingModel = false },
            onCreate = { makeId, name ->
                createModel(makeId, name); search = ""; addingModel = false
            },
        )
    }
    ShopSection(stringResource(R.string.finding_storage_locations)) {
        ShopSecondaryButton(
            onClick = { addingLocation = true },
            enabled = !busy,
            modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
        ) { Text(stringResource(R.string.finding_create_location)) }
        val locations = shop.locations.filter { matches(it.name) }
        if (locations.isNotEmpty()) ShopListGroup {
            locations.forEachIndexed { index, location ->
                LookupRetirement(
                    location.name,
                    location.retired,
                    busy,
                    position = ShopListPosition(index, locations.size)
                ) { retireLocation(location.id) }
            }
        }
        if (shop.locations.isEmpty()) Text(stringResource(R.string.finding_no_locations), style = MaterialTheme.typography.bodyMedium)
        if (addingLocation) LookupNameDialog(
            title = stringResource(R.string.finding_create_location),
            fieldLabel = stringResource(R.string.finding_location_name),
            createLabel = stringResource(R.string.finding_create_location),
            busy = busy,
            onDismiss = { addingLocation = false },
            onCreate = { createLocation(it); search = ""; addingLocation = false },
        )
    }
}

@Composable
private fun LookupRetirement(
    name: String,
    retired: Boolean,
    busy: Boolean,
    position: ShopListPosition,
    retire: () -> Unit,
) {
    ShopListRow(
        if (retired) name + stringResource(R.string.retired_suffix) else name,
        supporting = if (retired) stringResource(R.string.retired) else stringResource(R.string.retire_option, name),
        enabled = !busy && !retired,
        onClick = if (retired) null else retire,
        position = position,
        minHeight = ShopSpacing.touchTarget
    )
}
