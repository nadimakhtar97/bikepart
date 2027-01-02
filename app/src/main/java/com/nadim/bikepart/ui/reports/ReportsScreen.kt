package com.nadim.bikepart.ui.reports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.ui.ShopPredictiveDialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.R
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.ui.products.thresholdLabel
import com.nadim.bikepart.shop.DayTotal
import com.nadim.bikepart.shop.ProductRank
import com.nadim.bikepart.shop.ReportData
import com.nadim.bikepart.shop.ReportRange
import com.nadim.bikepart.shop.RestockEntry
import com.nadim.bikepart.shop.StockHealth
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.components.ShopChoiceChip
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopLoadingIndicator
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopStatCard
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusIconTile
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopTileGrid
import com.nadim.bikepart.ui.sales.groupedRupees
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReportsScreen(
    session: SalesReadSession,
    modifier: Modifier = Modifier,
    onOpenReceiptDay: (from: LocalDate, until: LocalDate) -> Unit,
    onOpenProduct: (String) -> Unit,
    onOpenStockHealth: (StockHealth) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    var period by rememberSaveable { mutableStateOf("today") }
    var startDay by rememberSaveable { mutableStateOf<String?>(null) }
    var endDay by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingDates by rememberSaveable { mutableStateOf(false) }
    var soldOnly by rememberSaveable { mutableStateOf(false) }
    var rankMode by rememberSaveable { mutableStateOf("units") }
    var attempt by rememberSaveable { mutableIntStateOf(0) }
    val today = LocalDate.now(zone)
    val range = when (period) {
        "last7" -> ReportRange(today.minusDays(6), today)
        "month" -> ReportRange(today.withDayOfMonth(1), today)
        "custom" -> ReportRange(
            startDay?.let(LocalDate::parse) ?: today,
            endDay?.let(LocalDate::parse) ?: today,
        )
        else -> ReportRange(today, today)
    }
    val data by key(session, range, attempt) {
        remember(session, range, attempt) { session.reports(zone, range) }
            .collectAsStateWithLifecycle(initialValue = null)
    }
    val report = data
    val visible = remember(report?.inventory, soldOnly) { report?.inventory?.visibleShortages(soldOnly) }
    val dayFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

    fun reset() {
        period = "today"; startDay = null; endDay = null
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(ShopSpacing.content),
        verticalArrangement = Arrangement.spacedBy(ShopSpacing.content),
    ) {
        item(key = "filters") {
            Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    listOf(
                        "today" to R.string.today,
                        "last7" to R.string.last_7_days,
                        "month" to R.string.this_month,
                    ).forEach { (id, label) ->
                        ShopChoiceChip(
                            label = stringResource(label),
                            selected = period == id,
                            onClick = { period = id },
                        )
                    }
                    ShopChoiceChip(
                        label = stringResource(R.string.date_range),
                        selected = period == "custom",
                        onClick = { choosingDates = true },
                        leading = {
                            Icon(
                                painterResource(R.drawable.ic_calendar_month),
                                contentDescription = null,
                            )
                        },
                    )
                }
                if (period == "custom") {
                    val from = startDay?.let(LocalDate::parse)
                    val until = endDay?.let(LocalDate::parse)
                    if (from != null && until != null) {
                        Text(
                            from.format(dayFormat) + " – " + until.format(dayFormat),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(
                    onClick = { reset() },
                    enabled = period != "today",
                    modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
                ) { Text(stringResource(R.string.report_reset)) }
            }
        }

        if (report == null) {
            item(key = "loading") {
                Column(Modifier.fillMaxWidth()) {
                    ShopLoadingIndicator()
                }
            }
            return@LazyColumn
        }
        if (report.failed) {
            item(key = "error") {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
                    ShopEmptyState(
                        stringResource(R.string.report_load_failed),
                        stringResource(R.string.report_no_sales_desc),
                        R.drawable.ic_receipt,
                    )
                    TextButton(
                        onClick = { attempt++ },
                        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
                    ) { Text(stringResource(R.string.report_retry)) }
                }
            }
            return@LazyColumn
        }

        item(key = "sales-tiles") {
            val sales = report.sales
            Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
                ShopSectionHeader(stringResource(R.string.reports_sales_section))
                ShopTileGrid { tile ->
                    ShopStatCard(
                        stringResource(R.string.report_sales_amount),
                        rupees(report.sales.totalRupees),
                        R.drawable.ic_payments,
                        modifier = tile,
                    )
                    ShopStatCard(
                        stringResource(R.string.report_receipts),
                        indianNumber(report.sales.receiptCount),
                        R.drawable.ic_receipt,
                        modifier = tile,
                    )
                    ShopStatCard(
                        stringResource(R.string.report_units_sold),
                        androidx.compose.ui.res.pluralStringResource(
                            R.plurals.editor_pieces,
                            if (report.sales.unitsSold == java.math.BigInteger.ONE) 1 else 2,
                            groupedRupees(report.sales.unitsSold),
                        ),
                        R.drawable.ic_inventory,
                        modifier = tile,
                    )
                    ShopStatCard(
                        stringResource(R.string.report_average_sale),
                        report.sales.averageSaleValue?.let { rupeesLong(it) }
                            ?: stringResource(R.string.report_not_available),
                        R.drawable.ic_trending,
                        modifier = tile,
                    )
                }
                Text(
                    stringResource(R.string.report_timezone_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                report.sales.earliestSaleAt?.let { earliest ->
                    Text(
                        stringResource(
                            R.string.report_history_since,
                            Instant.ofEpochMilli(earliest).atZone(zone).toLocalDate().format(dayFormat),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (report.sales.receiptCount == 0L) {
            item(key = "sales-empty") {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
                    ShopEmptyState(
                        stringResource(R.string.report_no_sales_title),
                        stringResource(R.string.report_no_sales_desc),
                        R.drawable.ic_receipt,
                    )
                    TextButton(
                        onClick = { reset() },
                        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
                    ) { Text(stringResource(R.string.report_reset)) }
                }
            }
        } else {
            item(key = "daily-header") {
                ShopSectionHeader(stringResource(R.string.report_daily_totals))
            }
            items(report.sales.days, key = { "daily:${it.date}" }) { dayTotal ->
                DayRow(dayTotal, today, dayFormat) {
                    onOpenReceiptDay(dayTotal.date, dayTotal.date)
                }
            }

            item(key = "best-sellers") {
                val ranked = if (rankMode == "amount") report.sales.productsByAmount else report.sales.productsByUnits
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    ShopSectionHeader(stringResource(R.string.report_best_sellers))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        ShopChoiceChip(
                            label = stringResource(R.string.report_by_units),
                            selected = rankMode == "units",
                            onClick = { rankMode = "units" },
                        )
                        ShopChoiceChip(
                            label = stringResource(R.string.report_by_amount),
                            selected = rankMode == "amount",
                            onClick = { rankMode = "amount" },
                        )
                    }
                    ShopListGroup {
                        ranked.forEachIndexed { index, rank ->
                            ProductRankRow(rank, index, ranked.size)
                        }
                    }
                }
            }

            if (report.sales.categories.isNotEmpty()) {
                item(key = "categories") {
                    Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        ShopSectionHeader(stringResource(R.string.report_category_section))
                        ShopListGroup {
                            report.sales.categories.forEachIndexed { index, category ->
                                val label = category.category.ifBlank { stringResource(R.string.report_category_not_recorded) }
                                ShopListRow(
                                    title = label,
                                    supporting = stringResource(R.string.pieces, groupedRupees(category.units)),
                                    meta = rupees(category.amountRupees),
                                    position = ShopListPosition(index, report.sales.categories.size),
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "inventory-head") {
            Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                ShopSectionHeader(stringResource(R.string.reports_inventory_section))
                Text(
                    stringResource(R.string.report_now_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val inventory = report.inventory
        if (inventory.shortageCount == 0) {
            item(key = "inventory-empty") {
                ShopEmptyState(
                    stringResource(R.string.report_no_restock_title),
                    stringResource(R.string.report_no_restock_desc),
                    R.drawable.ic_inventory,
                )
            }
        } else {
            item(key = "inventory-summary") {
                ShopListGroup {
                    ShopListRow(
                        title = pluralStringResource(
                            R.plurals.out_of_stock_product_count,
                            pluralOf(inventory.outOfStock.size),
                            inventory.outOfStock.size,
                        ),
                        supporting = stringResource(R.string.report_open_stock_out),
                        position = ShopListPosition(0, 2),
                        leading = { ShopStatusIconTile(R.drawable.ic_no_stock, ShopStatusTone.Danger) },
                        actionLabel = stringResource(R.string.report_open_stock_out),
                        onClick = { onOpenStockHealth(StockHealth.OutOfStock) },
                    )
                    ShopListRow(
                        title = pluralStringResource(
                            R.plurals.low_stock_product_count,
                            pluralOf(inventory.lowStock.size),
                            inventory.lowStock.size,
                        ),
                        supporting = stringResource(R.string.report_open_stock_low),
                        position = ShopListPosition(1, 2),
                        leading = { ShopStatusIconTile(R.drawable.ic_warning, ShopStatusTone.Warning) },
                        actionLabel = stringResource(R.string.report_open_stock_low),
                        onClick = { onOpenStockHealth(StockHealth.LowStock) },
                    )
                }
            }
            val rows = requireNotNull(visible)
            item(key = "inventory-filter") {
                Column {
                    ShopChoiceChip(
                        label = stringResource(R.string.report_sold_only),
                        selected = soldOnly,
                        onClick = { soldOnly = !soldOnly },
                    )
                    Text(
                        pluralStringResource(
                            R.plurals.report_shortage_count,
                            inventory.shortageCount,
                            indianNumber(rows.shortageCount.toLong()),
                            indianNumber(inventory.shortageCount.toLong()),
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (rows.shortageCount == 0) {
                item(key = "inventory-no-matches") {
                    Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        ShopSectionHeader(
                            stringResource(R.string.report_no_matches),
                            supporting = stringResource(R.string.report_no_matches_desc),
                        )
                        TextButton(onClick = { soldOnly = false }) {
                            Text(stringResource(R.string.report_show_all_shortages))
                        }
                    }
                }
            }
            items(rows.outOfStock, key = { "out:" + it.productId }) { entry ->
                RestockRow(entry, StockHealth.OutOfStock) { onOpenProduct(entry.productId) }
            }
            items(rows.lowStock, key = { "low:" + it.productId }) { entry ->
                RestockRow(entry, StockHealth.LowStock) { onOpenProduct(entry.productId) }
            }
        }
    }

    if (choosingDates) {
        val picker = rememberDateRangePickerState(
            initialSelectedStartDateMillis = startDay?.let {
                LocalDate.parse(it).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            },
            initialSelectedEndDateMillis = endDay?.let {
                LocalDate.parse(it).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            },
            initialDisplayMode = DisplayMode.Input,
        )
        ShopPredictiveDialog(
            onDismissRequest = { choosingDates = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .imePadding(),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(ShopSpacing.content),
                ) {
                    DateRangePicker(
                        picker,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        showModeToggle = true,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        TextButton(onClick = { choosingDates = false }) {
                            Text(stringResource(R.string.cancel))
                        }
                        TextButton(
                            enabled = picker.selectedStartDateMillis != null && picker.selectedEndDateMillis != null,
                            onClick = {
                                startDay =
                                    Instant.ofEpochMilli(requireNotNull(picker.selectedStartDateMillis))
                                        .atZone(ZoneOffset.UTC).toLocalDate().toString()
                                endDay =
                                    Instant.ofEpochMilli(requireNotNull(picker.selectedEndDateMillis))
                                        .atZone(ZoneOffset.UTC).toLocalDate().toString()
                                period = "custom"
                                choosingDates = false
                            },
                        ) { Text(stringResource(R.string.apply_dates)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayRow(
    day: DayTotal,
    today: LocalDate,
    dayFormat: DateTimeFormatter,
    onClick: () -> Unit,
) {
    val heading = when (day.date) {
        today -> stringResource(R.string.today)
        today.minusDays(1) -> stringResource(R.string.yesterday)
        else -> day.date.format(dayFormat)
    }
    ShopListRow(
        title = heading,
        supporting = pluralStringResource(
            R.plurals.sales_day_summary,
            pluralOf(day.receiptCount),
            day.receiptCount,
            groupedRupees(day.totalRupees),
        ) + " · " + stringResource(R.string.pieces, groupedRupees(day.unitsSold)),
        meta = rupees(day.totalRupees),
        actionLabel = stringResource(R.string.report_view_receipts),
        onClick = onClick,
    )
}

@Composable
private fun ProductRankRow(rank: ProductRank, index: Int, count: Int) {
    val category = rank.category.ifBlank { stringResource(R.string.report_category_not_recorded) }
    ShopListRow(
        title = "${index + 1}. ${rank.title}",
        supporting = "$category · " + stringResource(R.string.pieces, groupedRupees(rank.units)),
        meta = rupees(rank.amountRupees),
        position = ShopListPosition(index, count),
    )
}

@Composable
private fun RestockRow(entry: RestockEntry, health: StockHealth, onClick: () -> Unit) {
    val threshold = thresholdLabel(entry.threshold)
    val shelf = if (entry.shelfLabels.isEmpty()) {
        stringResource(R.string.no_finding_locations_assigned)
    } else {
        entry.shelfLabels.map { stringResource(R.string.location, it) }.joinToString(" · ")
    }
    val fitment = if (entry.fitmentLabels.isEmpty()) {
        stringResource(R.string.finding_unknown_fitment)
    } else {
        entry.fitmentLabels.joinToString("; ")
    }
    val movements = stringResource(
        R.string.report_movements,
        indianNumber(entry.soldPieces),
        indianNumber(entry.arrivedPieces),
        indianNumber(entry.correctionNetPieces),
    ) + if (entry.correctionEvents > 0) {
        " · " + stringResource(R.string.report_corrections_records, entry.correctionEvents)
    } else ""
    val supporting = listOfNotNull(
        entry.categoryName.ifBlank { null },
        stringResource(R.string.report_now_pieces, indianNumber(entry.quantityNow)),
        threshold,
        shelf,
        fitment,
        movements,
    ).joinToString(" · ")
    val tone = if (health == StockHealth.OutOfStock) ShopStatusTone.Danger else ShopStatusTone.Warning
    ShopListRow(
        title = entry.title,
        supporting = supporting,
        status = { ShopStatusChip(stringResource(health.label), tone) },
        actionLabel = stringResource(R.string.report_open_product, entry.title),
        onClick = onClick,
        wrapText = true,
    )
}

private fun pluralOf(count: Long): Int = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
private fun pluralOf(count: Int): Int = count

@Composable
private fun rupees(value: BigInteger): String = "₹" + groupedRupees(value)

@Composable
private fun rupeesLong(value: Long): String = stringResource(R.string.rupee_amount, indianNumber(value))
