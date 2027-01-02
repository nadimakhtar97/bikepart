package com.nadim.bikepart.demo

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.catalog.*
import com.nadim.bikepart.ui.components.*
import com.nadim.bikepart.ui.corrections.CorrectionRoute
import com.nadim.bikepart.ui.products.*
import com.nadim.bikepart.ui.receiving.ArrivalRoute
import com.nadim.bikepart.ui.theme.shopIconVector
import java.util.UUID

/** This workspace has no membership. Only these routes and their local callbacks are exposed. */
@Composable
internal fun AdminRoutes(demo: DemoShop, holder: SaveableStateHolder) {
    check(demo.admin)
    val data = demo.snapshot
    val busy = demo.busy
    val clear = { demo.error = null }
    val product = data.products.singleOrNull { it.id == demo.productId && it.availableForSelection }
    var kind by rememberSaveable { mutableStateOf(CorrectionKind.PhysicalCount) }
    when (val route = demo.screen) {
        Screen.Home -> AdminPage(stringResource(R.string.demo_admin_title), demo) {
            Text(stringResource(R.string.demo_admin_help))
            ShopPrimaryButton(stringResource(R.string.title_new_product), enabled = !busy) {
                demo.go(Screen.Create)
            }
            listOf(
                R.string.title_categories to Screen.Categories,
                R.string.title_fitment_locations to Screen.FindingLookups,
                R.string.dest_more to Screen.More,
            ).forEach { (label, target) ->
                ShopListRow(stringResource(label), enabled = !busy, onClick = { demo.go(target) })
            }
            ShopSectionHeader(stringResource(R.string.dest_stock))
            data.products.filter { it.availableForSelection }.forEach { item ->
                ShopListRow(item.title, supporting = stringResource(R.string.current_stock_pieces, indianNumber(item.quantity)),
                    enabled = !busy, onClick = { demo.showProduct(item.id) })
            }
        }
        Screen.Detail -> {
            val item = requireNotNull(product)
            AdminPage(item.title, demo) {
                Text(stringResource(R.string.current_stock_pieces, indianNumber(item.quantity)))
                if (demo.hasImage(item.id)) {
                    Icon(shopIconVector(R.drawable.ic_stock_filled), null, Modifier.size(96.dp))
                    Text(stringResource(R.string.demo_image_saved))
                }
                ShopPrimaryButton(stringResource(R.string.title_edit_details), enabled = !busy) { demo.go(Screen.Edit) }
                ShopListRow(stringResource(R.string.product_receive_stock), enabled = !busy, onClick = { demo.go(Screen.Arrival) })
                CorrectionKind.entries.forEach { action ->
                    ShopListRow(stringResource(action.label), enabled = !busy, onClick = {
                        kind = action
                        demo.go(Screen.Correction)
                    })
                }
            }
        }
        Screen.Create, Screen.Edit -> AdminProduct(demo, holder, if (route == Screen.Edit) requireNotNull(product) else null)
        Screen.Arrival, Screen.Correction -> {
            val item = requireNotNull(product)
            val operation = rememberSaveable { UUID.randomUUID().toString() }
            val done = { demo.showProduct(item.id) }
            if (route == Screen.Arrival) {
                ArrivalRoute(item, operation, busy, demo.error, clear, save = { pieces, cost, price ->
                    demo.change(done) { receiveStock(operation, item.id, pieces, cost, price) }
                })
            } else {
                CorrectionRoute(item, operation, kind, busy, demo.error, clear, save = { pieces, reason ->
                    demo.change(done) { correctStock(operation, item.id, kind, pieces, reason) }
                })
            }
        }
        Screen.Categories -> AdminPage(stringResource(R.string.title_categories), demo) {
            var name by rememberSaveable { mutableStateOf("") }
            ShopTextField(name, { name = it; clear() }, stringResource(R.string.category_name_label), enabled = !busy)
            ShopPrimaryButton(stringResource(R.string.category_add), enabled = !busy && name.isNotBlank()) {
                demo.change({ name = "" }) { createCategory(name) }
            }
            data.categories.filterNot { it.deleted }.forEach { category ->
                ShopListRow(category.name, enabled = !busy, onClick = { demo.go(Screen.CategoryDetail(category.id)) })
            }
        }
        is Screen.CategoryDetail -> CategoryDetailRoute(data, route.categoryId, busy, demo.error, clear,
            CategoryFieldActions(
                create = { field, done -> demo.change(done) {
                    createAttribute(field.categoryId, field.name, field.type, field.required, field.unit)
                } },
                createOption = { id, name, done -> demo.change(done) { createOption(id, name) } },
                retire = { id -> demo.change { retireAttribute(id) } },
                retireOption = { id -> demo.change { retireOption(id) } },
                required = { id, value -> demo.change { setAttributeRequired(id, value) } },
                replace = { id, field, done -> demo.change(done) {
                    replaceAttribute(id, field.name, field.type, field.required, field.unit)
                } },
            ), editable = true) // Local-only Admin tools; no authenticated membership.
        Screen.FindingLookups -> FindingLookupsRoute(data, busy,
            onRetireMake = { id -> demo.change { retireMake(id) } },
            onRetireModel = { id -> demo.change { retireModel(id) } },
            onRetireLocation = { id -> demo.change { retireLocation(id) } },
            onCreateMake = { name, done -> demo.change(done) { createMake(name) } },
            onCreateModel = { make, name, done -> demo.change(done) { createModel(make, name) } },
            onCreateLocation = { name, done -> demo.change(done) { createLocation(name) } },
            error = demo.error, onChange = clear)
        else -> error("Unsupported catalog tool")
    }
}

