package com.nadim.bikepart.ui.account

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.AdminGrantCommand
import com.nadim.bikepart.sync.AdminGrantMemberProjection
import com.nadim.bikepart.sync.AdminGrantSubmissionOutcome
import com.nadim.bikepart.sync.AdminGrantWorkspaceSnapshot
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.ui.components.LocalShopRouteBack
import com.nadim.bikepart.ui.rememberShopLocalBackPreview
import com.nadim.bikepart.ui.shopBackPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

private fun AdminGrantMemberProjection.toSubject()=AdminPermissionSubject(member,grantRevision)

/** Dedicated full-screen list/editor/revocation presentation. The verified
 * route owner injects scoped reads and submissions; local Back only owns a
 * current nested editor/review. No direct Firestore write or fallback. */
@Composable
internal fun AdminPermissionsRoute(
    access: ShopAccess,
    approvalHubAvailable: Boolean,
    load: suspend () -> AdminGrantWorkspaceSnapshot,
    submit: suspend (AdminGrantCommand) -> AdminGrantSubmissionOutcome,
    onApprovalHub: () -> Unit,
) {
    val outerBack=LocalShopRouteBack.current
    val scope=rememberCoroutineScope()
    val allowed=access.isVerifiedAdmin()
    var available by remember(access) { mutableStateOf<AdminGrantWorkspaceSnapshot?>(null) }
    var draft by remember(access) { mutableStateOf<AdminPermissionDraft?>(null) }
    var state by remember(access) { mutableStateOf(AdminPermissionSaveState.Editing) }
    var reviewing by remember(access) { mutableStateOf(false) }
    var discard by remember(access) { mutableStateOf(false) }
    var busy by remember(access) { mutableStateOf(false) }
    var failed by remember(access) { mutableStateOf(false) }

    suspend fun readCurrent(subjectUid: String? = null) {
        if(!allowed)return
        busy=true;failed=false
        if(subjectUid!=null)state=AdminPermissionSaveState.Refreshing
        try {
            val result=load()
            available=result
            if(subjectUid!=null){
                draft=if(result.retained!=null)null else result.members.singleOrNull { it.member.uid==subjectUid }?.let {
                    AdminPermissionDraft.open(access,it.toSubject(),result.revisionlessTransitionVerified)
                }
                state=AdminPermissionSaveState.Editing
                reviewing=false
            }
        }catch(error: Exception){
            if(error is CancellationException)throw error
            failed=true
            if(subjectUid!=null)state=AdminPermissionSaveState.ReadFailed
        }finally {busy=false}
    }

    LaunchedEffect(access) { if(allowed)readCurrent() }
    fun refresh() { if(allowed&&!busy)scope.launch { readCurrent(draft?.subject?.member?.uid) } }

    fun requestSave(command: AdminGrantCommand) {
        if(!allowed||busy)return
        busy=true
        state=AdminPermissionSaveState.Saving
        reviewing=false
        scope.launch {
            try {
                when(val outcome=submit(command)){
                    is AdminGrantSubmissionOutcome.Saved -> {
                        draft=AdminPermissionDraft.open(access,outcome.member.toSubject(),
                            available?.revisionlessTransitionVerified==true)
                        available=available?.let { snapshot -> snapshot.copy(
                            members=snapshot.members.map { if(it.member.uid==outcome.member.member.uid)outcome.member else it },
                            retained=null) }
                        state=AdminPermissionSaveState.Saved
                    }
                    AdminGrantSubmissionOutcome.Conflict -> {
                        state=AdminPermissionSaveState.Conflict
                        available=available?.copy(retained=null)
                        if(draft==null)readCurrent()
                    }
                    AdminGrantSubmissionOutcome.RefreshRequired -> {
                        state=AdminPermissionSaveState.RefreshRequired
                        available=available?.copy(retained=null)
                        if(draft==null)readCurrent()
                    }
                    AdminGrantSubmissionOutcome.Unconfirmed -> {
                        state=AdminPermissionSaveState.Unconfirmed
                        // Fetch the actual retained command, not a guessed new ID.
                        // Keep current editor untouched until caller retries or leaves.
                        try {
                            val current=load()
                            available=current
                            // A recovered intent may belong to a different prior
                            // draft. Never create a new command to replace it.
                            val retained=current.retained
                            if(retained==null || retained.copy(mutationId=command.mutationId)!=command){
                                draft=null
                                state=AdminPermissionSaveState.Editing
                            }
                        } catch(error: Exception){ if(error is CancellationException)throw error;failed=true }
                    }
                }
            }catch(error: Exception){
                if(error is CancellationException)throw error
                state=AdminPermissionSaveState.Unconfirmed
                failed=true
            }finally{busy=false}
        }
    }
    fun save(change: AdminPermissionDraft){
        if(!change.canSubmit(access,state))return
        val candidate=AdminGrantCommand(change.subject.member.uid,UUID.randomUUID().toString(),change.expectedRevision,
            change.subject.member.role,change.active,change.permissions)
        val retained=available?.retained
        if(state==AdminPermissionSaveState.Unconfirmed && retained!=null){
            if(retained.copy(mutationId=candidate.mutationId)==candidate)requestSave(retained)
            // A different retained command requires recovery from the list,
            // not substitution of the user's newly edited intent.
            else { draft=null;state=AdminPermissionSaveState.Editing;refresh() }
        }else requestSave(candidate)
    }
    fun back(){
        if(busy)return
        if(reviewing){ reviewing=false;return }
        val current=draft
        if(current==null){outerBack();return}
        if(current.dirty&&state==AdminPermissionSaveState.Editing){discard=true;return}
        draft=null
        state=AdminPermissionSaveState.Editing
        if(allowed)scope.launch {readCurrent()}
    }
    val preview=rememberShopLocalBackPreview(enabled=draft!=null||reviewing||busy,onBack=::back)
    CompositionLocalProvider(LocalShopRouteBack provides ::back) {
        Box(Modifier.fillMaxSize().shopBackPreview(preview)) {
            val selected=draft
            if(selected!=null&&reviewing&&allowed)AdminPermissionRevocationContent(access,selected,
                onConfirm=::save,onBack={reviewing=false})
            else if(selected!=null)AdminPermissionsEditorContent(access,selected,state,
                onChange={draft=it},onSave=::save,onReviewRevocation={reviewing=true},onRefresh=::refresh,
                onDismissConflict={draft=null;state=AdminPermissionSaveState.Editing;refresh()})
            else AdminPermissionsListContent(access,available?.members?.map { it.toSubject() },approvalHubAvailable,
                available?.verifiedPendingCount,busy,failed,onRefresh=::refresh,onOpen={ subject ->
                    draft=AdminPermissionDraft.open(access,subject,available?.revisionlessTransitionVerified==true)
                    state=AdminPermissionSaveState.Editing
                },onApprovalHub=onApprovalHub,revisionlessTransitionVerified=available?.revisionlessTransitionVerified==true,
                unconfirmed=available?.retained!=null,onRetryUnconfirmed={available?.retained?.let(::requestSave)})
        }
    }
    if(discard&&allowed)AlertDialog(onDismissRequest={discard=false},
        title={Text(stringResource(R.string.iam_discard_title))},
        text={Text(stringResource(R.string.iam_discard_body))},
        confirmButton={TextButton(onClick={discard=false;draft=null;state=AdminPermissionSaveState.Editing}){Text(stringResource(R.string.iam_discard))}},
        dismissButton={TextButton(onClick={discard=false}){Text(stringResource(R.string.iam_keep_editing))}})
}
