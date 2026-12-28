package com.nadim.bikepart.ui.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.AttributeOption
import com.nadim.bikepart.shop.CategoryAttribute
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPanel
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPageHeader
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopTextField

internal class CategoryFieldActions(
    val create: (AttributeSetup, () -> Unit) -> Unit,
    val createOption: (String, String, () -> Unit) -> Unit,
    val retire: (String) -> Unit,
    val retireOption: (String) -> Unit,
    val required: (String, Boolean) -> Unit,
    val replace: (String, AttributeSetup, () -> Unit) -> Unit,
)

/** Keep the exact displayed target and warning conditions until explicit confirmation. */
private data class PendingRetirement(
    val member: ShopMembership?,
    val field: CategoryAttribute,
    val option: AttributeOption? = null,
    val lastRequiredOption: Boolean = false,
)

@Composable
internal fun CategoryFieldManagement(
    shop: ShopSnapshot,
    categoryId: String,
    busy: Boolean,
    error: ShopError?,
    onChange: () -> Unit,
    actions: CategoryFieldActions,
    editable: Boolean = LocalShopMembership.current?.allows(ShopPermission.EditProducts) == true,
) {
    val category = shop.categories.firstOrNull { it.id == categoryId }
    if (category == null) {
        ShopEmptyState(
            stringResource(R.string.category_unavailable),
            stringResource(R.string.return_to_categories_and_choose_an),
            R.drawable.ic_category
        )
        return
    }

    val fields = shop.attributes.filter { it.categoryId == categoryId && it.productId == null }
    val member = LocalShopMembership.current
    val canManage = !category.deleted && editable
    var pending by remember(categoryId, member) { mutableStateOf<PendingRetirement?>(null) }
    val confirmable = pending?.takeIf { target ->
        canManage && target.member == member && !target.field.retired && target.field in fields &&
            (target.option == null || (!target.option.retired && target.option in shop.options &&
                target.option.definitionId == target.field.id &&
                target.lastRequiredOption == (target.field.required &&
                    shop.options.count { it.definitionId == target.field.id && !it.retired } == 1)))
    }
    // Close rather than confirm an obsolete action if another device, permission change,
    // or prior write invalidates the target or changes the last-option warning.
    LaunchedEffect(pending, confirmable) { if (pending != null && confirmable == null) pending = null }
    val currentConfirmable by rememberUpdatedState(confirmable.takeUnless { busy })
    val currentActions by rememberUpdatedState(actions)
    ShopPageHeader(category.name, stringResource(R.string.shared_fields_and_choice_options_for))
    ShopSectionHeader(
        stringResource(R.string.category_fields),
        supporting = if (fields.isEmpty()) stringResource(R.string.no_shared_fields_yet) else pluralStringResource(R.plurals.shared_category_field_count, fields.size, fields.size),
    )

    if (category.deleted) {
        Text(stringResource(R.string.category_lifecycle_read_only), style = MaterialTheme.typography.bodyMedium)
    }

    var creating by rememberSaveable(categoryId, canManage) { mutableStateOf(false) }
    if (canManage) ShopSecondaryButton(
        onClick = { creating = !creating },
        enabled = !busy,
        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
    ) { Text(if (creating) stringResource(R.string.cancel) else stringResource(R.string.catalog_add_category_field)) }
    if (creating && canManage) {
        ShopSection(stringResource(R.string.new_category_field)) {
            FieldCreator(
                categoryId,
                busy,
                error?.takeIf { it.definitionId == null },
                onChange
            ) { setup ->
                actions.create(setup) { creating = false }
            }
        }
    }

    if (fields.isEmpty() && !creating) {
        ShopEmptyState(
            stringResource(R.string.no_category_fields),
            if (category.deleted) stringResource(R.string.category_lifecycle_read_only)
            else stringResource(R.string.add_a_field_to_describe_products, category.name),
            R.drawable.ic_category
        )
    }

    ShopListGroup {
        fields.forEachIndexed { index, field ->
            key(field.id) {
                ShopListPanel(position = ShopListPosition(index, fields.size), title = field.name) {
                    Text(
                        (if (field.required) stringResource(R.string.required) else stringResource(R.string.optional)) + " · " + stringResource(field.type.label) +
                                if (field.unit.isBlank()) "" else stringResource(R.string.middle_dot_separator, field.unit),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (field.retired) {
                        Text(
                            stringResource(R.string.retired_retained_for_existing_product_details),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else if (canManage) {
                        var replacing by rememberSaveable(field.id) { mutableStateOf(false) }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small),
                            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small),
                        ) {
                            ShopSecondaryButton(
                                onClick = { actions.required(field.id, !field.required) },
                                enabled = !busy,
                            ) { Text(if (field.required) stringResource(R.string.field_make_optional) else stringResource(R.string.field_make_required)) }
                            ShopSecondaryButton(
                                onClick = { pending = PendingRetirement(member, field) },
                                enabled = !busy,
                            ) { Text(stringResource(R.string.catalog_retire_field)) }
                            ShopSecondaryButton(
                                onClick = { replacing = !replacing; onChange() },
                                enabled = !busy,
                            ) { Text(if (replacing) stringResource(R.string.cancel_replacement) else stringResource(R.string.catalog_replace_field_type)) }
                        }
                        if (replacing) {
                            Text(
                                stringResource(R.string.catalog_replace_note),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            FieldCreator(
                                categoryId,
                                busy,
                                error?.takeIf { it.definitionId == field.id },
                                onChange
                            ) { setup ->
                                actions.replace(field.id, setup) { replacing = false }
                            }
                        }
                    }

                    if (field.type.isChoice) {
                        ShopSectionHeader(
                            stringResource(R.string.options),
                            supporting = stringResource(R.string.options_belong_to, field.name),
                        )
                        val options = shop.options.filter { it.definitionId == field.id }
                        val activeCount = options.count { !it.retired }
                        if (!field.retired && !category.deleted && field.required && activeCount == 0) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ) {
                                Text(stringResource(R.string.category_no_active_required_options),
                                    modifier = Modifier.padding(ShopSpacing.small),
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (options.isNotEmpty()) ShopListGroup {
                            options.forEachIndexed { index, option ->
                                ShopListRow(
                                    option.name,
                                    position = ShopListPosition(index, options.size),
                                    supporting = if (option.retired) stringResource(R.string.retired_kept_for_existing_product_values) else null,
                                    icon = R.drawable.ic_category,
                                    enabled = !busy && canManage && !option.retired && !field.retired,
                                    actionLabel = if (!canManage || option.retired || field.retired) option.name else stringResource(R.string.retire_option_2, option.name),
                                    onClick = if (!canManage || option.retired || field.retired) null else ({
                                        pending = PendingRetirement(member, field, option,
                                            lastRequiredOption = field.required && activeCount == 1)
                                    }),
                                )
                            }
                        } else Text(
                            stringResource(R.string.no_options_yet),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (canManage && !field.retired) {
                            var optionName by rememberSaveable(field.id) { mutableStateOf("") }
                            val optionError =
                                error?.takeIf { it.definitionId == field.id && it.field == ProductField.DefinitionName }
                            ShopTextField(
                                value = optionName,
                                onValueChange = { optionName = it; onChange() },
                                label = stringResource(R.string.new_option_for, field.name),
                                enabled = !busy,
                                error = optionError?.message,
                            )
                            ShopSecondaryButton(
                                onClick = {
                                    actions.createOption(field.id, optionName) { optionName = "" }
                                },
                                enabled = !busy && LookupNames.key(optionName).isNotEmpty(),
                            ) { Text(stringResource(R.string.add_option)) }
                        }
                    }
                }
            }
        }
    }

    confirmable?.let { target ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.category_mark_inactive_title,
                target.option?.name ?: target.field.name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    Text(stringResource(if (target.option == null) R.string.category_retire_field_note
                        else R.string.category_retire_option_note))
                    if (target.lastRequiredOption) Text(
                        stringResource(R.string.category_last_required_option_warning),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    if (pending == target && currentConfirmable == target) {
                        pending = null
                        if (target.option == null) currentActions.retire(target.field.id)
                        else currentActions.retireOption(target.option.id)
                    }
                }) { Text(stringResource(R.string.category_confirm_inactive)) }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
