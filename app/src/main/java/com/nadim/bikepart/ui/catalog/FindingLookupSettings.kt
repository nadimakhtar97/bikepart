package com.nadim.bikepart.ui.catalog

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconPainter

private enum class LookupKind { Make, Model, Location }

/** Unavailable models are not necessarily retired themselves. Keep their own Retire action. */
private data class LookupEntry(
    val kind: LookupKind,
    val id: String,
    val name: String,
    val retired: Boolean,
    val parentRetired: Boolean = false,
    val parentMissing: Boolean = false,
) {
    val available: Boolean get() = !retired && !parentRetired && !parentMissing
}

@Composable
internal fun FindingLookupSettings(
    shop: ShopSnapshot,
    busy: Boolean,
    retireMake: (String) -> Unit,
    retireModel: (String) -> Unit,
    retireLocation: (String) -> Unit,
    createMake: (String, () -> Unit) -> Unit,
    createModel: (String, String, () -> Unit) -> Unit,
    createLocation: (String, () -> Unit) -> Unit,
    error: ShopError? = null,
    onChange: () -> Unit = {},
) {
    val member = LocalShopMembership.current
    var search by rememberSaveable(shop.datasetId, member?.uid) { mutableStateOf("") }
    var addingMake by rememberSaveable(shop.datasetId, member?.uid) { mutableStateOf(false) }
    var addingModel by rememberSaveable(shop.datasetId, member?.uid) { mutableStateOf(false) }
    var addingLocation by rememberSaveable(shop.datasetId, member?.uid) { mutableStateOf(false) }
    var pending by remember(shop.datasetId, member) { mutableStateOf<LookupEntry?>(null) }
    val makesById = shop.makes.associateBy { it.id }
    val activeMakes = shop.makes.filterNot { it.retired }
    val entries = buildList {
        shop.makes.forEach { add(LookupEntry(LookupKind.Make, it.id, it.name, it.retired)) }
        shop.models.forEach { model ->
            val make = makesById[model.makeId]
            add(LookupEntry(LookupKind.Model, model.id,
                if (make == null) model.name else "${make.name} · ${model.name}", model.retired,
                parentRetired = make?.retired == true, parentMissing = make == null))
        }
        shop.locations.forEach { add(LookupEntry(LookupKind.Location, it.id, it.name, it.retired)) }
    }
    val query = LookupNames.key(search)
    val searching = query.isNotEmpty()
    val matching = if (!searching) entries else entries.filter { LookupNames.key(it.name).contains(query) }
    val noMatches = searching && matching.isEmpty()
    val confirmable = pending?.takeIf { !it.retired && it in entries }
    // Another device may retire the target while the dialog is open. Do not confirm stale state.
    LaunchedEffect(pending, confirmable) {
        if (pending != null && confirmable == null) pending = null
    }
    val currentTarget by rememberUpdatedState(confirmable.takeUnless { busy })
    val currentRetireMake by rememberUpdatedState(retireMake)
    val currentRetireModel by rememberUpdatedState(retireModel)
    val currentRetireLocation by rememberUpdatedState(retireLocation)

    ShopSearchField(search, { search = it }, stringResource(R.string.finding_find_lookup), enabled = !busy)
    if (noMatches) ShopGroup {
        Text(stringResource(R.string.finding_lookup_no_matches), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.finding_lookup_try_search), style = MaterialTheme.typography.bodyMedium)
        ShopSecondaryButton(onClick = { search = "" }, enabled = !busy) {
            Text(stringResource(R.string.finding_lookup_clear_search))
        }
    }

    if (error != null && !addingMake && !addingModel && !addingLocation) {
        Text(error.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }

    ShopSectionHeader(stringResource(R.string.finding_motorcycle_makes),
        actionLabel = stringResource(R.string.finding_create_make),
        actionEnabled = !busy, onAction = { onChange(); addingMake = true })
    if (activeMakes.isEmpty() && !noMatches) Text(
        stringResource(if (shop.makes.isEmpty()) R.string.finding_no_makes else R.string.finding_lookup_no_active_makes),
        style = MaterialTheme.typography.bodyMedium,
    )
    LookupSectionEntries(
        matching.filter { it.kind == LookupKind.Make }, searching, noMatches, busy,
        R.plurals.finding_lookup_retired_makes, { onChange(); pending = it },
    )

    ShopSectionHeader(stringResource(R.string.finding_motorcycle_models),
        actionLabel = if (activeMakes.isNotEmpty()) stringResource(R.string.finding_create_model) else null,
        actionEnabled = !busy, onAction = { onChange(); addingModel = true })
    if (activeMakes.isEmpty()) ShopGroup {
        Text(stringResource(R.string.finding_lookup_make_needed), style = MaterialTheme.typography.bodyMedium)
        val action = stringResource(R.string.finding_lookup_add_make_for_model)
        ShopSecondaryButton(
            onClick = { onChange(); addingMake = true },
            modifier = Modifier.heightIn(min = ShopSpacing.touchTarget).semantics { contentDescription = action },
            enabled = !busy,
        ) { Text(stringResource(R.string.finding_create_make)) }
    } else if (shop.models.isEmpty() && !noMatches) {
        Text(stringResource(R.string.finding_no_models), style = MaterialTheme.typography.bodyMedium)
    }
    LookupSectionEntries(
        matching.filter { it.kind == LookupKind.Model }, searching, noMatches, busy,
        R.plurals.finding_lookup_retired_models, { onChange(); pending = it },
    )

    ShopSectionHeader(stringResource(R.string.finding_storage_locations),
        actionLabel = stringResource(R.string.finding_create_location),
        actionEnabled = !busy, onAction = { onChange(); addingLocation = true })
    if (shop.locations.isEmpty() && !noMatches) Text(
        stringResource(R.string.finding_no_locations), style = MaterialTheme.typography.bodyMedium,
    )
    LookupSectionEntries(
        matching.filter { it.kind == LookupKind.Location }, searching, noMatches, busy,
        R.plurals.finding_lookup_retired_locations, { onChange(); pending = it },
    )

    if (addingMake) LookupNameDialog(
        title = stringResource(R.string.finding_create_make),
        fieldLabel = stringResource(R.string.finding_motorcycle_make_name),
        createLabel = stringResource(R.string.finding_create_make),
        busy = busy, error = error, onChange = onChange,
        onDismiss = { onChange(); addingMake = false },
        onCreate = { name -> createMake(name) { search = ""; addingMake = false } },
    )
    if (addingModel) CreateModelDialog(
        makes = activeMakes, busy = busy, error = error, onChange = onChange,
        onDismiss = { onChange(); addingModel = false },
        onCreate = { id, name -> createModel(id, name) { search = ""; addingModel = false } },
    )
    if (addingLocation) LookupNameDialog(
        title = stringResource(R.string.finding_create_location),
        fieldLabel = stringResource(R.string.finding_location_name),
        createLabel = stringResource(R.string.finding_create_location),
        busy = busy, error = error, onChange = onChange,
        onDismiss = { onChange(); addingLocation = false },
        onCreate = { name -> createLocation(name) { search = ""; addingLocation = false } },
    )

    confirmable?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!busy) pending = null },
            title = { Text(stringResource(R.string.finding_lookup_retire_title, target.name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(if (target.kind == LookupKind.Make) R.string.finding_lookup_retire_make_note
                        else R.string.finding_lookup_retire_entry_note))
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    if (currentTarget == target && pending == target) {
                        pending = null
                        when (target.kind) {
                            LookupKind.Make -> currentRetireMake(target.id)
                            LookupKind.Model -> currentRetireModel(target.id)
                            LookupKind.Location -> currentRetireLocation(target.id)
                        }
                    }
                }) { Text(stringResource(R.string.finding_lookup_retire), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { pending = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun LookupSectionEntries(
    entries: List<LookupEntry>,
    searching: Boolean,
    noMatches: Boolean,
    busy: Boolean,
    retiredHeadline: Int,
    onRetire: (LookupEntry) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val active = entries.filter { it.available }
    val unavailable = entries.filterNot { it.available }
    if (searching && !noMatches && entries.isEmpty()) {
        Text(stringResource(R.string.finding_lookup_no_section_matches), style = MaterialTheme.typography.bodyMedium)
    }
    LookupRows(active, busy, onRetire)
    if (unavailable.isNotEmpty()) {
        val showing = searching || expanded
        ShopListRow(
            pluralStringResource(retiredHeadline, unavailable.size, unavailable.size),
            onClick = if (searching) null else ({ expanded = !expanded }),
            enabled = true,
            wrapText = true,
            accessibilityState = stringResource(if (showing) R.string.finding_lookup_expanded else R.string.finding_lookup_collapsed),
            trailing = if (searching) null else ({
                Icon(shopIconPainter(R.drawable.ic_expand_more), contentDescription = null,
                    modifier = Modifier.rotate(if (expanded) 180f else 0f))
            }),
            minHeight = ShopSpacing.touchTarget,
        )
        if (showing) {
            Text(stringResource(R.string.finding_retired_names_note), style = MaterialTheme.typography.bodyMedium)
            LookupRows(unavailable, busy, onRetire)
        }
    }
}

@Composable
private fun LookupRows(entries: List<LookupEntry>, busy: Boolean, onRetire: (LookupEntry) -> Unit) {
    if (entries.isEmpty()) return
    ShopListGroup {
        entries.forEachIndexed { index, entry ->
            val status = stringResource(when {
                entry.retired -> R.string.finding_lookup_retired
                entry.parentRetired -> R.string.finding_lookup_parent_retired
                entry.parentMissing -> R.string.finding_lookup_parent_missing
                else -> R.string.template_active
            })
            BoxWithConstraints {
                val stack = maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.5f
                val action: (@Composable () -> Unit)? = if (entry.retired) null else ({
                    val label = stringResource(R.string.finding_lookup_retire_named, entry.name)
                    TextButton(onClick = { onRetire(entry) }, enabled = !busy,
                        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget).semantics {
                            contentDescription = label
                        }) { Text(stringResource(R.string.finding_lookup_retire)) }
                })
                ShopListRow(entry.name, supporting = status, wrapText = true,
                    trailing = if (stack) null else action, status = if (stack) action else null,
                    position = ShopListPosition(index, entries.size), minHeight = ShopSpacing.touchTarget)
            }
        }
    }
}
