package com.nadim.bikepart.ui.products

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.shop.availableForSelection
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
import com.nadim.bikepart.shop.ProductPhotoDraft
import com.nadim.bikepart.ui.components.PhotoField
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.SearchLookupDropdown
import com.nadim.bikepart.ui.components.ShopChoiceChip
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopTextField

internal data class ProductFormInput(
    val catalog: CatalogDraft, val openingPieces: String, val priceRupees: String, val buyingPriceRupees: String,
    val allowSimilar: Boolean, val categoryMappings: Map<String, String>, val locationIds: Set<String>,
    val photoUris: List<String>, val photoRemoved: Boolean,
    val sellingPriceEditRupees: String?,
    val photoDraft: ProductPhotoDraft?,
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
    recoveredCameraDraft: CameraRecoveryDraft? = null,
    persistCameraDraft: ((CameraFormState, String?, Int?) -> Boolean)? = null,
    createLayout: Boolean = false,
    save: (ProductFormInput) -> Unit
) {
    if (product != null && !product.availableForSelection) {
        Text(stringResource(R.string.product_lifecycle_read_only))
        return
    }
    val canReadBuyingPrices = LocalShopMembership.current?.role == com.nadim.bikepart.sync.ShopRole.Admin
    val fitmentRequired = stringResource(R.string.choose_at_least_one_motorcycle_model)
    val recovered = recoveredCameraDraft?.form
    val recoveredCatalog = remember(recovered) { recovered?.catalog?.let(::decodeCatalog) }
    var preparingCamera by remember { mutableStateOf(false) }
    var photoUris by rememberSaveable { mutableStateOf(ArrayList(recovered?.photoUris.orEmpty())) }
    val multiplePhotos = !templateMode
    var draft by rememberSaveable(product?.id, canReadBuyingPrices) {
        mutableStateOf(recovered?.editDraft ?: product?.takeIf { canReadBuyingPrices }?.let {
            ProductPhotoDraft(listOfNotNull(it.photo) + it.additionalPhotos)
        })
    }
    var photoRemoved by rememberSaveable { mutableStateOf(recovered?.photoRemoved ?: false) }
    var models by rememberSaveable(stateSaver = idSetSaver) { mutableStateOf(recoveredCatalog?.modelIds ?: product?.modelIds ?: initialCatalog?.modelIds ?: emptySet()) }
    var locations by rememberSaveable(stateSaver = idSetSaver) { mutableStateOf(recovered?.locations ?: product?.locationIds ?: emptySet()) }
    var assigned by rememberSaveable { mutableStateOf(recovered?.assigned ?: models.isNotEmpty()) }
    var findingError by remember { mutableStateOf<ShopError?>(null) }
    var title by rememberSaveable { mutableStateOf(recoveredCatalog?.title ?: product?.title ?: initialCatalog?.title ?: "") }
    var category by rememberSaveable { mutableStateOf(recoveredCatalog?.categoryId ?: product?.categoryId ?: initialCatalog?.categoryId ?: "") }
    var description by rememberSaveable { mutableStateOf(recoveredCatalog?.description ?: product?.description ?: initialCatalog?.description ?: "") }
    var quantity by rememberSaveable { mutableStateOf(recovered?.quantity ?: if (initialCatalog != null && !templateMode) "" else "0") }
    val initialSellingPrice by rememberSaveable { mutableStateOf(if (recovered != null) recovered.initialPrice else product?.priceRupees?.toString()) }
    var price by rememberSaveable { mutableStateOf(recovered?.price ?: initialSellingPrice.orEmpty()) }
    var buyingPrice by rememberSaveable { mutableStateOf(recovered?.buyingPrice ?: (product?.buyingPriceRupees ?: 0L).toString()) }
    var distinct by rememberSaveable { mutableStateOf(recovered?.distinct ?: false) }
    var mappings by rememberSaveable(stateSaver = mappingDraftSaver) { mutableStateOf(recovered?.mappings ?: emptyMap<String, String>()) }
    var values by rememberSaveable(stateSaver = attributeDraftSaver) { mutableStateOf(recoveredCatalog?.attributes ?: product?.attributes ?: initialCatalog?.attributes ?: emptyMap()) }
    var customPayload by rememberSaveable { mutableStateOf(CatalogDraft(customFields = recoveredCatalog?.customFields ?: initialCatalog?.customFields.orEmpty()).encode()) }
    val customFields = decodeCatalog(customPayload).customFields
    fun cameraFormState() = CameraFormState(
        CatalogDraft(title, category, description, values, customFields, models, initialCatalog?.photo).encode(),
        quantity, price, buyingPrice, initialSellingPrice, assigned, distinct, mappings, locations,
        photoUris.toList(), photoRemoved, draft,
    )

    val photoFields: @Composable () -> Unit = {
        if (canReadBuyingPrices) {
            PhotoField(
                initialCatalog?.photo,
                photoUris.firstOrNull(),
                photoRemoved,
                busy,
                loadPhoto,
                editDraft = draft,
                recoveredCaptureName = recoveredCameraDraft?.pendingName,
                recoveredReplacement = recoveredCameraDraft?.replacing,
                onPreparingCamera = { preparingCamera = it },
                persistCameraDraft = persistCameraDraft?.let { persist -> { name, index, copies ->
                    val protected = cameraFormState().withGalleryCopies(copies)
                    val committed = persist(protected, name, index)
                    if (committed && copies.isNotEmpty()) {
                        photoUris = ArrayList(protected.photoUris)
                        draft = protected.editDraft
                    }
                    committed
                } },
                updateDraft = { draft = it; onChange() },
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
                compactCreate = createLayout,
                removeSelected = { uri ->
                    photoUris = ArrayList(photoUris - uri)
                    onChange()
                },
            )
        }
    }
    val formFields: @Composable ColumnScope.() -> Unit = {
        if (createLayout) photoFields()
        ShopSection(stringResource(if (createLayout) R.string.form_create_basic_details else R.string.form_basic_details)) {
            if (templateMode || initialCatalog != null) Text(
                stringResource(R.string.form_catalog_only_note),
                style = MaterialTheme.typography.bodyMedium
            )
            ProductTextField(title, { title = it; distinct = false; onChange() }, stringResource(R.string.form_title_required), !busy, error?.takeIf { it.field == ProductField.Title })
            val selectCategory: (String) -> Unit = {
                category = it
                mappings = emptyMap()
                distinct = false
                onChange()
            }
            val categoryError = remember { BringIntoViewRequester() }
            LaunchedEffect(error) { if (createLayout && error?.field == ProductField.Category) categoryError.bringIntoView() }
            if (!createLayout) Text(stringResource(R.string.form_category_required), style = MaterialTheme.typography.labelLarge)
            val activeCategoryOptions = shop.categories.filter { !it.deleted }.map { it.id to it.name }
            val retainedCategory = shop.categories.firstOrNull { it.id == category && it.deleted }
            if (product != null && retainedCategory != null) {
                Text(retainedCategory.name, style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.category_lifecycle_existing_product_note), style = MaterialTheme.typography.bodyMedium)
            }
            if (product == null && !templateMode) {
                Box(Modifier.bringIntoViewRequester(categoryError)) { SearchLookupDropdown(
                    label = stringResource(R.string.form_search_category),
                    emptyMessage = stringResource(R.string.form_no_matching_category),
                    options = activeCategoryOptions,
                    selected = setOf(category),
                    busy = busy,
                    onSelect = selectCategory,
                    onRemove = { selectCategory("") },
                    singleChoice = true,
                    formLabel = if (createLayout) stringResource(R.string.form_category_required) else null,
                ) }
            } else {
                LookupSelector(
                    label = stringResource(R.string.form_search_category),
                    addLabel = "",
                    options = activeCategoryOptions,
                    selected = setOf(category),
                    busy = busy,
                    onSelect = selectCategory,
                    onCreate = null,
                    emptyMessage = stringResource(R.string.form_no_matching_category),
                )
            }
            ProductTextField(description, { description = it; onChange() }, stringResource(R.string.form_description_label), !busy)
        }
        val buyingPriceField: @Composable () -> Unit = {
            ProductTextField(
                buyingPrice, { buyingPrice = it; onChange() },
                stringResource(R.string.form_buying_price_label), !busy,
                error?.takeIf { it.field == ProductField.PurchaseCost }, number = true,
                displayLabel = if (createLayout) stringResource(R.string.form_buying_price_short) else null,
            )
        }
        if (product != null && product.availableForSelection && !templateMode) ShopSection(stringResource(R.string.form_prices)) {
            if (canReadBuyingPrices) buyingPriceField()
            ProductTextField(
                price, { price = it; onChange() }, stringResource(R.string.form_selling_price_label), !busy,
                error?.takeIf { it.field == ProductField.SellingPrice }, number = true
            )
            Text(
                stringResource(R.string.form_price_update_note),
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (product == null && !templateMode) ShopSection(stringResource(R.string.form_opening_stock_price)) {
            val stockField: @Composable (Modifier) -> Unit = { fieldModifier ->
                ProductTextField(quantity, { quantity = it; onChange() }, stringResource(R.string.form_opening_stock_label), !busy,
                    error?.takeIf { it.field == ProductField.OpeningStock }, number = true, modifier = fieldModifier)
            }
            val sellingPriceField: @Composable () -> Unit = {
                ProductTextField(price, { price = it; onChange() }, stringResource(R.string.form_selling_price_label), !busy,
                    error?.takeIf { it.field == ProductField.SellingPrice }, number = true,
                    displayLabel = if (createLayout) stringResource(R.string.form_selling_price_short) else null)
            }
            val priceFields: @Composable () -> Unit = {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (createLayout && canReadBuyingPrices && maxWidth >= 320.dp && LocalDensity.current.fontScale < 1.5f) {
                        Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                            Box(Modifier.weight(1f)) { buyingPriceField() }
                            Box(Modifier.weight(1f)) { sellingPriceField() }
                        }
                    } else Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        if (canReadBuyingPrices) buyingPriceField()
                        sellingPriceField()
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Create uses the full width for opening stock, then two responsive price fields.
                if (!createLayout && maxWidth >= 480.dp && LocalDensity.current.fontScale < 1.5f) Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                    Box(Modifier.weight(1f)) { stockField(Modifier.fillMaxWidth()) }
                    Box(Modifier.weight(1f)) { priceFields() }
                } else Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    stockField(Modifier.fillMaxWidth())
                    priceFields()
                }
            }
            Text(stringResource(if (canReadBuyingPrices) R.string.form_stock_price_note else R.string.form_stock_note), style = MaterialTheme.typography.bodyMedium)
        }
        if (templateMode && initialCatalog != null && initialCatalog.categoryId.isNotEmpty() && category != initialCatalog.categoryId) Text(stringResource(R.string.form_prev_category_note), style = MaterialTheme.typography.bodyMedium)
        if (category.isNotEmpty()) {
            val categoryName = shop.categories.firstOrNull { it.id == category }?.name ?: stringResource(R.string.category)
            val manageFields: @Composable () -> Unit = {
                if (createLayout) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onManageCategory(category) }, enabled = !busy,
                        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) {
                        Text(stringResource(R.string.manage_fields_in_more, categoryName))
                    }
                } else ShopSecondaryButton(onClick = { onManageCategory(category) }, enabled = !busy) {
                    Text(stringResource(R.string.manage_fields_in_more, categoryName))
                }
            }
            if (!createLayout) manageFields()
            CategoryFields(
                shop,
                category,
                values,
                busy,
                error,
                lookups,
                if (product != null) product.id else "catalog-draft",
                useDropdown = product == null && !templateMode,
                footer = if (createLayout) manageFields else null,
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
            compactForm = createLayout,
            onAssigned = { assigned = it; findingError = null; onChange() },
            onModels = { models = it; findingError = null; onChange() }, onLocations = { locations = it; onChange() }, showLocations = !templateMode)
        if (!createLayout) photoFields()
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
    }
    val saveButton: @Composable () -> Unit = {
        ShopPrimaryButton(if (busy) stringResource(R.string.form_saving) else if (templateMode) stringResource(R.string.form_save_template) else stringResource(R.string.form_save_product), enabled = !busy && !preparingCamera) {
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
            save(ProductFormInput(CatalogDraft(title, category, description, applicable, customFields, models, initialCatalog?.photo),
                quantity, price, buyingPrice, distinct, mappings, locations, photoUris, photoRemoved,
                sellingPriceEditOrNull(initialSellingPrice, price), draft))
        }
    }
    if (createLayout) {
        // One scroll owner, one save action; keep input fields above the persistent footer.
        Column(Modifier.fillMaxSize().widthIn(max = ShopSpacing.formWidth),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(ShopSpacing.content).testTag("newProductFields"),
                verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium), content = formFields)
            Surface(Modifier.fillMaxWidth().testTag("newProductSaveBar"), color = MaterialTheme.colorScheme.surface) {
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Box(Modifier.padding(horizontal = ShopSpacing.content, vertical = ShopSpacing.medium)) { saveButton() }
                }
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.content), content = formFields)
        saveButton()
    }
}

@Composable
private fun ProductTextField(value: String, onChange: (String) -> Unit, label: String, enabled: Boolean, error: ShopError? = null, number: Boolean = false, modifier: Modifier = Modifier.fillMaxWidth(), displayLabel: String? = null) {
    val bringError = remember { BringIntoViewRequester() }
    LaunchedEffect(error) { if (error != null) bringError.bringIntoView() }
    ShopTextField(
        value,
        onChange,
        displayLabel ?: label,
        contentDescription = label,
        modifier = modifier.bringIntoViewRequester(bringError),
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
