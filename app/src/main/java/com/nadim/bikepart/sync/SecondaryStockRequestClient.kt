package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.CorrectionKind
import java.util.UUID
import org.json.JSONObject

private val stockRequestHash = Regex("[a-f0-9]{64}")
private val stockRequestActor = Regex("[A-Za-z0-9_-]{1,128}")
internal val catalogLifecycleRequestKinds = setOf("archive", "delete", "restore")
private val stockRequestKinds = setOf("arrival", "correction", "opening") + catalogLifecycleRequestKinds
internal fun stockRequestPermission(kind: String): ShopPermission = when (kind) {
    "arrival" -> ShopPermission.ReceiveStock
    "correction" -> ShopPermission.CorrectStock
    "opening", in catalogLifecycleRequestKinds -> ShopPermission.EditProducts
    else -> error("Unknown stock request kind")
}
internal fun ShopMembership.allowsStockRequest(kind: String): Boolean =
    kind in stockRequestKinds && allows(stockRequestPermission(kind)) && (kind != "restore" || role == ShopRole.Admin)
private val stockRequestStates = setOf("pending", "claimed", "confirmed", "cancelled", "rejected")
private val stockRejectionReasons = setOf("stock-changed", "insufficient-stock", "product-unavailable", "permission-denied")
private const val STOCK_REQUEST_MAX_WIRE = 9_007_199_254_740_991L
internal const val SECONDARY_STOCK_PAYLOAD_LIMIT = 12_000
private const val SECONDARY_OPENING_PAYLOAD_LIMIT = 120_000

private fun stockId(value: String) = require(UUID.fromString(value).toString() == value)
private fun JSONObject.stockString(key: String): String = get(key) as? String ?: error("invalid-stock-request")
private fun JSONObject.stockDecimal(key: String): Long = stockString(key).let { text ->
    require(text.matches(Regex("0|[1-9][0-9]*")))
    text.toLong()
}
private fun JSONObject.stockWireLong(key: String): Long {
    val raw = get(key)
    require(raw is Int || raw is Long)
    return (raw as Number).toLong().also { require(it in 1..STOCK_REQUEST_MAX_WIRE) }
}
private fun JSONObject.stockKeys(required: Set<String>, optional: Set<String> = emptySet()) {
    val actual = keys().asSequence().toSet()
    require(actual.containsAll(required) && actual.all { it in required || it in optional })
}

/** Immutable intent, independent of current stock. A correction explicitly
 * records the balance reviewed by its origin; the primary must not replay a
 * stale count over a later sale. */
internal sealed interface SecondaryStockIntent {
    val operationId: String
    val productId: String
    val quantity: Long
    val kind: String

    data class CostStamp(val editedAtMillis: Long, val counter: Long) {
        init { require(editedAtMillis >= 0 && counter >= 0) }
    }

    data class Arrival(override val operationId: String, override val productId: String,
        override val quantity: Long, val unitCostRupees: Long? = null,
        val costStamp: CostStamp? = null) : SecondaryStockIntent {
        override val kind = "arrival"
        init {
            stockId(operationId); stockId(productId); require(quantity > 0)
            unitCostRupees?.let { require(it >= 0); Math.multiplyExact(quantity, it) }
            require(costStamp == null || unitCostRupees != null)
        }
    }

    data class Correction(override val operationId: String, override val productId: String,
        override val quantity: Long, val expectedBalance: Long, val correctionKind: CorrectionKind,
        val reason: String) : SecondaryStockIntent {
        override val kind = "correction"
        init {
            stockId(operationId); stockId(productId)
            require(quantity >= 0 && expectedBalance >= 0 && reason.isNotEmpty() && reason.trim() == reason &&
                reason.encodeToByteArray().size <= 4096 && '\u0000' !in reason)
            require(correctionKind == CorrectionKind.PhysicalCount || quantity in 1..expectedBalance)
        }
    }

    data class Lifecycle(override val operationId: String, override val productId: String,
        override val kind: String) : SecondaryStockIntent {
        override val quantity = 0L
        init { stockId(operationId); stockId(productId); require(kind in catalogLifecycleRequestKinds) }
    }

