package com.nadim.bikepart.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * Device-bound checkout signing credential, independent of Firebase UID and
 * not exportable or included in backups. Only explicit enrollment may create
 * it. Normal readiness checks use existing(), which fails closed if the key
 * is missing rather than silently recreating a supposed active authority.
 */
internal class PrimaryCheckoutDeviceKeyStore(
    private val alias: String = "bikepart-primary-checkout-authority-v1",
) {
    private fun store(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun existing(): PrimaryCheckoutDeviceSigner? {
        val keyStore = store()
        if (!keyStore.containsAlias(alias)) return null
        val privateKey = keyStore.getKey(alias, null) as? PrivateKey ?: error("Primary checkout key unavailable")
        val publicKey = keyStore.getCertificate(alias)?.publicKey ?: error("Primary checkout certificate unavailable")
        return PrimaryCheckoutDeviceSigner(PrimaryCheckoutPublicKey.from(publicKey), privateKey)
    }

    /** Call only while explicitly enrolling a device; never as a fallback during checkout. */
    fun createForEnrollment(): PrimaryCheckoutDeviceSigner = synchronized(enrollmentLock) {
        existing()?.let { return@synchronized it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(spec)
            generateKeyPair()
        }
        requireNotNull(existing()) { "Primary checkout key could not be created" }
    }

    companion object {
        private val enrollmentLock = Any()
    }
}

internal class PrimaryCheckoutDeviceSigner(
    val publicIdentity: PrimaryCheckoutPublicKey,
    private val privateKey: PrivateKey,
) {
    fun signEnrollment(challenge: PrimaryEnrollmentChallenge): String {
        require(challenge.installationId == publicIdentity.installationId)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(challenge.canonicalBytes())
            sign()
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
    }

    /** Only the existing enrolled key may sign a primary selection request. */
    fun signApproval(request: PrimarySelectionApprovalRequest, actorUid: String): String {
        require(request.installationId == publicIdentity.installationId)
        val bytes = request.canonicalBytes(actorUid)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(bytes)
            sign()
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
    }

    /** Notification-only purpose; signing this never enrolls stock authority. */
    fun signNotificationBinding(challenge: NotificationBindingChallenge): String {
        require(challenge.installationId == publicIdentity.installationId)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(challenge.canonicalBytes())
            sign()
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
    }

    fun signActivation(challenge: PrimaryActivationChallenge): String {
        require(challenge.installationId == publicIdentity.installationId)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(challenge.canonicalBytes())
            sign()
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
    }

    fun signSeal(challenge: PrimarySealChallenge): String {
        require(challenge.installationId == publicIdentity.installationId)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(challenge.canonicalBytes())
            sign()
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
    }

    fun signSecondaryRequest(proof: SecondaryCheckoutProof): String {
        require(proof.installationId == publicIdentity.installationId)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(proof.canonicalBytes())
            sign()
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
    }

    fun signSecondaryStockRequest(proof: SecondaryStockRequestProof): String {
        require(proof.installationId == publicIdentity.installationId)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(proof.canonicalBytes())
            sign()
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
    }

    fun signStock(proof: PrimaryStockProof): String {
        require(proof.installationId == publicIdentity.installationId)
        return signPrimaryStockProof(privateKey, proof)
    }
}
