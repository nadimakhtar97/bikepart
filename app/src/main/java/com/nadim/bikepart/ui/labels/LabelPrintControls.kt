package com.nadim.bikepart.ui.labels

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import com.nadim.bikepart.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import com.nadim.bikepart.ui.components.ShopGroup
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import com.nadim.bikepart.printing.*
import com.nadim.bikepart.shop.LabelMedia
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import timber.log.Timber
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun LabelPrintControls(media: LabelMedia, copies: Long, title: String, artwork: android.graphics.Bitmap,
    usbAccess: (Context, () -> Boolean) -> LabelUsbAccess, createPrinter: () -> LabelPrinter,
    session: PrinterSession?, onOpenPrinter: () -> Unit,
    preview: @Composable (Boolean) -> Unit, edit: () -> Unit, inspected: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val printer = remember { createPrinter() }
    val scope = rememberCoroutineScope()
    val cancelled = remember { AtomicBoolean(false) }
    val usb = remember { usbAccess(context) { cancelled.get() || session?.current?.invoke() != true } }
    var checkedSelection by remember(session) { mutableStateOf<Boolean?>(null) }
    val selected = checkedSelection == true
    LaunchedEffect(session) {
        checkedSelection = withContext(Dispatchers.IO) { runCatching { session?.read() == SelectionState.Selected }.getOrDefault(false) }
    }
    var sending by remember { mutableStateOf(false) }
    var confirmed by remember(media, copies) { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingPrint?>(null) }
    var journalReady by remember { mutableStateOf(false) }
    var journalFailed by remember { mutableStateOf(false) }
    var inspecting by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    val canConfirm = selected && journalReady && !sending && !inspecting && pending == null

    suspend fun refreshJournal() {
        journalReady = false
        try {
            pending = withContext(Dispatchers.IO) { printer.pending() }
            journalFailed = false
            journalReady = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            journalFailed = true
            Timber.w("step=label_journal outcome=blocked reason=read_failed")
        }
    }
    LaunchedEffect(printer) { refreshJournal() }
    var feedback by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == usb.permissionAction) {
                    if (pending != null || inspecting) return
                    feedback = if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                        context.getString(R.string.usb_access_granted_confirm_media_and)
                    else context.getString(R.string.usb_permission_denied_no_labels_sent)
                    confirmed = false
                } else if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
                    confirmed = false
                    if (sending) cancelled.set(true)
                } else if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                    cancelled.set(true)
                    confirmed = false
                    feedback = context.getString(R.string.usb_disconnected_inspect_any_output_before)
                }
            }
        }
        val filter = android.content.IntentFilter(usb.permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { cancelled.set(true); context.unregisterReceiver(receiver) }
    }
    LabelPage(busy = false, title = R.string.label_review, action = {
        if (sending) ShopSecondaryButton(enabled = !stopping, onClick = {
            stopping = true
            cancelled.set(true)
            feedback = context.getString(R.string.cancelling_unsent_copies_output_already_sent)
        },
            modifier = Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.label_cancel_unsent)) }
        else ShopPrimaryButton(stringResource(R.string.label_print_confirmed), enabled = canConfirm && confirmed) {
            if (sending || !confirmed) return@ShopPrimaryButton
            sending = true
            stopping = false
            cancelled.set(false)
            confirmed = false
            scope.launch {
                try {
                    feedback = withContext(Dispatchers.IO) {
                        if (cancelled.get() || session == null || session.read() != SelectionState.Selected) {
                            return@withContext context.getString(R.string.printer_check)
                        }
                        if (printer.pending() != null) {
                            return@withContext context.getString(R.string.inspect_previous_output_before_printing_again)
                        }
                        val commands = TsplLabel.encode(media, artwork)
                        val connection = usb.connect()
                        if (connection == null) {
                            context.getString(R.string.usb_permission_requested_nothing_has_been)
                        } else connection.use { transport ->
                            val description = context.getString(R.string.copies_2, title, context.getString(media.label), context.copyQuantity(copies))
                            val result = printer.send(description, copies, commands, transport) {
                                cancelled.get() || !session.current()
                            }
                            val sent = when (result.messageRes) {
                                R.string.usb_transport_failed_after_copies_sent,
                                R.string.cancelled_after_copies_sent_already_sent,
                                R.string.copies_sent_over_usb_physical_output -> context.copyQuantity(result.copiesSent)
                                else -> result.copiesSent.toString()
                            }
                            context.getString(result.messageRes, sent)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w("step=label_send outcome=blocked reason=connection_or_storage")
                    feedback = if (e is java.io.IOException && e.message in listOf<String?>(
                        context.getString(R.string.this_phone_does_not_support_usb),
                        context.getString(R.string.connect_exactly_one_te244_using_usb),
                        context.getString(R.string.unsupported_te244_usb_transport_record_firmware),
                        context.getString(R.string.te244_unavailable_reconnect_usb_otg_and),
                        context.getString(R.string.te244_usb_interface_is_busy_or),
                    )) e.message else context.getString(R.string.printer_check)
                } finally {
                    refreshJournal()
                    sending = false
                }
            }
        }
    }) {
        if (journalFailed) {
            Text(stringResource(R.string.printer_journal_failed), color = MaterialTheme.colorScheme.error)
        }
        val reviewed = pending
        if (reviewed == null) {
            preview(!sending && !inspecting)
            ShopGroup {
                PrinterHeading(R.drawable.ic_settings, R.string.label_print_section)
                Text(stringResource(R.string.printer_summary))
                if (checkedSelection == false) {
                    Text(stringResource(R.string.printer_required))
                    TextButton(onClick = { edit(); onOpenPrinter() }) { Text(stringResource(R.string.printer_settings)) }
                }
                // Feedback stays in the scrollable card, clear of the fixed Print action.
                feedback?.let { message ->
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.primaryContainer) {
                        Text(message, Modifier.padding(ShopSpacing.medium).semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget).toggleable(
                    value = confirmed, enabled = canConfirm, role = Role.Checkbox, onValueChange = { confirmed = it }),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = confirmed, enabled = canConfirm, onCheckedChange = null)
                    Text(stringResource(R.string.i_confirm_the_loaded_mm_roll_calibrated,
                        media.widthMm, media.heightMm, context.copyQuantity(copies)))
                }
            }
            Text(stringResource(R.string.label_cancel_note), style = MaterialTheme.typography.bodyMedium)
        } else {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
                Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                    PrinterHeading(R.drawable.ic_warning, R.string.label_inspect, MaterialTheme.colorScheme.onErrorContainer)
                    Text(reviewed.description, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Text(feedback ?: stringResource(R.string.label_inspect_unknown),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
                }
            }
            ShopGroup(stringResource(R.string.label_before_retry)) {
                listOf(R.string.label_step_wait, R.string.label_step_reset, R.string.label_step_count)
                    .forEachIndexed { index, instruction ->
                        Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                            Text(stringResource(R.string.label_step_number, index + 1),
                                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(instruction))
                        }
                    }
                ShopSecondaryButton(enabled = !sending && journalReady && !inspecting, onClick = {
                    if (inspecting) return@ShopSecondaryButton
                    inspecting = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                check(session?.current?.invoke() == true)
                                printer.inspected(reviewed)
                            }
                            confirmed = false
                            inspected()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            feedback = context.getString(R.string.could_not_save_inspection_printing_remains)
                            refreshJournal()
                        } finally {
                            inspecting = false
                        }
                    }
                }, modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.label_inspected_btn)) }
            }
            Text(stringResource(R.string.label_missing), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
