package com.nadim.bikepart.ui.approval

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import timber.log.Timber

private fun ApprovalRecord.uiStatus(): ApprovalUiStatus = when (status) {
    "PENDING" -> ApprovalUiStatus.Pending
    "APPROVED" -> when (effect.state) {
        "COMPLETED" -> ApprovalUiStatus.Approved
        "BLOCKED" -> ApprovalUiStatus.ApprovedBlocked
        else -> ApprovalUiStatus.ApprovedExecutionPending
    }
    "REJECTED" -> ApprovalUiStatus.Rejected
    "CANCELLED" -> ApprovalUiStatus.Cancelled
    "EXPIRED" -> ApprovalUiStatus.Expired
    else -> ApprovalUiStatus.Invalidated
}

@Composable
private fun ApprovalRecord.presentation(member: ShopMembership): ApprovalUiItem {
    val role = when (requesterDisplay?.role) {
        "admin" -> stringResource(R.string.approval_role_admin)
        "owner" -> stringResource(R.string.approval_role_owner)
        "staff" -> stringResource(R.string.approval_role_staff)
        else -> null
    }
    val label = if (requesterUid == member.uid) stringResource(R.string.approval_requester_you)
    else requesterDisplay?.name ?: stringResource(R.string.approval_requester_member)
    val requester = listOfNotNull(label, role).joinToString(" · ")
    val replacement = request.kind == PrimaryDeviceApprovalKind.Replacement
    val description = if (uiStatus() == ApprovalUiStatus.Approved)
        stringResource(if (replacement) R.string.approval_drain_requested else if (requesterUid == member.uid)
            R.string.approval_result_selected else R.string.approval_result_selected_other)
    else request.reason
    return ApprovalUiItem(request.requestId, revision, stringResource(if (replacement) R.string.approval_primary_replacement else R.string.approval_primary_access), requester,
        request.deviceLabel, request.reason, DateFormat.getDateTimeInstance().format(Date(createdAt)), uiStatus(), description)
}

private fun ShopAccessReviewRecord.uiStatus(): ApprovalUiStatus = when (status) {
    "PENDING" -> ApprovalUiStatus.Pending
    "APPROVED" -> ApprovalUiStatus.Approved
    "REJECTED" -> ApprovalUiStatus.Rejected
    "CANCELLED" -> ApprovalUiStatus.Cancelled
    "EXPIRED" -> ApprovalUiStatus.Expired
    else -> ApprovalUiStatus.Invalidated
}

private val TypedApprovalEntry.status: String
    get() = when (this) {
        is TypedApprovalEntry.PrimarySelection -> record.status
        is TypedApprovalEntry.PrimaryReplacement -> record.status
        is TypedApprovalEntry.ShopAccess -> record.status
        is TypedApprovalEntry.PermissionChange -> record.status
    }

@Composable
private fun TypedApprovalEntry.presentation(member: ShopMembership): ApprovalUiItem = when (this) {
    is TypedApprovalEntry.PrimarySelection -> record.presentation(member)
    is TypedApprovalEntry.PrimaryReplacement -> record.presentation(member)
    is TypedApprovalEntry.ShopAccess -> record.presentation(member)
    is TypedApprovalEntry.PermissionChange -> record.presentation(member)
}

@Composable
private fun ShopAccessReviewRecord.presentation(member: ShopMembership): ApprovalUiItem {
    val requester = if (requesterUid == member.uid) stringResource(R.string.approval_requester_you)
        else requesterDisplay?.name ?: stringResource(R.string.approval_requester_member)
    return ApprovalUiItem(requestId, revision, stringResource(R.string.shop_access_title), requester,
        "", reason, DateFormat.getDateTimeInstance().format(Date(createdAt)), uiStatus(),
        icon = R.drawable.ic_person)
}

