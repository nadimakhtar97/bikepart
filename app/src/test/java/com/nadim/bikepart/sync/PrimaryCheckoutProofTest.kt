package com.nadim.bikepart.sync

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimaryCheckoutProofTest {
    private val scope = PrimaryCheckoutScope(
        "demo-bikepart-permissions", "test-shop",
        "00000000-0000-0000-0000-000000000001", "00000000-0000-0000-0000-000000000002", 7L,
    )
    private fun envelope(id: String) = PrimaryStockProof(
        scope, 3L, id, "owner", "00000000-0000-0000-0000-000000000003", 1L, "b".repeat(64),
    )

    @Test
    fun canonicalBytesMatchServerVector() {
        val actual = envelope("a".repeat(64)).canonicalBytes().decodeToString()
        val expected = """["bikepart-primary-stock-proof-v1","publish-stock","demo-bikepart-permissions","test-shop","00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",7,3,"${"a".repeat(64)}","owner","00000000-0000-0000-0000-000000000003",1,"${"b".repeat(64)}"]"""
        assertEquals(expected, actual)
    }

    @Test
    fun stockRequestProofHasAnIndependentDomain() {
        val proof = SecondaryStockRequestProof("submit", scope, 3, "a".repeat(64), "owner",
            "00000000-0000-0000-0000-000000000003", "b".repeat(64))
        val expected = """["bikepart-secondary-stock-request-v1","submit","demo-bikepart-permissions","test-shop","00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",7,3,"${"a".repeat(64)}","owner","00000000-0000-0000-0000-000000000003","${"b".repeat(64)}"]"""
        assertEquals(expected, proof.canonicalBytes().decodeToString())
    }

    @Test
    fun signingBindsDeviceKeyAndPayload() {
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val identity = PrimaryCheckoutPublicKey.from(key.public)
        val proof = envelope(identity.installationId)
        val encoded = signPrimaryStockProof(key.private, proof)
        val signature = Base64.getUrlDecoder().decode(encoded)
        fun valid(candidate: PrimaryStockProof): Boolean = Signature.getInstance("SHA256withECDSA").run {
            initVerify(key.public)
            update(candidate.canonicalBytes())
            verify(signature)
        }
        assertTrue(valid(proof))
        assertFalse(valid(proof.copy(sequence = 2L)))
        assertFalse(valid(proof.copy(payloadSha256 = "c".repeat(64))))
    }


    @Test
    fun enrollmentChallengeCanonicalBytesMatchServerProtocol() {
        val challenge = PrimaryEnrollmentChallenge(
            "00000000-0000-0000-0000-000000000004", scope, "owner", "a".repeat(64), "c".repeat(64), 301000L,
        )
        val expected = """["bikepart-primary-enrollment-v1","00000000-0000-0000-0000-000000000004","demo-bikepart-permissions","test-shop","00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",7,"owner","${"a".repeat(64)}","${"c".repeat(64)}",301000]"""
        assertEquals(expected, challenge.canonicalBytes().decodeToString())
    }

    @Test
    fun activationChallengeCanonicalBytesMatchServerProtocol() {
        val challenge = PrimaryActivationChallenge(
            "00000000-0000-0000-0000-000000000004", scope, "owner", "a".repeat(64), 1L, 0L, 3L, 0L, "b".repeat(64), "c".repeat(64), 301000L,
        )
        val expected = """["bikepart-primary-activation-v1","00000000-0000-0000-0000-000000000004","demo-bikepart-permissions","test-shop","00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",7,"owner","${"a".repeat(64)}",1,0,3,0,"${"b".repeat(64)}","${"c".repeat(64)}",301000]"""
        assertEquals(expected, challenge.canonicalBytes().decodeToString())
    }

    @Test
    fun secondaryCheckoutProofMatchesServerVectorAndSeparatesTheAction() {
        val proof = SecondaryCheckoutProof("claim", scope, 3L, "a".repeat(64), "owner",
            "00000000-0000-0000-0000-000000000003", "b".repeat(64))
        val expected = """["bikepart-secondary-checkout-request-v1","claim","demo-bikepart-permissions","test-shop","00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",7,3,"${"a".repeat(64)}","owner","00000000-0000-0000-0000-000000000003","${"b".repeat(64)}"]"""
        assertEquals(expected, proof.canonicalBytes().decodeToString())
        assertFalse(proof.canonicalBytes().contentEquals(proof.copy(action = "cancel").canonicalBytes()))
        assertTrue(runCatching { proof.copy(action = "publish-stock").canonicalBytes() }.isFailure)
        assertTrue(runCatching { proof.copy(actorUid = "unsafe\"").canonicalBytes() }.isFailure)
    }

    @Test
    fun rejectsNoncanonicalAndUnsafeFields() {
        for (candidate in listOf(
            envelope("a".repeat(64)).copy(actorUid = "bad\"uid"),
            envelope("a".repeat(64)).copy(sequence = 0L),
            envelope("a".repeat(64)).copy(authorityEpoch = Long.MAX_VALUE),
            envelope("A".repeat(64)),
        )) {
            assertTrue(runCatching { candidate.canonicalBytes() }.isFailure)
        }
    }

    @Test fun sealCanonicalVectorMatchesBackendAndBindsExactSequence() {
        val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "test-shop", "00000000-0000-0000-0000-000000000001",
            "00000000-0000-0000-0000-000000000002", 7)
        val seal = PrimarySealChallenge(scope, "00000000-0000-0000-0000-000000000004", "owner", "a".repeat(64), 3, 91)
        assertEquals("[\"bikepart-primary-seal-v1\",\"demo-bikepart-permissions\",\"test-shop\",\"00000000-0000-0000-0000-000000000001\",\"00000000-0000-0000-0000-000000000002\",7,\"00000000-0000-0000-0000-000000000004\",\"owner\",\"" + "a".repeat(64) + "\",3,91]", seal.canonicalBytes().decodeToString())
        assertTrue(!seal.canonicalBytes().contentEquals(seal.copy(lastConfirmedSequence = 92).canonicalBytes()))
    }

}
