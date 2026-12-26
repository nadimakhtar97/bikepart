package com.nadim.bikepart.ui.sales

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import java.time.LocalDate

@Composable
internal fun SalesRoute(
    session: SalesReadSession?,
    initialFrom: LocalDate? = null,
    initialUntil: LocalDate? = null,
    onOpenReceipt: (String) -> Unit,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_sales_history), showBack = true) },
    ) { padding ->
        SalesHistoryContent(session, Modifier.padding(padding).consumeWindowInsets(padding), initialFrom, initialUntil, onOpenReceipt)
    }
}

@Composable
internal fun SalesHistoryContent(
    session: SalesReadSession?,
    modifier: Modifier = Modifier,
    initialFrom: LocalDate? = null,
    initialUntil: LocalDate? = null,
    onOpenReceipt: (String) -> Unit,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        if (session != null) key(session) {
            SalesHistory(
                session = session,
                modifier = Modifier.widthIn(max = ShopSpacing.formWidth).fillMaxWidth(),
                initialFrom = initialFrom,
                initialUntil = initialUntil,
                open = onOpenReceipt,
            )
        }
    }
}
