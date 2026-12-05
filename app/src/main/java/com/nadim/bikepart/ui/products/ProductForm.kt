package com.nadim.bikepart.ui.products

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.appliesTo
import com.nadim.bikepart.shop.decodeCatalog
import com.nadim.bikepart.shop.encode
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.catalog.CategoryFields
import com.nadim.bikepart.ui.catalog.LookupSelector
import com.nadim.bikepart.ui.catalog.ProductLookups
import com.nadim.bikepart.ui.catalog.attributeDraftSaver
import com.nadim.bikepart.ui.catalog.mappingDraftSaver
import com.nadim.bikepart.ui.components.PhotoField
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.SearchLookupDropdown
import com.nadim.bikepart.ui.components.ShopChoiceChip
import androidx.compose.ui.platform.testTag
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopTextField

internal data class ProductFormInput(
    val catalog: CatalogDraft,
    val openingPieces: String,
    val priceRupees: String,
    val buyingPriceRupees: String,
    val allowSimilar: Boolean,
    val categoryMappings: Map<String, String>,
    val locationIds: Set<String>,
    val photoUris: List<String>,
    val photoRemoved: Boolean,
    val baseSellingPriceRupees: Long?,
    val baseSellingPriceOperationId: String?,
    val unitOfMeasure: String = "pcs",
    val lowStockThreshold: String? = null,
    val supplierId: String? = null,
    val supplierName: String = "",
    val supplierContact: String = "",
    val supplierNotes: String = "",
    val supplierPartNumber: String = "",
)

