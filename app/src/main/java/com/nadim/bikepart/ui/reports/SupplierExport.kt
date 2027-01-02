package com.nadim.bikepart.ui.reports

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nadim.bikepart.R
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.shop.InventoryReport
import com.nadim.bikepart.shop.ReportData
import com.nadim.bikepart.shop.ReportRange
import com.nadim.bikepart.supplier.*
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.ui.ShopPredictiveDialog
import com.nadim.bikepart.ui.components.*
import com.nadim.bikepart.ui.theme.ShopSpacing
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

// Pass the same pure projection used by the shortage list for any demand filter.
// Apply it again to a fresh read, never to a captured list of IDs.
@Composable
internal fun supplierExport(
    session: SalesReadSession, zone: ZoneId, range: ReportRange, data: ReportData?,
    canShare: (SalesReadSession) -> Boolean,
    projection: (InventoryReport) -> InventoryReport = { it },
    filterKey: Any = Unit,
): (() -> Unit)? {
    if (!canShare(session) || data == null || data.failed || !session.member.allows(ShopPermission.ReadSales)) return null
    val inventory = projection(data.inventory)
    if (inventory.outOfStock.isEmpty() && inventory.lowStock.isEmpty()) return null
    return key(session, zone, range, filterKey) {
        var open by remember { mutableStateOf(false) }
        val context = LocalContext.current
        if (open) {
            val source = remember(data.inventory, filterKey) { data.inventory.projectedShortages(projection) }
            SupplierDialog(source, authorized = { canShare(session) }, reload = {
                val report = session.reports(zone, range).first()
                check(!report.failed && report.range == range)
                report.inventory.projectedShortages(projection)
            }, launchChooser = { context.startActivity(it) }, dismiss = { open = false })
        }
        val action: () -> Unit = { open = true }
        action
    }
}

@Composable
internal fun SupplierExportButton(prepare: (() -> Unit)?) {
    if (prepare != null) {
        FilledTonalButton(prepare, Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget)) {
            Text(stringResource(R.string.supplier_prepare))
        }
    }
}

