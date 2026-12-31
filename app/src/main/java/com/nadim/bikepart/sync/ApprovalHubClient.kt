package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.canonicalLiveJson
import org.json.JSONArray
import org.json.JSONObject

private val approvalUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private val approvalUid = Regex("[A-Za-z0-9_-]{1,128}")
private val approvalInstallation = Regex("[a-f0-9]{64}")
private const val APPROVAL_MAX_INTEGER = 9_007_199_254_740_991L

// Match Node String.trim() after validating the original bounded text.
private fun approvalText(value: String, max: Int, required: Boolean = false): String {
    require(value.length <= max && value.none { it.code in 0..31 || it.code in 127..159 ||
        it.code in 0x202a..0x202e || it.code in 0x2066..0x2069 })
    val trimmed = value.trim { it == ' ' || it == '\u00a0' || it == '\u1680' || it.code in 0x2000..0x200a ||
        it.code in 0x2028..0x2029 || it == '\u202f' || it == '\u205f' || it == '\u3000' || it == '\ufeff' }
    require(!required || trimmed.isNotEmpty())
    return trimmed
}

internal fun normalizePermissionChangeReason(value: String): String = approvalText(value, 500)

internal enum class PrimaryDeviceApprovalKind(val wireName: String) {
    Selection("PRIMARY_DEVICE_SELECTION"), Replacement("PRIMARY_DEVICE_REPLACEMENT")
}
internal data class PrimarySelectionPrior(val state: String, val authorityEpoch: Long?, val installationId: String?) {
    fun validate(target: String, kind: PrimaryDeviceApprovalKind) {
        if (kind == PrimaryDeviceApprovalKind.Selection && state == "unconfigured") require(authorityEpoch == null && installationId == null)
        else require(state == (if (kind == PrimaryDeviceApprovalKind.Replacement) "active" else "retired") &&
            authorityEpoch != null && authorityEpoch in 1..APPROVAL_MAX_INTEGER && installationId != null &&
            approvalInstallation.matches(installationId) && installationId != target)
    }
    fun json() = JSONObject().put("state", state).put("authorityEpoch", authorityEpoch ?: JSONObject.NULL)
        .put("installationId", installationId ?: JSONObject.NULL)
}
internal data class PrimarySelectionApprovalRequest(
    val requestId: String,
    val scope: PrimaryCheckoutScope,
    val installationId: String,
    val deviceLabel: String,
    val prior: PrimarySelectionPrior,
    val reason: String,
    val kind: PrimaryDeviceApprovalKind = PrimaryDeviceApprovalKind.Selection,
) {
    fun normalized(): PrimarySelectionApprovalRequest {
        scope.validate()
        require(approvalUuid.matches(requestId) && approvalInstallation.matches(installationId))
        prior.validate(installationId, kind)
        return copy(deviceLabel = approvalText(deviceLabel, 80, required = true), reason = approvalText(reason, 500))
    }
    fun json(): JSONObject = normalized().let { r ->
        JSONObject().put("requestId", r.requestId).put("type", r.kind.wireName).put("policyVersion", 1)
            .put("scope", r.scope.json()).put("target", JSONObject().put("installationId", r.installationId)
                .put("deviceLabel", r.deviceLabel).put("prior", r.prior.json())).put("reason", r.reason)
    }
    /** Same domain-separated array and escaping as approvalCreateProofBytes. */
    fun canonicalBytes(actorUid: String): ByteArray {
        require(approvalUid.matches(actorUid))
        val r = normalized()
        val values = JSONArray().put("bikepart-approval-create-v1").put(actorUid).put(r.requestId)
            .put(r.kind.wireName).put(1).put(r.scope.projectId).put(r.scope.shopId)
            .put(r.scope.datasetId).put(r.scope.liveEpoch).put(r.scope.checkoutFence).put(r.installationId)
            .put(r.deviceLabel).put(r.prior.state).put(r.prior.authorityEpoch ?: JSONObject.NULL)
            .put(r.prior.installationId ?: JSONObject.NULL).put(r.reason)
        return canonicalLiveJson(values).encodeToByteArray()
    }
}
internal data class ApprovalEffect(val state: String, val primaryState: String? = null, val authorityEpoch: Long? = null, val reason: String? = null)
internal data class ApprovalDecision(val byUid: String, val at: Long, val reason: String)
internal data class ApprovalRequesterDisplay(val name: String?, val role: String?)
internal data class ApprovalRecord(
    val request: PrimarySelectionApprovalRequest,
    val requesterUid: String,
    val status: String,
    val revision: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
    val decision: ApprovalDecision?,
    val effect: ApprovalEffect,
    val invalidatedReason: String?,
    val requesterDisplay: ApprovalRequesterDisplay? = null,
)
internal data class ApprovalCursor(val createdAt: Long, val requestId: String) {
    fun json(): JSONObject {
        require(createdAt in 0..APPROVAL_MAX_INTEGER && approvalUuid.matches(requestId))
        return JSONObject().put("createdAt", createdAt).put("requestId", requestId)
    }
}
internal data class ApprovalPage(val items: List<ApprovalRecord>, val next: ApprovalCursor?, val reviewAllowed: Boolean)

