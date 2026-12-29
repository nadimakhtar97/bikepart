package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.canonicalLiveJson
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

private val requestHash = Regex("[a-f0-9]{64}")
private val requestActor = Regex("[A-Za-z0-9_-]{1,128}")
private val requestStates = setOf("pending", "claimed", "confirmed", "cancelled", "rejected")
private val rejectionReasons = setOf("insufficient-stock", "product-unavailable", "cart-already-sold", "cart-changed", "permission-denied")
internal const val SECONDARY_REQUEST_PAYLOAD_LIMIT = 64_000

internal fun secondaryPayloadHash(payload: String): String = MessageDigest.getInstance("SHA-256")
    .digest(payload.encodeToByteArray()).joinToString("") { "%02x".format(it) }

private fun requireRequestId(id: String) = require(UUID.fromString(id).toString() == id)
private fun JSONObject.string(key: String): String = get(key) as? String ?: error("invalid-secondary-request")
private fun JSONObject.decimal(key: String): Long = string(key).let { text ->
    require(text.matches(Regex("0|[1-9][0-9]*")))
    text.toLong()
}
private fun JSONObject.keysExactly(required: Set<String>, optional: Set<String> = emptySet()) {
    val present = keys().asSequence().toSet()
    require(present.containsAll(required) && present.all { it in required || it in optional })
}
private fun String.bounded(max: Int): Boolean = encodeToByteArray().size <= max && '\u0000' !in this

internal data class SecondaryCheckoutLine(val productId: String, val quantity: Long, val quotedPriceRupees: Long)
internal data class SecondaryDraftDisplay(val day: String, val ordinal: Long) {
    init { require(LocalDate.parse(day).toString() == day && day.length == 10 && ordinal in 1 until Long.MAX_VALUE) }
    fun json() = JSONObject().put("version", 1).put("day", day).put("ordinal", ordinal.toString())
    companion object {
        fun read(json: JSONObject): SecondaryDraftDisplay {
            json.keysExactly(setOf("version", "day", "ordinal"))
            require(json.get("version") == 1)
            return SecondaryDraftDisplay(json.string("day"), json.decimal("ordinal"))
        }
    }
}

/** Immutable checkout intent. The transport does not reserve or deduct stock. */
internal data class SecondaryCheckoutCart(
    val cartId: String, val cartNumber: Long, val editVersion: Long, val originDeviceId: String,
    val originLabel: String, val customer: String, val customerPhone: String, val customerAddress: String,
    val cashRupees: Long, val lines: List<SecondaryCheckoutLine>, val draftDisplay: SecondaryDraftDisplay? = null,
) {
    init {
        requireRequestId(cartId); requireRequestId(originDeviceId)
        require(cartNumber > 0 && editVersion >= 0 && cashRupees >= 0 && lines.size in 1..200)
        require(originLabel.bounded(512) && customer.bounded(512) && customerPhone.bounded(128) && customerAddress.bounded(512))
        require(lines.map { it.productId } == lines.map { it.productId }.distinct().sorted())
        var total = 0L
        for (line in lines) {
            requireRequestId(line.productId); require(line.quantity > 0 && line.quotedPriceRupees >= 0)
            total = Math.addExact(total, Math.multiplyExact(line.quantity, line.quotedPriceRupees))
        }
        require(cashRupees >= total)
    }

    fun payload(): String = JSONObject().put("schemaVersion", 1).put("cartId", cartId)
        .put("cartNumber", cartNumber.toString()).put("editVersion", editVersion.toString())
        .put("originDeviceId", originDeviceId).put("originLabel", originLabel).put("customer", customer)
        .put("customerPhone", customerPhone).put("customerAddress", customerAddress).put("cashRupees", cashRupees.toString())
        .put("lines", JSONArray(lines.map { line -> JSONObject().put("productId", line.productId)
            .put("quantity", line.quantity.toString()).put("quotedPriceRupees", line.quotedPriceRupees.toString()) }))
        .apply { draftDisplay?.let { put("draftDisplay", it.json()) } }.toString().also {
            require(it.encodeToByteArray().size in 1..SECONDARY_REQUEST_PAYLOAD_LIMIT)
        }

    companion object {
        fun read(payload: String): SecondaryCheckoutCart {
            require(payload.encodeToByteArray().size in 1..SECONDARY_REQUEST_PAYLOAD_LIMIT)
            val body = JSONObject(payload)
            body.keysExactly(setOf("schemaVersion", "cartId", "cartNumber", "editVersion", "originDeviceId", "originLabel",
                "customer", "customerPhone", "customerAddress", "cashRupees", "lines"), setOf("draftDisplay"))
            require(body.get("schemaVersion") == 1)
            val lines = body.getJSONArray("lines")
            require(lines.length() in 1..200)
            return SecondaryCheckoutCart(body.string("cartId"), body.decimal("cartNumber"), body.decimal("editVersion"),
                body.string("originDeviceId"), body.string("originLabel"), body.string("customer"), body.string("customerPhone"),
                body.string("customerAddress"), body.decimal("cashRupees"), (0 until lines.length()).map { index ->
                    val line = lines.getJSONObject(index)
                    line.keysExactly(setOf("productId", "quantity", "quotedPriceRupees"))
                    SecondaryCheckoutLine(line.string("productId"), line.decimal("quantity"), line.decimal("quotedPriceRupees"))
                }, if (body.has("draftDisplay")) SecondaryDraftDisplay.read(body.getJSONObject("draftDisplay")) else null)
        }
    }
}