@Composable
internal fun ProductForm(
    shop: ShopSnapshot,
    product: Product?,
    busy: Boolean,
    error: ShopError?,
    onChange: () -> Unit,
    lookups: ProductLookups,
    loadPhoto: PhotoLoader,
    onManageCategory: (String) -> Unit,
    initialCatalog: CatalogDraft? = null,
    templateMode: Boolean = false,
    save: (ProductFormInput) -> Unit
) {
    val canReadBuyingPrices = LocalShopMembership.current?.role == com.nadim.bikepart.sync.ShopRole.Admin
    val fitmentRequired = stringResource(R.string.choose_at_least_one_motorcycle_model)
    var photoUris by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val multiplePhotos = product == null && !templateMode
    var photoRemoved by rememberSaveable { mutableStateOf(false) }
    var models by rememberSaveable(stateSaver = idSetSaver) { mutableStateOf(product?.modelIds ?: initialCatalog?.modelIds ?: emptySet()) }
    var locations by rememberSaveable(stateSaver = idSetSaver) { mutableStateOf(product?.locationIds ?: emptySet()) }
    var assigned by rememberSaveable { mutableStateOf(models.isNotEmpty()) }
    var findingError by remember { mutableStateOf<ShopError?>(null) }
    var title by rememberSaveable { mutableStateOf(product?.title ?: initialCatalog?.title ?: "") }
    var category by rememberSaveable { mutableStateOf(product?.categoryId ?: initialCatalog?.categoryId ?: "") }
    var description by rememberSaveable { mutableStateOf(product?.description ?: initialCatalog?.description ?: "") }
    var quantity by rememberSaveable { mutableStateOf(if (initialCatalog != null && !templateMode) "" else "0") }
    val baseSellingPriceRupees by rememberSaveable { mutableStateOf(product?.priceRupees) }
    val baseSellingPriceOperationId by rememberSaveable { mutableStateOf(product?.sellingPriceOperationId) }
    var price by rememberSaveable { mutableStateOf(product?.priceRupees?.toString() ?: "") }
    var buyingPrice by rememberSaveable { mutableStateOf((product?.buyingPriceRupees ?: 0L).toString()) }
    var distinct by rememberSaveable { mutableStateOf(false) }
    var mappings by rememberSaveable(stateSaver = mappingDraftSaver) { mutableStateOf(emptyMap<String, String>()) }
    var values by rememberSaveable(stateSaver = attributeDraftSaver) { mutableStateOf(product?.attributes ?: initialCatalog?.attributes ?: emptyMap()) }
    var customPayload by rememberSaveable { mutableStateOf(CatalogDraft(customFields = initialCatalog?.customFields.orEmpty()).encode()) }
    val customFields = decodeCatalog(customPayload).customFields

    val standardUnits = listOf("pcs", "pair", "set", "box", "L", "ml")
    val initialUnit = product?.unitOfMeasure ?: initialCatalog?.unitOfMeasure ?: "pcs"
    var unitOfMeasure by rememberSaveable { mutableStateOf(if (initialUnit in standardUnits) initialUnit else "custom") }
    var customUnit by rememberSaveable { mutableStateOf(if (initialUnit !in standardUnits) initialUnit else "") }
    var lowStockThreshold by rememberSaveable { mutableStateOf(product?.lowStockThreshold?.toString() ?: "") }
    var supplierId by rememberSaveable { mutableStateOf(product?.supplierId ?: initialCatalog?.supplierId ?: "") }
    var isNewSupplier by rememberSaveable { mutableStateOf(false) }
    var newSupplierName by rememberSaveable { mutableStateOf("") }
    var newSupplierContact by rememberSaveable { mutableStateOf("") }
    var newSupplierNotes by rememberSaveable { mutableStateOf("") }
    var supplierPartNumber by rememberSaveable { mutableStateOf(product?.supplierPartNumber ?: initialCatalog?.supplierPartNumber ?: "") }

    ShopSection(stringResource(R.string.form_basic_details)) {
        if (templateMode || initialCatalog != null) Text(
            stringResource(R.string.form_catalog_only_note),
            style = MaterialTheme.typography.bodyMedium
        )
        if (canReadBuyingPrices) PhotoField(
            product?.photo ?: initialCatalog?.photo,
            photoUris.firstOrNull(),
            photoRemoved,
            busy,
            loadPhoto,
            select = { selected ->
                photoUris = ArrayList(if (multiplePhotos) (photoUris + selected).distinct() else selected)
                if (!multiplePhotos) photoRemoved = false
                onChange()
            },
            remove = {
                if (!multiplePhotos) photoUris = arrayListOf()
                photoRemoved = true
                onChange()
            },
            multipleUris = photoUris.takeIf { multiplePhotos },
            removeSelected = { uri ->
                photoUris = ArrayList(photoUris - uri)
                onChange()
            },
        )
        ProductTextField(title, { title = it; distinct = false; onChange() }, stringResource(R.string.form_title_required), !busy, error?.takeIf { it.field == ProductField.Title })
        val selectCategory: (String) -> Unit = {
            category = it
            mappings = emptyMap()
            distinct = false
            onChange()
        }
        Text(stringResource(R.string.form_category_required), style = MaterialTheme.typography.labelLarge)
        if (product == null && !templateMode) {
            SearchLookupDropdown(
                label = stringResource(R.string.form_search_category),
                emptyMessage = stringResource(R.string.form_no_matching_category),
                options = shop.categories.map { it.id to it.name },
                selected = setOf(category),
                busy = busy,
                onSelect = selectCategory,
                onRemove = { selectCategory("") },
                singleChoice = true,
            )
        } else {
            LookupSelector(
                label = stringResource(R.string.form_search_category),
                addLabel = "",
                options = shop.categories.map { it.id to it.name },
                selected = setOf(category),
                busy = busy,
                onSelect = selectCategory,
                onCreate = null,
                emptyMessage = stringResource(R.string.form_no_matching_category),
            )
        }
        ProductTextField(description, { description = it; onChange() }, stringResource(R.string.form_description_label), !busy)
    }
    if (templateMode && initialCatalog != null && initialCatalog.categoryId.isNotEmpty() && category != initialCatalog.categoryId) Text(stringResource(R.string.form_prev_category_note), style = MaterialTheme.typography.bodyMedium)
    if (category.isNotEmpty()) {
        val categoryName = shop.categories.firstOrNull { it.id == category }?.name ?: stringResource(R.string.category)
        ShopSecondaryButton(
            onClick = { onManageCategory(category) },
            enabled = !busy,
            modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
        ) { Text(stringResource(R.string.manage_fields_in_more, categoryName)) }
        CategoryFields(
            shop,
            category,
            values,
            busy,
            error,
            lookups,
            if (product != null) product.id else "catalog-draft",
            useDropdown = product == null && !templateMode,
            onValue = { id, value ->
                values = values.toMutableMap()
                    .apply { if (value == null) remove(id) else put(id, value) }; onChange()
            })
    }
    if (product != null && category != product.categoryId) CategoryMapping(
        shop,
        product,
        category,
        mappings,
        busy
    ) { mappings = it }
    FindingFields(
        shop,
        product,
        models,
        locations,
        busy,
        findingError ?: error,
        assigned,
        useDropdown = product == null && !templateMode,
        onAssigned = { assigned = it; findingError = null; onChange() },
        onModels = { models = it; findingError = null; onChange() }, onLocations = { locations = it; onChange() }, showLocations = !templateMode)
    val buyingPriceField: @Composable () -> Unit = {
        ProductTextField(
            buyingPrice, { buyingPrice = it; onChange() },
            stringResource(R.string.form_buying_price_label), !busy,
            error?.takeIf { it.field == ProductField.PurchaseCost }, number = true,
        )
    }

    ShopSection(stringResource(R.string.form_stock_section_title)) {
        Text(stringResource(R.string.form_stock_section_note), style = MaterialTheme.typography.bodyMedium)

        if (product == null && !templateMode) {
            ProductTextField(
                quantity, { quantity = it; onChange() },
                stringResource(R.string.form_opening_stock_label),
                !busy,
                error?.takeIf { it.field == ProductField.OpeningStock },
                number = true,
                modifier = Modifier.fillMaxWidth().testTag("opening_stock_input"),
            )
        }

        Text(stringResource(R.string.unit_of_measure_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            standardUnits.forEach { u ->
                ShopChoiceChip(
                    label = u,
                    selected = unitOfMeasure == u,
                    enabled = !busy,
                    onClick = { unitOfMeasure = u; onChange() },
                    modifier = Modifier.testTag("unit_chip_$u"),
                )
            }
            ShopChoiceChip(
                label = stringResource(R.string.unit_custom_label),
                selected = unitOfMeasure == "custom",
                enabled = !busy,
                onClick = { unitOfMeasure = "custom"; onChange() },
                modifier = Modifier.testTag("unit_chip_custom"),
            )
        }
        if (unitOfMeasure == "custom") {
            ProductTextField(
                customUnit, { customUnit = it; onChange() },
                stringResource(R.string.unit_custom_label),
                !busy,
                modifier = Modifier.fillMaxWidth().testTag("custom_unit_input"),
            )
        }

        ProductTextField(
            lowStockThreshold, { lowStockThreshold = it; onChange() },
            stringResource(R.string.threshold_field_label),
            !busy,
            error?.takeIf { it.field == ProductField.LowStockThreshold },
            number = true,
            modifier = Modifier.fillMaxWidth().testTag("threshold_input"),
        )

        if (product != null && !product.archived && !templateMode) {
            if (canReadBuyingPrices) buyingPriceField()
            ProductTextField(
                price, { price = it; onChange() },
                stringResource(R.string.form_selling_price_label),
                !busy,
                error?.takeIf { it.field == ProductField.SellingPrice },
                number = true,
                modifier = Modifier.fillMaxWidth().testTag("selling_price_input"),
            )
            Text(stringResource(R.string.form_price_update_note), style = MaterialTheme.typography.bodyMedium)
        } else if (product == null && !templateMode) {
            if (canReadBuyingPrices) buyingPriceField()
            ProductTextField(
                price, { price = it; onChange() },
                stringResource(R.string.form_selling_price_label),
                !busy,
                error?.takeIf { it.field == ProductField.SellingPrice },
                number = true,
                modifier = Modifier.fillMaxWidth().testTag("selling_price_input"),
            )
            Text(stringResource(if (canReadBuyingPrices) R.string.form_stock_price_note else R.string.form_stock_note), style = MaterialTheme.typography.bodyMedium)
        }
    }

    if (!templateMode) {
        ShopSection(stringResource(R.string.supplier_details_section)) {
            Text(stringResource(R.string.supplier_section_note), style = MaterialTheme.typography.bodyMedium)

            Text(stringResource(R.string.supplier_select_label), style = MaterialTheme.typography.labelLarge)
            val activeSuppliers = shop.suppliers.filterNot { it.retired }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                ShopChoiceChip(
                    label = stringResource(R.string.supplier_none_selected),
                    selected = supplierId.isEmpty() && !isNewSupplier,
                    enabled = !busy,
                    onClick = { supplierId = ""; isNewSupplier = false; onChange() },
                    modifier = Modifier.testTag("supplier_none_chip"),
                )
                activeSuppliers.forEach { sup ->
                    ShopChoiceChip(
                        label = sup.name,
                        selected = supplierId == sup.id && !isNewSupplier,
                        enabled = !busy,
                        onClick = { supplierId = sup.id; isNewSupplier = false; onChange() },
                        modifier = Modifier.testTag("supplier_chip_${sup.id}"),
                    )
                }
                ShopChoiceChip(
                    label = stringResource(R.string.supplier_new_option),
                    selected = isNewSupplier,
                    enabled = !busy,
                    onClick = { isNewSupplier = true; supplierId = ""; onChange() },
                    modifier = Modifier.testTag("supplier_new_chip"),
                )
            }

            if (isNewSupplier) {
                ProductTextField(
                    newSupplierName, { newSupplierName = it; onChange() },
                    stringResource(R.string.supplier_name_label),
                    !busy,
                    error?.takeIf { it.field == ProductField.SupplierName },
                    modifier = Modifier.fillMaxWidth().testTag("new_supplier_name_input"),
                )
                ProductTextField(
                    newSupplierContact, { newSupplierContact = it; onChange() },
                    stringResource(R.string.supplier_contact_label),
                    !busy,
                    modifier = Modifier.fillMaxWidth().testTag("new_supplier_contact_input"),
                )
                ProductTextField(
                    newSupplierNotes, { newSupplierNotes = it; onChange() },
                    stringResource(R.string.catalog_compare_notes),
                    !busy,
                    modifier = Modifier.fillMaxWidth().testTag("new_supplier_notes_input"),
                )
            }

            ProductTextField(
                supplierPartNumber, { supplierPartNumber = it; onChange() },
                stringResource(R.string.supplier_part_number_label),
                !busy,
                modifier = Modifier.fillMaxWidth().testTag("supplier_part_input"),
            )
        }
    }

    if (error?.similar == true) Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ShopSpacing.touchTarget)
            .toggleable(
                distinct,
                enabled = !busy,
                role = Role.Checkbox,
                onValueChange = { distinct = it }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = distinct, onCheckedChange = null)
        Text(stringResource(R.string.form_save_distinct), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(ShopSpacing.medium))
    }
    ShopPrimaryButton(if (busy) stringResource(R.string.form_saving) else if (templateMode) stringResource(R.string.form_save_template) else stringResource(R.string.form_save_product), enabled = !busy) {
        if (assigned && models.isEmpty()) {
            findingError = ShopError(fitmentRequired, ProductField.Fitment)
            return@ShopPrimaryButton
        }
        val applicable = values.filterKeys { id ->
            customFields.any { it.id == id } ||
                    shop.attributes.any {
                        it.id == id && it.appliesTo(
                            category,
                            product?.id ?: "catalog-draft"
                        )
                    }
        }
        val resolvedUnit = if (unitOfMeasure == "custom" && customUnit.isNotBlank()) customUnit.trim() else if (unitOfMeasure == "custom") "pcs" else unitOfMeasure
        val resolvedSupplierId = if (!isNewSupplier && supplierId.isNotBlank()) supplierId else null
        save(ProductFormInput(
            CatalogDraft(
                title, category, description, applicable, customFields, models, initialCatalog?.photo,
                unitOfMeasure = resolvedUnit,
                supplierId = resolvedSupplierId,
                supplierPartNumber = supplierPartNumber.trim(),
            ),
            quantity, price, buyingPrice, distinct, mappings, locations, photoUris, photoRemoved,
            baseSellingPriceRupees, baseSellingPriceOperationId,
            unitOfMeasure = resolvedUnit,
            lowStockThreshold = lowStockThreshold.trim().ifEmpty { null },
            supplierId = resolvedSupplierId,
            supplierName = if (isNewSupplier) newSupplierName.trim() else "",
            supplierContact = if (isNewSupplier) newSupplierContact.trim() else "",
            supplierNotes = if (isNewSupplier) newSupplierNotes.trim() else "",
            supplierPartNumber = supplierPartNumber.trim(),
        ))
    }
}

