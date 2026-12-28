package com.nadim.bikepart.ui.backups

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.shop.ManagedBackupDraft
import com.nadim.bikepart.shop.ManagedBackupRetirement
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Separate explicit backup account and durable capture workflow. A restore
 * downloads and validates independent backup material; never activates over
 * the live shop or sends a reset. All controls require the current verified Admin. */
@Composable
internal fun ManagedPortableBackupRoute(model: ShopViewModel) {
    val context = LocalContext.current
    val generation = model.photoAuthorizationGeneration()
    val coroutineScope = rememberCoroutineScope()
    val authClient = remember(context) { Identity.getAuthorizationClient(context) }
    var pendingAuthorization by remember(generation) { mutableStateOf<CompletableDeferred<AuthorizationResult?>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        pendingAuthorization?.complete(runCatching { authClient.getAuthorizationResultFromIntent(result.data) }.getOrNull()); pendingAuthorization = null
    }
    var accounts by remember(generation) { mutableStateOf<List<PortableBackupAccount>>(emptyList()) }
    var selectedAccount by remember(generation) { mutableStateOf<String?>(null) }
    var drafts by remember(generation) { mutableStateOf<List<ManagedBackupDraft>>(emptyList()) }
    var remotePending by remember(generation) { mutableStateOf<List<PortablePendingCapture>>(emptyList()) }
    var confirmRemoteCancel by remember(generation) { mutableStateOf<PortablePendingCapture?>(null) }
    var history by remember(generation) { mutableStateOf<PortableCapturePage?>(null) }
    var busy by remember(generation) { mutableStateOf(false) }
    var transferJob by remember(generation) { mutableStateOf<Job?>(null) }
    var progress by remember(generation) { mutableStateOf<PortableBackupProgress?>(null) }
    var message by remember(generation) { mutableStateOf<Int?>(null) }
    var confirmCapture by remember(generation) { mutableStateOf(false) }
    var confirmCancel by remember(generation) { mutableStateOf<ManagedBackupDraft?>(null) }
    var restorePreview by remember(generation) { mutableStateOf<Triple<PortableRestoreMaterial, Int, Long>?>(null) }
    suspend fun refresh() {
        val session = model.managedPortableBackupSession() ?: return
        val available = session.client.listAccounts()
        val pending = session.shop.managedBackupDrafts(session.source, session.member, session.current)
        val remote = session.client.listPendingCaptures()
        if (!session.current()) return
        accounts = available; drafts = pending; remotePending = remote.filter { server -> pending.none { it.snapshot.captureId == server.captureId } }
        if (available.none { it.accountKey == selectedAccount && it.enabled }) selectedAccount = available.firstOrNull { it.enabled }?.accountKey
    }
    LaunchedEffect(generation) {
        try { refresh() } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = R.string.managed_backup_retry }
    }
    fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true; message = null; progress = null
        transferJob = coroutineScope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: ManagedPhotoFailure) { message = if (failure.reason == "backup-photo-unavailable") R.string.managed_backup_photo_missing else R.string.managed_backup_retry }
            catch (_: Exception) { message = R.string.managed_backup_retry }
            finally { pendingAuthorization = null; busy = false; transferJob = null }
        }
    }
    fun connect(account: PortableBackupAccount?) = action {
        val session = model.managedPortableBackupSession() ?: return@action
        val attempt = session.client.beginEnrollment(account?.accountKey)
        if (!session.current()) return@action
        val started = authClient.authorize(managedPhotoAuthorizationRequest(attempt, account != null)).awaitResult()
        if (!session.current()) return@action
        val result = if (started.hasResolution()) CompletableDeferred<AuthorizationResult?>().also {
            pendingAuthorization = it; launcher.launch(IntentSenderRequest.Builder(requireNotNull(started.pendingIntent)).build())
        }.await() else started
        if (!session.current()) return@action
        val code = result?.serverAuthCode
        if (code.isNullOrBlank()) { message = R.string.managed_storage_cancelled; return@action }
        val connected = session.client.finishEnrollment(attempt.attemptId, code)
        if (!session.current()) return@action
        require(account == null || connected == account.accountKey)
        refresh(); selectedAccount = connected; message = R.string.managed_storage_connected
    }
    fun backup(existing: ManagedBackupDraft? = null) = action {
        val session = model.managedPortableBackupSession() ?: return@action
        val account = existing?.accountKey ?: selectedAccount ?: return@action
        val captured = existing ?: session.shop.startManagedBackupDraft(session.source, session.member, account, session.current)
        if (!session.current()) return@action
        val draft = session.shop.markManagedBackupStarted(captured, session.member, session.current)
        drafts = session.shop.managedBackupDrafts(session.source, session.member, session.current)
        val digest = PortableBackupTransfer(session.client).backup(draft.snapshot, draft.accountKey, session.current,
            { ref -> session.shop.openManagedBackupPhoto(draft.snapshot, ref, session.member, session.current) }) { if (session.current()) progress = it }
        if (!session.current()) return@action
        require(digest.matches(Regex("[0-9a-f]{64}"))) // terminal verified complete marker, not a pending upload
        session.shop.retireManagedBackupDraft(draft, ManagedBackupRetirement.Complete(draft.snapshot.captureId, digest), session.member, session.current)
        refresh(); message = R.string.managed_backup_complete
    }
    fun cancel(draft: ManagedBackupDraft) = action {
        val session = model.managedPortableBackupSession() ?: return@action
        val proof = if (draft.serverStarted) {
            session.client.cancelCapture(draft.snapshot.captureId)
            ManagedBackupRetirement.Cancelled(draft.snapshot.captureId)
        } else ManagedBackupRetirement.NeverSubmitted(draft.snapshot.captureId)
        if (!session.current()) return@action
        session.shop.retireManagedBackupDraft(draft, proof, session.member, session.current)
        refresh(); message = R.string.managed_backup_cancelled
    }
    fun loadHistory(after: String? = null) = action {
        val account = selectedAccount ?: return@action
        val session = model.managedPortableBackupSession() ?: return@action
        val value = session.client.listCompletedCaptures(account, after)
        if (session.current()) history = value
    }
    fun restore(capture: PortableCompletedCapture) = action {
        val account = selectedAccount ?: return@action
        val session = model.managedPortableBackupSession() ?: return@action
        val material = PortableBackupTransfer(session.client).restore(context, account, capture.capture.captureId,
            session.shop.managedRestoreStagingDirectory(), session.current) { if (session.current()) progress = it }
        if (!session.current()) return@action
        try {
            session.shop.validateLocalRestore(material.archive).use { staged ->
                check(session.current() && staged.snapshot.datasetId == capture.source.datasetId && staged.snapshot.revision == capture.capture.revision)
                restorePreview = Triple(material, staged.snapshot.products.size, staged.snapshot.revision)
            }
            message = R.string.managed_restore_verified
        } catch (error: Exception) {
            if (session.current()) runCatching { session.shop.discardManagedRestoreStaging(material.archive, session.current) }
            throw error
        }
    }

    Scaffold(modifier = ShopRouteScaffoldModifier, topBar = { ShopRouteAppBar(stringResource(R.string.managed_backup_title), showBack = !busy, enabled = !busy) }) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            Text(stringResource(R.string.managed_backup_help))
            Text(stringResource(R.string.managed_backup_account_title), style = MaterialTheme.typography.titleMedium)
            accounts.forEachIndexed { index, account ->
                ShopSecondaryButton(onClick = { selectedAccount = account.accountKey; history = null }, enabled = !busy && account.enabled, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (selectedAccount == account.accountKey) R.string.managed_backup_account_selected else R.string.managed_backup_account, index + 1))
                }
                ShopSecondaryButton(onClick = { connect(account) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_storage_reconnect)) }
            }
            if (accounts.size < 5) ShopSecondaryButton(onClick = { connect(null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_backup_connect)) }
            ShopSecondaryButton(onClick = { action { refresh() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_storage_refresh)) }
            Text(stringResource(R.string.managed_backup_capture_title), style = MaterialTheme.typography.titleMedium)
            ShopSecondaryButton(onClick = { confirmCapture = true }, enabled = !busy && selectedAccount != null, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_backup_create)) }
            drafts.forEach { draft ->
                Text(stringResource(R.string.managed_backup_pending, DateFormat.getDateTimeInstance().format(Date(draft.snapshot.capturedAt))))
                ShopSecondaryButton(onClick = { backup(draft) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_backup_resume)) }
                ShopSecondaryButton(onClick = { confirmCancel = draft }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_backup_cancel)) }
            }
            remotePending.forEach { pending ->
                Text(stringResource(R.string.managed_backup_remote_pending, pending.verifiedPins, pending.totalPins))
                ShopSecondaryButton(onClick = { confirmRemoteCancel = pending }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_backup_cancel)) }
            }
            progress?.let { Text(stringResource(R.string.managed_backup_progress, it.verified, it.total)) }
            if (busy) ShopSecondaryButton(onClick = { transferJob?.cancel(); message = R.string.managed_backup_paused }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_backup_pause)) }
            Text(stringResource(R.string.managed_restore_title), style = MaterialTheme.typography.titleMedium)
            ShopSecondaryButton(onClick = { loadHistory() }, enabled = !busy && selectedAccount != null, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_restore_list)) }
            history?.captures.orEmpty().forEach { capture ->
                Text(DateFormat.getDateTimeInstance().format(Date(capture.capture.capturedAt)))
                Text(stringResource(R.string.managed_restore_capture_size, capture.dependencyCount, Formatter.formatShortFileSize(context, capture.snapshot.sizeBytes)))
                ShopSecondaryButton(onClick = { restore(capture) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_restore_validate)) }
            }
            history?.nextCaptureId?.let { cursor -> ShopSecondaryButton(onClick = { loadHistory(cursor) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_move_next)) } }
            restorePreview?.let { (material, products, revision) ->
                Text(stringResource(R.string.managed_restore_preview, products, revision))
                ShopSecondaryButton(onClick = { action {
                    val session = model.managedPortableBackupSession() ?: return@action
                    session.shop.discardManagedRestoreStaging(material.archive, session.current)
                    restorePreview = null
                } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.managed_restore_discard_preview)) }
            }
            message?.let { Text(stringResource(it)) }
        }
    }
    if (confirmCapture) AlertDialog(onDismissRequest = { confirmCapture = false }, title = { Text(stringResource(R.string.managed_backup_create)) },
        text = { Text(stringResource(R.string.managed_backup_confirm_message)) },
        confirmButton = { TextButton(onClick = { confirmCapture = false; backup() }) { Text(stringResource(R.string.managed_backup_create)) } },
        dismissButton = { TextButton(onClick = { confirmCapture = false }) { Text(stringResource(R.string.cancel)) } })
    confirmRemoteCancel?.let { pending -> AlertDialog(onDismissRequest = { confirmRemoteCancel = null }, title = { Text(stringResource(R.string.managed_backup_cancel)) },
        text = { Text(stringResource(R.string.managed_backup_cancel_message)) },
        confirmButton = { TextButton(onClick = { confirmRemoteCancel = null; action {
            val session = model.managedPortableBackupSession() ?: return@action
            session.client.cancelCapture(pending.captureId); if (session.current()) { refresh(); message = R.string.managed_backup_cancelled }
        } }) { Text(stringResource(R.string.managed_backup_cancel)) } }, dismissButton = { TextButton(onClick = { confirmRemoteCancel = null }) { Text(stringResource(R.string.cancel)) } }) }
    confirmCancel?.let { draft -> AlertDialog(onDismissRequest = { confirmCancel = null }, title = { Text(stringResource(R.string.managed_backup_cancel)) },
        text = { Text(stringResource(R.string.managed_backup_cancel_message)) },
        confirmButton = { TextButton(onClick = { confirmCancel = null; cancel(draft) }) { Text(stringResource(R.string.managed_backup_cancel)) } },
        dismissButton = { TextButton(onClick = { confirmCancel = null }) { Text(stringResource(R.string.cancel)) } }) }
}