internal data class SecondaryCheckoutSummary(
    val requestId: String, val cartId: String, val state: String, val authorityEpoch: Long, val payloadSha256: String,
    val rejectionReason: String? = null, val receiptSha256: String? = null,
)
/** Verified current stock evidence is separate from the immutable receipt's
 * historical before/after balances. Read only within its authority scope. */
internal data class PrimaryStockProjection(
    val productId: String, val scope: PrimaryCheckoutScope, val authorityEpoch: Long,
    val revision: Long, val onHand: Long, val operationId: String,
)
/** Public follower response: operation IDs and affected products only.
 * Historical receipt details are separately permissioned. */
internal data class PrimaryProjectionEvent(val sequence: Long, val operationId: String, val productIds: List<String>)
internal data class PrimaryProjectionPage(
    val scope: PrimaryCheckoutScope, val authorityEpoch: Long, val afterSequence: Long,
    val nextSequence: Long, val lastConfirmedSequence: Long, val events: List<PrimaryProjectionEvent>,
    val heads: List<PrimaryStockProjection>,
) {
    companion object {
        fun read(body: JSONObject, scope: PrimaryCheckoutScope, epoch: Long, after: Long, limit: Int): PrimaryProjectionPage {
            scope.validate()
            require(epoch in 1..9_007_199_254_740_991L && after in 0..9_007_199_254_740_991L && limit in 1..20)
            fun JSONObject.wireLong(key: String): Long {
                val raw = get(key)
                require(raw is Int || raw is Long)
                return (raw as Number).toLong().also { require(it in 0..9_007_199_254_740_991L) }
            }
            body.keysExactly(setOf("authorityEpoch", "afterSequence", "nextSequence", "lastConfirmedSequence", "entries", "stockHeads"))
            require(body.wireLong("authorityEpoch") == epoch && body.wireLong("afterSequence") == after)
            val next = body.wireLong("nextSequence")
            val last = body.wireLong("lastConfirmedSequence")
            require(next >= after && next <= last && next - after <= limit && (next > after || next == last))
            val rows = body.getJSONArray("entries")
            require(rows.length().toLong() == next - after)
            val expected = linkedMapOf<String, PrimaryProjectionEvent>()
            val events = (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                row.keysExactly(setOf("sequence", "operationId", "productIds"))
                require(row.wireLong("sequence") == after + index + 1)
                val operationId = row.string("operationId").also(::requireRequestId)
                val ids = row.getJSONArray("productIds")
                require(ids.length() in 1..200)
                val products = (0 until ids.length()).map { i -> (ids.get(i) as String).also(::requireRequestId) }
                require(products.distinct().size == products.size)
                PrimaryProjectionEvent(after + index + 1, operationId, products).also { event ->
                    products.forEach { expected[it] = event }
                }
            }
            require(expected.size <= 200 && events.map { it.operationId }.distinct().size == events.size)
            val stock = body.getJSONArray("stockHeads")
            require(stock.length() == expected.size)
            val heads = (0 until stock.length()).map { index ->
                val head = stock.getJSONObject(index)
                head.keysExactly(setOf("productId", "schemaVersion", "datasetId", "liveEpoch", "authorityEpoch",
                    "onHand", "revision", "operationId"))
                require(head.get("schemaVersion") == 1 && head.string("datasetId") == scope.datasetId &&
                    head.string("liveEpoch") == scope.liveEpoch && head.wireLong("authorityEpoch") == epoch)
                val id = head.string("productId").also(::requireRequestId)
                val event = requireNotNull(expected[id])
                val revision = head.wireLong("revision")
                val operationId = head.string("operationId").also(::requireRequestId)
                require(revision in event.sequence..last && (revision > event.sequence || operationId == event.operationId))
                PrimaryStockProjection(id, scope, epoch, revision, head.decimal("onHand"), operationId)
            }
            require(heads.map { it.productId }.toSet() == expected.keys)
            return PrimaryProjectionPage(scope, epoch, after, next, last, events, heads)
        }
    }
}