private fun JSONObject.approvalString(key: String): String = get(key) as? String ?: error("invalid-approval-response")
private fun JSONObject.approvalLong(key: String): Long = get(key).let {
    require(it is Int || it is Long)
    (it as Number).toLong().also { number -> require(number in 0..APPROVAL_MAX_INTEGER) }
}
private fun JSONObject.approvalExact(vararg keys: String) { require(this.keys().asSequence().toSet() == keys.toSet()) }
private fun JSONObject.approvalScope(): PrimaryCheckoutScope {
    approvalExact("projectId", "shopId", "datasetId", "liveEpoch", "checkoutFence")
    return PrimaryCheckoutScope(approvalString("projectId"), approvalString("shopId"), approvalString("datasetId"),
        approvalString("liveEpoch"), approvalLong("checkoutFence")).also { it.validate() }
}
/** Strict wire decoder also used for the private, durable submission intent. */
internal fun parsePrimarySelectionApprovalRequest(input: JSONObject): PrimarySelectionApprovalRequest {
    input.approvalExact("requestId", "type", "policyVersion", "scope", "target", "reason")
    val kind = PrimaryDeviceApprovalKind.entries.singleOrNull { it.wireName == input.approvalString("type") }
        ?: error("unknown device approval type")
    require(input.approvalLong("policyVersion") == 1L)
    val target = input.getJSONObject("target")
    target.approvalExact("installationId", "deviceLabel", "prior")
    val prior = target.getJSONObject("prior")
    prior.approvalExact("state", "authorityEpoch", "installationId")
    return PrimarySelectionApprovalRequest(input.approvalString("requestId"), input.getJSONObject("scope").approvalScope(),
        target.approvalString("installationId"), target.approvalString("deviceLabel"),
        PrimarySelectionPrior(prior.approvalString("state"),
            if (prior.isNull("authorityEpoch")) null else prior.approvalLong("authorityEpoch"),
            if (prior.isNull("installationId")) null else prior.approvalString("installationId")),
        input.approvalString("reason"), kind).normalized()
}

private fun JSONObject.approvalRecord(): ApprovalRecord {
    val required = setOf("schemaVersion", "requestId", "type", "policyVersion", "scope", "target", "reason",
        "requesterUid", "status", "revision", "createdAt", "updatedAt", "expiresAt", "decision", "effect")
    val fields = keys().asSequence().toSet()
    require(fields.containsAll(required) && fields.all { it in required || it in setOf("lastCommand", "invalidatedReason", "requesterDisplay") })
    require(approvalLong("schemaVersion") == 1L && approvalLong("policyVersion") == 1L)
    val request = parsePrimarySelectionApprovalRequest(JSONObject().put("requestId", get("requestId"))
        .put("type", get("type")).put("policyVersion", get("policyVersion")).put("scope", get("scope"))
        .put("target", get("target")).put("reason", get("reason")))
    val requester = approvalString("requesterUid").also { require(approvalUid.matches(it)) }
    val status = approvalString("status").also { require(it in setOf("PENDING", "APPROVED", "REJECTED", "CANCELLED", "EXPIRED", "INVALIDATED")) }
    val revision = approvalLong("revision").also { require(it >= 1) }
    val created = approvalLong("createdAt")
    val updated = approvalLong("updatedAt")
    val expires = approvalLong("expiresAt")
    require(updated >= created && expires > created)
    val decision = if (isNull("decision")) null else getJSONObject("decision").let {
        it.approvalExact("byUid", "at", "reason")
        ApprovalDecision(it.approvalString("byUid").also { uid -> require(approvalUid.matches(uid) && uid != requester) },
            it.approvalLong("at"), approvalText(it.approvalString("reason"), 500))
    }
    require((decision != null) == (status in setOf("APPROVED", "REJECTED")))
    val effectJson = getJSONObject("effect")
    val effect = when (val state = effectJson.approvalString("state")) {
        "NOT_STARTED", "EXECUTION_PENDING" -> {
            effectJson.approvalExact("state")
            ApprovalEffect(state)
        }
        "BLOCKED" -> {
            effectJson.approvalExact("state", "reason")
            ApprovalEffect(state, reason = effectJson.approvalString("reason").also {
                require(it in setOf("authority-baseline-not-empty", "authority-session-changed", "authority-denied"))
            })
        }
        "COMPLETED" -> {
            effectJson.approvalExact("state", "result")
            val result = effectJson.getJSONObject("result")
            result.approvalExact("kind", "state", "authorityEpoch")
            val replacement = request.kind == PrimaryDeviceApprovalKind.Replacement
            val expectedState = if (replacement) "draining" else "preparing"
            require(result.approvalString("kind") == (if (replacement) "PRIMARY_DRAIN_REQUESTED" else "PRIMARY_SELECTED") &&
                result.approvalString("state") == expectedState)
            val epoch = result.approvalLong("authorityEpoch").also {
                require(it > 0 && (!replacement || it == request.prior.authorityEpoch))
            }
            ApprovalEffect(state, expectedState, epoch)
        }
        else -> error("invalid-approval-effect")
    }
    require(if (status == "APPROVED") effect.state != "NOT_STARTED" else effect.state == "NOT_STARTED")
    val invalidation = if (has("invalidatedReason")) approvalString("invalidatedReason").also {
        require(status == "INVALIDATED" && it in setOf("scope-or-authority-changed", "requester-or-enrollment-revoked"))
    } else null
    val display = if (has("requesterDisplay")) getJSONObject("requesterDisplay").let {
        it.approvalExact("name", "role")
        ApprovalRequesterDisplay(
            if (it.isNull("name")) null else approvalText(it.approvalString("name"), 80, required = true),
            if (it.isNull("role")) null else it.approvalString("role").also { role -> require(role in setOf("admin", "owner", "staff")) },
        )
    } else null
    return ApprovalRecord(request, requester, status, revision, created, updated, expires, decision, effect, invalidation, display)
}