@Composable
private fun AdminPage(title: String, demo: DemoShop, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(modifier = ShopRouteScaffoldModifier, topBar = {
        ShopRouteAppBar(title, showBack = demo.screen != Screen.Home, enabled = !demo.busy)
    }) { padding -> ShopRouteColumn(contentPadding = padding, content = content) }
}

/** Keep the account photo picker absent. The stock icon stays in memory for this visit. */
@Composable
private fun AdminProduct(demo: DemoShop, holder: SaveableStateHolder, item: Product?) {
    val clear = { demo.error = null }
    val fields = demo.form
    val form = ProductFormRouteContext(
        shop = demo.snapshot, product = item, busy = demo.busy, error = demo.error,
        stateHolder = holder, stateKey = fields.key, routeKey = fields.key,
        lookups = ProductLookups { id, name, selected ->
            demo.change { selected(createOption(id, name)) }
        },
        loadPhoto = { null },
        onManageCategory = { demo.go(Screen.CategoryDetail(it)) },
        onChange = clear,
        header = {
            ShopTextField(fields.cost, { fields.cost = it; clear() }, stringResource(R.string.form_buying_price_label),
                enabled = !demo.busy)
            ShopChoiceChip(stringResource(R.string.demo_image), fields.image, enabled = !demo.busy,
                onClick = { fields.image = !fields.image; clear() })
            if (fields.image) Icon(shopIconVector(R.drawable.ic_stock_filled), null, Modifier.size(64.dp))
        },
        onSave = { _, input ->
            check(input.photoUris.isEmpty() && input.catalog.photo == null)
            var id = item?.id.orEmpty()
            demo.change({ demo.saved(id) }) {
                val catalog = input.catalog
                if (item == null) {
                    id = createFromCatalog(catalog, input.openingPieces, input.priceRupees, input.allowSimilar,
                        input.locationIds, buyingPriceRupees = fields.cost)
                } else {
                    editProduct(item.id, catalog.title, catalog.categoryId, catalog.description, catalog.attributes,
                        input.categoryMappings, catalog.modelIds, input.locationIds,
                        buyingPriceRupees = fields.cost, sellingPriceRupees = input.sellingPriceEditRupees)
                }
            }
        },
    )
    if (item == null) CreateProductRoute(form, null) else EditProductRoute(form)
}

internal class SampleFields(product: Product?, selected: Boolean = false) {
    val key = UUID.randomUUID().toString()
    var image by mutableStateOf(selected)
    var cost by mutableStateOf((product?.buyingPriceRupees ?: 0L).toString())
}
