package com.nadim.bikepart.ui.templates

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.components.ShopChoiceChip
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSearchField

@Composable
internal fun TemplateList(shop: ShopSnapshot, busy: Boolean, onCreate: () -> Unit, onOpen: (String) -> Unit, onUse: (String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var retired by rememberSaveable { mutableStateOf(false) }
    Text(stringResource(R.string.template_note), style = MaterialTheme.typography.bodyMedium)
    ShopPrimaryButton(stringResource(R.string.template_create), enabled = !busy, onClick = onCreate)
    ShopSearchField(search, { search = it }, stringResource(R.string.template_search), enabled = !busy)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        ShopChoiceChip(
            label = stringResource(R.string.template_active),
            selected = !retired,
            onClick = { retired = false },
            enabled = !busy
        )
        ShopChoiceChip(
            label = stringResource(R.string.template_retired),
            selected = retired,
            onClick = { retired = true },
            enabled = !busy
        )
    }
    val matches = shop.templates.filter { it.retired == retired && LookupNames.key(it.catalog.title + " " + it.catalog.description).contains(LookupNames.key(search)) }
    if (matches.isEmpty()) ShopEmptyState(stringResource(R.string.template_no_matching_title), stringResource(R.string.template_no_matching_desc), com.nadim.bikepart.R.drawable.ic_template)
    else ShopListGroup {
        matches.forEachIndexed { index, template ->
            ShopListRow(
                title = template.catalog.title,
                supporting = shop.categories.single { it.id == template.catalog.categoryId }.name,
                icon = R.drawable.ic_template,
                onClick = { onOpen(template.id) },
                enabled = !busy,
                actionLabel = "Open template: ${template.catalog.title}",
                trailing = if (retired) null else ({
                    TextButton(
                        onClick = { onUse(template.id) },
                        enabled = !busy,
                        modifier = Modifier
                            .heightIn(min = ShopSpacing.touchTarget)
                            .semantics {
                                contentDescription = "Use template: ${template.catalog.title}"
                            },
                    ) { Text(stringResource(R.string.template_use_primary)) }
                }),
                showChevron = true,
                position = ShopListPosition(index, matches.size),
            )
        }
    }
}