@Composable
private fun ProductTextField(value: String, onChange: (String) -> Unit, label: String, enabled: Boolean, error: ShopError? = null, number: Boolean = false, modifier: Modifier = Modifier.fillMaxWidth()) {
    ShopTextField(
        value,
        onChange,
        label,
        modifier = modifier,
        enabled = enabled,
        error = error?.message,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text),
        singleLine = number,
    )
}

@Composable
private fun CategoryMapping(shop: ShopSnapshot, product: Product, categoryId: String, mappings: Map<String, String>, busy: Boolean, onChange: (Map<String, String>) -> Unit) {
    ShopSection(stringResource(R.string.category_change)) {
        Text(stringResource(R.string.previous_category_values_will_be_kept_as), style = MaterialTheme.typography.bodyMedium)
        shop.attributes.filter { it.productId == null && it.categoryId == product.categoryId && it.id in product.attributes }.forEach { source ->
            val targets = shop.attributes.filter { it.productId == null && it.categoryId == categoryId && !it.retired && it.type == source.type && it.unit == source.unit && !it.type.isChoice }
            if (targets.isNotEmpty()) {
                Text(stringResource(R.string.copy_2, source.name), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    targets.forEach { target ->
                        ShopChoiceChip(
                            label = target.name,
                            selected = mappings[source.id] == target.id,
                            enabled = !busy,
                            onClick = { onChange(if (mappings[source.id] == target.id) mappings - source.id else mappings + (source.id to target.id)) })
                    }
                }
            }
        }
    }
}