@Composable
private fun PermissionChangeRecord.presentation(member: ShopMembership): ApprovalUiItem {
    val requester = if(requesterUid == member.uid) stringResource(R.string.approval_requester_you)
        else requesterDisplay?.name ?: stringResource(R.string.approval_requester_member)
    val uiStatus = when(status) {
        "PENDING" -> ApprovalUiStatus.Pending
        "APPROVED" -> ApprovalUiStatus.Approved
        "REJECTED" -> ApprovalUiStatus.Rejected
        "CANCELLED" -> ApprovalUiStatus.Cancelled
        "EXPIRED" -> ApprovalUiStatus.Expired
        else -> ApprovalUiStatus.Invalidated
    }
    return ApprovalUiItem(requestId,revision,stringResource(R.string.permission_change_title),requester,"",reason,
        DateFormat.getDateTimeInstance().format(Date(createdAt)),uiStatus,icon=R.drawable.ic_person)
}

/** Records are never saveable navigation state. A disconnected or changed
 * account drops the active content; each page uses current verified access. */
@Composable
internal fun VerifiedApprovalCenterRoute(model: ShopViewModel, member: ShopMembership, verified: Boolean,
    onOpen: (String) -> Unit) {
    if (!verified) {
        ApprovalCenterContent(ApprovalTab.Mine, ApprovalFilter.Pending, emptyList(), false, false,
            stringResource(R.string.approval_unavailable), false, {}, {}, {}, { model.refreshAccess() }, {})
        return
    }
    key(member.uid, member.role) {
        var tab by rememberSaveable { mutableStateOf(ApprovalTab.Review) }
        // Capability is a server policy result, not a hardcoded Android role.
        var canReview by remember { mutableStateOf(false) }
        var filter by rememberSaveable { mutableStateOf(ApprovalFilter.Pending) }
        var records by remember { mutableStateOf(emptyList<TypedApprovalEntry>()) }
        var after by remember { mutableStateOf<ApprovalCursor?>(null) }
        var next by remember { mutableStateOf<ApprovalCursor?>(null) }
        var refresh by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var failed by remember { mutableStateOf(false) }
        fun resetPage() {
            records = emptyList(); after = null; next = null; failed = false; loading = true; refresh++
        }
        LaunchedEffect(model, member.uid) {
            com.nadim.bikepart.notifications.ApprovalNotificationWake.hints.collect { resetPage() }
        }
        LaunchedEffect(tab, filter, refresh, after) {
            loading = true
            failed = false
            if (after == null) records = emptyList()
            try {
                val cursor = after
                val page = model.approvalHub { it.listTyped(if (tab == ApprovalTab.Review) "review" else "my", cursor, 25) }
                canReview = page.reviewAllowed
                if (tab == ApprovalTab.Review && !canReview) {
                    tab = ApprovalTab.Mine
                    resetPage()
                    return@LaunchedEffect
                }
                records = (records + page.items).distinctBy { it.requestId }
                next = page.next
                Timber.d("step=approval_inbox outcome=verified")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                records = emptyList(); next = null; failed = true
                Timber.w("step=approval_inbox outcome=failed reason=remote")
            } finally { loading = false }
        }
        val items = records.filter { (it.status == "PENDING") == (filter == ApprovalFilter.Pending) }.map { it.presentation(member) }
        ApprovalCenterContent(tab, filter, items, canReview, loading,
            if (failed) stringResource(R.string.approval_load_failed) else null, next != null,
            onTab = { if (it != tab && (it != ApprovalTab.Review || canReview)) { tab = it; resetPage() } },
            onFilter = { if (it != filter) { filter = it; resetPage() } },
            onOpen = onOpen, onRefresh = { resetPage() },
            onMore = { if (!loading) next?.let { after = it } })
    }
}

private data class ApprovalDetailView(val entry: TypedApprovalEntry, val currentScope: PrimaryCheckoutScope)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApprovalDetailUnavailable(review: Boolean, error: String?, onRefresh: () -> Unit) {
    Scaffold(topBar = { ShopRouteAppBar(stringResource(if (review) R.string.approval_review_request else R.string.approval_my_request), true) }) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (error == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.approval_loading))
            } else {
                Text(error, color = MaterialTheme.colorScheme.error)
                ShopSecondaryButton(onClick = onRefresh) { Text(stringResource(R.string.approval_refresh)) }
            }
        }
    }
}

