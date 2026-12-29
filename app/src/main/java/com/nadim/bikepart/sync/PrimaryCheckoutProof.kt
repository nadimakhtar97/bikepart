package com.nadim.bikepart.sync

import java.security.AlgorithmParameters
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.util.Base64

private val authorityIdentifier = Regex("[A-Za-z0-9_-]{1,128}")
private val authorityUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private val authorityHash = Regex("[a-f0-9]{64}")
private const val MAX_WIRE_INTEGER = 9_007_199_254_740_991L

internal data class PrimaryCheckoutScope(
    val projectId: String,
    val shopId: String,
    val datasetId: String,
    val liveEpoch: String,
    val checkoutFence: Long,
) {
    internal fun validate() {
        require(authorityIdentifier.matches(projectId) && authorityIdentifier.matches(shopId))
        require(authorityUuid.matches(datasetId) && authorityUuid.matches(liveEpoch))
        require(checkoutFence in 0..MAX_WIRE_INTEGER)
    }
}

/** Executor UID is the authenticated primary user. The original requesting cashier
 * is part of the separately validated, digested immutable stock operation.
 */
internal data class PrimaryStockProof(
    val scope: PrimaryCheckoutScope,
    val authorityEpoch: Long,
    val installationId: String,
    val actorUid: String,
    val operationId: String,
    val sequence: Long,
    val payloadSha256: String,
) {
    fun canonicalBytes(): ByteArray {
        scope.validate()
        require(authorityEpoch in 1..MAX_WIRE_INTEGER && sequence in 1..MAX_WIRE_INTEGER)
        require(authorityHash.matches(installationId) && authorityHash.matches(payloadSha256))
        require(authorityIdentifier.matches(actorUid) && authorityUuid.matches(operationId))
        // All strings have strict ASCII alphabets without escape characters.
        // This order and decimal number encoding match the Node proof vector.
        return listOf(
            "bikepart-primary-stock-proof-v1", "publish-stock", scope.projectId,
            scope.shopId, scope.datasetId, scope.liveEpoch, scope.checkoutFence,
            authorityEpoch, installationId, actorUid, operationId, sequence, payloadSha256,
        ).joinToString(",", "[", "]") { value ->
            if (value is String) "\"$value\"" else value.toString()
        }.encodeToByteArray()
    }
}

internal data class PrimaryCheckoutPublicKey(val installationId: String, val spkiBase64Url: String) {
    companion object {
        fun from(key: PublicKey): PrimaryCheckoutPublicKey {
            require(key is ECPublicKey && key.format == "X.509")
            val expected = AlgorithmParameters.getInstance("EC").run {
                init(ECGenParameterSpec("secp256r1"))
                getParameterSpec(ECParameterSpec::class.java)
            }
            val actual = key.params
            require(actual.curve == expected.curve && actual.generator == expected.generator &&
                actual.order == expected.order && actual.cofactor == expected.cofactor)
            val der = key.encoded
            require(der != null && der.size in 1..256)
            val digest = MessageDigest.getInstance("SHA-256").digest(der)
            val id = digest.joinToString("") { "%02x".format(it) }
            return PrimaryCheckoutPublicKey(id, Base64.getUrlEncoder().withoutPadding().encodeToString(der))
        }
    }
}

