package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.BuildConfig
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

internal class PrimaryCheckoutFailure(val reason: String) : IOException(reason)

internal fun interface PrimaryCheckoutTransport {
    suspend fun call(action: String, data: JSONObject): JSONObject
}

internal data class PrimaryAuthorityStatus(
    val state: String,
    val primaryInstallationId: String?,
    val authorityEpoch: Long?,
    val lastConfirmedSequence: Long?,
)

internal data class PrimaryStockConfirmation(val operationId: String, val sequence: Long, val payloadSha256: String)

private val fingerprint = Regex("[a-f0-9]{64}")
private val identifier = Regex("[A-Za-z0-9_-]{1,128}")
private val states = setOf("unconfigured", "preparing", "active", "draining", "retired", "recovery-required")
private fun JSONObject.exact(vararg keys: String) {
    require(this.keys().asSequence().toSet() == keys.toSet())
}
private fun JSONObject.strictString(key: String): String = get(key) as? String ?: error("invalid-authority-response")
private fun JSONObject.strictLong(key: String): Long {
    val v = get(key)
    require(v is Int || v is Long)
    return (v as Number).toLong().also { require(it in 0..9_007_199_254_740_991L) }
}
internal fun PrimaryCheckoutScope.json(): JSONObject {
    validate()
    return JSONObject().put("projectId", projectId).put("shopId", shopId).put("datasetId", datasetId)
        .put("liveEpoch", liveEpoch).put("checkoutFence", checkoutFence)
}
private fun JSONObject.scope(): PrimaryCheckoutScope {
    exact("projectId", "shopId", "datasetId", "liveEpoch", "checkoutFence")
    return PrimaryCheckoutScope(strictString("projectId"), strictString("shopId"), strictString("datasetId"),
        strictString("liveEpoch"), strictLong("checkoutFence")).also { it.validate() }
}
private fun JSONObject.status(): PrimaryAuthorityStatus {
    exact("state", "primaryInstallationId", "authorityEpoch", "lastConfirmedSequence")
    val state = strictString("state")
    require(state in states)
    if (state == "unconfigured") {
        require(isNull("primaryInstallationId") && isNull("authorityEpoch") && isNull("lastConfirmedSequence"))
        return PrimaryAuthorityStatus(state, null, null, null)
    }
    val installation = strictString("primaryInstallationId").also { require(fingerprint.matches(it)) }
    val epoch = strictLong("authorityEpoch").also { require(it > 0) }
    return PrimaryAuthorityStatus(state, installation, epoch, strictLong("lastConfirmedSequence"))
}

/** Inactive enrollment, activation and ordered sale client.
 * Device key creation happens only after explicit enrollment intent.
 */