@Composable
internal fun SupplierDialog(
    source: List<Shortage>, reload: suspend () -> List<Shortage>,
    launchChooser: (Intent) -> Unit, dismiss: () -> Unit, authorized: () -> Boolean,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var baseline by remember { mutableStateOf(source) }
    var filter by remember { mutableStateOf(SupplierFilter()) }
    var selected by remember { mutableStateOf(emptyMap<String, String>()) }
    var preview by remember { mutableStateOf<SupplierFile?>(null) }
    var error by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var rendered by remember { mutableStateOf(false) }
    val scope = key(source) { rememberCoroutineScope() }
    val changed = source != baseline
    LaunchedEffect(source) {
        if (changed) {
            preview = null
            busy = false
            selected = retainUnchanged(baseline, source, selected)
            baseline = source
            error = R.string.supplier_changed
        }
    }

    val current = preview.takeUnless { changed }
    val back: () -> Unit = {
        if (!busy) {
            if (current == null) dismiss() else {
                preview = null
                error = 0
            }
        }
    }
    fun submit() {
        if (busy || changed) return
        busy = true
        error = 0
        scope.launch {
            var failure = R.string.supplier_read_error
            try {
                if (!authorized()) return@launch dismiss()
                val fresh = withContext(Dispatchers.Default) { reload() }
                if (!authorized()) return@launch dismiss()
                val request = withContext(Dispatchers.Default) {
                    supplierRequest(fresh, filter, selected, LocalDate.now())
                }
                if (fresh != source || request == null || (current != null && current.request != request)) {
                    preview = null
                    error = R.string.supplier_changed
                    return@launch
                }
                failure = R.string.supplier_error
                if (current == null) {
                    rendered = false
                    val generated = withContext(Dispatchers.IO) { createSupplierFile(context, request) }
                    if (!authorized()) {
                        withContext(Dispatchers.IO) { generated.file.delete() }
                        return@launch dismiss()
                    }
                    preview = generated
                } else {
                    val chooser = withContext(Dispatchers.IO) { current.chooser(context) }
                    ensureActive()
                    if (!authorized()) return@launch dismiss()
                    if (lifecycle.currentState == Lifecycle.State.RESUMED && preview === current && rendered) {
                        failure = R.string.supplier_share_error
                        launchChooser(chooser)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (failure != R.string.supplier_share_error) preview = null
                error = failure
            } catch (_: OutOfMemoryError) {
                preview = null
                error = R.string.supplier_error
            } finally {
                busy = false
            }
        }
    }

    ShopPredictiveDialog(back, DialogProperties(
        usePlatformDefaultWidth = false, dismissOnBackPress = !busy, dismissOnClickOutside = false,
    )) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                CompositionLocalProvider(LocalShopRouteBack provides back) {
                    ShopRouteAppBar(stringResource(if (current == null) R.string.supplier_title else R.string.supplier_preview),
                        showBack = true, enabled = !busy)
                }
                Column(Modifier.weight(1f).widthIn(max = ShopSpacing.formWidth).fillMaxWidth()
                    .padding(horizontal = ShopSpacing.content)) {
                    if (error != 0) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                    if (busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.supplier_loading))
                    }
                    if (current == null) {
                        SupplierEditor(source, filter, selected, !busy && !changed,
                            update = { newFilter, newSelection ->
                                filter = newFilter
                                selected = newSelection
                                error = 0
                            }, submit = ::submit)
                    } else {
                        SupplierPreview(current, !busy, rendered, onReady = { rendered = it }, onFailure = {
                            preview = null
                            error = R.string.supplier_error
                        }, share = ::submit)
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.SupplierEditor(
    source: List<Shortage>, filter: SupplierFilter, selected: Map<String, String>, enabled: Boolean,
    update: (SupplierFilter, Map<String, String>) -> Unit, submit: () -> Unit,
) {
    val visible = remember(source, filter) { source.filter(filter::matches) }
    val counts = remember(source) { source.groupingBy { it.label }.eachCount() }
    fun eligible(row: Shortage) = row.title.isNotBlank() && !row.ambiguous && counts[row.label] == 1
    val selectable = remember(visible, counts) { visible.filter(::eligible) }
    var pending by remember(source) { mutableStateOf<SupplierFilter?>(null) }
    fun change(next: SupplierFilter) {
        if (visible.any { it.key in selected && !next.matches(it) }) pending = next
        else update(next, selected)
    }
    pending?.let { next ->
        val keep = visible.filter(next::matches).map { it.key }.toSet()
        val remaining = selected.filterKeys { it in keep }
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.supplier_change)) },
            text = { Text(stringResource(R.string.supplier_exclude, selected.size - remaining.size)) },
            confirmButton = {
                TextButton({ pending = null; update(next, remaining) }) { Text(stringResource(R.string.supplier_remove)) }
            }, dismissButton = {
                TextButton({ pending = null }) { Text(stringResource(R.string.supplier_keep)) }
            })
    }

    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        item {
            OutlinedTextField(filter.query, { change(filter.copy(query = it)) },
                Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, shape = MaterialTheme.shapes.extraLarge,
                placeholder = { Text(stringResource(R.string.supplier_search)) })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                ShortageFilter.entries.forEach { stock ->
                    FilterChip(filter.stock == stock, { change(filter.copy(stock = stock)) },
                        label = { Text(stringResource(stock.label())) }, enabled = enabled)
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.supplier_selected, selected.size, visible.size),
                    Modifier.padding(vertical = ShopSpacing.medium))
                if (selectable.isNotEmpty()) {
                    val all = selected.size == selectable.size
                    TextButton({
                        update(filter, if (all) emptyMap() else selectable.associate { it.key to selected[it.key].orEmpty() })
                    }, enabled = enabled) {
                        Text(if (all) stringResource(R.string.supplier_clear)
                            else stringResource(R.string.supplier_select, selectable.size))
                    }
                }
            }
            if (visible.isEmpty()) {
                Text(stringResource(R.string.supplier_empty))
                TextButton({ change(SupplierFilter()) }, enabled = enabled) { Text(stringResource(R.string.supplier_reset)) }
            } else Text(stringResource(R.string.supplier_hint), style = MaterialTheme.typography.bodyMedium)
        }
        items(visible, key = { it.key }) { row ->
            val amount = selected[row.key]
            val checked = amount != null
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.fillMaxWidth().padding(ShopSpacing.small), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).toggleable(checked, enabled && eligible(row), Role.Checkbox) {
                        update(filter, if (it) selected + (row.key to "") else selected - row.key)
                    }.heightIn(min = ShopSpacing.touchTarget), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, null, enabled = enabled && eligible(row),
                            modifier = Modifier.padding(horizontal = ShopSpacing.small))
                        Column(Modifier.padding(end = ShopSpacing.small)) {
                            Text(row.title, style = MaterialTheme.typography.titleMedium)
                            if (row.fitment.isNotBlank()) Text(row.fitment, style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(row.stock.label()), style = MaterialTheme.typography.bodySmall)
                            if (!eligible(row)) Text(stringResource(R.string.supplier_ambiguous),
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (amount != null) {
                        val description = stringResource(R.string.supplier_quantity, row.title)
                        OutlinedTextField(amount, { update(filter, selected + (row.key to it.take(11))) },
                            Modifier.width(96.dp).semantics { contentDescription = description },
                            singleLine = true, enabled = enabled, label = { Text(stringResource(R.string.supplier_input)) },
                            isError = amount.isNotEmpty() && requestedPieces(amount) == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                }
            }
            if (!amount.isNullOrEmpty() && requestedPieces(amount) == null) {
                Text(stringResource(R.string.supplier_invalid), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    ShopPrimaryButton(pluralStringResource(R.plurals.supplier_preview_count, selected.size, selected.size),
        Modifier.padding(vertical = ShopSpacing.small),
        enabled && selected.isNotEmpty() && selected.values.all { requestedPieces(it) != null }, submit)
}

private fun ShortageFilter.label() = when (this) {
    ShortageFilter.All -> R.string.supplier_all
    ShortageFilter.Out -> R.string.supplier_out
    ShortageFilter.Low -> R.string.supplier_low
}

@Composable
private fun ColumnScope.SupplierPreview(
    pdf: SupplierFile, enabled: Boolean, ready: Boolean, onReady: (Boolean) -> Unit, onFailure: () -> Unit, share: () -> Unit,
) {
    var index by remember(pdf) { mutableIntStateOf(0) }
    var zoom by remember(pdf) { mutableStateOf(false) }
    val request = pdf.request
    val page = stringResource(R.string.supplier_page, index + 1, pdf.pages)
    val count = request.lines.size
    val parts = pluralStringResource(R.plurals.supplier_parts, count, count)
    val pieces = pluralStringResource(R.plurals.supplier_pieces, if (request.total == 1L) 1 else 2, request.total)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Text("$parts · $pieces", style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.supplier_fields), style = MaterialTheme.typography.bodyMedium)
        key(pdf, index) {
            var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
            LaunchedEffect(Unit) {
                onReady(false)
                try {
                    bitmap = withContext(Dispatchers.IO) { pdf.render(index) }
                    onReady(true)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    onFailure()
                } catch (_: OutOfMemoryError) {
                    onFailure()
                }
            }
            val image = bitmap
            if (image == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else BoxWithConstraints(Modifier.fillMaxWidth()) {
                val width = maxWidth * if (zoom) 2f else 1f
                Box(Modifier.horizontalScroll(rememberScrollState())) {
                    val description = buildString {
                        append(stringResource(R.string.supplier_description, page, pdf.preview.date))
                        for (line in pdf.preview.pages[index]) {
                            append('\n')
                            val quantity = line.pieces
                            if (quantity == null) {
                                append(stringResource(R.string.supplier_continued, line.number, line.text))
                            } else {
                                val amount = pluralStringResource(R.plurals.supplier_pieces, quantity, quantity)
                                append(stringResource(R.string.supplier_line, line.number, line.text, amount))
                            }
                        }
                    }
                    Image(image.asImageBitmap(), description, Modifier.width(width).aspectRatio(595f / 842f))
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ onReady(false); index-- }, enabled = enabled && index > 0) {
                    Text(stringResource(R.string.supplier_previous))
                }
                Text(page, Modifier.padding(vertical = ShopSpacing.medium))
                TextButton({ onReady(false); index++ }, enabled = enabled && index + 1 < pdf.pages) {
                    Text(stringResource(R.string.supplier_next))
                }
                TextButton({ zoom = !zoom }) {
                    Text(stringResource(if (zoom) R.string.supplier_fit else R.string.supplier_zoom))
                }
            }
        }
    }
    ShopPrimaryButton(stringResource(R.string.supplier_share), Modifier.padding(vertical = ShopSpacing.small),
        enabled = enabled && ready, onClick = share)
}