internal fun signPrimaryStockProof(key: PrivateKey, proof: PrimaryStockProof): String {
    val signature = Signature.getInstance("SHA256withECDSA").run {
        initSign(key)
        update(proof.canonicalBytes())
        sign()
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
}

/** Signed one-time enrollment challenge issued and checked by the trusted server. */
internal data class PrimaryEnrollmentChallenge(
    val challengeId: String,
    val scope: PrimaryCheckoutScope,
    val actorUid: String,
    val installationId: String,
    val nonce: String,
    val expiresAt: Long,
) {
    fun canonicalBytes(): ByteArray {
        scope.validate()
        require(authorityUuid.matches(challengeId) && authorityIdentifier.matches(actorUid))
        require(authorityHash.matches(installationId) && authorityHash.matches(nonce))
        require(expiresAt in 0..MAX_WIRE_INTEGER)
        return listOf(
            "bikepart-primary-enrollment-v1", challengeId,
            scope.projectId, scope.shopId, scope.datasetId, scope.liveEpoch, scope.checkoutFence,
            actorUid, installationId, nonce, expiresAt,
        ).joinToString(",", "[", "]") { value ->
            if (value is String) "\"$value\"" else value.toString()
        }.encodeToByteArray()
    }
}


/** Separate activation domain; enrollment signatures cannot activate stock authority. */
internal data class PrimaryActivationChallenge(
    val challengeId: String, val scope: PrimaryCheckoutScope, val actorUid: String,
    val installationId: String, val authorityEpoch: Long, val baselineSequence: Long,
    val publicRevision: Long, val privateRevision: Long, val audienceKey: String, val nonce: String, val expiresAt: Long,
) {
    fun canonicalBytes(): ByteArray {
        scope.validate()
        require(authorityUuid.matches(challengeId) && authorityIdentifier.matches(actorUid))
        require(authorityHash.matches(installationId) && authorityHash.matches(nonce))
        require(authorityEpoch in 1..MAX_WIRE_INTEGER && baselineSequence in 0..MAX_WIRE_INTEGER &&
            (authorityEpoch != 1L || baselineSequence == 0L) && publicRevision in 0..MAX_WIRE_INTEGER &&
            privateRevision in 0..MAX_WIRE_INTEGER && authorityHash.matches(audienceKey) && expiresAt in 0..MAX_WIRE_INTEGER)
        return listOf(
            "bikepart-primary-activation-v1", challengeId, scope.projectId, scope.shopId,
            scope.datasetId, scope.liveEpoch, scope.checkoutFence, actorUid, installationId,
            authorityEpoch, baselineSequence, publicRevision, privateRevision, audienceKey, nonce, expiresAt,
        ).joinToString(",", "[", "]") { value ->
            if (value is String) "\"$value\"" else value.toString()
        }.encodeToByteArray()
    }
}

/** The exact draining grant and confirmed high-water mark. The device signs
 * this only after its irreversible local Room seal has committed. */
internal data class PrimarySealChallenge(val scope: PrimaryCheckoutScope, val drainId: String,
    val actorUid: String, val installationId: String, val authorityEpoch: Long, val lastConfirmedSequence: Long) {
    fun canonicalBytes(): ByteArray {
        scope.validate()
        require(authorityUuid.matches(drainId) && authorityIdentifier.matches(actorUid) && authorityHash.matches(installationId))
        require(authorityEpoch in 1..MAX_WIRE_INTEGER && lastConfirmedSequence in 0..MAX_WIRE_INTEGER)
        return listOf("bikepart-primary-seal-v1", scope.projectId, scope.shopId, scope.datasetId, scope.liveEpoch,
            scope.checkoutFence, drainId, actorUid, installationId, authorityEpoch, lastConfirmedSequence)
            .joinToString(",", "[", "]") { if (it is String) "\"$it\"" else it.toString() }.encodeToByteArray()
    }
}

/** Secondary intent actions are deliberately in a different signing domain
 * from stock publication. The actual immutable payload is hashed before signing. */
internal data class SecondaryCheckoutProof(
    val action: String, val scope: PrimaryCheckoutScope, val authorityEpoch: Long,
    val installationId: String, val actorUid: String, val requestId: String, val payloadSha256: String,
) {
    fun canonicalBytes(): ByteArray {
        scope.validate()
        require(action in setOf("submit", "status", "claim", "cancel", "reject", "list"))
        require(authorityEpoch in 1..MAX_WIRE_INTEGER)
        require(authorityHash.matches(installationId) && authorityHash.matches(payloadSha256))
        require(authorityIdentifier.matches(actorUid) && authorityUuid.matches(requestId))
        return listOf("bikepart-secondary-checkout-request-v1", action, scope.projectId, scope.shopId,
            scope.datasetId, scope.liveEpoch, scope.checkoutFence, authorityEpoch, installationId,
            actorUid, requestId, payloadSha256).joinToString(",", "[", "]") { value ->
            if (value is String) "\"$value\"" else value.toString()
        }.encodeToByteArray()
    }
}

/** Inventory requests use their own domain; a signed cart cannot be replayed
 * as a stock command even with the same request ID and payload hash. */
internal data class SecondaryStockRequestProof(
    val action: String, val scope: PrimaryCheckoutScope, val authorityEpoch: Long,
    val installationId: String, val actorUid: String, val requestId: String, val payloadSha256: String,
) {
    fun canonicalBytes(): ByteArray {
        scope.validate()
        require(action in setOf("submit", "status", "claim", "cancel", "reject", "list"))
        require(authorityEpoch in 1..MAX_WIRE_INTEGER)
        require(authorityHash.matches(installationId) && authorityHash.matches(payloadSha256))
        require(authorityIdentifier.matches(actorUid) && authorityUuid.matches(requestId))
        return listOf("bikepart-secondary-stock-request-v1", action, scope.projectId, scope.shopId,
            scope.datasetId, scope.liveEpoch, scope.checkoutFence, authorityEpoch, installationId,
            actorUid, requestId, payloadSha256).joinToString(",", "[", "]") { value ->
            if (value is String) "\"$value\"" else value.toString()
        }.encodeToByteArray()
    }
}
