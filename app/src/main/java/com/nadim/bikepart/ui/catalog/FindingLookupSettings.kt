package com.nadim.bikepart.ui.catalog

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection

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
        name,
        supporting = if (retired) null else stringResource(R.string.retire_option, name),
        meta = stringResource(if (retired) R.string.template_retired else R.string.template_active),
        enabled = !busy && !retired,
        onClick = if (retired) null else retire,
        position = position,
        minHeight = ShopSpacing.touchTarget
    )
}
