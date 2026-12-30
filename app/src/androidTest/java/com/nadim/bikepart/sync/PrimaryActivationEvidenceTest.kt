package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import java.util.UUID
import java.security.KeyStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PrimaryActivationEvidenceTest {
    private val member = ShopMembership("synthetic-owner", ShopRole.Owner, emptySet())

    @Test fun activeSelectedKeyCannotSilentlyBindFreshRoomWithoutPendingChallenge() = runBlocking {
        withWorkspace { shop, scope, signer, _, _ ->
            val client = PrimaryCheckoutClient(scope, member.uid) { action, _ ->
                check(action == "AuthorityStatus")
                JSONObject().put("state", "active").put("primaryInstallationId", signer.publicIdentity.installationId)
                    .put("authorityEpoch", 1L).put("lastConfirmedSequence", 0L)
            }
            assertTrue(runCatching { shop.activatePrimaryCheckout(scope, client, signer, member) { true } }.isFailure)
            assertNull(shop.primaryLocalAuthority())
        }
    }

    @Test fun onlySameDurablePreparedWorkspaceRecoversActuallyLostActivationResponse() = runBlocking {
        withWorkspace { shop, scope, signer, context, name ->
            var serverState = "preparing"
            var finishes = 0
            val challengeId = UUID.randomUUID().toString()
            val client = PrimaryCheckoutClient(scope, member.uid) { action, _ ->
                when (action) {
                    "AuthorityStatus" -> JSONObject().put("state", serverState).put("primaryInstallationId", signer.publicIdentity.installationId)
                        .put("authorityEpoch", 1L).put("lastConfirmedSequence", 0L)
                    "BeginActivation" -> JSONObject().put("challengeId", challengeId).put("scope", scope.json())
                        .put("actorUid", member.uid).put("installationId", signer.publicIdentity.installationId)
                        .put("authorityEpoch", 1L).put("baselineSequence", 0L).put("publicRevision", 0L).put("privateRevision", 0L)
                        .put("audienceKey", primaryHistoryAudience(member)).put("nonce", "a".repeat(64)).put("expiresAt", 999999L)
                    "FinishActivation" -> {
                        finishes++
                        serverState = "active"
                        throw PrimaryCheckoutFailure("retry")
                    }
                    else -> error("Unexpected $action")
                }
            }
            assertTrue(runCatching { shop.activatePrimaryCheckout(scope, client, signer, member) { true } }.isFailure)
            assertEquals("active", serverState)
            assertNull(shop.primaryLocalAuthority())
            assertEquals(1, finishes)
            val backup = shop.captureLocalBackup()
            try {
                assertFalse("primary_activation_pending" in com.nadim.bikepart.shop.LocalBackup.read(context, backup.file).tables)
            } finally { backup.file.delete() }
            Shop.open(context, name, primarySharedRuntime = true).use { reopened ->
                val setup = PrimaryDeviceSetup(member, { signer }, { error("Existing key") }) { client }
                assertTrue(setup.inspect(reopened, true) { true }.mayActivate)
                assertTrue(setup.activate(reopened) { true }.localReady)
                assertEquals(1, finishes)
                assertEquals(0L, reopened.primaryLocalAuthority()?.lastConfirmedSequence)
            }
        }
    }

    @Test fun staleCatalogRevisionDoesNotSignOrActivateEvenWithExactStock() = runBlocking {
        withWorkspace { shop, scope, signer, _, _ ->
            var finishes = 0
            val client = PrimaryCheckoutClient(scope, member.uid) { action, _ ->
                when (action) {
                    "AuthorityStatus" -> JSONObject().put("state", "preparing").put("primaryInstallationId", signer.publicIdentity.installationId)
                        .put("authorityEpoch", 1L).put("lastConfirmedSequence", 0L)
                    "BeginActivation" -> JSONObject().put("challengeId", UUID.randomUUID().toString()).put("scope", scope.json())
                        .put("actorUid", member.uid).put("installationId", signer.publicIdentity.installationId)
                        .put("authorityEpoch", 1L).put("baselineSequence", 0L).put("publicRevision", 2L).put("privateRevision", 0L)
                        .put("audienceKey", primaryHistoryAudience(member)).put("nonce", "a".repeat(64)).put("expiresAt", 999999L)
                    "FinishActivation" -> { finishes++; error("Stale metadata must never sign") }
                    else -> error("Unexpected $action")
                }
            }
            val failure = runCatching { shop.activatePrimaryCheckout(scope, client, signer, member) { true } }.exceptionOrNull()
            assertEquals("authority-catalog-waiting", (failure as? PrimaryCheckoutFailure)?.reason)
            assertEquals(0, finishes)
            assertNull(shop.primaryLocalAuthority())
        }
    }

    private suspend fun withWorkspace(run: suspend (Shop, PrimaryCheckoutScope, PrimaryCheckoutDeviceSigner, Context, String) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-evidence-" + UUID.randomUUID() + ".db"
        val alias = "activation-evidence-key-" + UUID.randomUUID()
        val signer = PrimaryCheckoutDeviceKeyStore(alias).createForEnrollment()
        try {
            Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
                run(shop, scope, signer, context, name)
            }
        } finally {
            context.deleteDatabase(name)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
}
