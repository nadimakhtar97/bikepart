package com.nadim.bikepart.ui.sales

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.ui.ShopPredictiveDialog
import androidx.compose.ui.window.DialogProperties
import com.nadim.bikepart.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.shop.SaleCursor
import com.nadim.bikepart.shop.SalesFilter
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.theme.ShopSpacing
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource
import com.nadim.bikepart.ui.components.ShopChoiceChip
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSectionHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SalesHistory(
    session: SalesReadSession,
    modifier: Modifier = Modifier,
    initialFrom: LocalDate? = null,
    initialUntil: LocalDate? = null,
    open: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var period by rememberSaveable(initialFrom, initialUntil) {
        mutableStateOf(if (initialFrom != null && initialUntil != null) "custom" else "all")
    }
    var startDay by rememberSaveable(initialFrom, initialUntil) { mutableStateOf(initialFrom?.toString()) }
    var endDay by rememberSaveable(initialFrom, initialUntil) { mutableStateOf(initialUntil?.toString()) }
    var choosingDates by rememberSaveable { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val from = when (period) {
        "today" -> today
        "week" -> today.with(java.time.DayOfWeek.MONDAY)
        "month" -> today.withDayOfMonth(1)
        "custom" -> startDay?.let(LocalDate::parse)
        else -> null
    }
    val until = if (period == "custom") endDay?.let(LocalDate::parse) else if (period == "all") null else today
    val marker = "\u0001"
    val draftLabel = stringResource(R.string.cart_3, marker)
    val saleLabel = stringResource(R.string.sale_number, marker)
    // Previously shown Draft numbers remain searchable; new Sale labels use the same ordinal.
    val draftPrefix = draftLabel.substringBefore(marker).trim()
    val entered = query.trim()
    val cartLabel = if (entered.isNotBlank() && draftPrefix.isNotBlank() &&
        (entered.startsWith(draftPrefix, ignoreCase = true) || draftPrefix.startsWith(entered, ignoreCase = true))
    ) draftLabel else saleLabel
    val filter = SalesFilter(zone, from, until, query, cartLabel.substringBefore(marker), cartLabel.substringAfter(marker, ""))
    var after by remember(filter) { mutableStateOf<SaleCursor?>(null) }
    val results = remember(session, filter, after) {
        session.history(filter, after)
    }
    val history by key(filter) { results.collectAsStateWithLifecycle(initialValue = null) }
    val dayFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    val listState = rememberLazyListState()
    LaunchedEffect(filter) { listState.scrollToItem(0) }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(ShopSpacing.content),
    ) {
        item(key = "filters") {
            Column(
                modifier = Modifier.padding(bottom = ShopSpacing.content),
                verticalArrangement = Arrangement.spacedBy(ShopSpacing.content),
            ) {
                ShopSearchField(query, { query = it }, stringResource(R.string.search_receipts))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    listOf("all" to R.string.all_time, "today" to R.string.today,
                        "week" to R.string.this_week, "month" to R.string.this_month).forEach { (id, label) ->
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
                                contentDescription = null
                            )
                        })
                }
                if (period == "custom" && from != null && until != null) Text(
                    from.format(dayFormat) + " – " + until.format(dayFormat), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val window = history ?: return@LazyColumn
        item(key = "count") {
            Text(pluralStringResource(R.plurals.completed_sales, pluralQuantity(window.matchCount), window.matchCount),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (window.matchCount == 0L) {
            item(key = "empty") {
                Column(
                    modifier = Modifier.padding(top = ShopSpacing.content),
                    verticalArrangement = Arrangement.spacedBy(ShopSpacing.content),
                ) {
                    if (query.isBlank() && period == "all") ShopEmptyState(stringResource(R.string.no_completed_cash_sales_yet),
                        stringResource(R.string.completed_sales_and_their_receipts_appear), R.drawable.ic_receipt)
                    else {
                        ShopEmptyState(stringResource(R.string.no_matching_sales), stringResource(R.string.sales_filter_hint), R.drawable.ic_receipt)
                        TextButton(onClick = { query = ""; period = "all" }, modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) {
                            Text(stringResource(R.string.clear_sales_filters))
                        }
                    }
                }
            }
        }
        window.days.forEach { day ->
            item(key = "day:${day.date}") {
                val heading = when (day.date) {
                    today -> stringResource(R.string.today)
                    today.minusDays(1) -> stringResource(R.string.yesterday)
                    else -> day.date.format(dayFormat)
                }
                Column(Modifier.padding(vertical = ShopSpacing.content)) {
                    ShopSectionHeader(heading, supporting = pluralStringResource(R.plurals.sales_day_summary,
                        pluralQuantity(day.count), day.count, groupedRupees(day.totalRupees)))
                }
            }
            itemsIndexed(day.receipts, key = { _, sale -> "sale:${sale.id}" }) { index, sale ->
                val time = Instant.ofEpochMilli(sale.recordedAt).atZone(zone)
                    .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
                ShopListRow(stringResource(R.string.sale_number, sale.cartNumber),
                    modifier = Modifier.padding(bottom = androidx.compose.material3.ListItemDefaults.SegmentedGap),
                    position = ShopListPosition(index, day.receipts.size),
                    supporting = listOfNotNull(sale.customer.ifBlank { null }, time,
                        pluralStringResource(R.plurals.product_lines, sale.lineCount, sale.lineCount)).joinToString(" · "),
                    meta = stringResource(R.string.rupee_amount, indianNumber(sale.totalRupees)),
                    actionLabel = stringResource(R.string.open_receipt_cart, sale.cartNumber), onClick = { open(sale.cartId) })
            }
        }
        if (window.hasOlder) {
            item(key = "older") {
                TextButton(
                    onClick = { after = window.lastReceipt },
                    modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
                ) { Text(stringResource(R.string.load_older_sales)) }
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


private fun pluralQuantity(count: Long): Int = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