/** A decision always targets the exact displayed revision/current scope.
 * After any uncertain response, refetch before enabling another decision.
 * The actual PrimaryDeviceSetup controller alone can grant local authority. */
@Composable
internal fun VerifiedApprovalRequestRoute(model: ShopViewModel, member: ShopMembership, verified: Boolean, requestId: String,
    onViewSync: () -> Unit = {}, onViewRequests: () -> Unit = {}) {
    val admin = member.role == ShopRole.Admin
    if (!verified) {
        ApprovalDetailUnavailable(admin, stringResource(R.string.approval_unavailable)) { model.refreshAccess() }
        return
    }
    key(member.uid, member.role, requestId) {
        var detail by remember { mutableStateOf<ApprovalDetailView?>(null) }
        var failed by remember { mutableStateOf(false) }
        var uncertain by remember { mutableStateOf(false) }
        var refresh by remember { mutableIntStateOf(0) }
        val coroutine = rememberCoroutineScope()
        val mutationBusy by model.approvalBusy.collectAsStateWithLifecycle()
        val shopBusy by model.busy.collectAsStateWithLifecycle()
        val setup by model.primaryDeviceSetup.collectAsStateWithLifecycle()
        val setupError by model.primaryDeviceSetupError.collectAsStateWithLifecycle()
        LaunchedEffect(model, member.uid, requestId) {
            com.nadim.bikepart.notifications.ApprovalNotificationWake.hints.collect { hint ->
                if (hint.requestId == requestId && !model.approvalBusy.value) refresh++
            }
        }
        LaunchedEffect(refresh) {
            detail = null; failed = false
            try {
                detail = model.approvalHub { ApprovalDetailView(it.detailTyped(requestId), it.scope) }
                Timber.d("step=approval_detail outcome=verified")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                failed = true
                Timber.w("step=approval_detail outcome=failed reason=remote")
            }
        }
        val view = detail
        if (view == null) {
            ApprovalDetailUnavailable(admin, if (failed) stringResource(R.string.approval_load_failed) else null) { refresh++ }
        } else {
            val entry = view.entry
            if (entry is TypedApprovalEntry.PrimaryReplacement) {
                val record = entry.record
                val own = record.requesterUid == member.uid
                val scopeCurrent = record.request.scope == view.currentScope
                val mayReview = admin && !own && scopeCurrent
                val mayCancel = own && record.status == "PENDING"
                LaunchedEffect(record.revision, scopeCurrent) { if (scopeCurrent) model.refreshPrimaryDeviceSetup() }
                fun mutate(block: suspend (ApprovalHubClient) -> ApprovalRecord) {
                    if (mutationBusy || shopBusy) return
                    coroutine.launch {
                        uncertain = false
                        try { model.approvalHub(mutating = true, action = block) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { uncertain = true; Timber.w("step=approval_replacement_decision outcome=failed reason=remote") }
                        finally { detail = null; refresh++ }
                    }
                }
                PrimaryReplacementReviewContent(record.presentation(member), mayReview, mayCancel,
                    mutationBusy || shopBusy, if (uncertain) stringResource(R.string.approval_action_uncertain) else null,
                    setup?.remote?.state.takeIf { scopeCurrent && setup?.scope == record.request.scope },
                    onDecision = { accepted, reason ->
                        if (mayReview && record.status == "PENDING") mutate { client ->
                            check(client.scope == record.request.scope)
                            client.review(requestId, record.revision, if (accepted) "APPROVED" else "REJECTED", reason,
                                PrimaryDeviceApprovalKind.Replacement)
                        }
                    }, onCancel = { if (mayCancel) mutate { it.cancel(requestId, record.revision, PrimaryDeviceApprovalKind.Replacement) } },
                    onRefresh = { model.refreshPrimaryDeviceSetup(); refresh++ }, onViewSync = onViewSync)
            } else if (entry is TypedApprovalEntry.PermissionChange) {
                val record = entry.record
                val own = record.requesterUid == member.uid
                val scopeCurrent = record.scope == view.currentScope
                val mayReview = admin && !own && scopeCurrent
                fun mutate(block: suspend (ApprovalHubClient) -> PermissionChangeRecord) {
                    if(mutationBusy || shopBusy || !scopeCurrent) return
                    coroutine.launch {
                        uncertain = false
                        try { model.approvalHub(mutating=true) { client -> check(client.scope == record.scope); block(client) } }
                        catch(cancelled: CancellationException) { throw cancelled }
                        catch(_: Exception) { uncertain=true; Timber.w("step=permission_change_review outcome=failed reason=remote") }
                        finally { detail=null; refresh++ }
                    }
                }
                PermissionChangeReviewContent(record.presentation(member),record.role,record.priorPermissions,record.permissionIds,mayReview,own && scopeCurrent,
                    mutationBusy || shopBusy,if(uncertain) stringResource(R.string.approval_action_uncertain) else null,
                    onDecision={ approved,reason -> if(mayReview && record.status=="PENDING") mutate { it.reviewPermissionChange(requestId,record.revision,approved,reason) } },
                    onCancel={ if(own && record.status=="PENDING") mutate { it.cancelPermissionChange(requestId,record.revision) } },
                    onRefresh={ refresh++ },onRefreshAccess={ if(own && scopeCurrent && record.status=="APPROVED") model.refreshAccess() },
                    membershipVerified=own && scopeCurrent && record.permissionIds.all(member::allows),onViewRequests=onViewRequests)
            } else if (entry is TypedApprovalEntry.ShopAccess) {
                val record = entry.record
                val mayReview = admin && record.requesterUid != member.uid && record.scope == view.currentScope
                ShopAccessReviewContent(record.presentation(member), record.grant, mayReview,
                    mutationBusy || shopBusy, if (uncertain) stringResource(R.string.approval_action_uncertain) else null,
                    onDecision = { accepted, reason, grant ->
                        if (mayReview && record.status == "PENDING" && !mutationBusy && !shopBusy) coroutine.launch {
                            uncertain = false
                            try {
                                model.approvalHub(mutating = true) { client ->
                                    check(client.scope == record.scope)
                                    client.reviewShopAccess(requestId, record.revision, accepted, reason, grant)
                                }
                                Timber.d("step=shop_access_review outcome=verified")
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) {
                                uncertain = true
                                Timber.w("step=shop_access_review outcome=failed reason=remote")
                            } finally {
                                detail = null
                                refresh++
                            }
                        }
                    }, onRefresh = { refresh++ })
            } else {
                val record = (entry as TypedApprovalEntry.PrimarySelection).record
                val own = record.requesterUid == member.uid
                val scopeCurrent = record.request.scope == view.currentScope
                // A non-requester received this detail only after policy authorization.
                val mayReview = !own && scopeCurrent
                val mayCancel = own && record.status == "PENDING"
                LaunchedEffect(record.revision, record.effect.state, own, scopeCurrent) {
                    if (own && scopeCurrent && record.effect.state == "COMPLETED") model.refreshPrimaryDeviceSetup()
                }
                val selectedHere = own && scopeCurrent && record.effect.state == "COMPLETED" &&
                    setup?.scope == record.request.scope && setup?.deviceCode == record.request.installationId &&
                    setup?.remote?.authorityEpoch == record.effect.authorityEpoch
                val mayActivate = selectedHere && setup?.mayActivate == true
                val activated = selectedHere && setup?.localReady == true
                fun mutate(block: suspend (ApprovalHubClient) -> ApprovalRecord) {
                    if (mutationBusy || shopBusy) return
                    coroutine.launch {
                        uncertain = false
                        try { model.approvalHub(mutating = true, action = block) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) {
                            uncertain = true
                            Timber.w("step=approval_decision outcome=failed reason=remote")
                        } finally {
                            detail = null
                            refresh++
                        }
                    }
                }
                ApprovalRequestContent(record.presentation(member), mayReview, mayCancel, mayActivate,
                    mutationBusy || shopBusy, setupError.takeIf { own && record.effect.state == "COMPLETED" } ?: if (uncertain) stringResource(R.string.approval_action_uncertain) else null,
                    onDecision = { accepted, reason ->
                        if (mayReview && record.status == "PENDING") mutate { client ->
                            check(client.scope == record.request.scope)
                            client.review(requestId, record.revision, if (accepted) "APPROVED" else "REJECTED", reason)
                        }
                    },
                    onCancel = { if (mayCancel) mutate { it.cancel(requestId, record.revision) } },
                    onActivate = { if (mayActivate) model.changePrimaryDeviceSetup(PrimaryDeviceSetupAction.Activate) },
                    activationComplete = activated,
                    onRefresh = { refresh++ },
                )
            }
        }
    }
}

/** Request route derives target exclusively from current verified phone setup. */
@Composable
internal fun VerifiedPrimaryReplacementRequestRoute(model: ShopViewModel, member: ShopMembership, verified: Boolean,
    onSubmitted: (String) -> Unit, onCancel: () -> Unit) {
    val setup by model.primaryDeviceSetup.collectAsStateWithLifecycle()
    val intent by model.primaryApprovalIntent.collectAsStateWithLifecycle()
    val intentReady by model.primaryApprovalIntentReady.collectAsStateWithLifecycle()
    val approvalBusy by model.approvalBusy.collectAsStateWithLifecycle()
    val shopBusy by model.busy.collectAsStateWithLifecycle()
    val error by model.primaryDeviceSetupError.collectAsStateWithLifecycle()
    val state = setup
    val device = state?.deviceCode
    val pending = intent?.takeIf { verified && it.actorUid == member.uid && it.request.scope == state?.scope &&
        it.request.installationId == device }?.request
    val retained = pending?.takeIf { it.kind == PrimaryDeviceApprovalKind.Replacement }
    val current = state?.remote
    val eligible = verified && model.approvalHubEnabled && member.role != ShopRole.Admin && member.allows(ShopPermission.Checkout) &&
        device != null && state?.enrollmentVerified == true && state.localReady != true && intentReady &&
        (retained != null || (pending == null && current?.state == "active" && current.primaryInstallationId != device))
    val label = android.os.Build.MODEL.take(80).filter { it.code !in 0..31 && it.code !in 127..159 &&
        it.code !in 0x202a..0x202e && it.code !in 0x2066..0x2069 }.trim().ifBlank { stringResource(R.string.approval_this_phone) }
    key(member.uid, state?.scope, device, verified) {
        PrimaryReplacementRequestContent(retained?.deviceLabel ?: label, retained?.reason, eligible, approvalBusy || shopBusy,
            error, onSubmit = { reason -> if (eligible) model.requestPrimaryApproval(reason, PrimaryDeviceApprovalKind.Replacement, onSubmitted) },
            onCancel = onCancel, currentPrimaryState = current?.state.takeIf { verified })
    }
}

@Composable
internal fun VerifiedPermissionChangeRequestRoute(model: ShopViewModel, member: ShopMembership, verified: Boolean,
    onSubmitted: (String)->Unit, onCancel: ()->Unit) {
    val busy by model.approvalBusy.collectAsStateWithLifecycle()
    val shopBusy by model.busy.collectAsStateWithLifecycle()
    val eligible=verified && model.approvalHubEnabled && (member.role==ShopRole.Owner || member.role==ShopRole.Staff)
    key(member.uid,verified) {
        var retained by remember { mutableStateOf<PermissionChangeIntent?>(null) }
        var ready by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val coroutine=rememberCoroutineScope()
        suspend fun loadIntent() {
            ready=false
            try { retained=model.permissionChangeIntent(); ready=true }
            catch(cancelled: CancellationException) { throw cancelled }
            catch(_: Exception) { failed=true }
        }
        LaunchedEffect(eligible) { if(eligible) loadIntent() }
        PermissionChangeRequestContent(member,retained,ready && eligible,busy || shopBusy,
            if(failed) stringResource(R.string.approval_action_uncertain) else if(!eligible) stringResource(R.string.approval_unavailable) else null,
            onSubmit={ ids,reason -> if(eligible && ready && !busy && !shopBusy) coroutine.launch {
                failed=false
                try { onSubmitted(model.submitPermissionChange(ids,reason)) }
                catch(cancelled: CancellationException) { throw cancelled }
                catch(_: Exception) { failed=true; loadIntent() }
            } },onCancel=onCancel)
    }
}
