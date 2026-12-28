package com.nadim.bikepart.sync

import java.security.KeyStore
import java.security.Signature
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimaryCheckoutDeviceKeyStoreTest {
    @Test
    fun explicitEnrollmentCreatesNonexportableKeyAndLookupNeverReplacesIt() {
        val alias = "bikepart-primary-test-${UUID.randomUUID()}"
        val keyStore = PrimaryCheckoutDeviceKeyStore(alias)
        try {
            assertNull(keyStore.existing())
            val device = keyStore.createForEnrollment()
            val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(alias, null)
            assertNull(key.encoded)
            assertEquals(device.publicIdentity, keyStore.existing()?.publicIdentity)
            assertEquals(device.publicIdentity, keyStore.createForEnrollment().publicIdentity)
            val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "test-shop", UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), 0)
            val challenge = PrimaryEnrollmentChallenge(UUID.randomUUID().toString(), scope, "owner",
                device.publicIdentity.installationId, "a".repeat(64), 301000)
            val signature = Base64.getUrlDecoder().decode(device.signEnrollment(challenge))
            val verifier = Signature.getInstance("SHA256withECDSA").apply {
                initVerify(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getCertificate(alias))
                update(challenge.canonicalBytes())
            }
            assertTrue(verifier.verify(signature))
            assertTrue(runCatching { device.signEnrollment(challenge.copy(installationId = "b".repeat(64))) }.isFailure)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            assertNull("Lookup must not silently mint a replacement authority", keyStore.existing())
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
}
