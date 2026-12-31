package com.nadim.bikepart.sync

import com.google.firebase.firestore.DocumentSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val MAX_ADMIN_MEMBER_REVISION=9_007_199_254_740_991L
private val adminMemberUid=Regex("[A-Za-z0-9_-]{1,128}")

internal data class AdminGrantMemberProjection(val member: ShopMember,val grantRevision: Long?)

/** New editor must not use the old lenient membership parser that drops
 * unknown/duplicate grant IDs. A malformed record prevents a verified edit;
 * missing revision zero is explicit transition only, never a cached guess. */
internal fun parseAdminGrantMember(uid: String,data: Map<String,Any?>,revisionlessTransitionVerified: Boolean): AdminGrantMemberProjection? {
    if(!uid.matches(adminMemberUid))return null
    val active=data["active"] as? Boolean ?: return null
    val role=ShopRole.entries.singleOrNull { it.wireName==data["role"] } ?: return null
    val raw=data["permissions"] as? List<*> ?: return null
    if(raw.size>ShopPermission.entries.size || raw.toSet().size!=raw.size)return null
    val permissions=raw.map { id ->
        ShopPermission.entries.singleOrNull { it.wireName==id } ?: return null
    }.toSet()
    val editable=role==ShopRole.Owner || role==ShopRole.Staff
    val revision=if(!editable)null else when(val value=data["grantRevision"]){
        is Long -> value.takeIf { it in 1 until MAX_ADMIN_MEMBER_REVISION }
        is Int -> value.toLong().takeIf { it in 1 until MAX_ADMIN_MEMBER_REVISION }
        null -> 0L.takeIf { !data.containsKey("grantRevision") && revisionlessTransitionVerified }
        else -> null
    }
    return AdminGrantMemberProjection(
        ShopMember(uid,active,role,permissions,
            displayName=(data["displayName"] as? String)?.takeIf { it.length in 1..80 }),
        revision)
}

internal fun projectVerifiedAdminGrantMember(document: DocumentSnapshot,revisionlessTransitionVerified: Boolean): AdminGrantMemberProjection? {
    if(!document.exists() || document.metadata.isFromCache || document.metadata.hasPendingWrites())return null
    return document.data?.let { parseAdminGrantMember(document.id,it,revisionlessTransitionVerified) }
}

internal data class AdminGrantWorkspaceSnapshot(
    val members: List<AdminGrantMemberProjection>,
    val retained: AdminGrantCommand?,
    val revisionlessTransitionVerified: Boolean,
    val verifiedPendingCount: Int? = null,
)

internal data class AdminGrantSessionBinding(
    val context: AdminGrantContext,
    val client: AdminGrantClient,
    val listMembers: suspend () -> List<AdminGrantMemberProjection>,
    val readMember: suspend (String) -> AdminGrantMemberProjection?,
)

internal sealed interface AdminGrantSubmissionOutcome {
    data class Saved(val member: AdminGrantMemberProjection): AdminGrantSubmissionOutcome
    /** Exact server-proven rejection. No write by this operation. */
    data object Conflict: AdminGrantSubmissionOutcome
    /** Confirmed write, but current authoritative read is unavailable or has
     * advanced since the receipt; do not claim Saved or silently reapply. */
    data object RefreshRequired: AdminGrantSubmissionOutcome
    /** Durable retained command remains the only allowed retry. */
    data object Unconfirmed: AdminGrantSubmissionOutcome
}

/** Workspace-owned submission controller. Retain before send, verify exact
 * result, then independently reread current authoritative subject. No old
 * direct Firestore writer exists here. The host supplies current Admin and
 * access-revision fences and a Source.SERVER member reader. */
internal class AdminGrantWorkspace(
    private val context: AdminGrantContext,
    private val client: AdminGrantClient,
    private val intents: AdminGrantIntentStore,
    private val isCurrentVerifiedContext: () -> Boolean,
    private val readMember: suspend (String) -> AdminGrantMemberProjection?,
    private val listMembers: suspend () -> List<AdminGrantMemberProjection> = { error("iam-grant-list-unavailable") },
) {
    private val mutex=Mutex()
    fun retained(): AdminGrantCommand? {
        require(isCurrentVerifiedContext()) { "iam-grant-context-changed" }
        return intents.read(context)
    }

    suspend fun snapshot(): AdminGrantWorkspaceSnapshot = mutex.withLock {
        check(isCurrentVerifiedContext()) { "iam-grant-context-changed" }
        val members=listMembers()
        check(isCurrentVerifiedContext() && members.map { it.member.uid }.toSet().size==members.size)
        val pending=intents.read(context)
        check(isCurrentVerifiedContext())
        AdminGrantWorkspaceSnapshot(members,pending,context.revisionlessTransitionVerified)
    }

    suspend fun submit(candidate: AdminGrantCommand): AdminGrantSubmissionOutcome = mutex.withLock {
        if(!isCurrentVerifiedContext())return@withLock AdminGrantSubmissionOutcome.Unconfirmed
        val exact=try { intents.retain(context,candidate) }
        catch(error: Exception){
            if(error is CancellationException)throw error
            return@withLock AdminGrantSubmissionOutcome.Unconfirmed
        }
        if(!isCurrentVerifiedContext())return@withLock AdminGrantSubmissionOutcome.Unconfirmed
        val confirmation=try { client.update(exact) }
        catch(error: Exception){
            if(error is CancellationException)throw error
            if(error is AdminGrantTransportFailure && error.verifiedServerResponse && isCurrentVerifiedContext()){
                val retired=runCatching { intents.confirmRejected(context,exact,error.reason) }.getOrDefault(false)
                if(retired)return@withLock AdminGrantSubmissionOutcome.Conflict
            }
            return@withLock AdminGrantSubmissionOutcome.Unconfirmed
        }
        if(!isCurrentVerifiedContext())return@withLock AdminGrantSubmissionOutcome.Unconfirmed
        val retired=runCatching { intents.confirm(context,confirmation) }.getOrDefault(false)
        if(!retired)return@withLock AdminGrantSubmissionOutcome.Unconfirmed
        if(!isCurrentVerifiedContext())return@withLock AdminGrantSubmissionOutcome.RefreshRequired
        val current=try { readMember(exact.subjectUid) }
        catch(error: Exception){
            if(error is CancellationException)throw error
            null
        }
        if(!isCurrentVerifiedContext() || current==null ||
            current.member.uid!=exact.subjectUid || current.member.role!=exact.role ||
            current.member.active!=exact.active || current.member.permissions!=exact.permissions ||
            current.grantRevision!=confirmation.grantRevision)
            return@withLock AdminGrantSubmissionOutcome.RefreshRequired
        AdminGrantSubmissionOutcome.Saved(current)
    }
}