    data class Opening(override val operationId: String, override val productId: String,
        val catalogPayload: String, val unitCostRupees: Long? = null) : SecondaryStockIntent {
        val catalog = SecondaryOpeningCatalog.read(catalogPayload)
        override val kind = "opening"
        override val quantity = catalog.quantity
        init {
            stockId(operationId)
            require(productId == operationId && catalog.operationId == operationId)
            unitCostRupees?.let { require(it >= 0); Math.multiplyExact(quantity, it) }
        }
    }

    fun privateUnitCost(): Long? = when (this) {
        is Arrival -> unitCostRupees
        is Opening -> unitCostRupees
        else -> null
    }

    /** Compare reviewed business input on retry; the durable origin stamp is
     * generated once and never rebuilt from a form. */
    fun withoutCostStamp(): SecondaryStockIntent = when (this) {
        is Arrival -> copy(costStamp = null)
        is Correction, is Lifecycle, is Opening -> this
    }

    fun payload(): String = JSONObject().put("schemaVersion", 1).put("kind", kind).put("operationId", operationId)
        .put("productId", productId).also { body ->
            if (this is Arrival || this is Correction) body.put("quantity", quantity.toString())
            when (this) {
                is Arrival -> {
                    unitCostRupees?.let { body.put("unitCostRupees", it.toString()) }
                    costStamp?.let { body.put("costStamp", JSONObject().put("editedAtMillis", it.editedAtMillis.toString())
                        .put("counter", it.counter.toString())) }
                }
                is Correction -> body.put("expectedBalance", expectedBalance.toString())
                    .put("correctionKind", correctionKind.name).put("reason", reason)
                is Lifecycle -> Unit
                is Opening -> {
                    body.put("catalog", JSONObject(catalogPayload))
                    unitCostRupees?.let { body.put("unitCostRupees", it.toString()) }
                }
            }
        }.toString().also { require(it.encodeToByteArray().size in 1..if (this is Opening) SECONDARY_OPENING_PAYLOAD_LIMIT else SECONDARY_STOCK_PAYLOAD_LIMIT) }

    companion object {
        fun read(raw: String): SecondaryStockIntent {
            require(raw.encodeToByteArray().size in 1..SECONDARY_OPENING_PAYLOAD_LIMIT)
            val body = JSONObject(raw)
            val identity = setOf("schemaVersion", "kind", "operationId", "productId")
            require(body.get("schemaVersion") == 1)
            val id = body.stockString("operationId")
            val product = body.stockString("productId")
            val kind = body.stockString("kind")
            if (kind == "opening") {
                body.stockKeys(identity + "catalog", setOf("unitCostRupees"))
                return Opening(id, product, SecondaryOpeningCatalog.canonical(body.getJSONObject("catalog")).payload,
                    if (body.has("unitCostRupees")) body.stockDecimal("unitCostRupees") else null)
            }
            require(raw.encodeToByteArray().size <= SECONDARY_STOCK_PAYLOAD_LIMIT)
            if (kind in catalogLifecycleRequestKinds) {
                body.stockKeys(identity)
                return Lifecycle(id, product, kind)
            }
            val common = identity + "quantity"
            val quantity = body.stockDecimal("quantity")
            return when (kind) {
                "arrival" -> {
                    body.stockKeys(common, setOf("unitCostRupees", "costStamp"))
                    val stamp = if (body.has("costStamp")) body.getJSONObject("costStamp").let {
                        it.stockKeys(setOf("editedAtMillis", "counter"))
                        CostStamp(it.stockDecimal("editedAtMillis"), it.stockDecimal("counter"))
                    } else null
                    Arrival(id, product, quantity, if (body.has("unitCostRupees")) body.stockDecimal("unitCostRupees") else null, stamp)
                }
                "correction" -> {
                    body.stockKeys(common + setOf("expectedBalance", "correctionKind", "reason"))
                    Correction(id, product, quantity, body.stockDecimal("expectedBalance"),
                        CorrectionKind.valueOf(body.stockString("correctionKind")), body.stockString("reason"))
                }
                else -> error("invalid-stock-request")
            }
        }
    }
}

