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
    preview: @Composable () -> Unit, edit: () -> Unit, inspected: () -> Unit) {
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
                            val description = context.getString(R.string.copies_2, title, context.getString(media.label), copies.toString())
                            val result = printer.send(description, copies, commands, transport) {
                                cancelled.get() || !session.current()
                            }
                            context.getString(result.messageRes, result.copiesSent)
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
        if (pending == null) {
            preview()
            TextButton(enabled = !sending && !inspecting, onClick = edit) { Text(stringResource(R.string.label_edit)) }
        }
        // Keep USB status in the review content: a snackbar can cover the fixed Print button,
        // and uncertain output must stay readable until the user inspects it.
        feedback?.let { message ->
            Text(message, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (journalFailed) {
            Text(stringResource(R.string.printer_journal_failed), color = MaterialTheme.colorScheme.error)
        }
        if (checkedSelection == false && pending == null) {
            Text(stringResource(R.string.printer_required))
            TextButton(onClick = { edit(); onOpenPrinter() }) { Text(stringResource(R.string.printer_settings)) }
        }
        if (pending == null) {
            Text(stringResource(R.string.label_print_section), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.label_print_hardware), style = MaterialTheme.typography.bodyMedium)
        }
        pending?.let { reviewed ->
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
                Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                    Text(stringResource(R.string.inspect_previous_output, reviewed.description), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Text(stringResource(R.string.check_the_physical_labels_after_interrupted_output))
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
            }
        }
        if (pending == null) {
            Row(Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget).toggleable(
                value = confirmed, enabled = canConfirm, role = Role.Checkbox, onValueChange = { confirmed = it }),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked = confirmed, enabled = canConfirm, onCheckedChange = null)
                Text(stringResource(R.string.i_confirm_the_loaded_mm_roll_calibrated, media.widthMm, media.heightMm, copies))
            }
            Text(stringResource(R.string.label_cancel_note), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
