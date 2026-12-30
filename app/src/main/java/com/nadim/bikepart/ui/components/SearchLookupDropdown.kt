package com.nadim.bikepart.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.InputChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.ui.theme.ShopSpacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchLookupDropdown(
    label: String,
    emptyMessage: String,
    options: List<Pair<String, String>>,
    selected: Set<String>,
    busy: Boolean,
    onSelect: (String) -> Unit,
    onRemove: (String) -> Unit,
    singleChoice: Boolean = false,
    selectedOptions: List<Pair<String, String>> = options.filter { it.first in selected },
    formLabel: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val hasSingleSelection = singleChoice && selectedOptions.isNotEmpty()

    fun dismiss() {
        focusManager.clearFocus()
        expanded = false
        query = ""
    }

    val menuExpanded = expanded && !hasSingleSelection
    ExposedDropdownMenuBox(
        expanded = menuExpanded,
        onExpandedChange = { if (!it && !busy) dismiss() },
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (formLabel == null) {
            ShopSearchField(
                value = if (expanded) query else "",
                onValueChange = { query = it; expanded = true },
                label = label,
                enabled = !busy && !hasSingleSelection,
                onSearchFocusChanged = { focused -> if (!busy) expanded = focused },
                // The search field already opens the menu on focus.
                inputModifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable, enabled = false),
            )
        } else {
            // A form is not a stock search screen: keep a single outlined control with
            // the selected value in place. Multi-select retains the existing removable chips.
            val focus = remember { FocusRequester() }
            val chosen = selectedOptions.firstOrNull()?.takeIf { hasSingleSelection }
            OutlinedTextField(
                value = chosen?.second ?: if (expanded) query else "",
                onValueChange = { if (chosen == null) { query = it; expanded = true } },
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    .onFocusChanged { if (it.isFocused && !busy && chosen == null) expanded = true }
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable, enabled = false)
                    .semantics { contentDescription = label; if (chosen != null) this.selected = true },
                enabled = !busy,
                readOnly = chosen != null,
                singleLine = false,
                label = { Text(formLabel) },
                placeholder = { Text(label) },
                trailingIcon = {
                    if (chosen != null) IconButton(enabled = !busy, onClick = { onRemove(chosen.first); dismiss() }) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.lookup_remove_named, chosen.second))
                    } else IconButton(enabled = !busy, onClick = { focus.requestFocus(); expanded = true }) {
                        Icon(painterResource(R.drawable.ic_expand_more), contentDescription = stringResource(R.string.lookup_open_choices))
                    }
                },
            )
        }
        ExposedDropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { if (!busy) dismiss() },
            // Docked-search/menu spec height (m3.material.io search specs).
            modifier = Modifier.heightIn(max = ShopSpacing.menuMaxHeight),
        ) {
            val queryKey = LookupNames.key(query)
            val matches = options.filter { LookupNames.key(it.second).contains(queryKey) }
            if (matches.isEmpty()) {
                Text(
                    emptyMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(ShopSpacing.medium),
                )
            }
            matches.forEach { (id, name) ->
                DropdownMenuItem(
                    text = { Text(name) },
                    modifier = Modifier.semantics { this.selected = id in selected },
                    enabled = !busy,
                    onClick = {
                        onSelect(id)
                        dismiss()
                    },
                )
            }
        }
    }
    if (formLabel == null || !hasSingleSelection) SelectedLookupChips(selectedOptions, busy, onRemove)
}

@Composable
internal fun SelectedLookupChips(
    options: List<Pair<String, String>>,
    busy: Boolean,
    onRemove: (String) -> Unit,
) {
    if (options.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small),
        verticalArrangement = Arrangement.spacedBy(ShopSpacing.small),
    ) {
        options.forEach { (id, name) ->
            val removeLabel = stringResource(R.string.lookup_remove_named, name)
            InputChip(
                selected = true,
                onClick = { onRemove(id) },
                label = { Text(name) },
                enabled = !busy,
                // Spec chip height; the 48dp target comes from
                // minimum-interactive-component-size.
                modifier = Modifier.semantics { contentDescription = removeLabel },
                trailingIcon = { Icon(painterResource(R.drawable.ic_close), contentDescription = null) },
            )
        }
    }
}
