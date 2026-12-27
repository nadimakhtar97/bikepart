package com.nadim.bikepart.ui.account

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.MAX_MANAGED_PHOTO_BYTES
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun accountLabel(accounts: List<ManagedPhotoAccount>, account: ManagedPhotoAccount): String =
    if (account.primary) stringResource(R.string.managed_storage_primary) else stringResource(R.string.managed_storage_secondary, accounts.indexOf(account))

@Composable
private fun AccountPicker(label: String, accounts: List<ManagedPhotoAccount>, selected: String?, enabled: Boolean, allowDisabled: Boolean = false, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val chosen = accounts.firstOrNull { it.accountKey == selected }
    Box {
        ShopSecondaryButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(if (chosen == null) label else "$label: ${accountLabel(accounts, chosen)}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            accounts.filter { it.enabled || allowDisabled }.forEach { account ->
                DropdownMenuItem(text = { Text(accountLabel(accounts, account)) }, onClick = { expanded = false; onSelect(account.accountKey) })
            }
        }
    }
}

/** Durable job is server-owned; opening this UI never starts a move. One batch
 * explicitly freezes and confirms up to 50 refs, then one asset per call.
 * Leaving the UI stops new calls; a running server item may finish safely. */
@Composable
internal fun ManagedPhotoMoveSettings(model: ShopViewModel, accounts: List<ManagedPhotoAccount>, generation: String) {
    val enabledAccounts = accounts.filter { it.enabled }
    if (enabledAccounts.size < 2) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember(generation, accounts) { mutableStateOf(enabledAccounts.first().accountKey) }
    var destination by remember(generation, accounts) { mutableStateOf(enabledAccounts[1].accountKey) }
    var pendingCursor by remember(generation) { mutableStateOf<String?>(null) }
    var previewId by remember(generation) { mutableStateOf(UUID.randomUUID().toString()) }
    var displayed by remember(generation) { mutableStateOf<ManagedMoveJob?>(null) }
    var jobs by remember(generation) { mutableStateOf<ManagedMoveJobs?>(null) }
    var busy by remember(generation) { mutableStateOf(false) }
    var running by remember(generation) { mutableStateOf(false) }
    var pauseRequested by remember(generation) { mutableStateOf(false) }
    var confirm by remember(generation) { mutableStateOf(false) }
    var message by remember(generation) { mutableStateOf<Int?>(null) }
    suspend fun reload(after: String? = null) {
        val session = model.managedPhotoAccountSession() ?: return
        val result = session.client.listMoveJobs(after)
        if (session.current()) jobs = result
    }
    LaunchedEffect(generation) {
        try { reload() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { message = R.string.managed_move_retry }
    }
    fun launchAction(action: suspend () -> Unit) {
        if (busy || running) return
        busy = true; message = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.managed_move_retry }
            finally { busy = false }
        }
    }
    fun resetPreview() { displayed = null; pendingCursor = null; previewId = UUID.randomUUID().toString() }
    fun preview(cursor: String? = null) = launchAction {
        if (source == destination) return@launchAction
        if (pendingCursor != cursor || displayed != null) { pendingCursor = cursor; previewId = UUID.randomUUID().toString() }
        val session = model.managedPhotoAccountSession() ?: return@launchAction
        val value = session.client.previewMove(source, destination, previewId, cursor)
        if (session.current()) displayed = value
    }
    fun start(job: ManagedMoveJob, selected: List<String>? = null) {
        if (busy || running) return
        running = true; pauseRequested = false; message = null
        scope.launch {
            try {
                val session = model.managedPhotoAccountSession() ?: return@launch
                var value = if (selected != null) session.client.confirmMove(job.jobId, selected)
                    else if (job.state in setOf("paused", "blocked")) session.client.resumeMove(job.jobId) else job
                if (!session.current()) return@launch
                displayed = value
                var stagnant = 0
                for (step in 0 until 64) {
                    if (!session.current() || pauseRequested || value.state !in setOf("ready", "running")) break
                    val next = session.client.runMove(value.jobId)
                    if (!session.current()) return@launch
                    stagnant = if (next.pendingCount == value.pendingCount && next.state in setOf("ready", "running")) stagnant + 1 else 0
                    value = next; displayed = next
                    if (pauseRequested || stagnant >= 3) break
                    if (value.state == "running") delay(2_000)
                }
                if (pauseRequested && session.current()) displayed = session.client.pauseMove(value.jobId)
                if (session.current()) reload()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.managed_move_retry }
            finally { running = false; pauseRequested = false }
        }
    }
    Text(stringResource(R.string.managed_move_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.managed_move_help))
    AccountPicker(stringResource(R.string.managed_move_from), accounts, source, !busy && !running) { source = it; resetPreview() }
    AccountPicker(stringResource(R.string.managed_move_to), accounts, destination, !busy && !running) { destination = it; resetPreview() }
    ShopSecondaryButton(onClick = { preview() }, enabled = !busy && !running && source != destination,
        modifier = Modifier.fillMaxWidth().testTag("managed-move-preview")) { Text(stringResource(R.string.managed_move_preview)) }
    displayed?.let { job ->
        Text(stringResource(R.string.managed_move_preview_count, job.assetCount, Formatter.formatShortFileSize(context, job.totalBytes)))
        Text(stringResource(R.string.managed_move_progress, job.verifiedCount, job.conflictCount, job.pendingCount))
        if (job.blockedReason != null) Text(stringResource(when (job.blockedReason) {
            "capacity-exhausted" -> R.string.managed_photo_storage_full
            "reconnect-required" -> R.string.managed_storage_connect_needed
            else -> R.string.managed_move_retry
        }))
        when (job.state) {
            "preview" -> if (job.assetCount > 0) ShopSecondaryButton(onClick = { confirm = true }, enabled = !busy && !running,
                modifier = Modifier.fillMaxWidth().testTag("managed-move-confirm")) { Text(stringResource(R.string.managed_move_confirm)) }
            "complete" -> {
                Text(stringResource(if (job.conflictCount > 0) R.string.managed_move_review else R.string.managed_move_complete))
                job.nextAfterSha256?.let { cursor -> ShopSecondaryButton(onClick = {
                    source = job.sourceAccountKey; destination = job.destinationAccountKey; preview(cursor)
                }, enabled = !busy && !running, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_move_next)) } }
            }
            else -> {
                if (!running) ShopSecondaryButton(onClick = { start(job) }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_move_resume)) }
                ShopSecondaryButton(onClick = {
                    pauseRequested = true
                    if (!running) launchAction {
                        val session = model.managedPhotoAccountSession() ?: return@launchAction
                        val value = session.client.pauseMove(job.jobId); if (session.current()) displayed = value
                    }
                }, enabled = !busy && job.state != "paused" && !pauseRequested,
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_move_pause)) }
            }
        }
    }
    if (confirm) displayed?.let { job ->
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text(stringResource(R.string.managed_move_confirm)) },
            text = { Text(stringResource(R.string.managed_move_confirm_message, job.assetCount, Formatter.formatShortFileSize(context, job.totalBytes))) },
            confirmButton = { TextButton(onClick = { confirm = false; job.assets?.let { start(job, it.map { asset -> asset.reference.sha256 }) } }) { Text(stringResource(R.string.managed_move_confirm)) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
    }
    ShopSecondaryButton(onClick = { launchAction { reload() } }, enabled = !busy && !running, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_move_refresh_jobs)) }
    jobs?.jobs.orEmpty().forEachIndexed { index, job ->
        ShopSecondaryButton(onClick = { launchAction {
            val session = model.managedPhotoAccountSession() ?: return@launchAction
            val value = session.client.readMove(job.jobId); if (session.current()) displayed = value
        } }, enabled = !busy && !running, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.managed_move_saved_batch, index + 1, job.verifiedCount, job.assetCount))
        }
    }
    jobs?.nextAfterJobId?.let { cursor -> ShopSecondaryButton(onClick = { launchAction { reload(cursor) } }, enabled = !busy && !running, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_move_more_jobs)) } }
    message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
}

