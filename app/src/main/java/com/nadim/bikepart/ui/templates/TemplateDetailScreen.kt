package com.nadim.bikepart.ui.templates

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ProductTemplate
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.catalog.attributeDisplay
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ProductPhoto
import com.nadim.bikepart.ui.components.ShopPageHeader
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection

@Composable
internal fun TemplateDetails(shop: ShopSnapshot, template: ProductTemplate, busy: Boolean, loadPhoto: PhotoLoader, onEdit: () -> Unit, onUse: () -> Unit, onRetire: () -> Unit) {
    val draft = template.catalog
    ShopPageHeader(draft.title, if (template.retired) stringResource(R.string.template_retired_label) else stringResource(R.string.template_product_label))
    if (draft.photo != null) ProductPhoto(draft.photo, loadPhoto,
        Modifier
            .fillMaxWidth()
            .height(ShopSpacing.touchTarget * 3))
    ShopSection(stringResource(R.string.template_catalog_details)) {
        Text(shop.categories.single { it.id == draft.categoryId }.name, style = MaterialTheme.typography.titleMedium)
        Text(draft.description.ifBlank { stringResource(R.string.product_no_description) }, style = MaterialTheme.typography.bodyMedium)
        val options = shop.copy(options = shop.options + draft.customFields.flatMap { it.options })
        draft.attributes.forEach { (id, value) ->
            val name = draft.customFields.find { it.id == id }?.name ?: shop.attributes.single { it.id == id }.name
            Text(stringResource(R.string.formatted_text, name, attributeDisplay(options, value)), style = MaterialTheme.typography.bodyMedium)
        }
        Text(if (draft.modelIds.isEmpty()) stringResource(R.string.fitment_unknown) else stringResource(R.string.fitment_assigned), style = MaterialTheme.typography.bodyMedium)
        draft.modelIds.forEach { id ->
            val model = shop.models.single { it.id == id }
            Text(stringResource(R.string.formatted_text_2, shop.makes.single { it.id == model.makeId }.name, model.name), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (draft.historicalAttributes.isNotEmpty()) ShopSection(stringResource(R.string.product_historical_attributes)) {
        draft.historicalAttributes.forEach { item ->
            val definition = shop.attributes.single { it.id == item.definitionId }
            Text(stringResource(R.string.formatted_values_3, definition.name, attributeDisplay(shop, item.value), definition.unit), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (!template.retired) {
        ShopPrimaryButton(stringResource(R.string.template_use_primary), enabled = !busy, onClick = onUse)
        ShopSecondaryButton(onEdit, enabled = !busy, modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.template_edit)) }
        ShopSecondaryButton(onRetire, enabled = !busy, modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.template_retire)) }
    }
}
