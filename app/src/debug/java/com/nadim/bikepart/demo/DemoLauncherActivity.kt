package com.nadim.bikepart.demo

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.MainActivity
import com.nadim.bikepart.R
import com.nadim.bikepart.StockHistoryReader
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.visibleTo
import com.nadim.bikepart.ui.*
import com.nadim.bikepart.ui.carts.*
import com.nadim.bikepart.ui.checkout.CheckoutRoute
import com.nadim.bikepart.ui.components.*
import com.nadim.bikepart.ui.home.HomeRoute
import com.nadim.bikepart.ui.products.ArchivedProductsRoute
import com.nadim.bikepart.ui.products.ProductDetailRoute
import com.nadim.bikepart.ui.products.ProductHistoryRoute
import com.nadim.bikepart.ui.sales.ReceiptRoute
import com.nadim.bikepart.ui.sales.SalesHistoryContent
import com.nadim.bikepart.ui.sales.SalesRoute
import com.nadim.bikepart.ui.settings.AppearanceRoute
import com.nadim.bikepart.ui.settings.PrTestBuilds
import com.nadim.bikepart.ui.stock.StockRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconVector
import kotlinx.coroutines.flow.MutableStateFlow

/** The normal account activity remains a separate entry point, with no demo arguments or shared state. */
class DemoLauncherActivity : ComponentActivity() {
    private val model by viewModels<DemoModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val current = model.demo
            BikepartTheme(current?.snapshot?.appearance ?: Appearance.System) {
                Surface(Modifier.fillMaxSize()) {
                    if (current == null) Welcome(model) {
                        startActivity(Intent(this, MainActivity::class.java))
                    } else key(current.snapshot.datasetId) {
                        DemoCounter(current, model::exit)
                    }
                }
            }
        }
    }
}

@Composable
private fun Welcome(model: DemoModel, emulator: () -> Unit) {
    var admin by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(ShopSpacing.content, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(shopIconVector(R.drawable.ic_stock_filled), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.demo_title), style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.demo_description), style = MaterialTheme.typography.bodyLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(R.string.demo_staff, R.string.demo_admin).forEachIndexed { index, label ->
                    SegmentedButton(
                        selected = admin == (index == 1), enabled = !model.opening,
                        onClick = { admin = index == 1 }, shape = SegmentedButtonDefaults.itemShape(index, 2),
                    ) { Text(stringResource(label)) }
                }
            }
            if (model.failed) Text(stringResource(R.string.demo_failed), color = MaterialTheme.colorScheme.error)
            ShopPrimaryButton(stringResource(if (model.opening) R.string.demo_opening else R.string.demo_open),
                enabled = !model.opening, onClick = { model.open(admin) })
            HorizontalDivider()
            Text(stringResource(R.string.demo_emulator_hint), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = emulator, enabled = !model.opening, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.demo_emulator))
            }
        }
    }
}

@Composable
private fun DemoCounter(demo: DemoShop, exit: () -> Unit) {
    val screen = demo.screen
    val root = screen in listOf(Screen.Home, Screen.Stock, Screen.Carts, Screen.More)
    val back = { if (screen == Screen.Home) exit() else demo.back() }
    BackHandler { if (!demo.busy) back() }
    CompositionLocalProvider(LocalShopMembership provides (if (demo.admin) null else demo.staff), LocalShopRouteBack provides back) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (demo.admin) R.string.demo_admin_banner else R.string.demo_banner), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    TextButton(enabled = !demo.busy, onClick = exit) { Text(stringResource(R.string.demo_exit)) }
                }
            }
            if (root || demo.admin) demo.error?.let { Text(it.message, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) }
            Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) {
                ShopNavigationDisplay(demo.navigationStack, onBack = { if (!demo.busy) back() }, modifier = Modifier.fillMaxSize(), motionAllowed = !demo.busy) {
                    DemoRoutes(demo)
                }
            }
            if (root && !demo.admin) ShopBottomBar(demo.staff, screen, demo.busy) {
                if (shouldSelectPrimaryTab(screen, screen, it)) {
                    if (it == Screen.Stock) demo.stock(null) else demo.tab(it)
                }
            }
        }
    }
}