internal class PrimaryCheckoutClient(
    internal val scope: PrimaryCheckoutScope,
    internal val actorUid: String,
    private val transport: PrimaryCheckoutTransport,
) {
    init {
        scope.validate()
        require(identifier.matches(actorUid))
    }

    fun lostRecovery(): PrimaryLostRecoveryClient = PrimaryLostRecoveryClient(scope, transport)

    suspend fun status(): PrimaryAuthorityStatus =
        transport.call("AuthorityStatus", JSONObject().put("scope", scope.json())).status()

    /** Bounded read-only follower sync. Members do not need Checkout permission
     * to keep their local catalog stock current. */
    suspend fun projectionPage(authorityEpoch: Long, afterSequence: Long, limit: Int = 20): PrimaryProjectionPage {
        require(authorityEpoch in 1..9_007_199_254_740_991L && afterSequence in 0..9_007_199_254_740_991L && limit in 1..20)
        val response = transport.call("ProjectionPage", JSONObject().put("scope", scope.json())
            .put("authorityEpoch", authorityEpoch).put("afterSequence", afterSequence).put("limit", limit))
        return PrimaryProjectionPage.read(response, scope, authorityEpoch, afterSequence, limit)
    }

    /** Fresh follower bootstrap: stable ID cursor and fixed starting
     * sequence, with no need to replay all historical openings and sales. */
    suspend fun stockSnapshotPage(authorityEpoch: Long, snapshotSequence: Long?, afterProductId: String?,
        limit: Int = 200): PrimaryStockSnapshotPage {
        require(authorityEpoch in 1..9_007_199_254_740_991L && limit in 1..200 &&
            (snapshotSequence == null) == (afterProductId == null))
        val response = transport.call("StockSnapshotPage", JSONObject().put("scope", scope.json())
            .put("authorityEpoch", authorityEpoch).put("snapshotSequence", snapshotSequence ?: JSONObject.NULL)
            .put("afterProductId", afterProductId ?: JSONObject.NULL).put("limit", limit))
        return PrimaryStockSnapshotPage.read(response, scope, authorityEpoch, snapshotSequence, afterProductId, limit)
    }

    /** History is independently scoped to the current verified member. */
    suspend fun historyPage(authorityEpoch: Long, afterSequence: Long, audienceKey: String?,
        limit: Int = 20): PrimaryHistoryPage {
        require(authorityEpoch in 1..9_007_199_254_740_991L && afterSequence in 0..9_007_199_254_740_991L &&
            limit in 1..20 && (if (audienceKey == null) afterSequence == 0L else fingerprint.matches(audienceKey)))
        val response = transport.call("HistoryPage", JSONObject().put("scope", scope.json())
            .put("authorityEpoch", authorityEpoch).put("afterSequence", afterSequence)
            .put("audienceKey", audienceKey ?: JSONObject.NULL).put("limit", limit))
        return PrimaryHistoryPage.read(response, scope, authorityEpoch, afterSequence, audienceKey, limit)
    }

    suspend fun enroll(device: PrimaryCheckoutDeviceSigner): String {
        val key = device.publicIdentity
        val reply = transport.call("BeginEnrollment", JSONObject().put("scope", scope.json())
            .put("publicKeySpki", key.spkiBase64Url))
        reply.exact("challengeId", "scope", "actorUid", "installationId", "nonce", "expiresAt")
        val challenge = PrimaryEnrollmentChallenge(reply.strictString("challengeId"), reply.getJSONObject("scope").scope(),
            reply.strictString("actorUid"), reply.strictString("installationId"), reply.strictString("nonce"),
            reply.strictLong("expiresAt"))
        require(challenge.scope == scope && challenge.actorUid == actorUid && challenge.installationId == key.installationId)
        val confirmed = transport.call("FinishEnrollment", JSONObject().put("scope", scope.json())
            .put("challengeId", challenge.challengeId).put("signature", device.signEnrollment(challenge)))
        confirmed.exact("installationId")
        return confirmed.strictString("installationId").also { require(it == key.installationId) }
    }

    /** Begin does not enable checkout. The exact returned challenge and local
     * baseline must be durably recorded before signing FinishActivation. */
    suspend fun beginActivation(device: PrimaryCheckoutDeviceSigner, expected: PrimaryAuthorityStatus): PrimaryActivationChallenge {
        val installation = device.publicIdentity.installationId
        val epoch = requireNotNull(expected.authorityEpoch)
        val baseline = requireNotNull(expected.lastConfirmedSequence)
        require(expected.state == "preparing" && expected.primaryInstallationId == installation && epoch > 0L &&
            (epoch != 1L || baseline == 0L))
        val reply = transport.call("BeginActivation", JSONObject().put("scope", scope.json()))
        reply.exact("challengeId", "scope", "actorUid", "installationId", "authorityEpoch", "baselineSequence",
            "publicRevision", "privateRevision", "audienceKey", "nonce", "expiresAt")
        val challenge = PrimaryActivationChallenge(reply.strictString("challengeId"), reply.getJSONObject("scope").scope(),
            reply.strictString("actorUid"), reply.strictString("installationId"), reply.strictLong("authorityEpoch"),
            reply.strictLong("baselineSequence"), reply.strictLong("publicRevision"), reply.strictLong("privateRevision"),
            reply.strictString("audienceKey"), reply.strictString("nonce"), reply.strictLong("expiresAt"))
        challenge.canonicalBytes()
        require(challenge.scope == scope && challenge.actorUid == actorUid && challenge.installationId == installation &&
            challenge.authorityEpoch == epoch && challenge.baselineSequence == baseline)
        return challenge
    }

    suspend fun finishActivation(device: PrimaryCheckoutDeviceSigner, challenge: PrimaryActivationChallenge): PrimaryAuthorityStatus {
        challenge.canonicalBytes()
        val installation = device.publicIdentity.installationId
        require(challenge.scope == scope && challenge.actorUid == actorUid && challenge.installationId == installation)
        return transport.call("FinishActivation", JSONObject().put("scope", scope.json())
            .put("challengeId", challenge.challengeId).put("signature", device.signActivation(challenge))).status().also {
            require(it.state == "active" && it.primaryInstallationId == installation &&
                it.authorityEpoch == challenge.authorityEpoch && it.lastConfirmedSequence == challenge.baselineSequence)
        }
    }

    suspend fun requestDrain(status: PrimaryAuthorityStatus): PrimaryAuthorityStatus {
        require(status.state in setOf("active", "draining"))
        val epoch = requireNotNull(status.authorityEpoch)
        val installation = requireNotNull(status.primaryInstallationId)
        val confirmed = requireNotNull(status.lastConfirmedSequence)
        return transport.call("RequestDrain", JSONObject().put("scope", scope.json()).put("authorityEpoch", epoch)
            .put("installationId", installation)).status().also {
            require(it.state == "draining" && it.authorityEpoch == epoch && it.primaryInstallationId == installation &&
                requireNotNull(it.lastConfirmedSequence) >= confirmed)
        }
    }

    suspend fun beginSeal(device: PrimaryCheckoutDeviceSigner): PrimarySealChallenge {
        val reply = transport.call("BeginSeal", JSONObject().put("scope", scope.json()))
        reply.exact("scope", "drainId", "actorUid", "installationId", "authorityEpoch", "lastConfirmedSequence")
        val challenge = PrimarySealChallenge(reply.getJSONObject("scope").scope(), reply.strictString("drainId"),
            reply.strictString("actorUid"), reply.strictString("installationId"), reply.strictLong("authorityEpoch"),
            reply.strictLong("lastConfirmedSequence"))
        challenge.canonicalBytes()
        require(challenge.scope == scope && challenge.actorUid == actorUid && challenge.installationId == device.publicIdentity.installationId)
        return challenge
    }

    /** Local coordinator must first persist the matching seal, so a failed
     * network result cannot reopen offline checkout. */
    suspend fun finishSeal(device: PrimaryCheckoutDeviceSigner, challenge: PrimarySealChallenge): PrimaryAuthorityStatus {
        challenge.canonicalBytes()
        require(challenge.scope == scope && challenge.actorUid == actorUid && challenge.installationId == device.publicIdentity.installationId)
        val body = JSONObject().put("scope", scope.json()).put("drainId", challenge.drainId).put("actorUid", challenge.actorUid)
            .put("installationId", challenge.installationId).put("authorityEpoch", challenge.authorityEpoch)
            .put("lastConfirmedSequence", challenge.lastConfirmedSequence)
        return transport.call("FinishSeal", JSONObject().put("scope", scope.json()).put("challenge", body)
            .put("signature", device.signSeal(challenge))).status().also {
            require(it.state == "retired" && it.authorityEpoch == challenge.authorityEpoch &&
                it.primaryInstallationId == challenge.installationId && it.lastConfirmedSequence == challenge.lastConfirmedSequence)
        }
    }

    /** Publish the exact signed journal bytes; a lost response must retry this
     * original operation. Never sign modified receipt bytes or acknowledge a
     * mismatched outcome. */
    suspend fun publishStockOperation(kind: String, proof: PrimaryStockProof, payload: String, signature: String): PrimaryStockConfirmation {
        require(kind in setOf("sale", "arrival", "correction", "catalog-stock"))
        val limit = primaryStockPayloadLimit(kind)
        proof.canonicalBytes()
        require(proof.scope == scope && proof.actorUid == actorUid)
        val bytes = payload.encodeToByteArray()
        require(bytes.size in 1..limit && MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) } == proof.payloadSha256)
        require(signature.isNotBlank() && signature.length <= 144)
        val envelope = JSONObject().put("purpose", "publish-stock").put("scope", scope.json())
            .put("authorityEpoch", proof.authorityEpoch).put("installationId", proof.installationId)
            .put("actorUid", proof.actorUid).put("operationId", proof.operationId).put("sequence", proof.sequence)
            .put("payloadSha256", proof.payloadSha256)
        val reply = transport.call(when (kind) { "sale" -> "PublishSale"; "catalog-stock" -> "PublishCatalog"; else -> "PublishMovement" }, JSONObject().put("envelope", envelope)
            .put("payload", payload).put("signature", signature))
        reply.exact("outcome", "operationId", "sequence", "payloadSha256")
        val confirmation = PrimaryStockConfirmation(reply.strictString("operationId"), reply.strictLong("sequence"),
            reply.strictString("payloadSha256"))
        require(reply.strictString("outcome") == "confirmed" && confirmation.operationId == proof.operationId &&
            confirmation.sequence == proof.sequence && confirmation.payloadSha256 == proof.payloadSha256)
        return confirmation
    }

    suspend fun prepare(installationId: String): PrimaryAuthorityStatus {
        require(fingerprint.matches(installationId))
        return transport.call("PrepareAuthority", JSONObject().put("scope", scope.json())
            .put("installationId", installationId)).status().also {
            require(it.state == "preparing" && it.primaryInstallationId == installationId)
        }
    }
}

