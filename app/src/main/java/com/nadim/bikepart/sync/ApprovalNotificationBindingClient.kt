package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.canonicalLiveJson
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

private val notificationUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private val notificationHex = Regex("[a-f0-9]{64}")
private val notificationUid = Regex("[A-Za-z0-9_-]{1,128}")
private val notificationTokenPattern = Regex("[!-~]{1,2048}")
private const val NOTIFICATION_MAX_SAFE = 9_007_199_254_740_991L

internal enum class NotificationBindingOperation(val wireName: String) { Bind("bind"), Unbind("unbind") }

internal data class NotificationBindingChallenge(
    val challengeId: String,
    val scope: PrimaryCheckoutScope,
    val actorUid: String,
    val installationId: String,
    val tokenHash: String,
    val operation: NotificationBindingOperation,
    val expectedBindingId: String?,
    val nonce: String,
    val expiresAt: Long,
) {
    /** Domain separation keeps notification signatures distinct from every
     * primary authority and approval creation proof. */
    fun canonicalBytes(): ByteArray {
        scope.validate()
        require(notificationUuid.matches(challengeId) && notificationUid.matches(actorUid) &&
            notificationHex.matches(installationId) && notificationHex.matches(tokenHash) && notificationHex.matches(nonce) &&
            (expectedBindingId == null || notificationUuid.matches(expectedBindingId)) && expiresAt in 1..NOTIFICATION_MAX_SAFE)
        return canonicalLiveJson(JSONArray().put("bikepart-approval-notification-binding-v1").put(challengeId)
            .put(scope.projectId).put(scope.shopId).put(scope.datasetId).put(scope.liveEpoch).put(scope.checkoutFence)
            .put(actorUid).put(installationId).put(tokenHash).put(operation.wireName)
            .put(expectedBindingId ?: JSONObject.NULL).put(nonce).put(expiresAt)).encodeToByteArray()
    }
}

internal data class NotificationBindingResult(val installationId: String, val bindingId: String?, val expiresAt: Long?)

internal fun notificationTokenHash(token: String): String {
    require(notificationTokenPattern.matches(token))
    return MessageDigest.getInstance("SHA-256").digest(token.encodeToByteArray()).joinToString("") { "%02x".format(it) }
}
private fun JSONObject.notificationExact(vararg keys: String) {
    require(this.keys().asSequence().toSet() == keys.toSet())
}
private fun JSONObject.notificationString(key: String): String = get(key) as? String ?: error("invalid-notification-binding")
private fun JSONObject.notificationLong(key: String): Long = get(key).let {
    require(it is Int || it is Long)
    (it as Number).toLong().also { number -> require(number in 0..NOTIFICATION_MAX_SAFE) }
}
private fun JSONObject.notificationScope(): PrimaryCheckoutScope {
    notificationExact("projectId", "shopId", "datasetId", "liveEpoch", "checkoutFence")
    return PrimaryCheckoutScope(notificationString("projectId"), notificationString("shopId"),
        notificationString("datasetId"), notificationString("liveEpoch"), notificationLong("checkoutFence")).also { it.validate() }
}

/** The notification registration protocol is not checkout enrollment. Supply
 * an independent notification-only installation key and an FCM token from
 * the current app account. The transport remains explicitly local-only. */
internal class ApprovalNotificationBindingClient(
    private val scope: PrimaryCheckoutScope,
    private val actorUid: String,
    private val transport: PrimaryCheckoutTransport,
) {
    init { scope.validate(); require(notificationUid.matches(actorUid)) }

    suspend fun begin(token: String, key: PrimaryCheckoutPublicKey, operation: NotificationBindingOperation): NotificationBindingChallenge {
        val hash = notificationTokenHash(token)
        val reply = transport.call("BindNotificationBegin", JSONObject().put("scope", scope.json())
            .put("publicKeySpki", key.spkiBase64Url).put("tokenHash", hash).put("operation", operation.wireName))
        reply.notificationExact("challengeId", "scope", "actorUid", "installationId", "tokenHash", "operation",
            "expectedBindingId", "nonce", "expiresAt")
        require(reply.notificationString("operation") == operation.wireName)
        val challenge = NotificationBindingChallenge(reply.notificationString("challengeId"),
            reply.getJSONObject("scope").notificationScope(), reply.notificationString("actorUid"),
            reply.notificationString("installationId"), reply.notificationString("tokenHash"), operation,
            if (reply.isNull("expectedBindingId")) null else reply.notificationString("expectedBindingId"),
            reply.notificationString("nonce"), reply.notificationLong("expiresAt"))
        require(challenge.scope == scope && challenge.actorUid == actorUid &&
            challenge.installationId == key.installationId && challenge.tokenHash == hash)
        challenge.canonicalBytes()
        return challenge
    }

    /** A lost response can retry this exact challenge and signature while it
     * is still current. Replay after an account or token switch fails closed. */
    suspend fun finish(challenge: NotificationBindingChallenge, token: String, signer: PrimaryCheckoutDeviceSigner): NotificationBindingResult {
        require(challenge.scope == scope && challenge.actorUid == actorUid &&
            challenge.installationId == signer.publicIdentity.installationId && challenge.tokenHash == notificationTokenHash(token))
        val reply = transport.call("BindNotificationFinish", JSONObject().put("scope", scope.json())
            .put("challengeId", challenge.challengeId).put("token", token).put("signature", signer.signNotificationBinding(challenge)))
        reply.notificationExact("installationId", "bindingId", "expiresAt")
        val result = NotificationBindingResult(reply.notificationString("installationId"),
            if (reply.isNull("bindingId")) null else reply.notificationString("bindingId"),
            if (reply.isNull("expiresAt")) null else reply.notificationLong("expiresAt"))
        require(result.installationId == challenge.installationId)
        if (challenge.operation == NotificationBindingOperation.Bind) {
            require(result.bindingId != null && notificationUuid.matches(result.bindingId) && result.expiresAt != null && result.expiresAt > 0)
        } else require(result.bindingId == null && result.expiresAt == null)
        return result
    }

    suspend fun bind(token: String, signer: PrimaryCheckoutDeviceSigner): NotificationBindingResult =
        finish(begin(token, signer.publicIdentity, NotificationBindingOperation.Bind), token, signer)

    suspend fun unbind(token: String, signer: PrimaryCheckoutDeviceSigner): NotificationBindingResult =
        finish(begin(token, signer.publicIdentity, NotificationBindingOperation.Unbind), token, signer)
}