/** Fresh follower snapshot pages have a fixed start sequence. Latest
 * heads may be newer; the incremental feed catches changes after the start. */
internal data class PrimaryStockSnapshotPage(
    val scope: PrimaryCheckoutScope, val authorityEpoch: Long, val snapshotSequence: Long,
    val lastConfirmedSequence: Long, val afterProductId: String?, val nextProductId: String?,
    val done: Boolean, val heads: List<PrimaryStockProjection>,
) {
    companion object {
        fun read(body: JSONObject, scope: PrimaryCheckoutScope, epoch: Long, start: Long?, after: String?,
            limit: Int): PrimaryStockSnapshotPage {
            scope.validate()
            require(epoch in 1..9_007_199_254_740_991L && limit in 1..200 && (start == null) == (after == null))
            fun JSONObject.wireLong(key: String): Long {
                val raw = get(key)
                require(raw is Int || raw is Long)
                return (raw as Number).toLong().also { require(it in 0..9_007_199_254_740_991L) }
            }
            fun JSONObject.cursor(key: String): String? = if (isNull(key)) null else string(key).also(::requireRequestId)
            body.keysExactly(setOf("authorityEpoch", "snapshotSequence", "lastConfirmedSequence",
                "afterProductId", "nextProductId", "done", "stockHeads"))
            require(body.wireLong("authorityEpoch") == epoch && body.cursor("afterProductId") == after)
            val snapshot = body.wireLong("snapshotSequence")
            val last = body.wireLong("lastConfirmedSequence")
            require(snapshot <= last && if (start == null) snapshot == last else snapshot == start)
            val next = body.cursor("nextProductId")
            val done = body.get("done") as? Boolean ?: error("invalid-snapshot")
            val rows = body.getJSONArray("stockHeads")
            require(rows.length() in 0..limit && (done || rows.length() == limit))
            var previous = after
            val heads = (0 until rows.length()).map { index ->
                val head = rows.getJSONObject(index)
                head.keysExactly(setOf("productId", "schemaVersion", "datasetId", "liveEpoch", "authorityEpoch",
                    "onHand", "revision", "operationId"))
                require(head.get("schemaVersion") == 1 && head.string("datasetId") == scope.datasetId &&
                    head.string("liveEpoch") == scope.liveEpoch && head.wireLong("authorityEpoch") == epoch)
                val product = head.string("productId").also(::requireRequestId)
                require(previous?.let { product > it } ?: true)
                previous = product
                val revision = head.wireLong("revision")
                require(revision in 1..last)
                PrimaryStockProjection(product, scope, epoch, revision, head.decimal("onHand"),
                    head.string("operationId").also(::requireRequestId))
            }
            require(next == previous)
            return PrimaryStockSnapshotPage(scope, epoch, snapshot, last, after, next, done, heads)
        }
    }
}