/** Typed local transport for the first approval policy. State and decision
 * never imply a verified local stock grant; PrimaryDeviceSetup still owns activation. */
internal class ApprovalHubClient(
    val scope: PrimaryCheckoutScope,
    private val actorUid: String,
    private val transport: PrimaryCheckoutTransport,
) {
    init { scope.validate(); require(approvalUid.matches(actorUid)) }
    fun notificationBindingClient() = ApprovalNotificationBindingClient(scope, actorUid, transport)
    private fun record(value: JSONObject): ApprovalRecord = value.approvalRecord().also {
        require(it.request.scope.projectId == scope.projectId && it.request.scope.shopId == scope.shopId)
    }
    suspend fun create(request: PrimarySelectionApprovalRequest, signer: PrimaryCheckoutDeviceSigner): ApprovalRecord {
        val normalized = request.normalized()
        require(normalized.scope == scope)
        val data = JSONObject().put("request", normalized.json()).put("signature", signer.signApproval(normalized, actorUid))
        return record(transport.call("Create", data)).also {
            require(it.request == normalized && it.requesterUid == actorUid)
        }
    }
    suspend fun review(requestId: String, expectedRevision: Long, decision: String, reason: String,
        expectedKind: PrimaryDeviceApprovalKind = PrimaryDeviceApprovalKind.Selection): ApprovalRecord {
        require(approvalUuid.matches(requestId) && expectedRevision in 1..APPROVAL_MAX_INTEGER &&
            decision in setOf("APPROVED", "REJECTED"))
        return record(transport.call("Decision", JSONObject().put("requestId", requestId)
            .put("expectedRevision", expectedRevision).put("decision", decision).put("reason", approvalText(reason, 500))))
            .also { require(it.request.kind == expectedKind && it.request.requestId == requestId && it.requesterUid != actorUid &&
                (it.decision == null || it.decision.byUid == actorUid)) }
    }
    suspend fun cancel(requestId: String, expectedRevision: Long,
        expectedKind: PrimaryDeviceApprovalKind = PrimaryDeviceApprovalKind.Selection): ApprovalRecord {
        require(approvalUuid.matches(requestId) && expectedRevision in 1..APPROVAL_MAX_INTEGER)
        return record(transport.call("Cancel", JSONObject().put("requestId", requestId).put("expectedRevision", expectedRevision)))
            .also { require(it.request.kind == expectedKind && it.request.requestId == requestId && it.requesterUid == actorUid) }
    }
    suspend fun detail(requestId: String): ApprovalRecord {
        require(approvalUuid.matches(requestId))
        return record(transport.call("Detail", JSONObject().put("requestId", requestId))).also { require(it.request.requestId == requestId) }
    }
    suspend fun createPermissionChange(requestId: String, permissionIds: Set<ShopPermission>, reason: String): PermissionChangeRecord {
        require(approvalUuid.matches(requestId) && permissionIds.isNotEmpty() && permissionIds.all { permission ->
            PermissionRegistry.permissions.any { it.id == permission.wireName && it.requestable && "admin" in it.grantedBy }
        })
        val normalized = approvalText(reason, 500)
        val data = JSONObject().put("requestId", requestId).put("permissionIds", JSONArray(permissionIds.map { it.wireName }.sorted())).put("reason", normalized)
        return permissionRecord(transport.call("CreatePermissionChange", data)).also {
            require(it.requestId == requestId && it.requesterUid == actorUid && it.scope == scope && it.permissionIds == permissionIds && it.reason == normalized)
        }
    }
    suspend fun reviewPermissionChange(requestId: String, expectedRevision: Long, approved: Boolean, reason: String): PermissionChangeRecord {
        require(approvalUuid.matches(requestId) && expectedRevision in 1..APPROVAL_MAX_INTEGER)
        return permissionRecord(transport.call("Decision", JSONObject().put("requestId", requestId).put("expectedRevision", expectedRevision)
            .put("decision", if (approved) "APPROVED" else "REJECTED").put("reason", approvalText(reason, 500)))).also {
            require(it.requestId == requestId && it.requesterUid != actorUid && it.revision > expectedRevision &&
                (it.decision == null || it.decision.byUid == actorUid))
            require(it.status in (if (approved) setOf("APPROVED", "INVALIDATED", "EXPIRED") else setOf("REJECTED", "INVALIDATED", "EXPIRED")))
        }
    }
    suspend fun cancelPermissionChange(requestId: String, expectedRevision: Long): PermissionChangeRecord {
        require(approvalUuid.matches(requestId) && expectedRevision in 1..APPROVAL_MAX_INTEGER)
        return permissionRecord(transport.call("Cancel", JSONObject().put("requestId", requestId).put("expectedRevision", expectedRevision))).also {
            require(it.requestId == requestId && it.requesterUid == actorUid && it.revision > expectedRevision && it.status in setOf("CANCELLED", "EXPIRED", "INVALIDATED"))
        }
    }
    private fun permissionRecord(value: JSONObject): PermissionChangeRecord = value.permissionChangeRecord().also {
        require(it.scope.projectId == scope.projectId && it.scope.shopId == scope.shopId)
    }
    private fun typedRecord(value: JSONObject): TypedApprovalEntry = when (value.approvalString("type")) {
        "PERMISSION_CHANGE" -> TypedApprovalEntry.PermissionChange(permissionRecord(value))
        "PRIMARY_DEVICE_SELECTION" -> TypedApprovalEntry.PrimarySelection(record(value))
        "PRIMARY_DEVICE_REPLACEMENT" -> TypedApprovalEntry.PrimaryReplacement(record(value))
        "SHOP_ACCESS" -> TypedApprovalEntry.ShopAccess(value.shopAccessApprovalRecord().also {
            require(it.scope.projectId == scope.projectId && it.scope.shopId == scope.shopId)
        })
        else -> error("unknown approval type")
    }
    suspend fun detailTyped(requestId: String): TypedApprovalEntry {
        require(approvalUuid.matches(requestId))
        return typedRecord(transport.call("Detail", JSONObject().put("requestId", requestId))).also { require(it.requestId == requestId) }
    }
    suspend fun reviewShopAccess(requestId: String, expectedRevision: Long, approved: Boolean, reason: String,
        grant: ShopAccessApprovalGrant?): ShopAccessReviewRecord {
        require(approvalUuid.matches(requestId) && expectedRevision in 1..APPROVAL_MAX_INTEGER && approved == (grant != null))
        val data = JSONObject().put("requestId", requestId).put("expectedRevision", expectedRevision)
            .put("decision", if (approved) "APPROVED" else "REJECTED").put("reason", approvalText(reason, 500))
        if (grant != null) data.put("grant", grant.json())
        val result = (typedRecord(transport.call("Decision", data)) as? TypedApprovalEntry.ShopAccess)?.record
            ?: error("wrong approval type")
        require(result.requestId == requestId && result.requesterUid != actorUid && result.revision > expectedRevision &&
            (result.decision == null || result.decision.byUid == actorUid))
        require(result.status in (if (approved) setOf("APPROVED", "EXPIRED", "INVALIDATED") else setOf("REJECTED", "EXPIRED", "INVALIDATED")))
        if (result.status == "APPROVED") require(result.grant == grant)
        return result
    }
    suspend fun cancelTyped(requestId: String, expectedRevision: Long): TypedApprovalEntry {
        require(approvalUuid.matches(requestId) && expectedRevision in 1..APPROVAL_MAX_INTEGER)
        return typedRecord(transport.call("Cancel", JSONObject().put("requestId", requestId).put("expectedRevision", expectedRevision)))
            .also { require(it.requestId == requestId && it.requesterUid == actorUid) }
    }
    suspend fun listTyped(mode: String, after: ApprovalCursor?, limit: Int): TypedApprovalPage {
        require(mode in setOf("my", "review") && limit in 1..50)
        val response = transport.call("List", JSONObject().put("mode", mode).put("after", after?.json() ?: JSONObject.NULL).put("limit", limit))
        response.approvalExact("items", "next", "reviewAllowed")
        val allowed = response.get("reviewAllowed") as? Boolean ?: error("invalid approval response")
        val items = response.getJSONArray("items")
        require(items.length() <= limit)
        val records = List(items.length()) { typedRecord(items.getJSONObject(it)) }
        require(records.map { it.requestId }.distinct().size == records.size && records.all {
            if (mode == "my") it.requesterUid == actorUid else it.requesterUid != actorUid
        })
        val next = if (response.isNull("next")) null else response.getJSONObject("next").let {
            it.approvalExact("createdAt", "requestId")
            ApprovalCursor(it.approvalLong("createdAt"), it.approvalString("requestId").also { id -> require(approvalUuid.matches(id)) })
        }
        require(next == null || next != after)
        require(mode != "review" || allowed || records.isEmpty())
        return TypedApprovalPage(records, next, allowed)
    }

    suspend fun list(mode: String, after: ApprovalCursor?, limit: Int): ApprovalPage {
        require(mode in setOf("my", "review") && limit in 1..50)
        val response = transport.call("List", JSONObject().put("mode", mode).put("after", after?.json() ?: JSONObject.NULL).put("limit", limit))
        response.approvalExact("items", "next", "reviewAllowed")
        val reviewAllowed = response.get("reviewAllowed") as? Boolean ?: error("invalid-approval-response")
        val items = response.getJSONArray("items")
        require(items.length() <= limit)
        val records = List(items.length()) { record(items.getJSONObject(it)) }.also { list ->
            require(list.map { it.request.requestId }.distinct().size == list.size)
            require(list.all { if (mode == "my") it.requesterUid == actorUid else it.requesterUid != actorUid })
        }
        val next = if (response.isNull("next")) null else response.getJSONObject("next").let {
            it.approvalExact("createdAt", "requestId")
            ApprovalCursor(it.approvalLong("createdAt"), it.approvalString("requestId").also { id -> require(approvalUuid.matches(id)) })
        }
        require(next == null || next != after)
        require(mode != "review" || reviewAllowed || records.isEmpty())
        return ApprovalPage(records, next, reviewAllowed)
    }
}