internal data class SecondaryStockSummary(val requestId: String, val kind: String, val state: String,
    val authorityEpoch: Long, val payloadSha256: String, val rejectionReason: String? = null)

/** Raw intent is revealed only to an authorized, selected executor after a
 * durable claim. Confirmation is evidence, never a replacement stock head. */
internal data class SecondaryStockReply(val summary: SecondaryStockSummary, val rawPayload: String? = null,
    val intent: SecondaryStockIntent? = null, val requesterUid: String? = null, val originInstallationId: String? = null,
    val confirmation: PrimaryStockConfirmation? = null, val executionPayloadSha256: String? = null)

internal class SecondaryStockRequestClient(val scope: PrimaryCheckoutScope, val actorUid: String,
    private val transport: PrimaryCheckoutTransport) {
    private suspend fun command(device: PrimaryCheckoutDeviceSigner, epoch: Long, action: String,
        id: String, payload: String = ""): JSONObject {
        require(payload.encodeToByteArray().size <= SECONDARY_OPENING_PAYLOAD_LIMIT)
        val proof = SecondaryStockRequestProof(action, scope, epoch, device.publicIdentity.installationId,
            actorUid, id, secondaryPayloadHash(payload))
        val envelope = JSONObject().put("action", action).put("scope", scope.json()).put("authorityEpoch", epoch)
            .put("installationId", proof.installationId).put("actorUid", actorUid).put("requestId", id)
            .put("payloadSha256", proof.payloadSha256)
        return transport.call("SecondaryStockRequest", JSONObject().put("envelope", envelope).put("payload", payload)
            .put("signature", device.signSecondaryStockRequest(proof)))
    }

    private fun parse(body: JSONObject, epoch: Long, expectedId: String? = null, expectedKind: String? = null,
        expectedHash: String? = null, allowPayload: Boolean = false): SecondaryStockReply {
        body.stockKeys(setOf("requestId", "kind", "state", "authorityEpoch", "payloadSha256"),
            setOf("rejectionReason", "payload", "requesterUid", "originInstallationId", "confirmation", "executionPayloadSha256"))
        val id = body.stockString("requestId").also(::stockId)
        val kind = body.stockString("kind").also { require(it in stockRequestKinds) }
        val state = body.stockString("state").also { require(it in stockRequestStates) }
        val hash = body.stockString("payloadSha256").also { require(stockRequestHash.matches(it)) }
        require(body.stockWireLong("authorityEpoch") == epoch && (expectedId == null || expectedId == id) &&
            (expectedKind == null || expectedKind == kind) && (expectedHash == null || expectedHash == hash))
        val reason = if (body.has("rejectionReason")) body.stockString("rejectionReason") else null
        require((state == "rejected") == (reason != null) && (reason == null || reason in stockRejectionReasons || reason in setOf("never-admitted", "primary-lost-review")))
        val raw = if (body.has("payload")) body.stockString("payload") else null
        val requester = if (body.has("requesterUid")) body.stockString("requesterUid") else null
        val origin = if (body.has("originInstallationId")) body.stockString("originInstallationId") else null
        require((raw == null) == (requester == null) && (raw == null) == (origin == null))
        val executionHash = if (body.has("executionPayloadSha256")) body.stockString("executionPayloadSha256").also {
            require(raw != null && kind in setOf("arrival", "opening") && stockRequestHash.matches(it) && it != hash)
        } else null
        val intent = raw?.let {
            require(allowPayload && state == "claimed" && secondaryPayloadHash(it) == (executionHash ?: hash) &&
                stockRequestActor.matches(requireNotNull(requester)) && stockRequestHash.matches(requireNotNull(origin)))
            SecondaryStockIntent.read(it).also { intent ->
                require(intent.operationId == id && intent.kind == kind)
                require(intent.privateUnitCost() == null)
            }
        }
        val confirmation = if (body.has("confirmation")) body.getJSONObject("confirmation").let {
            it.stockKeys(setOf("operationId", "sequence", "payloadSha256"))
            require(it.stockString("operationId") == id)
            PrimaryStockConfirmation(id, it.stockWireLong("sequence"), it.stockString("payloadSha256").also { hash ->
                require(stockRequestHash.matches(hash))
            })
        } else null
        require((state == "confirmed") == (confirmation != null))
        return SecondaryStockReply(SecondaryStockSummary(id, kind, state, epoch, hash, reason), raw, intent,
            requester, origin, confirmation, executionHash)
    }

    suspend fun submit(device: PrimaryCheckoutDeviceSigner, epoch: Long, intent: SecondaryStockIntent): SecondaryStockReply {
        val raw = intent.payload()
        return submitExact(device, epoch, intent.operationId, intent.kind, raw)
    }

    /** Persisted retries must use the original bytes, not rebuild a form. */
    suspend fun submitExact(device: PrimaryCheckoutDeviceSigner, epoch: Long, id: String, kind: String,
        raw: String): SecondaryStockReply {
        val intent = SecondaryStockIntent.read(raw)
        require(intent.operationId == id && intent.kind == kind)
        return parse(command(device, epoch, "submit", id, raw), epoch, id, kind, secondaryPayloadHash(raw))
    }

    suspend fun status(device: PrimaryCheckoutDeviceSigner, summary: SecondaryStockSummary, asPrimary: Boolean = false): SecondaryStockReply =
        transition(device, summary, "status", allowPayload = asPrimary).also {
            if (asPrimary && it.summary.state == "claimed") require(it.rawPayload != null)
        }

    suspend fun historicalStatus(device: PrimaryCheckoutDeviceSigner, summary: SecondaryStockSummary,
        exactPayload: String? = null): SecondaryStockReply {
        if (exactPayload != null) require(secondaryPayloadHash(exactPayload) == summary.payloadSha256 &&
            SecondaryStockIntent.read(exactPayload).operationId == summary.requestId)
        return transition(device, summary, "status", exactPayload.orEmpty())
    }

    suspend fun claim(device: PrimaryCheckoutDeviceSigner, summary: SecondaryStockSummary): SecondaryStockReply =
        transition(device, summary, "claim", allowPayload = true).also {
            require(it.summary.state == "rejected" || (it.summary.state == "claimed" && it.rawPayload != null))
        }

    suspend fun cancel(device: PrimaryCheckoutDeviceSigner, summary: SecondaryStockSummary): SecondaryStockReply =
        transition(device, summary, "cancel").also { require(it.summary.state == "cancelled") }

    suspend fun reject(device: PrimaryCheckoutDeviceSigner, summary: SecondaryStockSummary, reason: String): SecondaryStockReply {
        require(reason in stockRejectionReasons)
        return transition(device, summary, "reject", reason).also {
            require(it.summary.state == "rejected" && it.summary.rejectionReason == reason)
        }
    }

    private suspend fun transition(device: PrimaryCheckoutDeviceSigner, summary: SecondaryStockSummary, action: String,
        payload: String = "", allowPayload: Boolean = false): SecondaryStockReply =
        parse(command(device, summary.authorityEpoch, action, summary.requestId, payload), summary.authorityEpoch,
            summary.requestId, summary.kind, summary.payloadSha256, allowPayload)

    suspend fun list(device: PrimaryCheckoutDeviceSigner, epoch: Long): List<SecondaryStockSummary> {
        val body = command(device, epoch, "list", UUID.randomUUID().toString())
        body.stockKeys(setOf("requests"))
        val rows = body.getJSONArray("requests")
        require(rows.length() in 0..20)
        return (0 until rows.length()).map { i -> parse(rows.getJSONObject(i), epoch).summary.also {
            require(it.state in setOf("pending", "claimed"))
        } }.also { rows -> require(rows.map { it.requestId }.distinct().size == rows.size) }
    }
}