internal data class PrimaryLostRecoveryStatus(
    val recoveryId: String, val authorityEpoch: Long, val state: String,
    val lastConfirmedSequence: Long, val countedProducts: Long, val resolvedRequests: Long,
    val scanPhase: String?, val verifiedStock: Long, val verifiedCatalog: Long,
    val missingProductIds: List<String> = emptyList(),
)
internal data class PrimaryLostCountProduct(val productId: String, val title: String, val onHand: Long,
    val archived: Boolean, val deleted: Boolean, val countedQuantity: Long?, val countVersion: Long?)
internal data class PrimaryLostCountPage(val products: List<PrimaryLostCountProduct>, val nextProductId: String?, val done: Boolean)
internal data class PrimaryLostCountInput(val productId: String, val quantity: Long, val requestId: String, val expectedCountVersion: Long?)
internal data class PrimaryLostCountResult(val productId: String, val quantity: Long, val version: Long, val resultRevision: Long)
internal data class PrimaryLostCountConfirmation(val counts: List<PrimaryLostCountResult>, val lastConfirmedSequence: Long, val countedProducts: Long)
internal data class PrimaryLostRequestsResolution(val resolved: Int, val done: Boolean)
private val recoveryUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private fun JSONObject.recoveryUuid(key: String) = strictString(key).also { require(recoveryUuid.matches(it)) }
private fun JSONObject.recoveryNullableUuid(key: String) = if (isNull(key)) null else recoveryUuid(key)
private fun JSONObject.recoveryQuantity(key: String): Long =
    strictString(key).also { require(it.matches(Regex("0|[1-9][0-9]{0,18}"))) }.toLong().also { require(it >= 0) }
