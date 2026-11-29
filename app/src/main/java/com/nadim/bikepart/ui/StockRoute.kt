package com.nadim.bikepart.ui

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import com.google.firebase.auth.FirebaseAuth
import com.microsoft.fluentui.compose.Scaffold
import com.microsoft.fluentui.theme.token.controlTokens.FABSize
import com.microsoft.fluentui.theme.token.controlTokens.FABState
import com.microsoft.fluentui.tokenized.controls.FloatingActionButton as FluentFloatingActionButton
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.ui.theme.shopIconVector

@Composable
internal fun StockRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    stateHolder: SaveableStateHolder,
    session: Int,
    initialHealth: String?,
    initialQuery: String,
    loadPhoto: PhotoLoader,
    onAdd: () -> Unit,
    onOpen: (String) -> Unit,
    onScan: () -> Unit,
    onProductAction: (com.nadim.bikepart.shop.Product, String) -> Unit,
) {
    val auth = remember { FirebaseAuth.getInstance() }
    var signedInUid by remember(auth) { mutableStateOf(auth.currentUser?.uid) }
    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { signedInUid = it.currentUser?.uid }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }
    val uid = signedInUid
    var hasMembership by remember(uid) { mutableStateOf(false) }
    DisposableEffect(uid) {
        var active = true
        if (uid != null) {
            SharedShop.getMembership(uid).addOnSuccessListener { document ->
                if (active) hasMembership = SharedShop.activeRole(document) != null
            }
        }
        onDispose { active = false }
    }
    val preferShared = shop.products.none { !it.archived }
    var sharedSelected by rememberSaveable(uid) { mutableStateOf<Boolean?>(null) }
    val showShared = uid != null && hasMembership && (sharedSelected ?: preferShared)

    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.dest_stock), showBack = false, enabled = !busy) },
        floatingActionButton = {
            if (!busy && !showShared) {
                FluentFloatingActionButton(
                    onClick = onAdd,
                    state = FABState.Expanded,
                    size = FABSize.Large,
                    icon = shopIconVector(R.drawable.ic_add),
                    text = stringResource(R.string.fab_add_product),
                    modifier = Modifier.imePadding(),
                )
            }
        },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (hasMembership) {
                ShopSecondaryButton(enabled = !busy, onClick = { sharedSelected = !showShared }) {
                    Text(stringResource(if (showShared) R.string.stock_show_local else R.string.stock_show_shared))
                }
            }
            if (showShared) {
                SharedCatalog(uid, openImmediately = true)
                return@ShopRouteColumn
            }
            stateHolder.SaveableStateProvider("stock:$session") {
                StockScreen(
                    shop = shop,
                    onAdd = onAdd,
                    onOpen = onOpen,
                    loadPhoto = loadPhoto,
                    initialHealth = initialHealth,
                    initialQuery = initialQuery,
                    busy = busy,
                    onScan = onScan,
                    onProductAction = onProductAction,
                )
            }
        }
    }
}
