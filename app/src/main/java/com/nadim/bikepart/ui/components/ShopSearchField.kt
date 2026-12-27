package com.nadim.bikepart.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import com.nadim.bikepart.R
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconPainter
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun ShopSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supporting: String? = null,
    onSubmit: (() -> Unit)? = null,
    scanLabel: String? = null,
    onScan: () -> Unit = {},
    onSearchFocusChanged: (Boolean) -> Unit = {},
    inputModifier: Modifier = Modifier,
    clearOnExit: Boolean = true,
    placeholder: String = label,
) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(focused, ime, density) {
        if (focused) {
            snapshotFlow { ime.getBottom(density) }.collectLatest {
                bringIntoViewRequester.bringIntoView()
            }
        }
    }

    // Contained search-bar styling per the M3 search specs (surface-container-high
    // container, 56dp spec height, fully rounded). Deliberately NOT a SearchBar:
    // StockSearch renders live results inline below persistent filter chips,
    // while a SearchBar owns an expanded results container that would cover
    // them. The wrapper signature also serves as the SearchLookupDropdown
    // menu anchor. Revisit if live-inline results are ever redesigned.
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth()
            .bringIntoViewRequester(bringIntoViewRequester)
            .then(inputModifier)
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                onSearchFocusChanged(focused)
            }
            .semantics { contentDescription = label },
        enabled = enabled,
        singleLine = true,
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingText = supporting?.let { { Text(it) } },
        shape = MaterialTheme.shapes.extraLarge,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedIndicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            disabledIndicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            focusManager.clearFocus()
            onSubmit?.invoke()
        }),
        leadingIcon = {
            IconButton(
                modifier = Modifier.size(ShopSpacing.touchTarget),
                onClick = {
                    if (focused) {
                        if (clearOnExit && value.isNotEmpty()) onValueChange("")
                        focusManager.clearFocus()
                    } else {
                        focusRequester.requestFocus()
                    }
                },
                enabled = enabled,
            ) {
                Icon(
                    shopIconPainter(if (focused) R.drawable.ic_arrow_back else R.drawable.ic_search),
                    contentDescription = stringResource(
                        when {
                            !focused -> R.string.search_focus
                            clearOnExit -> R.string.search_exit
                            else -> R.string.search_finish_editing
                        }
                    ),
                )
            }
        },
        trailingIcon = if (value.isNotEmpty() || scanLabel != null) {
            {
                Row {
                    if (value.isNotEmpty()) {
                        IconButton(onClick = { onValueChange("") }, enabled = enabled, modifier = Modifier.size(ShopSpacing.touchTarget)) {
                            Icon(shopIconPainter(R.drawable.ic_close), stringResource(R.string.search_clear))
                        }
                    }
                    if (scanLabel != null) {
                        IconButton(onClick = onScan, enabled = enabled, modifier = Modifier.size(ShopSpacing.touchTarget)) {
                            Icon(shopIconPainter(R.drawable.ic_qr_code_scanner), scanLabel)
                        }
                    }
                }
            }
        } else null,
    )
}
