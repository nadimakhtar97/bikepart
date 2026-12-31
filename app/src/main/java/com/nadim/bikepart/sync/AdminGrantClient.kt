package com.nadim.bikepart.sync

import org.json.JSONArray
import org.json.JSONObject

private const val MAX_GRANT_REVISION = 9_007_199_254_740_991L
private val grantIdentifier = Regex("[A-Za-z0-9_-]{1,128}")
private val grantUuid = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
private val editableGrantRoles = setOf(ShopRole.Owner, ShopRole.Staff)

private fun JSONObject.grantExact(vararg fields: String) {
    require(keys().asSequence().toSet() == fields.toSet()) { "iam-grant-invalid" }
}
private fun JSONObject.grantString(field: String): String =
    get(field) as? String ?: error("iam-grant-invalid")
private fun JSONObject.grantBoolean(field: String): Boolean =
    get(field) as? Boolean ?: error("iam-grant-invalid")
private fun JSONObject.grantLong(field: String): Long {
    val value = get(field)
    require(value is Int || value is Long) { "iam-grant-invalid" }
    return (value as Number).toLong()
}
private fun JSONObject.grantRole(): ShopRole =
    editableGrantRoles.singleOrNull { it.wireName == grantString("role") } ?: error("iam-grant-invalid")
private fun JSONObject.grantPermissions(): Set<ShopPermission> {
    val values = get("permissions") as? JSONArray ?: error("iam-grant-invalid")
    require(values.length() <= ShopPermission.entries.size) { "iam-grant-invalid" }
    val names = (0 until values.length()).map { values.get(it) as? String ?: error("iam-grant-invalid") }
    require(names == names.sorted() && names.toSet().size == names.size) { "iam-grant-invalid" }
    return names.map { id -> ShopPermission.entries.singleOrNull { it.wireName == id } ?: error("iam-grant-invalid") }.toSet()
}

/** Local verified workspace binding for retaining a command. None of these
 * scope/actor values is supplied to the server by the callable command. */
internal data class AdminGrantContext(
    val projectId: String,
    val shopId: String,
    val actorUid: String,
    val datasetId: String,
    val liveEpoch: String,
    val revisionlessTransitionVerified: Boolean = false,
) {
    fun validate(command: AdminGrantCommand? = null) {
        require(projectId.matches(grantIdentifier) && shopId.matches(grantIdentifier) &&
            actorUid.matches(grantIdentifier) && datasetId.matches(grantUuid) && liveEpoch.matches(grantUuid))
        command?.let {
            it.validate()
            require(it.subjectUid != actorUid &&
                (it.expectedGrantRevision > 0 || revisionlessTransitionVerified)) { "iam-grant-denied" }
        }
    }

    fun json(): JSONObject {
        validate()
        return JSONObject().put("projectId",projectId).put("shopId",shopId).put("actorUid",actorUid)
            .put("datasetId",datasetId).put("liveEpoch",liveEpoch)
            .put("revisionlessTransitionVerified",revisionlessTransitionVerified)
    }
}

internal fun parseAdminGrantContext(data: JSONObject): AdminGrantContext {
    data.grantExact("projectId","shopId","actorUid","datasetId","liveEpoch","revisionlessTransitionVerified")
    return AdminGrantContext(data.grantString("projectId"),data.grantString("shopId"),data.grantString("actorUid"),
        data.grantString("datasetId"),data.grantString("liveEpoch"),data.grantBoolean("revisionlessTransitionVerified"))
        .also { it.validate() }
}

/** Exact DIRECT_EDIT command. The server derives actor/scope and checks the
 * current membership revision. Role is an expected current role, not a role promotion. */
internal data class AdminGrantCommand(
    val subjectUid: String,
    val mutationId: String,
    val expectedGrantRevision: Long,
    val role: ShopRole,
    val active: Boolean,
    val permissions: Set<ShopPermission>,
) {
    fun validate() {
        require(subjectUid.matches(grantIdentifier) && mutationId.matches(grantUuid) &&
            expectedGrantRevision in 0 until MAX_GRANT_REVISION && role in editableGrantRoles) { "iam-grant-invalid" }
    }
    fun normalized(): AdminGrantCommand = copy(permissions=permissions.toSet()).also { it.validate() }
    fun json(): JSONObject {
        validate()
        return JSONObject().put("subjectUid",subjectUid).put("mutationId",mutationId)
            .put("expectedGrantRevision",expectedGrantRevision).put("role",role.wireName).put("active",active)
            .put("permissions",JSONArray(permissions.map { it.wireName }.sorted()))
    }
}

internal fun parseAdminGrantCommand(data: JSONObject): AdminGrantCommand {
    data.grantExact("subjectUid","mutationId","expectedGrantRevision","role","active","permissions")
    return AdminGrantCommand(data.grantString("subjectUid"),data.grantString("mutationId"),
        data.grantLong("expectedGrantRevision"),data.grantRole(),data.grantBoolean("active"),
        data.grantPermissions()).also { it.validate() }
}

internal data class AdminGrantConfirmation(val command: AdminGrantCommand,val grantRevision: Long)

/** Future fixed server endpoint injected by the verified workspace host.
 * This candidate deliberately has no active callable or direct Firestore fallback. */
internal fun interface AdminGrantTransport {
    suspend fun update(data: JSONObject): JSONObject
}

internal class AdminGrantClient(private val context: AdminGrantContext,private val transport: AdminGrantTransport) {
    suspend fun update(command: AdminGrantCommand): AdminGrantConfirmation {
        val exact=command.normalized()
        context.validate(exact)
        val response=transport.update(exact.json())
        response.grantExact("role","active","permissions","grantRevision")
        val revision=response.grantLong("grantRevision")
        require(revision == exact.expectedGrantRevision+1 &&
            response.grantRole()==exact.role && response.grantBoolean("active")==exact.active &&
            response.grantPermissions()==exact.permissions) { "iam-grant-invalid-response" }
        return AdminGrantConfirmation(exact,revision)
    }
}