private fun JSONObject.recoveryBoolean(key: String): Boolean = get(key) as? Boolean ?: error("invalid-recovery-response")
private fun JSONObject.recoveryStatus(epoch: Long, recoveryId: String?, verification: Boolean = false): PrimaryLostRecoveryStatus {
    val keys = arrayOf("state", "recoveryId", "authorityEpoch", "lastConfirmedSequence", "countedProducts",
        "resolvedRequests", "scanPhase", "verifiedStock", "verifiedCatalog")
    exact(*(if (verification) keys + "missingProductIds" else keys))
    val id = recoveryUuid("recoveryId")
    val state = strictString("state")
    val scan = if (isNull("scanPhase")) null else strictString("scanPhase")
    val count = strictLong("countedProducts")
    val stock = strictLong("verifiedStock")
    val catalog = strictLong("verifiedCatalog")
    require(strictLong("authorityEpoch") == epoch && (recoveryId == null || recoveryId == id))
    require(stock <= count && catalog <= count)
    when (state) {
        "counting" -> require(scan == null && stock == 0L && catalog == 0L)
        "verifying" -> require(scan in setOf("stock", "catalog"))
        "retired" -> require(scan == "complete" && stock == count && catalog == count)
        else -> error("invalid-recovery-state")
    }
    val missing = if (verification) getJSONArray("missingProductIds").let { arr ->
        require(arr.length() <= 100)
        List(arr.length()) { i -> (arr.get(i) as? String ?: error("invalid-product-id")).also { require(recoveryUuid.matches(it)) } }
    } else emptyList()
    require(missing.distinct().size == missing.size && (missing.isEmpty() || state == "counting"))
    return PrimaryLostRecoveryStatus(id, epoch, state, strictLong("lastConfirmedSequence"), count,
        strictLong("resolvedRequests"), scan, stock, catalog, missing)
}