/** Authorization-specific cursor. Hidden entries advance the sequence but never
 * reveal another cashier's receipt. A new permission set starts at zero. */
internal fun primaryHistoryAudience(member: ShopMembership): String {
    require(member.role != ShopRole.PendingApproval && requestActor.matches(member.uid))
    return secondaryPayloadHash(canonicalLiveJson(JSONObject().put("uid", member.uid)
        .put("role", member.role.wireName).put("permissions", JSONArray(member.permissions.map { it.wireName }.sorted()))))
}

internal data class PrimaryHistoryEntry(val sequence: Long, val authorityEpoch: Long, val kind: String,
    val operationId: String? = null, val payload: String? = null, val payloadSha256: String? = null)

internal data class PrimaryHistoryPage(val scope: PrimaryCheckoutScope, val authorityEpoch: Long,
    val audienceKey: String, val afterSequence: Long, val nextSequence: Long,
    val lastConfirmedSequence: Long, val entries: List<PrimaryHistoryEntry>) {
    companion object {
        fun read(body: JSONObject, scope: PrimaryCheckoutScope, epoch: Long, after: Long,
            audience: String?, limit: Int): PrimaryHistoryPage {
            scope.validate()
            require(epoch in 1..9_007_199_254_740_991L && after >= 0 && limit in 1..20)
            require(if (audience == null) after == 0L else requestHash.matches(audience))
            fun JSONObject.wireLong(key: String): Long {
                val raw = get(key)
                require(raw is Int || raw is Long)
                return (raw as Number).toLong().also { require(it in 0..9_007_199_254_740_991L) }
            }
            body.keysExactly(setOf("authorityEpoch", "audienceKey", "afterSequence", "nextSequence", "lastConfirmedSequence", "entries"))
            require(body.wireLong("authorityEpoch") == epoch && body.wireLong("afterSequence") == after)
            val returnedAudience = body.string("audienceKey")
            require(requestHash.matches(returnedAudience) && (audience == null || audience == returnedAudience))
            val next = body.wireLong("nextSequence")
            val last = body.wireLong("lastConfirmedSequence")
            require(next in after..last && next - after <= limit && (next > after || next == last))
            val rows = body.getJSONArray("entries")
            require(rows.length().toLong() == next - after && rows.toString().encodeToByteArray().size <= 1_048_576)
            var previousEpoch = 0L
            val entries = (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                val sequence = row.wireLong("sequence")
                val originalEpoch = row.wireLong("authorityEpoch")
                require(originalEpoch in 1..epoch && originalEpoch >= previousEpoch)
                previousEpoch = originalEpoch
                require(sequence == after + index + 1)
                val kind = row.string("kind")
                when (kind) {
                    "catalog", "hidden" -> {
                        row.keysExactly(setOf("sequence", "authorityEpoch", "kind"))
                        PrimaryHistoryEntry(sequence, originalEpoch, kind)
                    }
                    "sale", "arrival", "correction" -> {
                        row.keysExactly(setOf("sequence", "authorityEpoch", "kind", "operationId", "payload", "payloadSha256"))
                        val id = row.string("operationId").also(::requireRequestId)
                        val payload = row.string("payload")
                        val hash = row.string("payloadSha256")
                        require(requestHash.matches(hash) && secondaryPayloadHash(payload) == hash)
                        val event = JSONObject(payload)
                        require(event.get("schemaVersion") == 1 && event.string("kind") == kind &&
                            event.string(if (kind == "sale") "saleId" else "operationId") == id)
                        PrimaryHistoryEntry(sequence, originalEpoch, kind, id, payload, hash)
                    }
                    else -> error("invalid-primary-history")
                }
            }
            val ids = entries.mapNotNull { it.operationId }
            require(ids.distinct().size == ids.size)
            return PrimaryHistoryPage(scope, epoch, returnedAudience, after, next, last, entries)
        }
    }
}