/** The pending applicant gets only its own status, never a shop scope,
 * membership grant, approver identity, device key or internal command receipts.
 * A completed result is not an access grant: refresh verified membership. */
internal data class PendingShopAccessApprovalStatus(
    val requestId: String,
    val reason: String,
    val status: String,
    val revision: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
    val decidedAt: Long?,
    val decisionReason: String?,
    val effectState: String,
)
internal data class PendingShopAccessApprovalPage(val items: List<PendingShopAccessApprovalStatus>, val next: ApprovalCursor?)

private fun JSONObject.pendingShopAccessApprovalStatus(): PendingShopAccessApprovalStatus {
    approvalExact("schemaVersion", "requestId", "type", "policyVersion", "reason", "status", "revision",
        "createdAt", "updatedAt", "expiresAt", "decision", "effect")
    require(approvalLong("schemaVersion") == 1L && approvalLong("policyVersion") == 1L && approvalString("type") == "SHOP_ACCESS")
    val id = approvalString("requestId").also { require(approvalUuid.matches(it)) }
    val reason = approvalText(approvalString("reason"), 500)
    val status = approvalString("status").also { require(it in setOf("PENDING", "APPROVED", "REJECTED", "CANCELLED", "EXPIRED", "INVALIDATED")) }
    val revision = approvalLong("revision").also { require(it >= 1) }
    val created = approvalLong("createdAt")
    val updated = approvalLong("updatedAt")
    val expires = approvalLong("expiresAt")
    require(updated >= created && expires > created)
    val decision = if (isNull("decision")) null else getJSONObject("decision").let {
        it.approvalExact("at", "reason")
        it.approvalLong("at").also { at -> require(at in created..updated) } to approvalText(it.approvalString("reason"), 500)
    }
    require((decision != null) == (status in setOf("APPROVED", "REJECTED")))
    val effect = getJSONObject("effect").let {
        it.approvalExact("state")
        it.approvalString("state")
    }
    require(if (status == "APPROVED") effect in setOf("EXECUTION_PENDING", "BLOCKED", "COMPLETED") else effect == "NOT_STARTED")
    return PendingShopAccessApprovalStatus(id, reason, status, revision, created, updated, expires,
        decision?.first, decision?.second, effect)
}