private data class RecoverySelection(val asset: ManagedStoredAsset, val destination: String, val operationId: String, val bytes: ByteArray)

/** Explicit SAF grant for one exact file. Never accepts a raw provider object ID
 * or opens unbounded media. Recompression would change content identity and is
 * therefore not used for reconciliation. */
@Composable
internal fun ManagedPhotoReconcileSettings(model: ShopViewModel, accounts: List<ManagedPhotoAccount>, generation: String) {
    val enabled = accounts.filter { it.enabled }
    if (enabled.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shop by model.state.collectAsStateWithLifecycle()
    var source by remember(generation, accounts) { mutableStateOf(enabled.first().accountKey) }
    var destination by remember(generation, accounts) { mutableStateOf(enabled.first().accountKey) }
    var listing by remember(generation) { mutableStateOf<ManagedStoredAssets?>(null) }
    var selected by remember(generation) { mutableStateOf<ManagedStoredAsset?>(null) }
    var recovery by remember(generation) { mutableStateOf<RecoverySelection?>(null) }
    var busy by remember(generation) { mutableStateOf(false) }
    var message by remember(generation) { mutableStateOf<Int?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val asset = selected
        if (uri == null || asset == null) { busy = false; return@rememberLauncherForActivityResult }
        val destinationKey = destination
        scope.launch {
            try {
                val session = model.managedPhotoAccountSession() ?: return@launch
                val bytes = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readNBytes(MAX_MANAGED_PHOTO_BYTES.toInt() + 1) } }
                if (!session.current()) return@launch
                if (bytes == null || bytes.size.toLong() != asset.reference.sizeBytes || LocalBackup.hash(bytes) != asset.reference.sha256) {
                    message = R.string.managed_reconcile_wrong_file; return@launch
                }
                recovery = RecoverySelection(asset, destinationKey, UUID.randomUUID().toString(), bytes)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.managed_move_retry }
            finally { busy = false }
        }
    }
    fun load(after: String? = null) {
        if (busy) return
        busy = true; message = null; selected = null; recovery = null
        scope.launch {
            try {
                val session = model.managedPhotoAccountSession() ?: return@launch
                val value = session.client.listAssets(source, after)
                if (session.current()) listing = value
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.managed_move_retry }
            finally { busy = false }
        }
    }
    Text(stringResource(R.string.managed_reconcile_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.managed_reconcile_help))
    AccountPicker(stringResource(R.string.managed_move_from), accounts, source, !busy, allowDisabled = true) { source = it; listing = null; selected = null; recovery = null }
    AccountPicker(stringResource(R.string.managed_move_to), accounts, destination, !busy) { destination = it; recovery = null }
    ShopSecondaryButton(onClick = { load() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_reconcile_list)) }
    listing?.assets.orEmpty().forEach { asset ->
        val product = shop?.products?.firstOrNull { it.photo == asset.reference || asset.reference in it.additionalPhotos }
        ShopSecondaryButton(onClick = {
            selected = asset; message = null; busy = true
            try { picker.launch(arrayOf("*/*")) } catch (_: Exception) { busy = false; message = R.string.managed_move_retry }
        }, enabled = !busy,
            modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.managed_reconcile_choose, product?.title ?: stringResource(R.string.managed_reconcile_stored_photo), Formatter.formatShortFileSize(context, asset.reference.sizeBytes)))
        }
    }
    listing?.nextAfterSha256?.let { cursor -> ShopSecondaryButton(onClick = { load(cursor) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_move_next)) } }
    recovery?.let { selection ->
        AlertDialog(onDismissRequest = { recovery = null }, title = { Text(stringResource(R.string.managed_reconcile_confirm)) },
            text = { androidx.compose.foundation.layout.Column { Text(stringResource(R.string.managed_reconcile_confirm_message)); message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) } } },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                busy = true; message = null
                scope.launch {
                    try {
                        val session = model.managedPhotoAccountSession() ?: return@launch
                        session.client.reconcileBytes(selection.asset.reference, selection.operationId, selection.destination, selection.asset.locationRevision, selection.bytes)
                        if (session.current()) { recovery = null; listing = null; message = R.string.managed_reconcile_success }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { message = R.string.managed_move_retry }
                    finally { busy = false }
                }
            }) { Text(stringResource(R.string.managed_reconcile_confirm)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { recovery = null }) { Text(stringResource(R.string.cancel)) } })
    }
    message?.let { Text(stringResource(it)) }
}