internal data class SecondaryReceiptProjection(val sequence: Long, val heads: List<PrimaryStockProjection>) {
    companion object {
        fun read(json: JSONObject, scope: PrimaryCheckoutScope, epoch: Long, receipt: String): SecondaryReceiptProjection {
            fun JSONObject.wireSequence(key: String): Long {
                val raw = get(key)
                require(raw is Int || raw is Long)
                return (raw as Number).toLong().also { require(it in 1..9_007_199_254_740_991L) }
            }
            val sequence = json.wireSequence("sequence")
            val sale = JSONObject(receipt)
            val lines = sale.getJSONArray("lines")
            val expected = (0 until lines.length()).associate { index ->
                val line = lines.getJSONObject(index)
                line.string("productId") to line.decimal("resultingBalance")
            }
            val stock = json.getJSONArray("stockHeads")
            require(stock.length() == lines.length() && stock.length() in 1..200)
            val heads = (0 until stock.length()).map { index ->
                val head = stock.getJSONObject(index)
                head.keysExactly(setOf("productId", "schemaVersion", "datasetId", "liveEpoch", "authorityEpoch",
                    "onHand", "revision", "operationId"))
                require(head.get("schemaVersion") == 1 && head.string("datasetId") == scope.datasetId &&
                    head.string("liveEpoch") == scope.liveEpoch && head.wireSequence("authorityEpoch") == epoch)
                val productId = head.string("productId").also(::requireRequestId)
                val operationId = head.string("operationId").also(::requireRequestId)
                val revision = head.wireSequence("revision")
                val onHand = head.decimal("onHand")
                require(productId in expected && revision >= sequence)
                if (revision == sequence) require(operationId == sale.string("saleId") && onHand == expected.getValue(productId))
                PrimaryStockProjection(productId, scope, epoch, revision, onHand, operationId)
            }
            require(heads.map { it.productId }.toSet() == expected.keys && expected.size == heads.size)
            return SecondaryReceiptProjection(sequence, heads)
        }
    }
}

/** Non-PII server terminal evidence for a cart sold by another checkout.
 * Never turn this into a receipt owned by the requesting cashier. */
internal data class SecondarySoldTerminal(val saleId: String, val sequence: Long, val payloadSha256: String) {
    companion object {
        fun read(body: JSONObject, cartId: String): SecondarySoldTerminal {
            body.keysExactly(setOf("saleId", "sequence", "payloadSha256"))
            val id = body.string("saleId").also(::requireRequestId)
            val hash = body.string("payloadSha256")
            val raw = body.get("sequence")
            require(raw is Int || raw is Long)
            val sequence = (raw as Number).toLong()
            require(id == cartId && requestHash.matches(hash) && sequence in 1..9_007_199_254_740_991L)
            return SecondarySoldTerminal(id, sequence, hash)
        }
    }
}

internal data class SecondaryCheckoutReply(
    val summary: SecondaryCheckoutSummary, val payload: String? = null, val cashierUid: String? = null,
    val originInstallationId: String? = null, val receiptPayload: String? = null,
    val receiptProjectionJson: String? = null,
    val terminalProofJson: String? = null,
)

/** No network result mutates Room here. The durable processor must compare the
 * current session and stored immutable request before accepting any response. */