/** Admin-only recovery wire. No device or UI code can infer successful sales
 * from a lost phone or promote a replacement before the server's coverage proof. */
internal class PrimaryLostRecoveryClient(private val scope: PrimaryCheckoutScope, private val transport: PrimaryCheckoutTransport) {
    private fun request(recovery: PrimaryLostRecoveryStatus): JSONObject {
        require(recoveryUuid.matches(recovery.recoveryId) && recovery.authorityEpoch in 1..9_007_199_254_740_991L)
        return JSONObject().put("scope", scope.json()).put("authorityEpoch", recovery.authorityEpoch)
            .put("recoveryId", recovery.recoveryId)
    }
    suspend fun declareLost(authority: PrimaryAuthorityStatus, physicalRetirementAcknowledged: Boolean,
        unsyncedSalesAcknowledged: Boolean): PrimaryLostRecoveryStatus {
        require(authority.state in setOf("active", "draining", "recovery-required") &&
            physicalRetirementAcknowledged && unsyncedSalesAcknowledged)
        val epoch = requireNotNull(authority.authorityEpoch)
        val installation = requireNotNull(authority.primaryInstallationId)
        require(epoch > 0 && fingerprint.matches(installation))
        return transport.call("DeclareLost", JSONObject().put("scope", scope.json()).put("authorityEpoch", epoch)
            .put("installationId", installation).put("physicalRetirementAcknowledged", true)
            .put("unsyncedSalesAcknowledged", true)).recoveryStatus(epoch, null).also {
                require(it.lastConfirmedSequence >= requireNotNull(authority.lastConfirmedSequence))
            }
    }
    /** Resume an Admin's durable workflow after process death without repeating the declaration. */
    suspend fun discover(authority: PrimaryAuthorityStatus): PrimaryLostRecoveryStatus {
        require(authority.state in setOf("recovery-required", "retired"))
        val epoch = requireNotNull(authority.authorityEpoch)
        return transport.call("LostRecoveryStatus", JSONObject().put("scope", scope.json())
            .put("authorityEpoch", epoch).put("recoveryId", JSONObject.NULL)).recoveryStatus(epoch, null)
    }
    suspend fun status(recovery: PrimaryLostRecoveryStatus) =
        transport.call("LostRecoveryStatus", request(recovery)).recoveryStatus(recovery.authorityEpoch, recovery.recoveryId)
    suspend fun resolveRequests(recovery: PrimaryLostRecoveryStatus): PrimaryLostRequestsResolution {
        require(recovery.state == "counting")
        val result = transport.call("ResolveLostRequests", request(recovery))
        result.exact("resolved", "done")
        return PrimaryLostRequestsResolution(result.strictLong("resolved").also { require(it <= 40) }.toInt(), result.recoveryBoolean("done"))
    }
    suspend fun countPage(recovery: PrimaryLostRecoveryStatus, afterProductId: String?, limit: Int = 100): PrimaryLostCountPage {
        require(recovery.state in setOf("counting", "verifying") && limit in 1..100 &&
            (afterProductId == null || recoveryUuid.matches(afterProductId)))
        val result = transport.call("LostCountPage", request(recovery).put("afterProductId", afterProductId ?: JSONObject.NULL).put("limit", limit))
        result.exact("products", "nextProductId", "done")
        val products = result.getJSONArray("products")
        require(products.length() <= limit)
        var previous = afterProductId
        val parsed = List(products.length()) { i ->
            val row = products.getJSONObject(i)
            row.exact("productId", "title", "onHand", "archived", "deleted", "countedQuantity", "countVersion")
            val id = row.recoveryUuid("productId")
            require(previous?.let { id > it } != false)
            previous = id
            val quantity = if (row.isNull("countedQuantity")) null else row.recoveryQuantity("countedQuantity")
            val version = if (row.isNull("countVersion")) null else row.strictLong("countVersion").also { require(it > 0) }
            val onHand = row.recoveryQuantity("onHand")
            val archived = row.recoveryBoolean("archived")
            val deleted = row.recoveryBoolean("deleted")
            require((quantity == null) == (version == null) && (quantity == null || quantity == onHand))
            require(!archived || onHand == 0L)
            PrimaryLostCountProduct(id, row.strictString("title"), onHand, archived, deleted, quantity, version)
        }
        val next = result.recoveryNullableUuid("nextProductId")
        val done = result.recoveryBoolean("done")
        require(next == previous && (done || parsed.size == limit))
        return PrimaryLostCountPage(parsed, next, done)
    }
    suspend fun recordCounts(recovery: PrimaryLostRecoveryStatus, inputs: List<PrimaryLostCountInput>): PrimaryLostCountConfirmation {
        require(recovery.state == "counting" && inputs.size in 1..40 && inputs.map { it.productId }.distinct().size == inputs.size &&
            inputs.map { it.requestId }.distinct().size == inputs.size)
        val counts = org.json.JSONArray()
        for (input in inputs) {
            require(recoveryUuid.matches(input.productId) && recoveryUuid.matches(input.requestId) && input.quantity >= 0 &&
                (input.expectedCountVersion == null || input.expectedCountVersion in 1..9_007_199_254_740_990L))
            counts.put(JSONObject().put("productId", input.productId).put("quantity", input.quantity.toString())
                .put("requestId", input.requestId).put("expectedCountVersion", input.expectedCountVersion ?: JSONObject.NULL))
        }
        val result = transport.call("RecordLostCounts", request(recovery).put("counts", counts))
        result.exact("counts", "lastConfirmedSequence", "countedProducts")
        val sequence = result.strictLong("lastConfirmedSequence")
        val rows = result.getJSONArray("counts")
        require(rows.length() == inputs.size)
        val parsed = List(rows.length()) { i ->
            val input = inputs[i]
            val row = rows.getJSONObject(i)
            row.exact("productId", "quantity", "version", "resultRevision")
            val confirmed = PrimaryLostCountResult(row.recoveryUuid("productId"), row.recoveryQuantity("quantity"),
                row.strictLong("version"), row.strictLong("resultRevision"))
            require(confirmed.productId == input.productId && confirmed.quantity == input.quantity &&
                confirmed.version == (input.expectedCountVersion ?: 0L) + 1L && confirmed.resultRevision in 1..sequence)
            confirmed
        }
        return PrimaryLostCountConfirmation(parsed, sequence, result.strictLong("countedProducts"))
    }
    suspend fun beginVerification(recovery: PrimaryLostRecoveryStatus) =
        transport.call("BeginLostVerification", request(recovery)).recoveryStatus(recovery.authorityEpoch, recovery.recoveryId)
    suspend fun verifyPage(recovery: PrimaryLostRecoveryStatus) =
        transport.call("VerifyLostPage", request(recovery)).recoveryStatus(recovery.authorityEpoch, recovery.recoveryId, true)
}