/** A bounded local create intent. No shop scope, requester identity or grant. */
internal data class PendingShopAccessIntent(val requestId: String, val reason: String) {
    fun normalized(): PendingShopAccessIntent {
        require(approvalUuid.matches(requestId))
        return copy(reason = approvalText(reason, 500))
    }
}

/** The pending-user API takes no scope or requester UID. The server derives
 * both from its own authenticated actor and active marker. It cannot review. */
internal class PendingShopAccessApprovalClient(private val transport: PrimaryCheckoutTransport) {
    /** Called only under the verified pending account guard. actorUid is the
     * local file owner, never sent to the server or used as authorization. */
    suspend fun submitRetained(actorUid: String, store: PendingShopAccessSubmissionStore,
        candidate: PendingShopAccessIntent): PendingShopAccessApprovalStatus {
        val retained = store.retain(actorUid, candidate)
        val result = create(retained.requestId, retained.reason)
        store.confirm(actorUid, PendingShopAccessIntent(result.requestId, result.reason))
        return result
    }

    suspend fun create(requestId: String, reason: String): PendingShopAccessApprovalStatus {
        val intent = PendingShopAccessIntent(requestId, reason).normalized()
        return transport.call("CreateShopAccess", JSONObject().put("requestId", intent.requestId).put("reason", intent.reason))
            .pendingShopAccessApprovalStatus().also { require(it.requestId == intent.requestId && it.reason == intent.reason) }
    }
    suspend fun detail(requestId: String): PendingShopAccessApprovalStatus {
        require(approvalUuid.matches(requestId))
        return transport.call("Detail", JSONObject().put("requestId", requestId)).pendingShopAccessApprovalStatus()
            .also { require(it.requestId == requestId) }
    }
    suspend fun cancel(requestId: String, expectedRevision: Long): PendingShopAccessApprovalStatus {
        require(approvalUuid.matches(requestId) && expectedRevision in 1..APPROVAL_MAX_INTEGER)
        return transport.call("Cancel", JSONObject().put("requestId", requestId).put("expectedRevision", expectedRevision))
            .pendingShopAccessApprovalStatus().also { require(it.requestId == requestId && it.revision > expectedRevision && it.status != "PENDING") }
    }
    suspend fun list(after: ApprovalCursor?, limit: Int): PendingShopAccessApprovalPage {
        require(limit in 1..50)
        val response = transport.call("List", JSONObject().put("mode", "my").put("after", after?.json() ?: JSONObject.NULL).put("limit", limit))
        response.approvalExact("items", "next", "reviewAllowed")
        require(response.get("reviewAllowed") == false)
        val items = response.getJSONArray("items")
        require(items.length() <= limit)
        val records = List(items.length()) { items.getJSONObject(it).pendingShopAccessApprovalStatus() }
        require(records.map { it.requestId }.distinct().size == records.size)
        val next = if (response.isNull("next")) null else response.getJSONObject("next").let {
            it.approvalExact("createdAt", "requestId")
            ApprovalCursor(it.approvalLong("createdAt"), it.approvalString("requestId").also { id -> require(approvalUuid.matches(id)) })
        }
        require(next == null || next != after)
        return PendingShopAccessApprovalPage(records, next)
    }
}

