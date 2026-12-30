package com.nadim.bikepart.ui.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.appliesTo
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.components.SearchLookupDropdown
import com.nadim.bikepart.ui.components.ShopChoiceChip
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopTextField

internal data class AttributeSetup(val categoryId: String, val name: String, val type: AttributeType, val required: Boolean, val unit: String)

internal class ProductLookups(
    val option: (String, String, (String) -> Unit) -> Unit,
)

internal val attributeDraftSaver = listSaver<Map<String, AttributeValue>, String>(
    save = { values -> values.flatMap { (id, value) -> when (value) {
        is AttributeValue.Text -> listOf(id, "text", value.text)
        is AttributeValue.Decimal -> listOf(id, "decimal", value.exact)
        is AttributeValue.Choices -> listOf(id, "choices", value.optionIds.sorted().joinToString(","))
    } } },
    restore = { saved -> saved.chunked(3).associate { (id, type, value) -> id to when (type) {
        "text" -> AttributeValue.Text(value)
        "decimal" -> AttributeValue.Decimal(value)
        else -> AttributeValue.Choices(value.split(',').filter { it.isNotEmpty() }.toSet())
    } } },
)

@Composable
internal fun LookupSelector(
    label: String,
    addLabel: String,
    options: List<Pair<String, String>>,
    selected: Set<String>,
    busy: Boolean,
    onSelect: (String) -> Unit,
    onCreate: ((String) -> Unit)?,
    emptyMessage: String? = null,
    useDropdown: Boolean = false,
    dropdownSingleChoice: Boolean = false,
    onDropdownRemove: (String) -> Unit = onSelect,
    dropdownSelectedOptions: List<Pair<String, String>> = options.filter { it.first in selected },
    formLabel: String? = null,
) {
    if (useDropdown) {
        SearchLookupDropdown(
            label, emptyMessage ?: stringResource(R.string.no_matching_choices), options, selected, busy, onSelect,
            onRemove = onDropdownRemove,
            singleChoice = dropdownSingleChoice,
            selectedOptions = dropdownSelectedOptions,
            formLabel = formLabel,
        )
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    ShopSearchField(query, { query = it }, label, enabled = !busy)
    val matchingOptions =
        options.filter { LookupNames.key(it.second).contains(LookupNames.key(query)) }
    val visibleOptions = options.filter {
        LookupNames.key(it.second).contains(LookupNames.key(query)) || it.first in selected
    }
    if (visibleOptions.isNotEmpty()) ShopListGroup(
        modifier = Modifier
            .heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState()),

    ) {
        visibleOptions.forEachIndexed { index, (id, name) ->
            ShopListRow(
                name,
                trailing = {
                    Checkbox(
                        checked = id in selected,
                        onCheckedChange = null,
                        enabled = !busy
                    )
                },
                onClick = { onSelect(id); query = "" },
                enabled = !busy,
                selected = id in selected,
                position = ShopListPosition(index, visibleOptions.size),
                minHeight = ShopSpacing.touchTarget
            )
        }
    }
    if (query.isNotBlank() && matchingOptions.isEmpty() && onCreate == null && emptyMessage != null) {
        Text(emptyMessage, style = MaterialTheme.typography.bodyMedium)
    }
    if (query.isNotBlank() && onCreate != null) ShopSecondaryButton(
        onClick = { onCreate(query); query = "" }, enabled = !busy,
        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(addLabel) }
}