internal class SecondaryCheckoutClient(
    val scope: PrimaryCheckoutScope, val actorUid: String, private val transport: PrimaryCheckoutTransport,
) {
    private suspend fun command(device: PrimaryCheckoutDeviceSigner, epoch: Long, action: String,
        requestId: String, payload: String = ""): JSONObject {
        val proof = SecondaryCheckoutProof(action, scope, epoch, device.publicIdentity.installationId, actorUid,
            requestId, secondaryPayloadHash(payload))
        proof.canonicalBytes()
        val envelope = JSONObject().put("action", action).put("scope", scope.json()).put("authorityEpoch", epoch)
            .put("installationId", proof.installationId).put("actorUid", actorUid).put("requestId", requestId)
            .put("payloadSha256", proof.payloadSha256)
        return transport.call("SecondaryRequest", JSONObject().put("envelope", envelope).put("payload", payload)
            .put("signature", device.signSecondaryRequest(proof)))
    }

    private fun parse(body: JSONObject, epoch: Long, expectedRequestId: String?, expectedCartId: String?,
        expectedHash: String?, allowPayload: Boolean, status: Boolean = false): SecondaryCheckoutReply {
        body.keysExactly(setOf("requestId", "cartId", "state", "authorityEpoch", "payloadSha256"),
            setOf("rejectionReason", "receiptSha256", "payload", "cashierUid", "originInstallationId", "receipt", "terminal"))
        val requestId = body.string("requestId").also(::requireRequestId)
        val cartId = body.string("cartId").also(::requireRequestId)
        val state = body.string("state").also { require(it in requestStates) }
        val acceptedEpoch = body.get("authorityEpoch")
        require(acceptedEpoch is Int || acceptedEpoch is Long)
        require((acceptedEpoch as Number).toLong() == epoch)
        val hash = body.string("payloadSha256").also { require(requestHash.matches(it)) }
        require((expectedRequestId == null || expectedRequestId == requestId) &&
            (expectedCartId == null || expectedCartId == cartId) && (expectedHash == null || expectedHash == hash))
        val reason = if (body.has("rejectionReason")) body.string("rejectionReason") else null
        val receiptHash = if (body.has("receiptSha256")) body.string("receiptSha256") else null
        require((state == "rejected") == (reason != null) && (reason == null || reason in rejectionReasons || reason in setOf("never-admitted", "primary-lost-review")))
        require((state == "confirmed") == (receiptHash != null) && (receiptHash == null || requestHash.matches(receiptHash)))
        val rawPayload = if (body.has("payload")) body.string("payload") else null
        val cashier = if (body.has("cashierUid")) body.string("cashierUid") else null
        val origin = if (body.has("originInstallationId")) body.string("originInstallationId") else null
        require((rawPayload == null) == (cashier == null) && (rawPayload == null) == (origin == null))
        if (rawPayload != null) require(allowPayload && secondaryPayloadHash(rawPayload) == hash &&
            SecondaryCheckoutCart.read(rawPayload).cartId == cartId && requestActor.matches(requireNotNull(cashier)) &&
            requestHash.matches(requireNotNull(origin)))
        val receipt = if (body.has("receipt")) body.getJSONObject("receipt").let {
            require(status && state == "confirmed")
            it.keysExactly(setOf("payload", "payloadSha256", "sequence", "stockHeads"))
            val raw = it.string("payload")
            require(raw.encodeToByteArray().size in 1..PRIMARY_SALE_PAYLOAD_LIMIT_BYTES &&
                it.string("payloadSha256") == receiptHash && secondaryPayloadHash(raw) == receiptHash)
            val sale = JSONObject(raw)
            require(sale.get("schemaVersion") == 1 && sale.string("kind") == "sale" &&
                sale.string("saleId") == cartId && sale.string("cartId") == cartId &&
                sale.string("cashierUid") == (cashier ?: actorUid))
            val reference = sale.getJSONObject("secondaryRequest")
            reference.keysExactly(setOf("requestId", "payloadSha256"))
            require(reference.string("requestId") == requestId && reference.string("payloadSha256") == hash)
            SecondaryReceiptProjection.read(it, scope, epoch, raw)
            raw
        } else null
        require(!status || (state == "confirmed") == (receipt != null))
        val terminal = body.optJSONObject("terminal")
        val needsTerminal = state == "rejected" && reason == "cart-already-sold"
        require(!body.has("terminal") || terminal != null && status && needsTerminal)
        require(!status || needsTerminal == (terminal != null))
        terminal?.let { SecondarySoldTerminal.read(it, cartId) }
        return SecondaryCheckoutReply(SecondaryCheckoutSummary(requestId, cartId, state, epoch, hash, reason, receiptHash),
            rawPayload, cashier, origin, receipt,
            if (receipt == null) null else body.getJSONObject("receipt").let {
                JSONObject().put("sequence", it.get("sequence")).put("stockHeads", it.getJSONArray("stockHeads")).toString()
            }, terminal?.toString())
    }

    suspend fun submit(device: PrimaryCheckoutDeviceSigner, epoch: Long, requestId: String, payload: String): SecondaryCheckoutReply {
        val cart = SecondaryCheckoutCart.read(payload)
        return parse(command(device, epoch, "submit", requestId, payload), epoch, requestId, cart.cartId,
            secondaryPayloadHash(payload), false)
    }

    suspend fun status(device: PrimaryCheckoutDeviceSigner, request: SecondaryCheckoutSummary, asPrimary: Boolean = false): SecondaryCheckoutReply =
        parse(command(device, request.authorityEpoch, "status", request.requestId), request.authorityEpoch,
            request.requestId, request.cartId, request.payloadSha256, asPrimary, status = true)

    /** Read-only status of a previously attempted immutable request. The
     * server may prove non-admission only after its old epoch is fenced. */
    suspend fun historicalStatus(device: PrimaryCheckoutDeviceSigner, request: SecondaryCheckoutSummary,
        exactPayload: String? = null): SecondaryCheckoutReply {
        if (exactPayload != null) require(secondaryPayloadHash(exactPayload) == request.payloadSha256 &&
            SecondaryCheckoutCart.read(exactPayload).cartId == request.cartId)
        return parse(command(device, request.authorityEpoch, "status", request.requestId, exactPayload.orEmpty()),
            request.authorityEpoch, request.requestId, request.cartId, request.payloadSha256, false, status = true)
    }

    suspend fun list(device: PrimaryCheckoutDeviceSigner, epoch: Long): List<SecondaryCheckoutSummary> {
        val response = command(device, epoch, "list", UUID.randomUUID().toString())
        response.keysExactly(setOf("requests"))
        val rows = response.getJSONArray("requests")
        require(rows.length() <= 20)
        return (0 until rows.length()).map { index ->
            parse(rows.getJSONObject(index), epoch, null, null, null, false).summary.also {
                require(it.state in setOf("pending", "claimed"))
            }
        }.also { require(it.map { row -> row.requestId }.distinct().size == it.size) }
    }

    suspend fun claim(device: PrimaryCheckoutDeviceSigner, request: SecondaryCheckoutSummary): SecondaryCheckoutReply =
        parse(command(device, request.authorityEpoch, "claim", request.requestId), request.authorityEpoch,
            request.requestId, request.cartId, request.payloadSha256, true).also {
                require((it.summary.state == "claimed" && it.payload != null) ||
                    (it.summary.state == "rejected" && it.summary.rejectionReason == "permission-denied" && it.payload == null))
            }

    suspend fun cancel(device: PrimaryCheckoutDeviceSigner, request: SecondaryCheckoutSummary): SecondaryCheckoutReply =
        parse(command(device, request.authorityEpoch, "cancel", request.requestId), request.authorityEpoch,
            request.requestId, request.cartId, request.payloadSha256, false).also { require(it.summary.state == "cancelled") }

    suspend fun reject(device: PrimaryCheckoutDeviceSigner, request: SecondaryCheckoutSummary, reason: String): SecondaryCheckoutReply {
        require(reason in rejectionReasons)
        return parse(command(device, request.authorityEpoch, "reject", request.requestId, reason), request.authorityEpoch,
            request.requestId, request.cartId, request.payloadSha256, false).also {
                require(it.summary.state == "rejected" && it.summary.rejectionReason == reason)
            }
    }
}