@Composable
private fun DemoRoutes(demo: DemoShop) {
    val holder = key(demo.form.key) { rememberSaveableStateHolder() }
    when (demo.screen) {
        Screen.More -> {
            Column(Modifier.navigationBarsPadding().padding(16.dp).verticalScroll(rememberScrollState())) {
                if (demo.admin) ShopRouteAppBar(stringResource(R.string.dest_more), showBack = true)
                else Text(stringResource(R.string.dest_more), style = MaterialTheme.typography.headlineMedium)
                ShopListRow(stringResource(R.string.more_appearance), onClick = { demo.go(Screen.AppearanceSettings) })
                if (!demo.admin) ShopListRow(stringResource(R.string.more_archived_products), onClick = { demo.go(Screen.ArchivedProducts) })
                Text(stringResource(R.string.demo_description))
                PrTestBuilds(demo.busy)
            }
            return
        }
        Screen.AppearanceSettings -> {
            AppearanceRoute(demo.snapshot.appearance, demo.busy, demo::appearance)
            return
        }
        else -> Unit
    }
    if (demo.admin) {
        AdminRoutes(demo, holder)
        return
    }
    val data = remember(demo.snapshot) { requireNotNull(demo.snapshot.visibleTo(demo.staff)) }
    val busy = demo.busy
    val clear = { demo.error = null }
    val history = { demo.go(Screen.Sales) }
    val detail = { id: String -> demo.productId = id; demo.go(Screen.Detail) }
    var showHint by remember { mutableStateOf(false) }
    val manual = { showHint = true }
    if (showHint) AlertDialog(
        onDismissRequest = { showHint = false },
        text = { Text(stringResource(R.string.demo_manual)) },
        confirmButton = { TextButton(onClick = { showHint = false }) { Text(stringResource(android.R.string.ok)) } },
    )
    when (demo.screen) {
        Screen.Home -> {
            val recent by remember(demo) { demo.sales.recentSales() }.collectAsStateWithLifecycle(emptyList())
            var query by rememberSaveable { mutableStateOf("") }
            HomeRoute(data, recent, busy, onAdd = {}, onStock = { demo.stock(it) },
                onNewSale = demo::newCart, onCarts = { demo.tab(Screen.Carts) }, onReceive = {},
                onSales = history, onSale = demo::showReceipt) {
                ShopSearchField(query, { query = it }, stringResource(R.string.search_products), enabled = !busy,
                    onSubmit = { demo.stock(null, query.trim()) })
            }
        }
        Screen.Stock -> StockRoute(data, busy, holder, demo.stockSession, demo.health?.name, demo.query,
            loadPhoto = { null }, onAdd = {}, onOpen = detail, onScan = manual, onProductAction = { _, _ -> })
        Screen.Detail -> ProductDetailRoute(data, data.products.singleOrNull { it.id == demo.productId },
            demo.sales, busy, demo.error, loadPhoto = { null },
            stockHistory = remember { StockHistoryReader(MutableStateFlow(null), MutableStateFlow(ShopAccess())) },
            onEdit = {}, onManageFields = {}, onCopy = {}, onMakeTemplate = {}, onCorrection = {},
            onArchive = {}, onReceive = {}, onLabels = {}, onChange = clear, onThresholdSave = {}, onHistory = demo::go)
        is Screen.ProductHistory -> ProductHistoryRoute(data, demo.screen as Screen.ProductHistory, demo.sales,
            remember { StockHistoryReader(MutableStateFlow(null), MutableStateFlow(ShopAccess())) })
        Screen.Carts -> holder.SaveableStateProvider("carts") {
            CartsRoute(data, busy, demo::newCart, demo::openCart, demo::delete) {
                SalesHistoryContent(demo.sales, onOpenReceipt = demo::showReceipt)
            }
        }
        Screen.Cart -> demo.draft?.let { draft ->
            CartRoute(data, draft, busy, demo.error,
                edit = { demo.edit(draft.copy(customer = it)) },
                editPhone = { demo.edit(draft.copy(phone = it)) },
                step = demo::step, addProduct = { demo.save { demo.go(Screen.CartProducts) } },
                retry = { demo.save() }, reload = demo::reload,
                checkout = { demo.save { if (demo.draft?.cart?.lines?.isNotEmpty() == true) demo.go(Screen.Checkout) } },
                removeProduct = demo::removeCartProduct)
        }
        Screen.CartProducts -> CartProductsRoute(data, demo.draft, busy, demo.error, { null }, manual, clear, demo::add)
        Screen.Checkout -> CheckoutRoute(data, demo.draft?.cart, null, busy, demo.error, clear, { cart, cash, _ -> demo.complete(cart, cash) }, history, allowReceiptShare = false)
        Screen.Sales -> SalesRoute(demo.sales, onOpenReceipt = demo::showReceipt)
        Screen.Receipt -> ReceiptRoute(demo.receipt, onOpenSales = { demo.tab(Screen.Carts); history() })
        Screen.ArchivedProducts -> ArchivedProductsRoute(data, { null }, detail)
        else -> error("Unsupported demo screen")
    }
}
