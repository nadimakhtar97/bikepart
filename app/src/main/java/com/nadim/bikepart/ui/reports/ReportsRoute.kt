package com.nadim.bikepart.ui.reports

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.shop.StockHealth
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.theme.ShopSpacing
import java.time.LocalDate

@Composable
internal fun ReportsRoute(
    session: SalesReadSession?,
    onOpenReceiptDay: (from: LocalDate, until: LocalDate) -> Unit,
    onOpenProduct: (String) -> Unit,
    onOpenStockHealth: (StockHealth) -> Unit,
    canShare: (SalesReadSession) -> Boolean = { false },
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_reports), showBack = true) },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (session != null) key(session) {
                ReportsScreen(
                    session = session,
                    canShare = canShare,
                    modifier = Modifier.widthIn(max = ShopSpacing.formWidth).fillMaxWidth(),
                    onOpenReceiptDay = onOpenReceiptDay,
                    onOpenProduct = onOpenProduct,
                    onOpenStockHealth = onOpenStockHealth,
                )
            }
        }
    }
}