/** The reviewing Admin explicitly selects only the current grantable role and
 * exact permissions. This is not an authority token or membership writer. */
internal data class ShopAccessApprovalGrant(val role: ShopRole, val permissions: Set<ShopPermission>) {
    fun json(): JSONObject {
        require(role == ShopRole.Owner || role == ShopRole.Staff)
        return JSONObject().put("role", role.wireName).put("permissions", JSONArray(permissions.map { it.wireName }.sorted()))
    }
}
private fun JSONObject.shopAccessGrant(): ShopAccessApprovalGrant {
    approvalExact("role", "permissions")
    val role = ShopRole.entries.singleOrNull { it.wireName == approvalString("role") } ?: error("unknown role")
    require(role == ShopRole.Owner || role == ShopRole.Staff)
    val values = getJSONArray("permissions")
    require(values.length() <= ShopPermission.entries.size)
    val grants = List(values.length()) { index ->
        val value = values.get(index) as? String ?: error("invalid permission")
        ShopPermission.entries.singleOrNull { it.wireName == value } ?: error("unknown permission")
    }
    require(grants.distinct().size == grants.size)
    return ShopAccessApprovalGrant(role, grants.toSet())
}
internal data class ShopAccessReviewRecord(
    val requestId: String,
    val requesterUid: String,
    val scope: PrimaryCheckoutScope,
    val reason: String,
    val status: String,
    val revision: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
    val decision: ApprovalDecision?,
    val grant: ShopAccessApprovalGrant?,
    val effectState: String,
    val invalidatedReason: String?,
    val requesterDisplay: ApprovalRequesterDisplay?,
)
private fun JSONObject.shopAccessApprovalRecord(): ShopAccessReviewRecord {
    val required = setOf("schemaVersion", "requestId", "type", "policyVersion", "scope", "target", "reason",
        "requesterUid", "status", "revision", "createdAt", "updatedAt", "expiresAt", "decision", "effect")
    val fields = keys().asSequence().toSet()
    require(fields.containsAll(required) && fields.all { it in required || it in setOf("lastCommand", "invalidatedReason", "requesterDisplay") })
    require(approvalLong("schemaVersion") == 1L && approvalLong("policyVersion") == 1L && approvalString("type") == "SHOP_ACCESS")
    val id = approvalString("requestId").also { require(approvalUuid.matches(it)) }
    val requester = approvalString("requesterUid").also { require(approvalUid.matches(it)) }
    getJSONObject("target").apply { approvalExact("applicantUid"); require(approvalString("applicantUid") == requester) }
    val scope = getJSONObject("scope").approvalScope()
    val reason = approvalText(approvalString("reason"), 500)
    val status = approvalString("status").also { require(it in setOf("PENDING", "APPROVED", "REJECTED", "CANCELLED", "EXPIRED", "INVALIDATED")) }
    val revision = approvalLong("revision").also { require(it >= 1) }
    val created = approvalLong("createdAt"); val updated = approvalLong("updatedAt"); val expires = approvalLong("expiresAt")
    require(updated >= created && expires > created)
    var grant: ShopAccessApprovalGrant? = null
    val decision = if (isNull("decision")) null else getJSONObject("decision").let {
        if (status == "APPROVED") {
            it.approvalExact("byUid", "at", "reason", "grant"); grant = it.getJSONObject("grant").shopAccessGrant()
        } else it.approvalExact("byUid", "at", "reason")
        ApprovalDecision(it.approvalString("byUid").also { uid -> require(approvalUid.matches(uid) && uid != requester) },
            it.approvalLong("at").also { at -> require(at in created..updated) }, approvalText(it.approvalString("reason"), 500))
    }
    require((decision != null) == (status in setOf("APPROVED", "REJECTED")))
    val effect = getJSONObject("effect")
    val state = effect.approvalString("state")
    if (status == "APPROVED") {
        // Membership change and decision are one transaction, not a queued grant.
        effect.approvalExact("state", "result"); require(state == "COMPLETED")
        val result = effect.getJSONObject("result")
        result.approvalExact("kind", "role", "permissions"); require(result.approvalString("kind") == "SHOP_ACCESS_GRANTED")
        require(JSONObject().put("role", result.get("role")).put("permissions", result.get("permissions")).shopAccessGrant() == grant)
    } else { effect.approvalExact("state"); require(state == "NOT_STARTED") }
    val invalidation = if (has("invalidatedReason")) approvalString("invalidatedReason").also {
        require(status == "INVALIDATED" && it in setOf("scope-or-authority-changed", "requester-or-enrollment-revoked"))
    } else null
    val display = if (has("requesterDisplay")) getJSONObject("requesterDisplay").let {
        it.approvalExact("name", "role")
        ApprovalRequesterDisplay(if (it.isNull("name")) null else approvalText(it.approvalString("name"), 80, required = true),
            if (it.isNull("role")) null else it.approvalString("role").also { role -> require(role in setOf("admin", "owner", "staff")) })
    } else null
    return ShopAccessReviewRecord(id, requester, scope, reason, status, revision, created, updated, expires, decision, grant, state, invalidation, display)
}
internal data class PermissionChangeRecord(
    val requestId: String, val requesterUid: String, val scope: PrimaryCheckoutScope,
    val reason: String, val status: String, val revision: Long, val createdAt: Long, val updatedAt: Long, val expiresAt: Long,
    val decision: ApprovalDecision?, val role: ShopRole, val priorPermissions: Set<ShopPermission>, val permissionIds: Set<ShopPermission>,
    val expectedGrantRevision: Long, val resultGrantRevision: Long?, val effectState: String, val invalidatedReason: String?,
    val requesterDisplay: ApprovalRequesterDisplay?,
)
private fun JSONObject.permissionChangeRecord(): PermissionChangeRecord {
    val required = setOf("schemaVersion", "requestId", "type", "policyVersion", "scope", "target", "reason",
        "requesterUid", "status", "revision", "createdAt", "updatedAt", "expiresAt", "decision", "effect")
    val fields = keys().asSequence().toSet()
    require(fields.containsAll(required) && fields.all { it in required || it in setOf("lastCommand", "invalidatedReason", "requesterDisplay") })
    require(approvalLong("schemaVersion") == 1L && approvalLong("policyVersion") == 1L && approvalString("type") == "PERMISSION_CHANGE")
    val id = approvalString("requestId").also { require(approvalUuid.matches(it)) }
    val requester = approvalString("requesterUid").also { require(approvalUid.matches(it)) }
    val target = getJSONObject("target").apply { approvalExact("subjectUid", "role", "priorPermissions", "permissionIds", "expectedGrantRevision"); require(approvalString("subjectUid") == requester) }
    val prior = JSONObject().put("role", target.get("role")).put("permissions", target.get("priorPermissions")).shopAccessGrant()
    val delta = JSONObject().put("role", target.get("role")).put("permissions", target.get("permissionIds")).shopAccessGrant().permissions
    val expectedGrantRevision = target.approvalLong("expectedGrantRevision").also { require(it < APPROVAL_MAX_INTEGER) }
    require(delta.isNotEmpty() && delta.all { permission -> PermissionRegistry.permissions.any { it.id == permission.wireName && it.requestable && "admin" in it.grantedBy } &&
        !PermissionRegistry.allowsMembership(prior.role, prior.permissions, permission) })
    val scope = getJSONObject("scope").approvalScope()
    val reason = approvalText(approvalString("reason"), 500)
    val status = approvalString("status").also { require(it in setOf("PENDING", "APPROVED", "REJECTED", "CANCELLED", "EXPIRED", "INVALIDATED")) }
    val revision = approvalLong("revision").also { require(it >= 1) }
    val created = approvalLong("createdAt"); val updated = approvalLong("updatedAt"); val expires = approvalLong("expiresAt")
    require(updated >= created && expires > created)
    var resultGrantRevision: Long? = null
    val decision = if (isNull("decision")) null else getJSONObject("decision").let {
        it.approvalExact("byUid", "at", "reason")
        ApprovalDecision(it.approvalString("byUid").also { uid -> require(approvalUid.matches(uid) && uid != requester) },
            it.approvalLong("at").also { at -> require(at in created..updated) }, approvalText(it.approvalString("reason"), 500))
    }
    require((decision != null) == (status in setOf("APPROVED", "REJECTED")))
    val effect = getJSONObject("effect")
    val state = effect.approvalString("state")
    if (status == "APPROVED") {
        // Membership change and decision are one transaction, not a queued grant.
        effect.approvalExact("state", "result"); require(state == "COMPLETED")
        val result = effect.getJSONObject("result")
        result.approvalExact("kind", "role", "active", "permissions", "grantRevision")
        require(result.approvalString("kind") == "PERMISSION_GRANTED" && result.get("active") == true)
        resultGrantRevision = result.approvalLong("grantRevision").also { require(it == expectedGrantRevision + 1) }
        require(JSONObject().put("role", result.get("role")).put("permissions", result.get("permissions")).shopAccessGrant() ==
            ShopAccessApprovalGrant(prior.role, prior.permissions + delta))
    } else { effect.approvalExact("state"); require(state == "NOT_STARTED") }
    val invalidation = if (has("invalidatedReason")) approvalString("invalidatedReason").also {
        require(status == "INVALIDATED" && it in setOf("scope-or-authority-changed", "requester-or-enrollment-revoked"))
    } else null
    val display = if (has("requesterDisplay")) getJSONObject("requesterDisplay").let {
        it.approvalExact("name", "role")
        ApprovalRequesterDisplay(if (it.isNull("name")) null else approvalText(it.approvalString("name"), 80, required = true),
            if (it.isNull("role")) null else it.approvalString("role").also { role -> require(role in setOf("admin", "owner", "staff")) })
    } else null
    return PermissionChangeRecord(id, requester, scope, reason, status, revision, created, updated, expires, decision, prior.role, prior.permissions, delta, expectedGrantRevision, resultGrantRevision, state, invalidation, display)
}
internal sealed interface TypedApprovalEntry {
    val requestId: String
    val requesterUid: String
    val scope: PrimaryCheckoutScope
    val revision: Long
    data class PrimarySelection(val record: ApprovalRecord): TypedApprovalEntry {
        override val requestId get() = record.request.requestId
        override val requesterUid get() = record.requesterUid
        override val scope get() = record.request.scope
        override val revision get() = record.revision
    }
    data class PrimaryReplacement(val record: ApprovalRecord): TypedApprovalEntry {
        override val requestId get() = record.request.requestId
        override val requesterUid get() = record.requesterUid
        override val scope get() = record.request.scope
        override val revision get() = record.revision
    }
    data class PermissionChange(val record: PermissionChangeRecord): TypedApprovalEntry {
        override val requestId get() = record.requestId
        override val requesterUid get() = record.requesterUid
        override val scope get() = record.scope
        override val revision get() = record.revision
    }
    data class ShopAccess(val record: ShopAccessReviewRecord): TypedApprovalEntry {
        override val requestId get() = record.requestId
        override val requesterUid get() = record.requesterUid
        override val scope get() = record.scope
        override val revision get() = record.revision
    }
}
internal data class TypedApprovalPage(val items: List<TypedApprovalEntry>, val next: ApprovalCursor?, val reviewAllowed: Boolean)