@Composable
internal fun CategoryFields(shop: ShopSnapshot, categoryId: String, values: Map<String, AttributeValue>, busy: Boolean,
    error: ShopError?, lookups: ProductLookups, productId: String? = null, useDropdown: Boolean, footer: (@Composable () -> Unit)? = null, onValue: (String, AttributeValue?) -> Unit) {
    ShopSection(stringResource(R.string.category_fields)) {
        shop.attributes
            .filter { it.appliesTo(categoryId, productId) && (!it.retired || it.id in values) }
            .forEach { definition ->
            key(definition.id) {
                val value = values[definition.id]
                val nameWithUnit = if (definition.unit.isBlank()) definition.name
                    else stringResource(R.string.formatted_values_2, definition.name, definition.unit)
                val requirement = stringResource(R.string.formatted_values_2, nameWithUnit, stringResource(if (definition.required) R.string.required_2 else R.string.optional_2))
                val label = when (definition.productId) {
                    "catalog-draft" -> stringResource(R.string.copy_only, requirement)
                    null -> requirement
                    else -> stringResource(R.string.product_only, requirement)
                }
                val fieldError = error?.takeIf { it.definitionId == definition.id }
                if (definition.retired) {
                    Text(stringResource(R.string.retired_2, definition.name, attributeDisplay(shop, value)), style = MaterialTheme.typography.bodyMedium)
                } else when (definition.type) {
                    AttributeType.Text, AttributeType.Decimal -> {
                        val text = when (value) { is AttributeValue.Text -> value.text; is AttributeValue.Decimal -> value.exact; else -> "" }
                        ShopTextField(text, { input -> onValue(definition.id, if (definition.type == AttributeType.Text) AttributeValue.Text(input) else if (input.isBlank()) null else AttributeValue.Decimal(input)) },
                            label = label, enabled = !busy, error = fieldError?.message,
                            keyboardOptions = KeyboardOptions(keyboardType = if (definition.type == AttributeType.Decimal) KeyboardType.Decimal else KeyboardType.Text),
                            singleLine = false)
                        if (definition.type == AttributeType.Decimal) Text(stringResource(R.string.up_to_18_whole_and_12_decimal), style = MaterialTheme.typography.bodySmall)
                    }
                    AttributeType.SingleChoice, AttributeType.MultipleChoice -> {
                        val selected = (value as? AttributeValue.Choices)?.optionIds.orEmpty()
                        fun select(id: String) {
                            val next = if (definition.type == AttributeType.SingleChoice) (if (id in selected) emptySet() else setOf(id))
                                else if (id in selected) selected - id else selected + id
                            onValue(definition.id, AttributeValue.Choices(next))
                        }
                        val canCreateOption = definition.productId != null
                        // Product-only fields still need the inline search-and-create action.
                        val dropdown = useDropdown && !(canCreateOption && productId != "catalog-draft")
                        if (footer == null || !dropdown) Text(label, style = MaterialTheme.typography.labelLarge)
                        LookupSelector(
                            if (canCreateOption && !dropdown) stringResource(R.string.search_or_add_option, definition.name) else stringResource(R.string.search_options, definition.name),
                            stringResource(R.string.add_option),
                            shop.options.filter { it.definitionId == definition.id && (!it.retired || it.id in selected) }
                                .map { it.id to (if (it.retired) stringResource(R.string.retired_suffix_2, it.name) else it.name) },
                            selected,
                            busy,
                            onSelect = { select(it) },
                            onCreate = if (canCreateOption) { name ->
                                lookups.option(definition.id, name) { id ->
                                    val next = if (definition.type == AttributeType.SingleChoice) setOf(id) else selected + id
                                    onValue(definition.id, AttributeValue.Choices(next))
                                }
                            } else null,
                            emptyMessage = stringResource(R.string.lookup_no_matching_field_options, definition.name),
                            useDropdown = dropdown,
                            dropdownSingleChoice = definition.type == AttributeType.SingleChoice,
                            formLabel = label.takeIf { footer != null && dropdown },
                        )
                    }
                }
            }
        }
        footer?.invoke()
    }
}

@Composable
internal fun FieldCreator(categoryId: String, busy: Boolean, error: ShopError? = null, onChange: () -> Unit = {}, create: (AttributeSetup) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf(AttributeType.Text) }
    var unit by rememberSaveable { mutableStateOf("") }
    var required by rememberSaveable { mutableStateOf(false) }
    ShopTextField(
        name,
        { name = it; onChange() },
        stringResource(R.string.field_name_label),
        enabled = !busy,
        error = error?.takeIf { it.field == ProductField.DefinitionName }?.message
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        AttributeType.entries.forEach { item ->
            ShopChoiceChip(
                label = stringResource(item.label), selected = type == item,
                onClick = { type = item; onChange() }, enabled = !busy
            )
        }
    }
    ShopTextField(unit, { unit = it }, stringResource(R.string.field_unit_label), enabled = !busy)
    Row(Modifier
        .fillMaxWidth()
        .heightIn(min = ShopSpacing.touchTarget)
        .toggleable(
            required,
            enabled = !busy,
            role = Role.Checkbox,
            onValueChange = { required = it }), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(required, onCheckedChange = null)
        Text(stringResource(R.string.field_required), modifier = Modifier.padding(ShopSpacing.small))
    }
    ShopPrimaryButton(stringResource(R.string.field_create), enabled = !busy) { create(AttributeSetup(categoryId, name, type, required, unit)) }
}

@Composable
internal fun attributeDisplay(shop: ShopSnapshot, value: AttributeValue?): String {
    val resources = LocalResources.current
    return when (value) {
        is AttributeValue.Text -> value.text
        is AttributeValue.Decimal -> value.exact
        is AttributeValue.Choices -> shop.options.filter { it.id in value.optionIds }.joinToString {
            if (it.retired) resources.getString(R.string.retired_suffix_2, it.name) else it.name
        }
        null -> stringResource(R.string.not_provided)
    }
}

internal val mappingDraftSaver = listSaver<Map<String, String>, String>(
    save = { it.flatMap { (source, target) -> listOf(source, target) } },
    restore = { it.chunked(2).associate { (source, target) -> source to target } },
)