private val checkoutCallableHttp = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .callTimeout(45, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .build()

internal const val PRIMARY_SALE_PAYLOAD_LIMIT_BYTES = 480_000
internal const val PRIMARY_MOVEMENT_PAYLOAD_LIMIT_BYTES = 12_000
internal const val PRIMARY_CATALOG_PAYLOAD_LIMIT_BYTES = 120_000
internal fun primaryStockPayloadLimit(kind: String): Int = when (kind) {
    "sale" -> PRIMARY_SALE_PAYLOAD_LIMIT_BYTES
    "catalog-stock" -> PRIMARY_CATALOG_PAYLOAD_LIMIT_BYTES
    "arrival", "correction" -> PRIMARY_MOVEMENT_PAYLOAD_LIMIT_BYTES
    else -> error("Unknown primary stock operation")
}
private const val PRIMARY_CALLABLE_LIMIT_BYTES = 16_384
private const val PRIMARY_SALE_REQUEST_LIMIT_BYTES = 1_048_576
private val checkoutActions = setOf("BeginEnrollment", "FinishEnrollment", "PrepareAuthority", "AuthorityStatus",
    "BeginActivation", "FinishActivation", "RequestDrain", "BeginSeal", "FinishSeal", "DeclareLost", "LostRecoveryStatus", "ResolveLostRequests", "RecordLostCounts", "LostCountPage", "BeginLostVerification", "VerifyLostPage", "PublishSale", "PublishMovement", "PublishCatalog", "SecondaryRequest", "SecondaryStockRequest", "ProjectionPage", "StockSnapshotPage", "HistoryPage")
private val checkoutReasons = setOf("authority-denied", "authority-session-changed", "authority-baseline-not-empty", "authority-drain-pending", "invalid-authority-request", "authority-catalog-waiting", "retry")
internal enum class SignedCallableFamily(val prefix: String) {
    PrimaryCheckout("primaryCheckout"), ApprovalHub("approvalHub"),
}
private val approvalActions = setOf("Create", "CreateShopAccess", "CreatePermissionChange", "Decision", "Cancel", "Detail", "List", "BindNotificationBegin", "BindNotificationFinish")
private val approvalReasons = setOf("approval-invalid", "approval-denied", "approval-stale", "approval-conflict", "approval-expired", "retry")


/** The endpoint is derived from trusted project configuration, not from a
 * request or response. Plain HTTP is only available to the exact debug demo project.
 * No production app composition wires this client during Phase 2.
 */
internal class PrimaryCheckoutHttpTransport(
    private val auth: FirebaseAuth,
    private val actorUid: String,
    projectId: String,
    emulatorPort: Int? = null,
    private val family: SignedCallableFamily = SignedCallableFamily.PrimaryCheckout,
) : PrimaryCheckoutTransport {
    private val base: String

    init {
        require(projectId.matches(Regex("[a-z0-9-]{1,128}")) && identifier.matches(actorUid))
        // Approval source remains inactive outside its explicitly guarded local harness.
        if (family == SignedCallableFamily.ApprovalHub) require(
            BuildConfig.BUILD_TYPE == "debug" &&
                ((projectId == "demo-bikepart-permissions" && emulatorPort == 8387) ||
                    (BuildConfig.PRIMARY_CHECKOUT_RUNTIME && projectId == "demo-bikepart-ci" && emulatorPort == 5001)),
        )
        base = if (emulatorPort != null) {
            require(BuildConfig.BUILD_TYPE == "debug" && ((projectId == "demo-bikepart-permissions" && emulatorPort in 1..65535) ||
                (projectId == "demo-bikepart-ci" && emulatorPort == 5001)))
            "http://127.0.0.1:$emulatorPort/$projectId/asia-south2/${family.prefix}"
        } else {
            require((BuildConfig.CONNECTED_STAGING && projectId == "bikepart-staging-97") ||
                (BuildConfig.BUILD_TYPE == "release" && projectId == "bikepart-e0528"))
            "https://asia-south2-$projectId.cloudfunctions.net/primaryCheckout"
        }
    }

    override suspend fun call(action: String, data: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        require(action in if (family == SignedCallableFamily.ApprovalHub) approvalActions else checkoutActions)
        val actor = auth.currentUser?.takeIf { it.uid == actorUid } ?: throw PrimaryCheckoutFailure("authority-denied")
        val token = actor.getIdToken(false).awaitResult().token ?: throw PrimaryCheckoutFailure("authority-denied")
        if (auth.currentUser !== actor) throw PrimaryCheckoutFailure("authority-session-changed")
        val payload = JSONObject().put("data", data).toString().encodeToByteArray()
        val limit = when (action) {
            "PublishSale" -> PRIMARY_SALE_REQUEST_LIMIT_BYTES
            "PublishMovement" -> 32_768
            "PublishCatalog" -> 262_144
            "SecondaryRequest" -> 192_000
            "SecondaryStockRequest" -> 262_144
            else -> PRIMARY_CALLABLE_LIMIT_BYTES
        }
        require(payload.size <= limit)
        val request = Request.Builder().url(base + action).header("Authorization", "Bearer $token")
            .post(payload.toRequestBody("application/json".toMediaType())).build()
        val call = checkoutCallableHttp.newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(PrimaryCheckoutFailure("retry"))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            val body = it.body ?: throw PrimaryCheckoutFailure("retry")
                            // A confirmed secondary result carries the original signed receipt
                            // (up to 480 KB, escaped inside JSON); all other replies stay small.
                            val responseLimit = when {
                                family == SignedCallableFamily.ApprovalHub && action == "List" -> 262_144
                                action in setOf("SecondaryRequest", "ProjectionPage", "StockSnapshotPage", "HistoryPage", "LostCountPage") -> 1_048_576
                                action == "SecondaryStockRequest" -> 64_000
                                else -> PRIMARY_CALLABLE_LIMIT_BYTES
                            }
                            if (body.contentLength() > responseLimit) throw PrimaryCheckoutFailure("retry")
                            val bytes = body.byteStream().readNBytes(responseLimit + 1)
                            if (bytes.size > responseLimit) throw PrimaryCheckoutFailure("retry")
                            if (auth.currentUser !== actor) throw PrimaryCheckoutFailure("authority-session-changed")
                            val json = JSONObject(bytes.decodeToString())
                            if (!it.isSuccessful) {
                                val reason = json.optJSONObject("error")?.optString("message")
                                throw PrimaryCheckoutFailure(reason?.takeIf { reason -> reason in if (family == SignedCallableFamily.ApprovalHub) approvalReasons else checkoutReasons } ?: "retry")
                            }
                            json.exact("result")
                            json.getJSONObject("result")
                        }
                        if (continuation.isActive) continuation.resume(result)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(
                            if (e is PrimaryCheckoutFailure) e else PrimaryCheckoutFailure("retry"),
                        )
                    }
                }
            })
        }
    }
}
