package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.CorrectionKind
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrimaryCheckoutCallableEmulatorTest {
    private val project = "demo-bikepart-permissions"
    private val shop = "primary-checkout-callable-shop"
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun realOwnerActivatesEmptyRoomAndPublishesSignedSaleOnceAfterLostResponse() = runBlocking {
        val authPort = port("liveAuthPort")
        val firestorePort = port("liveFirestorePort")
        val functionPort = port("primaryCheckoutFunctionsPort")
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val ownerApp = FirebaseApp.initializeApp(context, options, "primary-owner-" + UUID.randomUUID())
        val adminApp = FirebaseApp.initializeApp(context, options, "primary-admin-" + UUID.randomUUID())
        val staffApp = FirebaseApp.initializeApp(context, options, "primary-staff-" + UUID.randomUUID())
        val alias = "bikepart-primary-enrollment-test-" + UUID.randomUUID()
        val dbName = "primary-activation-" + UUID.randomUUID() + ".db"
        val localShop = Shop.open(context, dbName)
        try {
            withTimeout(240_000) {
                val owner = FirebaseAuth.getInstance(ownerApp).apply { useEmulator("127.0.0.1", authPort) }
                val admin = FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1", authPort) }
                val ownerUid = requireNotNull(owner.signInAnonymously().awaitResult().user).uid
                val adminUid = requireNotNull(admin.signInAnonymously().awaitResult().user).uid
                val staff = FirebaseAuth.getInstance(staffApp).apply { useEmulator("127.0.0.1", authPort) }
                val staffUid = requireNotNull(staff.signInAnonymously().awaitResult().user).uid
                val scope = PrimaryCheckoutScope(project, shop, localShop.datasetId(), UUID.randomUUID().toString(), 0)
                val root = "http://127.0.0.1:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$shop"
                seed("$root/members/$ownerUid", mapOf("active" to true, "role" to "owner", "permissions" to listOf("editProducts")))
                seed("$root/members/$adminUid", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
                seed("$root/sync/live", mapOf("schemaVersion" to 2, "minimumClientProtocol" to 2,
                    "datasetId" to scope.datasetId, "epoch" to scope.liveEpoch, "state" to "active"))
                val ownerClient = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutHttpTransport(owner, ownerUid, project, functionPort))
                val adminClient = PrimaryCheckoutClient(scope, adminUid, PrimaryCheckoutHttpTransport(admin, adminUid, project, functionPort))
                val ownerTransport = PrimaryCheckoutHttpTransport(owner, ownerUid, project, functionPort)
                val signer = verifyDeviceSetup(localShop, scope, alias, ownerApp, owner, admin, ownerUid, adminUid,
                    firestorePort, functionPort, ownerClient, adminClient, ownerTransport)
                val member = ShopMembership(ownerUid, ShopRole.Owner, setOf(ShopPermission.EditProducts))
                val category = localShop.snapshot().categories.first()
                val generation = "$root/liveGenerations/${scope.liveEpoch}"
                val categoryKey = "categories-${category.id}"
                val stamp = mapOf("editedAtMillis" to "1000", "counter" to "0", "actorId" to ownerUid,
                    "operationId" to UUID.randomUUID().toString())
                val productId = localShop.createProductAsPrimary(scope, signer, member, UUID.randomUUID().toString(),
                    "Synthetic pad", category.id, "", "10", "25") { true }
                val opening = localShop.pendingPrimaryLedger().single()
                // Missing metadata is a recoverable dependency, never a reason to skip the signed opening.
                val waiting = runCatching { localShop.publishNextPrimaryStock(scope, ownerClient) { true } }.exceptionOrNull()
                assertEquals("authority-catalog-waiting", (waiting as PrimaryCheckoutFailure).reason)
                assertEquals(opening, localShop.pendingPrimaryLedger().single())
                seed("$generation/publicHeads/$categoryKey", mapOf("recordKey" to categoryKey,
                    "fields" to mapOf("name" to category.name, "position" to "0"),
                    "stamps" to mapOf("name" to stamp, "position" to stamp), "deleted" to false,
                    "dependencies" to emptyList<String>(), "recordedAtMillis" to 1000))
                val cart = localShop.createCart()
                val version = localShop.saveCart(cart, 0L, "Synthetic", mapOf(productId to "3"))
                val router = PrimaryCheckoutRouter(signer) { throw PrimaryCheckoutFailure("retry") }
                assertTrue(runCatching {
                    router.checkout(localShop, cart, version, "100", member, ShopAccess.Status.Verified, true) { true }
                }.isFailure)
                assertEquals(10L, localShop.snapshot().products.single().quantity)
                assertTrue(localShop.salesForTest().isEmpty())
                val offline = router.checkout(localShop, cart, version, "100", member, ShopAccess.Status.Offline, false) { true }
                val sale = (offline as PrimaryCheckoutOutcome.Confirmed).sale
                assertTrue(offline.freshlyCommitted)
                assertEquals(cart, sale.id)
                assertEquals(7L, localShop.snapshot().products.single().quantity)
                assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
                assertEquals("10", serverString("$root/stockBalances/$productId", "onHand"))
                val session = LiveSyncSession(scope.datasetId, scope.liveEpoch, member)
                localShop.stageLiveCommit(serverCommit(generation, 1), session) { true }
                assertEquals(1L, localShop.liveSyncAppliedRevision(session))
                assertEquals(7L, localShop.snapshot().products.single().quantity)
                assertEquals(10L, localShop.openingHistory(productId).single().quantity)
                val journal = localShop.pendingPrimaryLedger().single()
                assertTrue(localShop.hasUnconfirmedPrimarySale(sale.id))
                val lostSale = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, data ->
                    val result = ownerTransport.call(action, data)
                    if (action == "PublishSale") throw PrimaryCheckoutFailure("retry")
                    result
                })
                assertTrue(runCatching { localShop.publishNextPrimaryStock(scope, lostSale) { true } }.isFailure)
                assertEquals(journal, localShop.pendingPrimaryLedger().single())
                assertEquals(2L, ownerClient.status().lastConfirmedSequence)
                val wrongResponse = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, data ->
                    ownerTransport.call(action, data).put("payloadSha256", "0".repeat(64))
                })
                assertTrue(runCatching { localShop.publishNextPrimaryStock(scope, wrongResponse) { true } }.isFailure)
                assertEquals(journal, localShop.pendingPrimaryLedger().single())
                val changedSession = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, data ->
                    ownerTransport.call(action, data)
                })
                var current = true
                val responseAfterSwitch = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, data ->
                    ownerTransport.call(action, data).also { current = false }
                })
                assertTrue(runCatching { localShop.publishNextPrimaryStock(scope, responseAfterSwitch) { current } }.isFailure)
                assertEquals(journal, localShop.pendingPrimaryLedger().single())
                assertTrue(localShop.publishNextPrimaryStock(scope, changedSession) { true })
                assertTrue(localShop.pendingPrimaryLedger().isEmpty())
                assertTrue(!localShop.hasUnconfirmedPrimarySale(sale.id))
                assertTrue(!localShop.publishNextPrimaryStock(scope, ownerClient) { true })
                assertEquals(2L, ownerClient.status().lastConfirmedSequence)
                assertEquals("7", serverString("$root/stockBalances/$productId", "onHand"))
                assertEquals(journal.payload, serverString("$root/sales/$cart", "payloadJson"))
                assertEquals(1, localShop.salesForTest().size)
                val movementMember = ShopMembership(ownerUid, ShopRole.Owner, setOf(ShopPermission.ReceiveStock, ShopPermission.CorrectStock))
                seed("$root/members/$ownerUid", mapOf("active" to true, "role" to "owner",
                    "permissions" to listOf("receiveStock", "correctStock")))
                val arrivalId = UUID.randomUUID().toString()
                val correctionId = UUID.randomUUID().toString()
                localShop.receiveStockAsPrimary(scope, signer, movementMember, arrivalId, productId, "3", "20") { true }
                localShop.correctStockAsPrimary(scope, signer, movementMember, correctionId, productId, CorrectionKind.Damage,
                    "1", "Synthetic damage") { true }
                assertEquals(9L, localShop.snapshot().products.single().quantity)
                val movements = localShop.pendingPrimaryLedger()
                assertEquals(listOf("arrival", "correction"), movements.map { it.kind })
                assertEquals(listOf(3L, 4L), movements.map { it.sequence })
                assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
                assertEquals("10", serverString("$root/stockBalances/$productId", "onHand"))
                assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
                assertEquals("9", serverString("$root/stockBalances/$productId", "onHand"))
                assertEquals(4L, ownerClient.status().lastConfirmedSequence)
                assertEquals(movements[0].payload, serverString("$root/stockOperations/$arrivalId", "payloadJson"))
                assertEquals(movements[1].payload, serverString("$root/stockOperations/$correctionId", "payloadJson"))
                assertTrue(localShop.pendingPrimaryLedger().isEmpty())
                // A delayed accepted delete must not undo a newer local restore.
                val elevated = movementMember.copy(role = ShopRole.Admin)
                seed("$root/members/$ownerUid", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
                localShop.deleteProductAsPrimary(scope, signer, elevated, UUID.randomUUID().toString(), productId) { true }
                localShop.restoreProductAsPrimary(scope, signer, elevated, UUID.randomUUID().toString(), productId) { true }
                assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
                val adminSession = LiveSyncSession(scope.datasetId, scope.liveEpoch, elevated)
                localShop.stageLiveCommit(serverCommit(generation, 2), adminSession) { true }
                assertEquals(2L, localShop.liveSyncAppliedRevision(adminSession))
                assertTrue(!localShop.snapshot().products.single().deleted)
                assertEquals(9L, localShop.snapshot().products.single().quantity)
                assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
                localShop.stageLiveCommit(serverCommit(generation, 3), adminSession) { true }
                assertEquals(3L, localShop.liveSyncAppliedRevision(adminSession))
                assertTrue(!localShop.snapshot().products.single().deleted)
                localShop.correctStockAsPrimary(scope, signer, elevated, UUID.randomUUID().toString(), productId,
                    CorrectionKind.PhysicalCount, "0", "Synthetic zero") { true }
                localShop.archiveProductAsPrimary(scope, signer, elevated, UUID.randomUUID().toString(), productId) { true }
                assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
                assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
                localShop.stageLiveCommit(serverCommit(generation, 4), adminSession) { true }
                assertEquals(4L, localShop.liveSyncAppliedRevision(adminSession))
                assertTrue(localShop.snapshot().products.single().archived)
                assertEquals(0L, localShop.snapshot().products.single().quantity)
                assertEquals("0", serverString("$root/stockBalances/$productId", "onHand"))
                assertEquals(8L, ownerClient.status().lastConfirmedSequence)
                verifySecondaryRequestTransport(localShop, scope, signer, elevated, category, ownerClient, root, staffUid,
                    staff, functionPort, alias, ownerUid, ownerTransport)
                val id = verifyRichCatalogOpening(localShop, scope, signer, elevated, category.id, ownerClient, ownerTransport, ownerUid, root, generation)
                verifyRetainedDeletedProduct(localShop, scope, signer, elevated, category.id, ownerClient, root)
                verifyFreshFollower(localShop, scope, root, staffUid, staff, staffApp, firestorePort, functionPort)
                val replaced = verifyHistoricalFollowerHandoff(localShop, scope, root, ownerUid, ownerClient, adminClient, ownerTransport,
                    ownerApp, owner, signer, alias, id, elevated, staffUid, staffApp, staff, functionPort)
                try { verifyLostPrimaryRecovery(scope, root, ownerUid, ownerClient, adminClient, ownerApp, owner, alias, replaced) }
                finally { context.deleteDatabase(replaced.name) }
                owner.signOut()
                assertTrue(runCatching { ownerClient.status() }.isFailure)
            }
        } finally {
            localShop.close()
            context.deleteDatabase(dbName)
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null); deleteEntry(alias); deleteEntry(alias + "-staff"); deleteEntry(alias + "-other"); deleteEntry(alias + "-replacement"); deleteEntry(alias + "-lost-replacement")
            }
            ownerApp.delete()
            adminApp.delete()
            staffApp.delete()
        }
    }

    private suspend fun verifyRichCatalogOpening(localShop: Shop, scope: PrimaryCheckoutScope,
        signer: PrimaryCheckoutDeviceSigner, elevated: ShopMembership, categoryId: String, ownerClient: PrimaryCheckoutClient,
        ownerTransport: PrimaryCheckoutTransport, ownerUid: String, root: String, generation: String): String {
        // The real product form includes product-owned custom fields.
        seed("$root/members/$ownerUid", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
        val fieldId = UUID.randomUUID().toString()
        val optionId = UUID.randomUUID().toString()
        val draft = com.nadim.bikepart.shop.CatalogDraft("Synthetic custom opening", categoryId, "Synthetic",
            attributes = mapOf(fieldId to com.nadim.bikepart.shop.AttributeValue.Choices(setOf(optionId))),
            customFields = listOf(com.nadim.bikepart.shop.DraftField(fieldId, "Variant",
                com.nadim.bikepart.shop.AttributeType.SingleChoice, true, "",
                listOf(com.nadim.bikepart.shop.AttributeOption(optionId, fieldId, "Synthetic choice")))))
        val operation = UUID.randomUUID().toString()
        val connection = PrimaryCheckoutConnection(ownerClient,
            SecondaryCheckoutClient(scope, ownerUid, ownerTransport), signer)
        val catalogRouter = PrimaryCatalogRouter(signer) { connection }
        val failedRouter = PrimaryCatalogRouter(signer) { throw PrimaryCheckoutFailure("retry") }
        assertTrue(runCatching { failedRouter.execute(localShop, elevated, ShopAccess.Status.Verified, true, { true }) { _, _, _ ->
            error("online failure must never become a local catalog write")
        } }.isFailure)
        assertTrue(localShop.pendingPrimaryLedger().isEmpty())
        val id = catalogRouter.execute(localShop, elevated, ShopAccess.Status.Offline, false, { true }) { verifiedScope, device, active ->
            localShop.createFromCatalogAsPrimary(verifiedScope, device, elevated, operation, draft, "4", "28",
                buyingPriceRupees = "13", sessionCurrent = active)
        }
        assertEquals(operation, id)
        assertEquals(id, catalogRouter.execute(localShop, elevated, ShopAccess.Status.Verified, true, { true }) { verifiedScope, device, active ->
            localShop.createFromCatalogAsPrimary(verifiedScope, device, elevated, operation, draft, "4", "28",
                buyingPriceRupees = "13", sessionCurrent = active)
        })
        assertTrue(runCatching { localShop.createFromCatalogAsPrimary(scope, signer, elevated, operation,
            draft, "5", "28", buyingPriceRupees = "13") { true } }.isFailure)
        val catalogOpening = localShop.pendingPrimaryLedger().single()
        assertEquals(id, catalogOpening.operationId)
        val changes = JSONObject(catalogOpening.payload).getJSONObject("catalog").getJSONArray("changes")
        assertEquals(3, changes.length())
        val snapshot = localShop.snapshot()
        val actual = snapshot.products.single { it.id == id }
        assertEquals(4L, actual.quantity)
        val custom = snapshot.attributes.single { it.productId == id }
        assertEquals(com.nadim.bikepart.shop.AttributeType.SingleChoice, custom.type)
        assertEquals(1, actual.attributes.size)
        assertEquals(setOf(custom.id), actual.attributes.keys)
        assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
        assertEquals("4", serverString("$root/stockBalances/$id", "onHand"))
        assertEquals("Variant", serverString("$generation/publicHeads/attributes-${custom.id}", "fields.name"))
        assertEquals("Synthetic custom opening", serverString("$generation/publicHeads/products-$id", "fields.title"))
        assertTrue(!localShop.publishNextPrimaryStock(scope, ownerClient) { true })
        assertTrue(runCatching { catalogRouter.execute(localShop, elevated, ShopAccess.Status.Verified, true, { true }) { verifiedScope, device, active ->
            localShop.archiveProductAsPrimary(verifiedScope, device, elevated, UUID.randomUUID().toString(), id, active)
        } }.isFailure)
        assertTrue(!localShop.snapshot().products.single { it.id == id }.archived)
        return id
    }

    private suspend fun verifyRetainedDeletedProduct(localShop: Shop, scope: PrimaryCheckoutScope,
        signer: PrimaryCheckoutDeviceSigner, elevated: ShopMembership, categoryId: String, client: PrimaryCheckoutClient, root: String) {
        val retained = localShop.createProductAsPrimary(scope, signer, elevated, UUID.randomUUID().toString(),
            "Synthetic retained deleted stock", categoryId, "", "2", "25") { true }
        assertTrue(localShop.publishNextPrimaryStock(scope, client) { true })
        localShop.deleteProductAsPrimary(scope, signer, elevated, UUID.randomUUID().toString(), retained) { true }
        assertTrue(localShop.publishNextPrimaryStock(scope, client) { true })
        assertEquals("2", serverString("$root/stockBalances/$retained", "onHand"))
    }

    private data class ReplacementFixture(val name: String, val signer: PrimaryCheckoutDeviceSigner,
        val member: ShopMembership, val productId: String)

    /** Real normal handoff: old local seal, verified replacement setup, activation
     * and a new signed stock mutation with the global sequence preserved. */
    private suspend fun verifyCrossEpochFeed(localShop: Shop, scope: PrimaryCheckoutScope, root: String,
        ownerUid: String, client: PrimaryCheckoutClient, admin: PrimaryCheckoutClient, transport: PrimaryCheckoutTransport,
        ownerApp: FirebaseApp, owner: FirebaseAuth, oldSigner: PrimaryCheckoutDeviceSigner, alias: String, productId: String): ReplacementFixture {
        val prior = client.status()
        val oldEpoch = requireNotNull(prior.authorityEpoch)
        val priorSequence = requireNotNull(prior.lastConfirmedSequence)
        val replacement = PrimaryCheckoutDeviceKeyStore(alias + "-replacement").createForEnrollment()
        val epoch = oldEpoch + 1
        seed("$root/members/$ownerUid", mapOf("active" to true, "role" to "owner", "permissions" to listOf("receiveStock", "correctStock")))
        val member = ShopMembership(ownerUid, ShopRole.Owner, setOf(ShopPermission.ReceiveStock, ShopPermission.CorrectStock))
        // The checkout Owner has one unconfirmed signed stock movement.
        // A different authenticated Admin starts the transfer but cannot
        // re-sign the owner's immutable local journal entry.
        localShop.receiveStockAsPrimary(scope, oldSigner, member, UUID.randomUUID().toString(), productId, "1", "0") { true }
        assertEquals(priorSequence + 1, localShop.pendingPrimaryLedger().single().sequence)
        assertEquals("draining", admin.requestDrain(prior).state)
        val adminMember = ShopMembership(admin.actorUid, ShopRole.Admin, emptySet())
        val noExecutorRequests = SecondaryCheckoutClient(scope, admin.actorUid, PrimaryCheckoutTransport { _, _ ->
            error("Wrong actor must be blocked before issuing any queue action")
        })
        val wrongActor = PrimaryCheckoutProcessor(admin, noExecutorRequests, oldSigner, adminMember)
        val blocked = wrongActor.drainOnce(localShop) { true }
        assertEquals("original-actor-required", blocked.blockedReason)
        assertEquals(priorSequence, client.status().lastConfirmedSequence)
        assertEquals(priorSequence + 1, localShop.pendingPrimaryLedger().single().sequence)
        val processor = PrimaryCheckoutProcessor(client, SecondaryCheckoutClient(scope, ownerUid, transport), oldSigner, member,
            SecondaryStockRequestClient(scope, ownerUid, transport))
        var lostSealResponse = false
        val lossyClient = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, payload ->
            transport.call(action, payload).also {
                if (action == "FinishSeal") {
                    lostSealResponse = true
                    throw PrimaryCheckoutFailure("retry")
                }
            }
        })
        val lossyProcessor = PrimaryCheckoutProcessor(lossyClient, SecondaryCheckoutClient(scope, ownerUid, transport), oldSigner,
            member, SecondaryStockRequestClient(scope, ownerUid, transport))
        assertTrue(runCatching { lossyProcessor.drainOnce(localShop) { true } }.isFailure)
        assertTrue(lostSealResponse)
        assertEquals("sealed", localShop.primaryLocalAuthority()?.drainState)
        assertEquals("retired", processor.drainOnce(localShop) { true }.state)
        assertEquals("retired", client.status().state)
        assertEquals("sealed", localShop.primaryLocalAuthority()?.drainState)
        assertTrue(requireNotNull(localShop.primaryLocalAuthority()).blocked)
        val beforeSequence = priorSequence + 1
        assertEquals(beforeSequence, client.status().lastConfirmedSequence)
        assertEquals(replacement.publicIdentity.installationId, client.enroll(replacement))
        val prepared = admin.prepare(replacement.publicIdentity.installationId)
        assertEquals("preparing", prepared.state)
        assertEquals(epoch, prepared.authorityEpoch)
        assertEquals(beforeSequence, prepared.lastConfirmedSequence)
        assertEquals(prepared, client.status())
        val before = localShop.snapshot().products.single { it.id == productId }.quantity
        val snapshot = client.stockSnapshotPage(epoch, null, null)
        assertEquals(before, snapshot.heads.single { it.productId == productId }.onHand)
        assertTrue(snapshot.heads.all { it.authorityEpoch == epoch })
        val operation = UUID.randomUUID().toString()
        val payload = JSONObject().put("schemaVersion", 1).put("kind", "arrival").put("actorUid", ownerUid)
            .put("operationId", operation).put("productId", productId).put("quantity", "1")
            .put("before", before.toString()).put("after", (before + 1).toString()).put("recordedAt", "123456").toString()
        val oldProof = PrimaryStockProof(scope, oldEpoch, oldSigner.publicIdentity.installationId, ownerUid, operation,
            beforeSequence + 1, secondaryPayloadHash(payload))
        assertTrue(runCatching { client.publishStockOperation("arrival", oldProof, payload, oldSigner.signStock(oldProof)) }.isFailure)
        val proof = oldProof.copy(authorityEpoch = epoch, installationId = replacement.publicIdentity.installationId)
        assertTrue(runCatching { client.publishStockOperation("arrival", proof, payload, replacement.signStock(proof)) }.isFailure)
        val targetName = "real-primary-replacement-" + UUID.randomUUID() + ".db"
        val firestore = FirebaseFirestore.getInstance(ownerApp)
        val downloader = PhoneSetupDownloader(context, firestore.collection("shops").document(shop), owner,
            primaryProjectionFactory = { verified, actor, current ->
                check(verified == VerifiedShop(scope.datasetId, scope.liveEpoch) && actor == member && current())
                PrimaryFreshSetupProjection(client, actor)
            })
        try {
            // Cannot activate an empty or incomplete local store against the
            // nonzero confirmed past; actual verified fresh setup is mandatory.
            Shop.open(context, targetName, primarySharedRuntime = true).use { target ->
                assertTrue(runCatching { target.activatePrimaryCheckout(scope, client, replacement, member) { true } }.isFailure)
                assertEquals("preparing", client.status().state)
                assertEquals(SetupResult.Ready, downloader.setup(target, member, { true },
                    { error("Replacement must use strict verified staging") }, VerifiedShop(scope.datasetId, scope.liveEpoch),
                    validateAndActivate = { _, _ -> error("Replacement must not use portable restore") }))
            }
            Shop.open(context, targetName, primarySharedRuntime = true).use { target ->
                assertEquals(localShop.snapshot().products.associate { it.id to it.quantity },
                    target.snapshot().products.associate { it.id to it.quantity })
                assertNull(target.primaryLocalAuthority())
                assertEquals(beforeSequence, target.primaryProjectionSequence(scope, epoch))
                assertEquals(beforeSequence, target.primaryHistorySequence(scope, epoch, member))
                val setup = PrimaryDeviceSetup(member, { replacement }, { error("Already enrolled") }) { client }
                assertTrue(setup.inspect(target, true) { true }.mayActivate)
                val lost = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, body ->
                    transport.call(action, body).also { if (action == "FinishActivation") throw PrimaryCheckoutFailure("retry") }
                })
                assertTrue(runCatching { target.activatePrimaryCheckout(scope, lost, replacement, member) { true } }.isFailure)
                assertNull(target.primaryLocalAuthority())
                assertEquals("active", client.status().state)
                assertTrue(setup.inspect(target, true) { true }.mayActivate)
                assertTrue(setup.activate(target) { true }.localReady)
                val grant = requireNotNull(target.primaryLocalAuthority())
                assertEquals(beforeSequence, grant.lastLocalSequence)
                assertEquals(beforeSequence, grant.lastConfirmedSequence)
                assertEquals(epoch, grant.authorityEpoch)
                target.receiveStockAsPrimary(scope, replacement, member, operation, productId, "1", "0") { true }
                assertEquals(beforeSequence + 1, target.pendingPrimaryLedger().single().sequence)
                assertTrue(target.publishNextPrimaryStock(scope, client) { true })
                assertEquals(before + 1, target.snapshot().products.single { it.id == productId }.quantity)
                assertEquals(beforeSequence + 1, client.status().lastConfirmedSequence)
            }
        } catch (failure: Throwable) { context.deleteDatabase(targetName); throw failure }
        try {
        verifyNoSilentReactivation(scope, client, replacement, member, downloader)
        val projection = client.projectionPage(epoch, beforeSequence)
        assertEquals(beforeSequence + 1, projection.nextSequence)
        assertEquals(before + 1, projection.heads.single().onHand)
        var cursor = 0L
        var audience: String? = null
        var sawOriginal = false
        var sawReplacement = false
        while (cursor < beforeSequence + 1) {
            val history = client.historyPage(epoch, cursor, audience)
            for (entry in history.entries) {
                if (entry.sequence <= beforeSequence) { assertEquals(oldEpoch, entry.authorityEpoch); sawOriginal = true }
                else { assertEquals(epoch, entry.authorityEpoch); assertEquals(operation, entry.operationId); sawReplacement = true }
            }
            cursor = history.nextSequence; audience = history.audienceKey
        }
        assertTrue(sawOriginal && sawReplacement)
        return ReplacementFixture(targetName, replacement, member, productId)
        } catch (failure: Throwable) { context.deleteDatabase(targetName); throw failure }
    }

    private suspend fun verifyNoSilentReactivation(scope: PrimaryCheckoutScope, client: PrimaryCheckoutClient,
        selected: PrimaryCheckoutDeviceSigner, member: ShopMembership, downloader: PhoneSetupDownloader) {
        val name = "synthetic-wiped-primary-" + UUID.randomUUID() + ".db"
        try {
            val before = client.status()
            // Simulate loss of only the local Room workspace while retaining
            // the signing key. Never reconstruct stock authority from server
            // quantities; unknown unsynced sales require physical recovery.
            Shop.open(context, name, primarySharedRuntime = true).use { fresh ->
                assertEquals(SetupResult.Ready, downloader.setup(fresh, member, { true },
                    { error("Strict setup staging only") }, VerifiedShop(scope.datasetId, scope.liveEpoch),
                    validateAndActivate = { _, _ -> error("No portable restore") }))
            }
            Shop.open(context, name, primarySharedRuntime = true).use { fresh ->
                val setup = PrimaryDeviceSetup(member, { selected }, { error("Existing key") }) { client }
                assertTrue(!setup.inspect(fresh, true) { true }.mayActivate)
                assertTrue(runCatching { fresh.activatePrimaryCheckout(scope, client, selected, member) { true } }.isFailure)
                assertNull(fresh.primaryLocalAuthority())
                assertEquals(before, client.status())
            }
        } finally { context.deleteDatabase(name) }
    }

    /** Keep a real secondary open across the old primary's normal retirement.
     * One sale was confirmed but its receipt was never downloaded. Another
     * immutable request was marked attempted locally but never reached Firebase.
     * The new epoch recovers both without performing an old stock write. */
    private suspend fun verifyHistoricalFollowerHandoff(localShop: Shop, scope: PrimaryCheckoutScope, root: String,
        ownerUid: String, ownerClient: PrimaryCheckoutClient, admin: PrimaryCheckoutClient, ownerTransport: PrimaryCheckoutHttpTransport,
        ownerApp: FirebaseApp, owner: FirebaseAuth, signer: PrimaryCheckoutDeviceSigner, alias: String, productId: String,
        elevated: ShopMembership, staffUid: String, staffApp: FirebaseApp, staff: FirebaseAuth, functionPort: Int): ReplacementFixture {
        val staffMember = ShopMembership(staffUid, ShopRole.Staff, setOf(ShopPermission.Checkout))
        seed("$root/members/$staffUid", mapOf("active" to true, "role" to "staff", "permissions" to listOf("checkout")))
        val staffTransport = PrimaryCheckoutHttpTransport(staff, staffUid, project, functionPort)
        val staffClient = PrimaryCheckoutClient(scope, staffUid, staffTransport)
        val staffSigner = requireNotNull(PrimaryCheckoutDeviceKeyStore(alias + "-staff").existing())
        val requests = SecondaryCheckoutClient(scope, staffUid, staffTransport)
        val downloader = PhoneSetupDownloader(context, FirebaseFirestore.getInstance(staffApp).collection("shops").document(shop), staff,
            primaryProjectionFactory = { verified, actor, current ->
                check(verified == VerifiedShop(scope.datasetId, scope.liveEpoch) && actor == staffMember && current())
                PrimaryFreshSetupProjection(staffClient, actor)
            })
        val name = "historical-follower-" + UUID.randomUUID() + ".db"
        val old = staffClient.status()
        val epoch = requireNotNull(old.authorityEpoch)
        val requestId = UUID.randomUUID().toString()
        val uncertainId = UUID.randomUUID().toString()
        var oldCart = ""
        var uncertainCart = ""
        var replaced: ReplacementFixture? = null
        var completed = false
        try {
            Shop.open(context, name, primarySharedRuntime = true).use { target ->
                assertEquals(SetupResult.Ready, downloader.setup(target, staffMember, { true },
                    { error("Strict fresh follower staging only") }, VerifiedShop(scope.datasetId, scope.liveEpoch),
                    validateAndActivate = { _, _ -> error("No portable restore") }))
            }
            Shop.open(context, name, primarySharedRuntime = true).use { follower ->
                oldCart = follower.createDailyDraft()
                val oldVersion = follower.saveCart(oldCart, 0L, "Synthetic historical", mapOf(productId to "1"),
                    customerPhone = "+1 202 555 0100", customerAddress = "Synthetic historical private address")
                follower.captureSecondaryCheckoutRequest(scope, old, staffSigner, staffMember, requestId,
                    oldCart, oldVersion, "100") { true }
                val submitted = follower.submitSecondaryCheckoutRequest(requestId, requests, staffSigner, staffMember) { true }
                assertEquals("pending", submitted.state)
                val primary = SecondaryCheckoutClient(scope, ownerUid, ownerTransport)
                localShop.claimSecondaryCheckoutRequest(submitted.summary(), primary, signer, elevated) { true }
                localShop.executeClaimedSecondaryCheckout(requestId, scope, signer, elevated) { true }
                assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
                assertEquals("pending", follower.secondaryCheckoutRequest(requestId)?.state)
                assertNull(follower.receipt(oldCart))
                assertTrue(follower.customerContactOutbox().none { it.saleId == oldCart })
                assertTrue(follower.findCustomerContacts("5550100").isEmpty())
                uncertainCart = follower.createDailyDraft()
                val uncertainVersion = follower.saveCart(uncertainCart, 0L, "Synthetic unsent", mapOf(productId to "1"))
                follower.captureSecondaryCheckoutRequest(scope, old, staffSigner, staffMember, uncertainId,
                    uncertainCart, uncertainVersion, "100") { true }
                val noNetwork = SecondaryCheckoutClient(scope, staffUid, PrimaryCheckoutTransport { _, _ -> throw PrimaryCheckoutFailure("retry") })
                assertTrue(runCatching { follower.submitSecondaryCheckoutRequest(uncertainId, noNetwork, staffSigner, staffMember) { true } }.isFailure)
                assertEquals("submit-pending", follower.secondaryCheckoutRequest(uncertainId)?.state)
            }
            replaced = verifyCrossEpochFeed(localShop, scope, root, ownerUid, ownerClient, admin, ownerTransport, ownerApp, owner, signer, alias, productId)
            val newStatus = staffClient.status()
            assertEquals(epoch + 1, newStatus.authorityEpoch)
            Shop.open(context, name, primarySharedRuntime = true).use { follower ->
                val processor = PrimaryCheckoutProcessor(staffClient, requests, staffSigner, staffMember,
                    SecondaryStockRequestClient(scope, staffUid, staffTransport))
                repeat(10) { processor.drainOnce(follower) { true } }
                assertEquals("applied", follower.secondaryCheckoutRequest(requestId)?.state)
                val row = requireNotNull(follower.secondaryCheckoutRequest(uncertainId))
                assertEquals("rejected", row.state);assertEquals("never-admitted", row.rejectionReason)
                assertEquals(staffUid, follower.receipt(oldCart)?.cashierUid)
                assertEquals(1, follower.salesForTest().count { it.id == oldCart })
                assertEquals("Synthetic historical private address", follower.findCustomerContacts("5550100").single().address)
                assertEquals(1, follower.customerContactOutbox().count { it.saleId == oldCart })
                assertFalse(requireNotNull(follower.secondaryCheckoutRequest(requestId)?.receiptPayload).contains("Synthetic historical private address"))
                assertNull(follower.receipt(uncertainCart))
                val current = staffClient.stockSnapshotPage(epoch + 1, null, null)
                assertEquals(current.heads.single { it.productId == productId }.onHand,
                    follower.snapshot().products.single { it.id == productId }.quantity)
                assertEquals(newStatus.lastConfirmedSequence, follower.primaryProjectionSequence(scope, epoch + 1))
                assertNull(follower.primaryLocalAuthority())
                // The non-admitted draft can now be modified, not automatically sold.
                val snapshot = SecondaryCheckoutCart.read(row.payload)
                follower.saveCart(uncertainCart, snapshot.editVersion, "Reviewed after verified non-admission", mapOf(productId to "1"))
                assertNull(follower.receipt(uncertainCart))
            }
            completed = true
            return requireNotNull(replaced)
        } finally {
            context.deleteDatabase(name)
            if (!completed) replaced?.let { context.deleteDatabase(it.name) }
        }
    }

    /** Actual local Auth/Firestore/Functions through the Android recovery wire.
     * A count is not a sale. Missing counts keep checkout frozen, retries
     * preserve the exact audited result, and the replacement gets the verified
     * counted baseline rather than blindly reusing a lost phone's quantities. */
    private suspend fun verifyLostPrimaryRecovery(scope: PrimaryCheckoutScope, root: String, ownerUid: String,
        ownerClient: PrimaryCheckoutClient, admin: PrimaryCheckoutClient, ownerApp: FirebaseApp, owner: FirebaseAuth,
        alias: String, replaced: ReplacementFixture) {
        // Real device-local sequence: get to 3 units, sync a sale (cloud 2),
        // then complete one sale offline (physical 1) and never contact
        // the old phone until the replacement has been activated.
        var missingSaleId = ""
        var syncedSaleId = ""
        Shop.open(context, replaced.name, primarySharedRuntime = true).use { old ->
            old.correctStockAsPrimary(scope, replaced.signer, replaced.member, UUID.randomUUID().toString(),
                replaced.productId, CorrectionKind.PhysicalCount, "3", "Synthetic three physical units") { true }
            assertTrue(old.publishNextPrimaryStock(scope, ownerClient) { true })
            val router = PrimaryCheckoutRouter(replaced.signer) { error("Offline checkout must not contact Firebase") }
            suspend fun sell(): String {
                val cart = old.createDailyDraft()
                val version = old.saveCart(cart, 0L, "Synthetic", mapOf(replaced.productId to "1"))
                val sold = router.checkout(old, cart, version, "100", replaced.member, ShopAccess.Status.Offline, false) { true }
                return (sold as PrimaryCheckoutOutcome.Confirmed).sale.id
            }
            syncedSaleId = sell()
            assertTrue(old.publishNextPrimaryStock(scope, ownerClient) { true })
            assertEquals("2", serverString("$root/stockBalances/${replaced.productId}", "onHand"))
            missingSaleId = sell()
            assertEquals(1L, old.snapshot().products.single { it.id == replaced.productId }.quantity)
            assertEquals(missingSaleId, old.pendingPrimaryLedger().single().operationId)
            assertTrue(old.receipt(missingSaleId) != null)
        }
        val before = admin.status()
        val recovery = admin.lostRecovery()
        assertTrue(runCatching { ownerClient.lostRecovery().declareLost(before, true, true) }.isFailure)
        assertTrue(runCatching { recovery.declareLost(before, false, true) }.isFailure)
        var lost = recovery.declareLost(before, true, true)
        assertEquals("counting", lost.state)
        assertEquals("recovery-required", admin.status().state)
        assertEquals(lost, recovery.discover(admin.status()))
        assertTrue(recovery.resolveRequests(lost).done)
        val products = mutableListOf<PrimaryLostCountProduct>()
        var cursor: String? = null
        do {
            val page = recovery.countPage(lost, cursor, 2)
            products.addAll(page.products)
            cursor = page.nextProductId
        } while (!page.done)
        assertTrue(products.size >= 2)
        val changed = products.single { it.productId == replaced.productId }
        assertEquals(2L, changed.onHand)
        assertTrue(!changed.archived && !changed.deleted)
        val skipped = products.first { it.productId != changed.productId }
        fun input(product: PrimaryLostCountProduct) = PrimaryLostCountInput(product.productId,
            if (product.productId == changed.productId) product.onHand - 1 else product.onHand,
            UUID.randomUUID().toString(), null)
        val counts = products.filterNot { it.productId == skipped.productId }.map(::input)
        for (batch in counts.chunked(40)) {
            val saved = recovery.recordCounts(lost, batch)
            assertEquals(saved, recovery.recordCounts(lost, batch))
        }
        lost = recovery.beginVerification(lost)
        assertEquals("verifying", lost.state)
        lost = recovery.verifyPage(lost)
        assertEquals("counting", lost.state)
        assertTrue(skipped.productId in lost.missingProductIds)
        assertEquals("recovery-required", admin.status().state)
        recovery.recordCounts(lost, listOf(input(skipped)))
        lost = recovery.beginVerification(lost)
        while (lost.state == "verifying") lost = recovery.verifyPage(lost)
        assertEquals("retired", lost.state)
        assertEquals(products.size.toLong(), lost.verifiedStock)
        assertEquals(products.size.toLong(), lost.verifiedCatalog)
        assertEquals(requireNotNull(before.lastConfirmedSequence) + 1, lost.lastConfirmedSequence)
        assertEquals(lost, recovery.verifyPage(lost))
        assertEquals(lost.copy(missingProductIds = emptyList()), recovery.discover(admin.status()))

        val replacement = PrimaryCheckoutDeviceKeyStore(alias + "-lost-replacement").createForEnrollment()
        ownerClient.enroll(replacement)
        val next = admin.prepare(replacement.publicIdentity.installationId)
        assertEquals("preparing", next.state)
        assertEquals(requireNotNull(before.authorityEpoch) + 1, next.authorityEpoch)
        assertEquals(lost.lastConfirmedSequence, next.lastConfirmedSequence)
        val member = ShopMembership(ownerUid, ShopRole.Owner, setOf(ShopPermission.ReceiveStock, ShopPermission.CorrectStock))
        val targetName = "lost-primary-replacement-" + UUID.randomUUID() + ".db"
        val downloader = PhoneSetupDownloader(context, FirebaseFirestore.getInstance(ownerApp).collection("shops").document(shop), owner,
            primaryProjectionFactory = { verified, actor, current ->
                check(verified == VerifiedShop(scope.datasetId, scope.liveEpoch) && actor == member && current())
                PrimaryFreshSetupProjection(ownerClient, actor)
            })
        try {
            Shop.open(context, targetName, primarySharedRuntime = true).use { target ->
                assertEquals(SetupResult.Ready, downloader.setup(target, member, { true },
                    { error("Lost replacement must use strict staging") }, VerifiedShop(scope.datasetId, scope.liveEpoch),
                    validateAndActivate = { _, _ -> error("No portable restore") }))
            }
            Shop.open(context, targetName, primarySharedRuntime = true).use { target ->
                val expected = products.associate { it.productId to if (it.productId == changed.productId) it.onHand - 1 else it.onHand }
                assertEquals(expected, target.snapshot().products.associate { it.id to it.quantity })
                target.activatePrimaryCheckout(scope, ownerClient, replacement, member) { true }
                val grant = requireNotNull(target.primaryLocalAuthority())
                assertEquals(lost.lastConfirmedSequence, grant.lastLocalSequence)
                assertEquals(lost.lastConfirmedSequence, grant.lastConfirmedSequence)
                assertEquals(next.authorityEpoch, grant.authorityEpoch)
                assertEquals("active", admin.status().state)
                assertEquals(1L, target.snapshot().products.single { it.id == replaced.productId }.quantity)
                assertTrue(target.receipt(syncedSaleId) != null)
                assertNull(target.receipt(missingSaleId))
            }
            // The old phone now reconnects, but its unconfirmed signed sale
            // cannot debit the counted replacement stock or create a receipt.
            Shop.open(context, replaced.name, primarySharedRuntime = true).use { old ->
                val pending = old.pendingPrimaryLedger().single()
                assertEquals(missingSaleId, pending.operationId)
                assertTrue(runCatching { old.publishNextPrimaryStock(scope, ownerClient) { true } }.isFailure)
                assertEquals(pending, old.pendingPrimaryLedger().single())
                val unusedRequests = SecondaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { _, _ ->
                    error("Fenced old writer must not list or claim requests")
                })
                val oldWorker = PrimaryCheckoutProcessor(ownerClient, unusedRequests, replaced.signer, replaced.member)
                assertEquals("blocked", oldWorker.drainOnce(old) { true }.state)
                assertTrue(requireNotNull(old.primaryLocalAuthority()).blocked)
            }
            assertEquals("1", serverString("$root/stockBalances/${replaced.productId}", "onHand"))
            assertTrue(runCatching { serverString("$root/sales/$missingSaleId", "actorUid") }.isFailure)
            val history = ownerClient.historyPage(requireNotNull(next.authorityEpoch), requireNotNull(before.lastConfirmedSequence),
                primaryHistoryAudience(member))
            val correction = history.entries.single()
            assertEquals("correction", correction.kind)
            assertEquals("2", JSONObject(requireNotNull(correction.payload)).getString("before"))
            assertEquals("1", JSONObject(requireNotNull(correction.payload)).getString("after"))
        } finally { context.deleteDatabase(targetName) }
    }

    private suspend fun verifyFreshFollower(localShop: Shop, scope: PrimaryCheckoutScope, root: String,
        staffUid: String, staff: FirebaseAuth, staffApp: FirebaseApp, firestorePort: Int, functionPort: Int) {
        // A new Staff phone with no receipt/stock-history permission
        // must still get authoritative stock and must not receive
        // another cashier's history or the primary's authority.
        seed("$root/members/$staffUid", mapOf("active" to true, "role" to "staff", "permissions" to emptyList<String>()))
        val readOnly = ShopMembership(staffUid, ShopRole.Staff, emptySet())
        val staffFirestore = FirebaseFirestore.getInstance(staffApp).apply { useEmulator("127.0.0.1", firestorePort) }
        val followerTransport = PrimaryCheckoutHttpTransport(staff, staffUid, project, functionPort)
        var snapshotCalls = 0
        var interruptedHistory = false
        val followerClient = PrimaryCheckoutClient(scope, staffUid, PrimaryCheckoutTransport { action, payload ->
            if (action == "StockSnapshotPage") snapshotCalls++
            if (action == "HistoryPage" && !interruptedHistory) {
                interruptedHistory = true
                throw java.io.IOException("synthetic network loss after stock snapshot")
            }
            followerTransport.call(action, payload)
        })
        val downloader = PhoneSetupDownloader(context, staffFirestore.collection("shops").document(shop), staff,
            primaryProjectionFactory = { verified, actor, current ->
                check(verified == VerifiedShop(scope.datasetId, scope.liveEpoch) && actor == readOnly && current())
                PrimaryFreshSetupProjection(followerClient, actor)
            })
        val targetName = "real-primary-fresh-phone-" + UUID.randomUUID() + ".db"
        val unrelatedName = "synthetic-unrelated-" + UUID.randomUUID() + ".db"
        val statusBefore = followerClient.status()
        val staleName = PrimarySetupStageIdentity(scope, statusBefore.state, statusBefore.authorityEpoch,
            statusBefore.primaryInstallationId, primaryHistoryAudience(readOnly.copy(permissions = setOf(ShopPermission.ReadSales))), 0L, 0L).name()
        try {
            Shop.open(context, staleName, primarySharedRuntime = true).close()
            Shop.open(context, unrelatedName).close()
            var publicApply = 0
            Shop.open(context, targetName, primarySharedRuntime = true).use { target ->
                suspend fun attempt(): SetupResult = downloader.setup(target, readOnly, { true },
                    { error("Strict setup must use its durable private staging slot") }, VerifiedShop(scope.datasetId, scope.liveEpoch),
                    onStage = { if (it == SetupStage.PublicApply) publicApply++ }, validateAndActivate = { _, _ ->
                        error("Strict setup must not use the portable restore path")
                    })
                val first = attempt()
                assertTrue(first is SetupResult.Failed && interruptedHistory)
                assertTrue(target.isUnsetLocalSeed())
                assertTrue(!context.getDatabasePath(staleName).exists())
                assertTrue(context.getDatabasePath(unrelatedName).isFile)
                val firstSnapshotCalls = snapshotCalls
                assertEquals(1, firstSnapshotCalls)
                assertEquals(1, publicApply)
                val stage = context.databaseList().single { PrimarySetupStageIdentity.ownedName.matches(it) }
                assertTrue(context.getDatabasePath(stage).isFile)
                assertEquals(SetupResult.Ready, attempt())
                // Exact same grant, catalog, and authority: resume from the
                // saved cursor, without reapplying catalog or fetching stock.
                assertEquals(firstSnapshotCalls, snapshotCalls)
                assertEquals(1, publicApply)
                assertTrue(!context.getDatabasePath(stage).exists())
            }
            Shop.open(context, targetName, primarySharedRuntime = true).use { follower ->
                val status = followerClient.status()
                val confirmed = requireNotNull(status.lastConfirmedSequence)
                val epoch = requireNotNull(status.authorityEpoch)
                assertEquals(localShop.snapshot().products.associate { it.id to it.quantity },
                    follower.snapshot().products.associate { it.id to it.quantity })
                assertTrue(follower.salesForTest().isEmpty())
                assertEquals(confirmed, follower.primaryProjectionSequence(scope, epoch))
                assertEquals(confirmed, follower.primaryHistorySequence(scope, epoch, readOnly))
                assertNull(follower.primaryLocalAuthority())
                assertNull(follower.restoreOrigin())
            }
        } finally { context.deleteDatabase(targetName); context.deleteDatabase(staleName); context.deleteDatabase(unrelatedName) }
    }

    private suspend fun verifySecondaryRequestTransport(localShop: Shop, scope: PrimaryCheckoutScope,
        signer: PrimaryCheckoutDeviceSigner, elevated: ShopMembership, category: com.nadim.bikepart.shop.Category,
        ownerClient: PrimaryCheckoutClient, root: String, staffUid: String, staff: FirebaseAuth, functionPort: Int,
        alias: String, ownerUid: String, ownerTransport: PrimaryCheckoutHttpTransport) {
        // Real claim and primary Room execution. The secondary's verified
        // receipt is persisted; its business history projection follows.
        val transportProduct = localShop.createProductAsPrimary(scope, signer, elevated, UUID.randomUUID().toString(),
            "Synthetic transport part", category.id, "", "5", "25") { true }
        assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
        seed("$root/members/$staffUid", mapOf("active" to true, "role" to "staff", "permissions" to listOf("checkout")))
        val staffTransport = PrimaryCheckoutHttpTransport(staff, staffUid, project, functionPort)
        val staffSigner = PrimaryCheckoutDeviceKeyStore(alias + "-staff").createForEnrollment()
        val sameUidSigner = PrimaryCheckoutDeviceKeyStore(alias + "-other").createForEnrollment()
        PrimaryCheckoutClient(scope, staffUid, staffTransport).enroll(staffSigner)
        ownerClient.enroll(sameUidSigner)
        val secondary = SecondaryCheckoutClient(scope, staffUid, staffTransport)
        val primary = SecondaryCheckoutClient(scope, ownerUid, ownerTransport)
        val secondaryDbName = "secondary-durable-" + UUID.randomUUID() + ".db"
        val secondaryShop = Shop.open(context, secondaryDbName)
        try {
            // Synthetic received catalog baseline only; the next phase
            // verifies the actual secondary projection and primary Room sale.
            val secondaryCategory = secondaryShop.snapshot().categories.first()
            val database = Shop.openDatabase(context, secondaryDbName)
            try {
                val dao = database.dao()
                dao.putState(requireNotNull(dao.state()).copy(datasetId = scope.datasetId))
                dao.insertProduct(com.nadim.bikepart.shop.ProductRow(transportProduct,
                    "BP-" + transportProduct.uppercase(java.util.Locale.ROOT), "Synthetic transport part", secondaryCategory.id, "", 25L))
                dao.insertBalance(com.nadim.bikepart.shop.BalanceRow(transportProduct, 5L))
            } finally { database.close() }
            val staffMember = ShopMembership(staffUid, ShopRole.Staff, setOf(ShopPermission.Checkout))
            val cartId = secondaryShop.createDailyDraft()
            val version = secondaryShop.saveCart(cartId, 0L, "Synthetic customer", mapOf(transportProduct to "2"))
            val requestId = UUID.randomUUID().toString()
            val verified = PrimaryCheckoutClient(scope, staffUid, staffTransport).status()
            val durable = secondaryShop.captureSecondaryCheckoutRequest(scope, verified, staffSigner, staffMember,
                requestId, cartId, version, "100") { true }
            val body = durable.payload
            val cartSnapshot = SecondaryCheckoutCart.read(body)
            val lose = SecondaryCheckoutClient(scope, staffUid, PrimaryCheckoutTransport { action, data ->
                staffTransport.call(action, data).also { throw PrimaryCheckoutFailure("retry") }
            })
            assertTrue(runCatching { secondaryShop.submitSecondaryCheckoutRequest(requestId, lose, staffSigner, staffMember) { true } }.isFailure)
            assertEquals("submit-pending", secondaryShop.secondaryCheckoutRequest(requestId)?.state)
            Shop.open(context, secondaryDbName).use { reopened ->
                assertEquals(body, reopened.secondaryCheckoutRequest(requestId)?.payload)
            }
            val submitted = secondaryShop.submitSecondaryCheckoutRequest(requestId, secondary, staffSigner, staffMember) { true }
            assertEquals("pending", submitted.state)
            assertTrue(runCatching { primary.claim(sameUidSigner, submitted.summary()) }.isFailure)
            assertTrue(runCatching { primary.status(sameUidSigner, submitted.summary(), asPrimary = true) }.isFailure)
            assertEquals(listOf(submitted.summary()), primary.list(signer, 1L))
            val claimed = localShop.claimSecondaryCheckoutRequest(submitted.summary(), primary, signer, elevated) { true }
            assertEquals(staffUid, claimed.cashierUid)
            assertEquals(staffSigner.publicIdentity.installationId, claimed.originInstallationId)
            assertEquals(cartSnapshot, SecondaryCheckoutCart.read(claimed.payload))
            assertEquals(claimed, localShop.secondaryCheckoutRequest(requestId))
            assertTrue(runCatching { secondaryShop.cancelSecondaryCheckoutRequest(requestId, secondary, staffSigner, staffMember) { true } }.isFailure)
            assertTrue(runCatching { secondaryShop.saveCart(cartId, version, "Changed", mapOf(transportProduct to "1")) }.isFailure)
            // Actual primary Room execution now replaces the synthetic signed
            // receipt fixture. A lost publication reply must preserve the exact row.
            val executed = localShop.executeClaimedSecondaryCheckout(requestId, scope, signer, elevated) { true }
            assertEquals("local-sale", executed.state)
            val salePayload = requireNotNull(executed.receiptPayload)
            assertEquals(3L, localShop.snapshot().products.single { it.id == transportProduct }.quantity)
            val sale = localShop.receipt(cartSnapshot.cartId)!!
            assertEquals(staffUid, sale.cashierUid)
            assertEquals(cartSnapshot.draftDisplay?.ordinal, sale.displayNumber)
            val pending = localShop.pendingPrimaryLedger().single()
            assertEquals(salePayload, pending.payload)
            assertEquals(ownerUid, pending.actorUid)
            val lostReceipt = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, data ->
                ownerTransport.call(action, data).also { throw PrimaryCheckoutFailure("retry") }
            })
            assertTrue(runCatching { localShop.publishNextPrimaryStock(scope, lostReceipt) { true } }.isFailure)
            assertEquals("local-sale", localShop.secondaryCheckoutRequest(requestId)?.state)
            assertEquals(pending, localShop.pendingPrimaryLedger().single())
            assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
            assertEquals("applied", localShop.secondaryCheckoutRequest(requestId)?.state)
            assertTrue(localShop.pendingPrimaryLedger().isEmpty())
            // Another primary stock change happens before the secondary sees its
            // receipt. Its historical result is 3, but current on-hand is 2.
            localShop.correctStockAsPrimary(scope, signer, elevated, UUID.randomUUID().toString(), transportProduct,
                CorrectionKind.PhysicalCount, "2", "Synthetic later count") { true }
            assertTrue(localShop.publishNextPrimaryStock(scope, ownerClient) { true })
            val recovered = secondaryShop.refreshSecondaryCheckoutRequest(requestId, secondary, staffSigner, staffMember) { true }
            assertEquals("confirmed", recovered.state)
            assertEquals(salePayload, recovered.receiptPayload)
            assertEquals(secondaryPayloadHash(salePayload), recovered.receiptSha256)
            assertTrue(primary.list(signer, 1L).isEmpty())
            assertEquals("2", serverString("$root/stockBalances/$transportProduct", "onHand"))
            val late = secondary.submit(staffSigner, 1L, UUID.randomUUID().toString(), body)
            assertEquals("cart-already-sold", late.summary.rejectionReason)
            val lateTerminal = secondary.status(staffSigner, late.summary)
            assertEquals(null, lateTerminal.receiptPayload)
            assertEquals(sale.id, JSONObject(requireNotNull(lateTerminal.terminalProofJson)).getString("saleId"))
            val corruptReply = SecondaryCheckoutClient(scope, staffUid, PrimaryCheckoutTransport { action, data ->
                staffTransport.call(action, data).apply { getJSONObject("receipt").put("payload", "{}") }
            })
            assertTrue(runCatching { corruptReply.status(staffSigner, submitted.summary()) }.isFailure)
            assertEquals(recovered, secondaryShop.secondaryCheckoutRequest(requestId))
            assertEquals(5L, secondaryShop.snapshot().products.single().quantity)
            assertTrue(secondaryShop.salesForTest().isEmpty())
            assertTrue(runCatching { secondaryShop.discardCart(cartSnapshot.cartId, version) }.isFailure)
            assertTrue(runCatching { secondaryShop.applyConfirmedSecondaryReceipt(requestId, scope, sameUidSigner, staffMember) { true } }.isFailure)
            assertTrue(runCatching { secondaryShop.applyConfirmedSecondaryReceipt(requestId, scope, staffSigner, staffMember) { false } }.isFailure)
            assertEquals(5L, secondaryShop.snapshot().products.single().quantity)
            val receipt = secondaryShop.applyConfirmedSecondaryReceipt(requestId, scope, staffSigner, staffMember) { true }
            assertEquals(staffUid, receipt.cashierUid)
            assertEquals(sale.id, receipt.id)
            assertEquals(sale.displayNumber, receipt.displayNumber)
            assertEquals(2L, secondaryShop.snapshot().products.single().quantity)
            assertEquals("applied", secondaryShop.secondaryCheckoutRequest(requestId)?.state)
            assertEquals(receipt, secondaryShop.applyConfirmedSecondaryReceipt(requestId, scope, staffSigner, staffMember) { true })
            Shop.open(context, secondaryDbName).use { reopened ->
                assertEquals(receipt, reopened.applyConfirmedSecondaryReceipt(requestId, scope, staffSigner, staffMember) { true })
                assertEquals(2L, reopened.snapshot().products.single().quantity)
                assertEquals(1, reopened.salesForTest().size)
            }
            verifyFollowerProjection(localShop, secondaryShop, secondaryDbName, scope,
                PrimaryCheckoutClient(scope, staffUid, staffTransport), transportProduct)
            verifyHistory(localShop, secondaryShop, secondaryDbName, scope,
                PrimaryCheckoutClient(scope, staffUid, staffTransport), staffMember, staffUid, root)
            verifyFreshFollowerSnapshot(localShop, scope, signer, elevated, ownerClient,
                PrimaryCheckoutClient(scope, staffUid, staffTransport), transportProduct)
            verifyAutomaticProcessing(localShop, secondaryShop, scope, signer, elevated, ownerClient, ownerTransport,
                primary, staffSigner, staffMember.copy(permissions = staffMember.permissions + ShopPermission.ReadSales),
                PrimaryCheckoutClient(scope, staffUid, staffTransport), secondary, transportProduct, root)
            verifyStockCommandTransport(localShop, secondaryShop, secondaryDbName, scope, signer, staffSigner, ownerUid, staffUid, ownerTransport, staffTransport, transportProduct, root)
        } finally {
            secondaryShop.close()
            context.deleteDatabase(secondaryDbName)
        }
    }

    private suspend fun verifyStockCommandTransport(primaryShop: Shop, follower: Shop, followerDbName: String, scope: PrimaryCheckoutScope, primarySigner: PrimaryCheckoutDeviceSigner,
        staffSigner: PrimaryCheckoutDeviceSigner, ownerUid: String, staffUid: String, ownerTransport: PrimaryCheckoutTransport,
        staffTransport: PrimaryCheckoutTransport, productId: String, root: String) {
        seed("$root/members/$staffUid", mapOf("active" to true, "role" to "staff", "permissions" to listOf("receiveStock", "correctStock")))
        val staff = SecondaryStockRequestClient(scope, staffUid, staffTransport)
        val primary = SecondaryStockRequestClient(scope, ownerUid, ownerTransport)
        val authority = PrimaryCheckoutClient(scope, ownerUid, ownerTransport)
        val epoch = requireNotNull(authority.status().authorityEpoch)
        val member = ShopMembership(staffUid, ShopRole.Staff, setOf(ShopPermission.ReceiveStock, ShopPermission.CorrectStock))
        val status = authority.status()
        val before = follower.snapshot().products.single { it.id == productId }.quantity
        val cancelled = SecondaryStockIntent.Correction(UUID.randomUUID().toString(), productId, before,
            before, CorrectionKind.PhysicalCount, "Locally reviewed count")
        val localCancel = follower.captureSecondaryStockRequest(scope, status, staffSigner, member, cancelled) { true }
        assertEquals("unsent", localCancel.state)
        assertEquals("cancelled", follower.cancelSecondaryStockRequest(localCancel.requestId, staff, staffSigner, member) { true }.state)
        val intent = SecondaryStockIntent.Arrival(UUID.randomUUID().toString(), productId, 2L)
        val captured = follower.captureSecondaryStockRequest(scope, status, staffSigner, member, intent) { true }
        assertEquals("unsent", captured.state)
        assertEquals(captured.requestId, follower.observePrimaryStockNotice(captured.requestId, staffUid).first()?.requestId)
        assertNull(follower.observePrimaryStockNotice(captured.requestId, ownerUid).first())
        assertEquals(captured, follower.captureSecondaryStockRequest(scope, status, staffSigner, member, intent) { true })
        assertTrue(runCatching { follower.captureSecondaryStockRequest(scope, status, staffSigner, member, intent.copy(quantity = 3)) { true } }.isFailure)
        val lost = SecondaryStockRequestClient(scope, staffUid, PrimaryCheckoutTransport { action, data ->
            staffTransport.call(action, data).also {
                if (data.optJSONObject("envelope")?.optString("action") == "submit") throw PrimaryCheckoutFailure("retry")
            }
        })
        assertTrue(runCatching { follower.submitSecondaryStockRequest(captured.requestId, lost, staffSigner, member) { true } }.isFailure)
        assertEquals("submit-pending", follower.secondaryStockRequest(captured.requestId)?.state)
        val recovered = Shop.open(context, followerDbName).use { reopened ->
            assertEquals(captured.payload, reopened.secondaryStockRequest(captured.requestId)?.payload)
            reopened.refreshSecondaryStockRequest(captured.requestId, staff, staffSigner, member) { true }
        }
        assertEquals("pending", recovered.state)
        assertTrue(runCatching { follower.refreshSecondaryStockRequest(captured.requestId, staff, staffSigner,
            member.copy(uid = "different-actor")) { true } }.isFailure)
        val submitted = staff.submit(staffSigner, epoch, intent)
        assertEquals(recovered.summary(), submitted.summary)
        assertEquals(before, follower.snapshot().products.single { it.id == productId }.quantity)
        assertEquals(submitted, staff.submit(staffSigner, epoch, intent))
        assertNull(submitted.rawPayload)
        assertTrue(runCatching { staff.claim(staffSigner, submitted.summary) }.isFailure)
        val listed = primary.list(primarySigner, epoch).single()
        assertEquals(submitted.summary, listed)
        val executor = ShopMembership(ownerUid, ShopRole.Owner, setOf(ShopPermission.ReceiveStock, ShopPermission.CorrectStock, ShopPermission.EditProducts))
        val claim = primaryShop.claimSecondaryStockRequest(listed, primary, primarySigner, executor) { true }
        assertEquals(intent, SecondaryStockIntent.read(claim.payload))
        assertEquals(staffUid, claim.requesterUid)
        assertEquals(staffSigner.publicIdentity.installationId, claim.originInstallationId)
        assertEquals(claim, primaryShop.claimSecondaryStockRequest(listed, primary, primarySigner, executor) { true })
        assertTrue(runCatching { staff.cancel(staffSigner, submitted.summary) }.isFailure)
        assertEquals(0L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        var sessionChecks = 0
        assertTrue(runCatching { primaryShop.executeClaimedSecondaryStockRequest(claim.requestId, scope, primarySigner, executor) {
            ++sessionChecks < 2
        } }.isFailure)
        assertEquals("claimed", primaryShop.secondaryStockRequest(claim.requestId)?.state)
        assertEquals(0L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertTrue(primaryShop.pendingPrimaryLedger().isEmpty())
        val local = primaryShop.executeClaimedSecondaryStockRequest(claim.requestId, scope, primarySigner, executor) { true }
        assertEquals("local-movement", local.state)
        assertEquals(2L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertEquals(local, primaryShop.executeClaimedSecondaryStockRequest(claim.requestId, scope, primarySigner, executor) { true })
        val ledger = primaryShop.pendingPrimaryLedger().single()
        assertEquals(claim.requestId, ledger.operationId)
        assertEquals(staffUid, JSONObject(ledger.payload).getString("actorUid"))
        assertEquals(ownerUid, ledger.actorUid)
        val lostPublication = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, data ->
            ownerTransport.call(action, data).also { if (action == "PublishMovement") throw PrimaryCheckoutFailure("retry") }
        })
        assertTrue(runCatching { primaryShop.publishNextPrimaryStock(scope, lostPublication) { true } }.isFailure)
        assertEquals("local-movement", primaryShop.secondaryStockRequest(claim.requestId)?.state)
        assertEquals(2L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertTrue(primaryShop.publishNextPrimaryStock(scope, authority) { true })
        assertEquals("confirmed", primaryShop.secondaryStockRequest(claim.requestId)?.state)
        assertTrue(primaryShop.pendingPrimaryLedger().isEmpty())
        val confirmation = PrimaryStockConfirmation(claim.requestId, ledger.sequence, ledger.payloadSha256)
        assertEquals(confirmation, staff.status(staffSigner, submitted.summary).confirmation)
        val locallyConfirmed = follower.refreshSecondaryStockRequest(captured.requestId, staff, staffSigner, member) { true }
        assertEquals("confirmed", locallyConfirmed.state)
        assertEquals(confirmation.sequence, locallyConfirmed.confirmationSequence)
        assertEquals(confirmation.payloadSha256, locallyConfirmed.confirmationSha256)
        assertEquals(before, follower.snapshot().products.single { it.id == productId }.quantity)
        assertTrue(primary.list(primarySigner, epoch).isEmpty())

        // The secondary still has the earlier stock projection. A physical
        // count based on those old units cannot undo the new primary arrival.
        val staleCount = SecondaryStockIntent.Correction(UUID.randomUUID().toString(), productId, before,
            before, CorrectionKind.PhysicalCount, "Reviewed before latest arrival")
        val count = follower.captureSecondaryStockRequest(scope, authority.status(), staffSigner, member, staleCount) { true }
        follower.submitSecondaryStockRequest(count.requestId, staff, staffSigner, member) { true }
        val pendingCount = primary.list(primarySigner, epoch).single()
        val countClaim = primaryShop.claimSecondaryStockRequest(pendingCount, primary, primarySigner, executor) { true }
        val rejected = primaryShop.executeClaimedSecondaryStockRequest(countClaim.requestId, scope, primarySigner, executor) { true }
        assertEquals("local-rejected", rejected.state)
        assertEquals("stock-changed", rejected.rejectionReason)
        assertTrue(primaryShop.pendingPrimaryLedger().isEmpty())
        assertEquals("rejected", primaryShop.publishPrimaryStockRejection(countClaim.requestId, primary, primarySigner, executor) { true }.state)
        assertEquals("rejected", follower.refreshSecondaryStockRequest(count.requestId, staff, staffSigner, member) { true }.state)
        assertEquals(2L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertEquals(ledger.sequence, authority.status().lastConfirmedSequence)
        val invalid = SecondaryStockRequestClient(scope, staffUid, PrimaryCheckoutTransport { action, data ->
            staffTransport.call(action, data).also { response ->
                if (action == "SecondaryStockRequest" && response.has("confirmation"))
                    response.getJSONObject("confirmation").put("operationId", UUID.randomUUID().toString())
            }
        })
        assertTrue(runCatching { invalid.status(staffSigner, submitted.summary) }.isFailure)
        verifyAutomaticStockCommands(primaryShop, follower, scope, primarySigner, staffSigner, executor, member,
            ownerTransport, staffTransport, productId)
        verifyPrivateStockClaim(primaryShop, follower, followerDbName, scope, primarySigner, staffSigner, executor,
            member, ownerTransport, staffTransport, productId, root)
    }

    private suspend fun verifyPrivateStockClaim(primaryShop: Shop, follower: Shop, followerDbName: String,
        scope: PrimaryCheckoutScope, primarySigner: PrimaryCheckoutDeviceSigner, staffSigner: PrimaryCheckoutDeviceSigner,
        selected: ShopMembership, member: ShopMembership, ownerTransport: PrimaryCheckoutTransport,
        staffTransport: PrimaryCheckoutTransport, productId: String, root: String) {
        val executor = selected.copy(permissions = emptySet())
        seed("$root/members/${executor.uid}", mapOf("active" to true, "role" to "owner",
            "permissions" to emptyList<String>()))
        seed("$root/members/${member.uid}", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
        val admin = member.copy(role = ShopRole.Admin)
        val staff = SecondaryStockRequestClient(scope, member.uid, staffTransport)
        val primary = SecondaryStockRequestClient(scope, executor.uid, ownerTransport)
        val authority = PrimaryCheckoutClient(scope, executor.uid, ownerTransport)
        val adminClient = PrimaryCheckoutClient(scope, member.uid, staffTransport)
        val status = authority.status()
        val epoch = requireNotNull(status.authorityEpoch)
        val before = primaryShop.snapshot().products.single { it.id == productId }
        assertTrue(executor.allows(ShopPermission.Checkout))
        assertTrue(!executor.allows(ShopPermission.ReceiveStock) && !executor.allows(ShopPermission.CorrectStock))
        assertTrue(runCatching {
            primaryShop.receiveStockAsPrimary(scope, primarySigner, executor, UUID.randomUUID().toString(), productId, "1", "0") { true }
        }.isFailure)
        assertTrue(runCatching {
            primaryShop.correctStockAsPrimary(scope, primarySigner, executor, UUID.randomUUID().toString(), productId,
                CorrectionKind.Damage, "1", "Synthetic ungranted correction") { true }
        }.isFailure)
        assertEquals(before.quantity, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        val intent = SecondaryStockIntent.Arrival(UUID.randomUUID().toString(), productId, 2L, 41L)
        val row = follower.captureSecondaryStockRequest(scope, status, staffSigner, admin, intent) { true }
        val stamp = JSONObject(row.payload).getJSONObject("costStamp")
        assertTrue(stamp.getString("editedAtMillis").toLong() > 0)
        assertEquals(row, follower.captureSecondaryStockRequest(scope, status, staffSigner, admin, intent) { true })
        Shop.open(context, followerDbName).use { reopened ->
            assertEquals(row, reopened.captureSecondaryStockRequest(scope, status, staffSigner, admin, intent) { true })
        }
        val requesterRouter = PrimaryStockRouter(staffSigner) {
            error("Existing offline request must not need transport")
        }
        assertEquals(PrimaryStockOutcome.Requested(row.requestId, "unsent"),
            requesterRouter.submit(follower, PrimaryStockCommand(intent), admin, ShopAccess.Status.Offline, false) { true })
        assertTrue(runCatching { follower.captureSecondaryStockRequest(scope, status, staffSigner, admin,
            intent.copy(unitCostRupees = 42L)) { true } }.isFailure)
        follower.submitSecondaryStockRequest(row.requestId, staff, staffSigner, admin) { true }
        val summary = primary.list(primarySigner, epoch).single()
        assertEquals(row.payloadSha256, summary.payloadSha256)
        // Claims are immutable even after a lost response. Reject corrupted hashes,
        // a leaked private cost, and an execution hash on a payload-free reply.
        for (corrupt in listOf<(JSONObject) -> Unit>(
            { it.put("executionPayloadSha256", "0".repeat(64)) },
            { it.put("payload", intent.payload()).put("executionPayloadSha256", row.payloadSha256) },
            { it.remove("payload"); it.remove("requesterUid"); it.remove("originInstallationId") }
        )) {
            val invalid = SecondaryStockRequestClient(scope, executor.uid, PrimaryCheckoutTransport { action, data ->
                ownerTransport.call(action, data).also(corrupt)
            })
            assertTrue(runCatching { invalid.claim(primarySigner, summary) }.isFailure)
        }
        val claim = primaryShop.claimSecondaryStockRequest(summary, primary, primarySigner, executor) { true }
        assertEquals(intent.copy(unitCostRupees = null), SecondaryStockIntent.read(claim.payload))
        assertEquals(row.payloadSha256, claim.payloadSha256)
        assertEquals(secondaryPayloadHash(claim.payload), claim.executionPayloadSha256)
        assertTrue(claim.executionPayloadSha256 != claim.payloadSha256)
        assertEquals(claim, primaryShop.claimSecondaryStockRequest(summary, primary, primarySigner, executor) { true })
        val result = primaryShop.executeClaimedSecondaryStockRequest(claim.requestId, scope, primarySigner, executor) { true }
        assertEquals("local-movement", result.state)
        val ledger = primaryShop.pendingPrimaryLedger().single()
        val movement = JSONObject(ledger.payload)
        assertTrue(!movement.has("unitCostRupees"))
        assertEquals(secondaryPayloadHash(claim.payload), movement.getJSONObject("secondaryRequest").getString("executionPayloadSha256"))
        assertEquals(row.payloadSha256, movement.getJSONObject("secondaryRequest").getString("payloadSha256"))
        assertEquals(before.buyingPriceRupees, primaryShop.snapshot().products.single { it.id == productId }.buyingPriceRupees)
        assertTrue(!primaryShop.observeArrivalHistory(productId).first().rows.single { it.operationId == row.requestId }.historyCostVerified)
        assertEquals(before.quantity + 2, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertEquals(result, primaryShop.executeClaimedSecondaryStockRequest(claim.requestId, scope, primarySigner, executor) { true })
        assertTrue(primaryShop.publishNextPrimaryStock(scope, authority) { true })
        assertTrue(!primaryShop.publishNextPrimaryStock(scope, authority) { true })
        assertEquals((before.quantity + 2).toString(), serverString("$root/stockBalances/$productId", "onHand"))
        assertEquals("41", serverString("$root/liveGenerations/${scope.liveEpoch}/privateHeads/productCosts-$productId", "fields.buyingPrice"))
        assertEquals("confirmed", follower.refreshSecondaryStockRequest(row.requestId, staff, staffSigner, admin) { true }.state)
        suspend fun history(client: PrimaryCheckoutClient): JSONObject {
            var page = client.historyPage(epoch, 0, null)
            while (true) {
                val entry = page.entries.firstOrNull { it.operationId == row.requestId }
                if (entry != null) return JSONObject(requireNotNull(entry.payload))
                check(page.nextSequence < page.lastConfirmedSequence)
                page = client.historyPage(epoch, page.nextSequence, page.audienceKey)
            }
        }
        assertTrue(!history(authority).has("unitCostRupees"))
        assertEquals("41", history(adminClient).getString("unitCostRupees"))
        val db = Shop.openDatabase(context, followerDbName)
        try {
            assertEquals(row.payload, db.dao().secondaryStockRequest(row.requestId)?.payload)
            assertNull(db.dao().secondaryStockRequest(row.requestId)?.executionPayloadSha256)
        } finally { db.close() }
        val count = SecondaryStockIntent.Correction(UUID.randomUUID().toString(), productId, 1L,
            before.quantity + 2, CorrectionKind.Damage, "Synthetic approved delegated correction")
        val submitted = staff.submit(staffSigner, epoch, count)
        val processor = PrimaryCheckoutProcessor(authority, SecondaryCheckoutClient(scope, executor.uid, ownerTransport),
            primarySigner, executor, primary)
        processor.drainOnce(primaryShop) { true }
        assertEquals(before.quantity + 1, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertEquals("confirmed", staff.status(staffSigner, submitted.summary).summary.state)
        assertEquals((before.quantity + 1).toString(), serverString("$root/stockBalances/$productId", "onHand"))
        processor.drainOnce(primaryShop) { true }
        assertEquals(before.quantity + 1, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertTrue(primaryShop.pendingPrimaryLedger().isEmpty())

        val secondaryRouter = PrimaryStockRouter(staffSigner) {
            PrimaryCheckoutConnection(adminClient, SecondaryCheckoutClient(scope, member.uid, staffTransport), staffSigner, staff)
        }
        val delete = SecondaryStockIntent.Lifecycle(UUID.randomUUID().toString(), productId, "delete")
        val queued = secondaryRouter.submit(follower, PrimaryStockCommand(delete), admin, ShopAccess.Status.Verified, true) { true }
            as PrimaryStockOutcome.Requested
        assertEquals("pending", queued.state)
        assertTrue(!follower.snapshot().products.single { it.id == productId }.deleted)
        processor.drainOnce(primaryShop) { true }
        assertTrue(primaryShop.snapshot().products.single { it.id == productId }.deleted)
        assertEquals(before.quantity + 1, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertEquals("confirmed", follower.refreshSecondaryStockRequest(delete.operationId, staff, staffSigner, admin) { true }.state)
        assertTrue(!follower.snapshot().products.single { it.id == productId }.deleted) // accepted catalog feed owns projection
        val restore = SecondaryStockIntent.Lifecycle(UUID.randomUUID().toString(), productId, "restore")
        val restored = staff.submit(staffSigner, epoch, restore)
        processor.drainOnce(primaryShop) { true }
        assertTrue(!primaryShop.snapshot().products.single { it.id == productId }.deleted)
        assertEquals("confirmed", staff.status(staffSigner, restored.summary).summary.state)
        assertEquals((before.quantity + 1).toString(), serverString("$root/stockBalances/$productId", "onHand"))
        processor.drainOnce(primaryShop) { true }
        assertTrue(primaryShop.pendingPrimaryLedger().isEmpty())
        // Both phones must have the same accepted category identity.
        val categoryId = primaryShop.snapshot().products.single { it.id == productId }.categoryId
        val catalogDb = Shop.openDatabase(context, followerDbName)
        try {
            if (catalogDb.dao().categories().none { it.id == categoryId })
                catalogDb.dao().insertCategory(com.nadim.bikepart.shop.CategoryRow(categoryId,
                    "Synthetic shared category", "synthetic shared category", 99))
        } finally { catalogDb.close() }
        val field = UUID.randomUUID().toString()
        val draft = com.nadim.bikepart.shop.CatalogDraft("Synthetic delegated part", categoryId, "",
            attributes = mapOf(field to com.nadim.bikepart.shop.AttributeValue.Text("Variant A")),
            customFields = listOf(com.nadim.bikepart.shop.DraftField(field, "Variant",
                com.nadim.bikepart.shop.AttributeType.Text, true, "")))
        val openingId = UUID.randomUUID().toString()
        val opening = follower.captureSecondaryCatalogOpening(scope, authority.status(), staffSigner, admin,
            openingId, draft, "4", "30", buyingPriceRupees = "17") { true }
        assertTrue(!follower.snapshot().products.any { it.id == openingId })
        assertTrue(opening.localInputSha256 != null)
        Shop.open(context, followerDbName).use { reopened ->
            assertEquals(opening, reopened.captureSecondaryCatalogOpening(scope, authority.status(), staffSigner, admin,
                openingId, draft, "4", "30", buyingPriceRupees = "17") { true })
        }
        assertTrue(runCatching { follower.captureSecondaryCatalogOpening(scope, authority.status(), staffSigner, admin,
            openingId, draft, "4", "30", buyingPriceRupees = "18") { true } }.isFailure)
        val openingCommand = PrimaryCatalogOpeningCommand(openingId, draft, "4", "30", false, emptySet(),
            com.nadim.bikepart.shop.PhotoChange.Keep, emptyList(), "17")
        val openingRouter = PrimaryCatalogRouter(staffSigner) { error("Existing request needs no transport") }
        assertEquals(PrimaryStockOutcome.Requested(openingId, "unsent"), openingRouter.submitOpening(follower,
            admin, ShopAccess.Status.Offline, false, { true }, openingCommand))
        assertEquals("pending", follower.submitSecondaryStockRequest(openingId, staff, staffSigner, admin) { true }.state)
        processor.drainOnce(primaryShop) { true }
        val opened = primaryShop.snapshot().products.single { it.id == openingId }
        assertEquals(4L, opened.quantity)
        assertEquals(0L, opened.buyingPriceRupees) // private value never reaches Owner
        assertEquals(com.nadim.bikepart.shop.AttributeValue.Text("Variant A"), opened.attributes.values.single())
        assertEquals("confirmed", follower.refreshSecondaryStockRequest(openingId, staff, staffSigner, admin) { true }.state)
        assertTrue(!follower.snapshot().products.any { it.id == openingId })
        assertEquals("4", serverString("$root/stockBalances/$openingId", "onHand"))
        assertEquals("17", serverString("$root/liveGenerations/${scope.liveEpoch}/privateHeads/productCosts-$openingId", "fields.buyingPrice"))
        processor.drainOnce(primaryShop) { true }
        assertTrue(primaryShop.pendingPrimaryLedger().isEmpty())
    }

    private suspend fun verifyAutomaticStockCommands(primaryShop: Shop, follower: Shop, scope: PrimaryCheckoutScope,
        primarySigner: PrimaryCheckoutDeviceSigner, staffSigner: PrimaryCheckoutDeviceSigner, executor: ShopMembership,
        member: ShopMembership, ownerTransport: PrimaryCheckoutTransport, staffTransport: PrimaryCheckoutTransport, productId: String) {
        val ownerClient = PrimaryCheckoutClient(scope, executor.uid, ownerTransport)
        val staffClient = PrimaryCheckoutClient(scope, member.uid, staffTransport)
        val primary = PrimaryCheckoutProcessor(ownerClient, SecondaryCheckoutClient(scope, executor.uid, ownerTransport),
            primarySigner, executor, SecondaryStockRequestClient(scope, executor.uid, ownerTransport))
        val secondary = PrimaryCheckoutProcessor(staffClient, SecondaryCheckoutClient(scope, member.uid, staffTransport),
            staffSigner, member, SecondaryStockRequestClient(scope, member.uid, staffTransport))
        assertTrue(!member.allows(ShopPermission.Checkout))
        repeat(4) { secondary.drainOnce(follower) { true } }
        val before = follower.snapshot().products.single { it.id == productId }.quantity
        assertEquals(2L, before)
        val intent = SecondaryStockIntent.Arrival(UUID.randomUUID().toString(), productId, 3L)
        val row = follower.captureSecondaryStockRequest(scope, staffClient.status(), staffSigner, member, intent) { true }
        secondary.drainOnce(follower) { true }
        assertEquals("pending", follower.secondaryStockRequest(row.requestId)?.state)
        assertEquals(before, follower.snapshot().products.single { it.id == productId }.quantity)
        primary.drainOnce(primaryShop) { true }
        assertEquals(5L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        repeat(4) { secondary.drainOnce(follower) { true } }
        assertEquals("confirmed", follower.secondaryStockRequest(row.requestId)?.state)
        assertEquals(5L, follower.snapshot().products.single { it.id == productId }.quantity)
        primary.drainOnce(primaryShop) { true }
        assertEquals(5L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertTrue(primaryShop.pendingPrimaryLedger().isEmpty())
        verifyStockRouter(primaryShop, follower, scope, primarySigner, staffSigner, executor, member,
            ownerTransport, staffTransport, productId, primary, secondary)
    }

    private suspend fun verifyStockRouter(primaryShop: Shop, follower: Shop, scope: PrimaryCheckoutScope,
        primarySigner: PrimaryCheckoutDeviceSigner, staffSigner: PrimaryCheckoutDeviceSigner, executor: ShopMembership,
        member: ShopMembership, ownerTransport: PrimaryCheckoutTransport, staffTransport: PrimaryCheckoutTransport,
        productId: String, primary: PrimaryCheckoutProcessor, secondary: PrimaryCheckoutProcessor) {
        val ownerClient = PrimaryCheckoutClient(scope, executor.uid, ownerTransport)
        val staffClient = PrimaryCheckoutClient(scope, member.uid, staffTransport)
        val ownerConnection = PrimaryCheckoutConnection(ownerClient, SecondaryCheckoutClient(scope, executor.uid, ownerTransport),
            primarySigner, SecondaryStockRequestClient(scope, executor.uid, ownerTransport))
        val staffConnection = PrimaryCheckoutConnection(staffClient, SecondaryCheckoutClient(scope, member.uid, staffTransport),
            staffSigner, SecondaryStockRequestClient(scope, member.uid, staffTransport))
        val ownerRouter = PrimaryStockRouter(primarySigner) { ownerConnection }
        val staffRouter = PrimaryStockRouter(staffSigner) { staffConnection }
        val failedRouter = PrimaryStockRouter(primarySigner) { throw PrimaryCheckoutFailure("retry") }
        val arrival = PrimaryStockCommand(SecondaryStockIntent.Arrival(UUID.randomUUID().toString(), productId, 1), localUnitCostRupees = 20)
        assertTrue(runCatching { failedRouter.submit(primaryShop, arrival, executor, ShopAccess.Status.Verified, true) { true } }.isFailure)
        assertEquals(5L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertTrue(ownerRouter.submit(primaryShop, arrival, executor, ShopAccess.Status.Offline, false) { true } is PrimaryStockOutcome.LocalCommitted)
        assertEquals(6L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        primary.drainOnce(primaryShop) { true }
        val secondaryArrival = PrimaryStockCommand(SecondaryStockIntent.Arrival(UUID.randomUUID().toString(), productId, 1))
        assertTrue(runCatching { staffRouter.submit(follower, secondaryArrival, member, ShopAccess.Status.Offline, false) { true } }.isFailure)
        assertNull(follower.secondaryStockRequest(secondaryArrival.intent.operationId))
        val pending = staffRouter.submit(follower, secondaryArrival, member, ShopAccess.Status.Verified, true) { true } as PrimaryStockOutcome.Requested
        assertEquals("pending", pending.state)
        val retry = staffRouter.submit(follower, secondaryArrival, member, ShopAccess.Status.Offline, false) { true } as PrimaryStockOutcome.Requested
        assertEquals(pending, retry)
        primary.drainOnce(primaryShop) { true }
        repeat(4) { secondary.drainOnce(follower) { true } }
        assertEquals(7L, follower.snapshot().products.single { it.id == productId }.quantity)
        assertEquals("confirmed", follower.secondaryStockRequest(pending.requestId)?.state)
        val stale = PrimaryStockCommand(SecondaryStockIntent.Correction(UUID.randomUUID().toString(), productId, 6, 6,
            CorrectionKind.PhysicalCount, "Stale reviewed count"))
        assertTrue(runCatching { ownerRouter.submit(primaryShop, stale, executor, ShopAccess.Status.Verified, true) { true } }.isFailure)
        assertEquals(7L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
    }

    private suspend fun verifyDeviceSetup(localShop: Shop, scope: PrimaryCheckoutScope, alias: String,
        ownerApp: FirebaseApp, owner: FirebaseAuth, admin: FirebaseAuth, ownerUid: String, adminUid: String, firestorePort: Int, functionPort: Int,
        ownerClient: PrimaryCheckoutClient, adminClient: PrimaryCheckoutClient,
        ownerTransport: PrimaryCheckoutHttpTransport): PrimaryCheckoutDeviceSigner {
        assertEquals("unconfigured", ownerClient.status().state)
        assertNull(ownerClient.status().primaryInstallationId)
        val keyStore = PrimaryCheckoutDeviceKeyStore(alias)
        val ownerMember = ShopMembership(ownerUid, ShopRole.Owner, setOf(ShopPermission.EditProducts))
        val adminMember = ShopMembership(adminUid, ShopRole.Admin, emptySet())
        val ownerSetup = PrimaryDeviceSetup(ownerMember, keyStore::existing, keyStore::createForEnrollment) { ownerClient }
        val adminSetup = PrimaryDeviceSetup(adminMember, { null }, { error("Admin need not enroll this phone") }) { adminClient }
        val before = ownerSetup.inspect(localShop, true) { true }
        assertEquals("unconfigured", before.remote?.state)
        assertNull(before.deviceCode)
        val registered = ownerSetup.enroll(localShop) { true }
        val signer = requireNotNull(keyStore.existing())
        val installation = requireNotNull(registered.deviceCode)
        assertEquals(signer.publicIdentity.installationId, installation)
        assertTrue(registered.enrollmentVerified)
        assertTrue(!registered.localReady)
        assertTrue(runCatching { ownerSetup.select(localShop, installation) { true } }.isFailure)
        assertEquals("authority-denied", (runCatching { ownerClient.prepare(installation) }.exceptionOrNull() as PrimaryCheckoutFailure).reason)
        val prepared = coroutineScope {
            val remote = FirebaseFirestore.getInstance(ownerApp).apply { useEmulator("127.0.0.1", firestorePort) }
                .collection("shops").document(shop)
            val wakes = Channel<Unit>(Channel.UNLIMITED)
            val listener = launch {
                PrimaryCheckoutWakeObserver(remote, owner, ownerUid).observe { true }.collect { wakes.send(Unit) }
            }
            try {
                withTimeout(10_000) { wakes.receive() } // verified absent initial document
                val ownerApprovalTransport = PrimaryCheckoutHttpTransport(owner, ownerUid, project, functionPort, SignedCallableFamily.ApprovalHub)
                val adminApprovalTransport = PrimaryCheckoutHttpTransport(admin, adminUid, project, functionPort, SignedCallableFamily.ApprovalHub)
                val ownerApproval = ApprovalHubClient(scope, ownerUid, ownerApprovalTransport)
                val adminApproval = ApprovalHubClient(scope, adminUid, adminApprovalTransport)
                val request = PrimarySelectionApprovalRequest(UUID.randomUUID().toString(), scope, installation,
                    "Synthetic / दुकान phone", PrimarySelectionPrior("unconfigured", null, null), "Counter \"setup\" / टेस्ट")
                val lostRequest = ApprovalHubClient(scope, ownerUid, PrimaryCheckoutTransport { action, data ->
                    ownerApprovalTransport.call(action, data)
                    throw PrimaryCheckoutFailure("retry")
                })
                val intentRoot = java.io.File(context.noBackupFilesDir, "synthetic-approval-intent-" + UUID.randomUUID())
                val store = PrimaryApprovalSubmissionStore(intentRoot)
                val pending = try {
                    val retained = store.retain(ownerUid, request)
                    assertTrue(runCatching { lostRequest.create(retained, signer) }.isFailure)
                    // Construct a new store, as after process death. Retry the
                    // exact retained bytes rather than generating another ID.
                    val restarted = PrimaryApprovalSubmissionStore(intentRoot)
                    val original = requireNotNull(restarted.read(ownerUid, scope, installation))
                    assertEquals(retained, original)
                    ownerApproval.create(original, signer).also {
                        restarted.confirm(ownerUid, original)
                        assertNull(restarted.read(ownerUid, scope, installation))
                    }
                } finally { intentRoot.deleteRecursively() }
                assertEquals("PENDING", pending.status)
                assertEquals(request.requestId, pending.request.requestId)
                assertEquals("unconfigured", ownerClient.status().state)
                assertTrue(adminApproval.list("review", null, 10).items.any { it.request.requestId == request.requestId })
                assertEquals("approval-denied", (runCatching { ownerApproval.review(request.requestId, pending.revision, "APPROVED", "") }
                    .exceptionOrNull() as PrimaryCheckoutFailure).reason)
                val approved = adminApproval.review(request.requestId, pending.revision, "APPROVED", "")
                assertEquals("APPROVED", approved.status)
                assertEquals("COMPLETED", approved.effect.state)
                assertEquals("preparing", approved.effect.primaryState)
                assertEquals(1L, approved.effect.authorityEpoch)
                assertEquals(approved, adminApproval.review(request.requestId, pending.revision, "APPROVED", ""))
                assertEquals("APPROVED", ownerApproval.detail(request.requestId).status)
                assertTrue(!localShop.hasLocalPrimaryAuthority())
                withTimeout(10_000) { wakes.receive() } // disposition committed with the same primary wake
                val selected = adminSetup.select(localShop, installation) { true } // direct path remains idempotent
                requireNotNull(selected.remote)
            } finally { listener.cancelAndJoin(); wakes.close() }
        }
        assertEquals("preparing", prepared.state)
        assertEquals(installation, prepared.primaryInstallationId)
        assertEquals(1L, prepared.authorityEpoch)
        assertEquals(0L, prepared.lastConfirmedSequence)
        assertEquals(prepared, ownerClient.status())
        val lostActivation = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, data ->
            val result = ownerTransport.call(action, data)
            if (action == "FinishActivation") throw PrimaryCheckoutFailure("retry")
            result
        })
        assertTrue(runCatching { localShop.activatePrimaryCheckout(scope, lostActivation, signer, ownerMember) { true } }.isFailure)
        assertTrue(!localShop.hasLocalPrimaryAuthority())
        assertEquals("active", ownerClient.status().state)
        val selectedOwner = ownerSetup.inspect(localShop, true) { true }
        assertTrue(selectedOwner.selectedHere && !selectedOwner.localReady)
        val activated = ownerSetup.activate(localShop) { true }
        assertTrue(activated.selectedHere && activated.localReady)
        assertTrue(localShop.hasLocalPrimaryAuthority())
        assertTrue(ownerSetup.inspect(localShop, false) { true }.localReady)
        assertTrue(!adminSetup.inspect(localShop, true) { true }.selectedHere)
        return signer
    }

    private suspend fun verifyAutomaticProcessing(primaryShop: Shop, follower: Shop, scope: PrimaryCheckoutScope,
        primarySigner: PrimaryCheckoutDeviceSigner, primaryMember: ShopMembership, primaryClient: PrimaryCheckoutClient,
        primaryTransport: PrimaryCheckoutTransport, primaryRequests: SecondaryCheckoutClient,
        staffSigner: PrimaryCheckoutDeviceSigner, staffMember: ShopMembership, staffClient: PrimaryCheckoutClient,
        staffRequests: SecondaryCheckoutClient, productId: String, root: String) {
        val originalReceipts = primaryShop.salesForTest().size
        assertEquals(1L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        val status = staffClient.status()
        val secondaryProcessor = PrimaryCheckoutProcessor(staffClient, staffRequests, staffSigner, staffMember)
        val automatic = PrimaryCheckoutProcessor(primaryClient, primaryRequests, primarySigner, primaryMember)
        val revokedCart = follower.createDailyDraft()
        val revokedVersion = follower.saveCart(revokedCart, 0L, "Revoked before claim", mapOf(productId to "1"))
        val router = PrimaryCheckoutRouter(staffSigner) { PrimaryCheckoutConnection(staffClient, staffRequests, staffSigner) }
        assertTrue(runCatching {
            router.checkout(follower, revokedCart, revokedVersion, "100", staffMember, ShopAccess.Status.Offline, false) { true }
        }.isFailure)
        assertEquals(null, follower.pendingPrimaryCheckoutForCart(revokedCart, staffMember.uid))
        val revoked = router.checkout(follower, revokedCart, revokedVersion, "100", staffMember, ShopAccess.Status.Verified, true) { true }
            as PrimaryCheckoutOutcome.Pending
        assertEquals("pending", follower.secondaryCheckoutRequest(revoked.requestId)?.state)
        assertEquals(revoked.requestId, follower.observePrimaryCheckoutNotice(revokedCart, staffMember.uid).first()?.requestId)
        assertEquals(null, follower.observePrimaryCheckoutNotice(revokedCart, primaryMember.uid).first())
        val retry = router.checkout(follower, revokedCart, revokedVersion, "100", staffMember, ShopAccess.Status.Offline, false) { true }
            as PrimaryCheckoutOutcome.Pending
        assertEquals(revoked.requestId, retry.requestId)
        assertEquals(originalReceipts, primaryShop.salesForTest().size)
        seed("$root/members/${staffMember.uid}", mapOf("active" to true, "role" to "staff",
            "permissions" to listOf("readSales")))
        val refused = automatic.drainOnce(primaryShop) { true }
        assertEquals(null, refused.blockedReason)
        assertEquals(originalReceipts, primaryShop.salesForTest().size)
        assertEquals(1L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        seed("$root/members/${staffMember.uid}", mapOf("active" to true, "role" to "staff",
            "permissions" to listOf("readSales", "checkout")))
        secondaryProcessor.drainOnce(follower) { true }
        assertEquals("rejected", follower.secondaryCheckoutRequest(revoked.requestId)?.state)
        assertEquals("permission-denied", follower.secondaryCheckoutRequest(revoked.requestId)?.rejectionReason)
        val refusedNotice = requireNotNull(follower.observePrimaryCheckoutNotice(revokedCart, staffMember.uid).first())
        assertEquals("rejected", refusedNotice.state)
        assertTrue(!refusedNotice.frozen)
        val first = follower.createDailyDraft()
        val second = follower.createDailyDraft()
        val v1 = follower.saveCart(first, 0L, "First automatic checkout", mapOf(productId to "1"))
        val v2 = follower.saveCart(second, 0L, "Second automatic checkout", mapOf(productId to "1"))
        val one = follower.captureSecondaryCheckoutRequest(scope, status, staffSigner, staffMember,
            UUID.randomUUID().toString(), first, v1, "100") { true }
        val two = follower.captureSecondaryCheckoutRequest(scope, status, staffSigner, staffMember,
            UUID.randomUUID().toString(), second, v2, "100") { true }
        secondaryProcessor.drainOnce(follower) { true }
        assertEquals("pending", follower.secondaryCheckoutRequest(one.requestId)?.state)
        assertEquals("pending", follower.secondaryCheckoutRequest(two.requestId)?.state)
        assertEquals(originalReceipts, primaryShop.salesForTest().size)
        assertEquals(1L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        // Lost reply after the primary publishes its first automatic sale:
        // the next pass must retry the same signed operation, not deduct again.
        val lostClient = PrimaryCheckoutClient(scope, primaryMember.uid, PrimaryCheckoutTransport { action, data ->
            primaryTransport.call(action, data).also { if (action == "PublishSale") throw PrimaryCheckoutFailure("retry") }
        })
        val interrupted = PrimaryCheckoutProcessor(lostClient, primaryRequests, primarySigner, primaryMember)
        assertTrue(runCatching { interrupted.drainOnce(primaryShop) { true } }.isFailure)
        assertEquals(0L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        val pending = primaryShop.pendingPrimaryLedger().single()
        assertEquals("sale", pending.kind)
        automatic.drainOnce(primaryShop) { true }
        assertTrue(primaryShop.pendingPrimaryLedger().isEmpty())
        secondaryProcessor.drainOnce(follower) { true }
        assertEquals(setOf("applied", "rejected"),
            setOf(follower.secondaryCheckoutRequest(one.requestId)?.state, follower.secondaryCheckoutRequest(two.requestId)?.state))
        assertEquals(originalReceipts + 1, primaryShop.salesForTest().size)
        assertEquals(originalReceipts + 1, follower.salesForTest().size)
        assertEquals(0L, follower.snapshot().products.single { it.id == productId }.quantity)
        automatic.drainOnce(primaryShop) { true }
        secondaryProcessor.drainOnce(follower) { true }
        assertEquals(originalReceipts + 1, primaryShop.salesForTest().size)
        assertEquals(0L, primaryShop.snapshot().products.single { it.id == productId }.quantity)

        // While the checkout obtains verified online status, another pass can
        // durably publish a new stock operation and advance the local cursor.
        primaryShop.receiveStockAsPrimary(scope, primarySigner, primaryMember,
            UUID.randomUUID().toString(), productId, "2", "20") { true }
        automatic.drainOnce(primaryShop) { true }
        val cart = primaryShop.createDailyDraft()
        val version = primaryShop.saveCart(cart, 0L, "Concurrent acknowledgement", mapOf(productId to "1"))
        val concurrentRouter = PrimaryCheckoutRouter(primarySigner) {
            primaryShop.correctStockAsPrimary(scope, primarySigner, primaryMember,
                UUID.randomUUID().toString(), productId, CorrectionKind.PhysicalCount, "2", "Concurrent recount") { true }
            automatic.drainOnce(primaryShop) { true }
            PrimaryCheckoutConnection(primaryClient, primaryRequests, primarySigner)
        }
        val committed = concurrentRouter.checkout(primaryShop, cart, version, "100", primaryMember,
            ShopAccess.Status.Verified, true) { true }
        assertTrue(committed is PrimaryCheckoutOutcome.Confirmed)
        assertTrue(!requireNotNull(primaryShop.primaryLocalAuthority()).blocked)
        assertEquals(1L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        automatic.drainOnce(primaryShop) { true }

        val older = PrimaryCheckoutClient(scope, primaryMember.uid, PrimaryCheckoutTransport { action, payload ->
            primaryTransport.call(action, payload).also { response ->
                if (action == "AuthorityStatus") response.put("lastConfirmedSequence", response.getLong("lastConfirmedSequence") - 1)
            }
        })
        val lastCart = primaryShop.createDailyDraft()
        val lastVersion = primaryShop.saveCart(lastCart, 0L, "Delayed acknowledgement", mapOf(productId to "1"))
        val delayedRouter = PrimaryCheckoutRouter(primarySigner) { PrimaryCheckoutConnection(older, primaryRequests, primarySigner) }
        assertEquals("retry", (runCatching { delayedRouter.checkout(primaryShop, lastCart, lastVersion, "100", primaryMember,
            ShopAccess.Status.Verified, true) { true } }.exceptionOrNull() as? PrimaryCheckoutFailure)?.reason)
        assertTrue(!requireNotNull(primaryShop.primaryLocalAuthority()).blocked)
        val delayedDrain = PrimaryCheckoutProcessor(older, primaryRequests, primarySigner, primaryMember).drainOnce(primaryShop) { true }
        assertTrue(delayedDrain.retry)
        assertNull(delayedDrain.blockedReason)
        assertTrue(!requireNotNull(primaryShop.primaryLocalAuthority()).blocked)
        assertEquals(1L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertNull(primaryShop.receipt(lastCart))
        val finalRouter = PrimaryCheckoutRouter(primarySigner) { PrimaryCheckoutConnection(primaryClient, primaryRequests, primarySigner) }
        assertTrue(finalRouter.checkout(primaryShop, lastCart, lastVersion, "100", primaryMember,
            ShopAccess.Status.Verified, true) { true } is PrimaryCheckoutOutcome.Confirmed)
        automatic.drainOnce(primaryShop) { true }
        assertEquals(0L, primaryShop.snapshot().products.single { it.id == productId }.quantity)
        assertEquals(originalReceipts + 3, primaryShop.salesForTest().size)
    }

    private suspend fun verifyFollowerProjection(primaryShop: Shop, follower: Shop, dbName: String,
        scope: PrimaryCheckoutScope, client: PrimaryCheckoutClient, receiptProduct: String) {
        val first = client.projectionPage(1L, 0L, 2)
        // The earlier product metadata has not arrived. Do not advance the
        // cursor or partly apply the page until metadata is available.
        assertTrue(runCatching { follower.applyPrimaryProjectionPage(first) { true } }.isFailure)
        assertEquals(0L, follower.primaryProjectionSequence(scope, 1L))
        assertEquals(2L, follower.snapshot().products.single().quantity)
        val category = follower.snapshot().categories.first()
        val primaryProducts = primaryShop.snapshot().products
        val db = Shop.openDatabase(context, dbName)
        try {
            val dao = db.dao()
            for (product in primaryProducts.filter { it.id != receiptProduct }) {
                dao.insertProduct(com.nadim.bikepart.shop.ProductRow(product.id, product.sku, product.title, category.id,
                    product.description, product.priceRupees, archived = product.archived, deleted = product.deleted))
                dao.insertBalance(com.nadim.bikepart.shop.BalanceRow(product.id, 0L))
            }
        } finally { db.close() }
        var cursor = 0L
        val last = requireNotNull(client.status().lastConfirmedSequence)
        while (cursor < last) {
            val page = client.projectionPage(1L, cursor, 2)
            val next = follower.applyPrimaryProjectionPage(page) { true }
            assertTrue(next > cursor)
            cursor = next
        }
        assertEquals(last, follower.primaryProjectionSequence(scope, 1L))
        assertEquals(last, follower.applyPrimaryProjectionPage(first) { true })
        assertEquals(primaryProducts.associate { it.id to it.quantity }, follower.snapshot().products.associate { it.id to it.quantity })
        assertEquals(1, follower.salesForTest().size)
        assertTrue(runCatching { primaryShop.applyPrimaryProjectionPage(first) { true } }.isFailure)
    }

    private suspend fun verifyHistory(primary: Shop, follower: Shop, dbName: String, scope: PrimaryCheckoutScope,
        client: PrimaryCheckoutClient, member: ShopMembership, staffUid: String, root: String) {
        val before = follower.snapshot().products.associate { it.id to it.quantity }
        val first = client.historyPage(1L, 0L, null, 2)
        assertTrue(first.entries.isNotEmpty())
        assertTrue(runCatching { follower.applyPrimaryHistoryPage(first, member) { false } }.isFailure)
        assertEquals(0L, follower.primaryHistorySequence(scope, 1L, member))
        assertTrue(runCatching { primary.applyPrimaryHistoryPage(first, member) { true } }.isFailure)
        var sequence = follower.applyPrimaryHistoryPage(first, member) { true }
        while (sequence < first.lastConfirmedSequence) {
            val page = client.historyPage(1L, sequence, first.audienceKey, 2)
            sequence = follower.applyPrimaryHistoryPage(page, member) { true }
        }
        assertEquals(first.lastConfirmedSequence, sequence)
        assertEquals(1, follower.salesForTest().size)
        assertEquals(staffUid, follower.salesForTest().single().cashierUid)
        assertEquals(before, follower.snapshot().products.associate { it.id to it.quantity })
        assertEquals(sequence, follower.applyPrimaryHistoryPage(first, member) { true })
        Shop.open(context, dbName).use { reopened ->
            assertEquals(sequence, reopened.primaryHistorySequence(scope, 1L, member))
        }
        val upgraded = member.copy(permissions = member.permissions + ShopPermission.ReadSales)
        seed("$root/members/$staffUid", mapOf("active" to true, "role" to "staff",
            "permissions" to listOf("checkout", "readSales")))
        assertTrue(runCatching { client.historyPage(1L, sequence, first.audienceKey, 2) }.isFailure)
        assertEquals(0L, follower.primaryHistorySequence(scope, 1L, upgraded))
        assertTrue(runCatching { follower.applyPrimaryHistoryPage(first, upgraded) { true } }.isFailure)
        var page = client.historyPage(1L, 0L, null, 2)
        assertTrue(page.audienceKey != first.audienceKey)
        while (true) {
            val next = follower.applyPrimaryHistoryPage(page, upgraded) { true }
            if (next == page.lastConfirmedSequence) break
            page = client.historyPage(1L, next, page.audienceKey, 2)
        }
        assertEquals(primary.salesForTest().map { it.id }.toSet(), follower.salesForTest().map { it.id }.toSet())
        assertEquals(before, follower.snapshot().products.associate { it.id to it.quantity })
        val sourceDb = Shop.openDatabase(context, dbName)
        try {
            assertTrue(sourceDb.dao().corrections().isNotEmpty())
            assertTrue(sourceDb.dao().arrivals().all { it.unitCostRupees == 0L })
        } finally { sourceDb.close() }
    }

    private suspend fun verifyFreshFollowerSnapshot(primaryShop: Shop, scope: PrimaryCheckoutScope,
        signer: PrimaryCheckoutDeviceSigner, member: ShopMembership, ownerClient: PrimaryCheckoutClient,
        client: PrimaryCheckoutClient, productId: String) {
        val dbName = "fresh-stock-snapshot-" + UUID.randomUUID() + ".db"
        try {
            val first = Shop.open(context, dbName).use { follower ->
                val category = follower.snapshot().categories.first()
                val db = Shop.openDatabase(context, dbName)
                try {
                    val dao = db.dao()
                    dao.putState(requireNotNull(dao.state()).copy(datasetId = scope.datasetId))
                    for (product in primaryShop.snapshot().products) {
                        dao.insertProduct(com.nadim.bikepart.shop.ProductRow(product.id, product.sku, product.title, category.id,
                            product.description, product.priceRupees, archived = product.archived, deleted = product.deleted))
                        dao.insertBalance(com.nadim.bikepart.shop.BalanceRow(product.id, 0L))
                    }
                } finally { db.close() }
                val page = client.stockSnapshotPage(1L, null, null, 1)
                assertTrue(!page.done)
                assertTrue(runCatching { follower.applyPrimaryStockSnapshotPage(page) { false } }.isFailure)
                assertEquals(null, follower.primaryStockSnapshotProgress(scope, 1L))
                val progress = follower.applyPrimaryStockSnapshotPage(page) { true }
                assertTrue(!progress.finished)
                assertEquals(page.nextProductId, progress.lastProductId)
                assertTrue(runCatching { follower.primaryProjectionSequence(scope, 1L) }.isFailure)
                assertTrue(runCatching { follower.applyPrimaryProjectionPage(client.projectionPage(1L, 0L, 1)) { true } }.isFailure)
                assertTrue(runCatching { primaryShop.applyPrimaryStockSnapshotPage(page) { true } }.isFailure)
                page
            }
            // A stock change lands after the snapshot started. Reopen the
            // follower and continue with exactly the persisted cursor.
            primaryShop.correctStockAsPrimary(scope, signer, member, UUID.randomUUID().toString(), productId,
                CorrectionKind.PhysicalCount, "1", "Synthetic snapshot catch-up") { true }
            assertTrue(primaryShop.publishNextPrimaryStock(scope, ownerClient) { true })
            Shop.open(context, dbName).use { follower ->
                var progress = requireNotNull(follower.primaryStockSnapshotProgress(scope, 1L))
                assertEquals(first.snapshotSequence, progress.snapshotSequence)
                assertEquals(first.nextProductId, progress.lastProductId)
                assertEquals(progress, follower.applyPrimaryStockSnapshotPage(first) { true })
                while (!progress.finished) {
                    val page = client.stockSnapshotPage(1L, progress.snapshotSequence, progress.lastProductId, 1)
                    progress = follower.applyPrimaryStockSnapshotPage(page) { true }
                }
                assertEquals(first.snapshotSequence, follower.primaryProjectionSequence(scope, 1L))
                val latest = client.projectionPage(1L, first.snapshotSequence, 20)
                assertEquals(requireNotNull(client.status().lastConfirmedSequence), follower.applyPrimaryProjectionPage(latest) { true })
                assertEquals(primaryShop.snapshot().products.associate { it.id to it.quantity },
                    follower.snapshot().products.associate { it.id to it.quantity })
                assertEquals(1L, follower.snapshot().products.single { it.id == productId }.quantity)
                assertTrue(follower.salesForTest().isEmpty())
            }
        } finally { context.deleteDatabase(dbName) }
    }

    private fun port(name: String): Int =
        requireNotNull(InstrumentationRegistry.getArguments().getString(name)?.toIntOrNull()?.takeIf { it in 1..65535 })

    private suspend fun serverString(url: String, key: String): String = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.setRequestProperty("Authorization", "Bearer owner")
            assertEquals(200, connection.responseCode)
            val result = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            var fields = result.getJSONObject("fields")
            val keys = key.split(".")
            for (part in keys.dropLast(1)) fields = fields.getJSONObject(part).getJSONObject("mapValue").getJSONObject("fields")
            fields.getJSONObject(keys.last()).getString("stringValue")
        } finally { connection.disconnect() }
    }

    private suspend fun serverCommit(generation: String, revision: Int): String = withContext(Dispatchers.IO) {
        fun decode(value: JSONObject): Any = when {
            value.has("stringValue") -> value.getString("stringValue")
            value.has("integerValue") -> value.getString("integerValue").toLong()
            value.has("booleanValue") -> value.getBoolean("booleanValue")
            value.has("nullValue") -> JSONObject.NULL
            value.has("arrayValue") -> JSONArray().apply {
                val items = value.getJSONObject("arrayValue").optJSONArray("values") ?: JSONArray()
                for (i in 0 until items.length()) put(decode(items.getJSONObject(i)))
            }
            value.has("mapValue") -> JSONObject().apply {
                val fields = value.getJSONObject("mapValue").optJSONObject("fields") ?: JSONObject()
                fields.keys().forEach { key -> put(key, decode(fields.getJSONObject(key))) }
            }
            else -> error("Unsupported Firestore commit fixture")
        }
        val id = revision.toString().padStart(16, '0')
        val connection = URL("$generation/publicCommits/$id").openConnection() as HttpURLConnection
        try {
            connection.setRequestProperty("Authorization", "Bearer owner")
            assertEquals(200, connection.responseCode)
            val document = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            decode(JSONObject().put("mapValue", JSONObject().put("fields", document.getJSONObject("fields")))).toString()
        } finally { connection.disconnect() }
    }

    private suspend fun seed(url: String, fields: Map<String, Any>) = withContext(Dispatchers.IO) {
        fun field(value: Any): JSONObject = when (value) {
            is Boolean -> JSONObject().put("booleanValue", value)
            is Int -> JSONObject().put("integerValue", value.toString())
            is Long -> JSONObject().put("integerValue", value.toString())
            is String -> JSONObject().put("stringValue", value)
            is Map<*, *> -> JSONObject().put("mapValue", JSONObject().put("fields", JSONObject().apply {
                value.forEach { (key, item) -> put(key as String, field(requireNotNull(item))) }
            }))
            is List<*> -> JSONObject().put("arrayValue", JSONObject().put("values", JSONArray().apply {
                value.forEach { put(field(requireNotNull(it))) }
            }))
            else -> error("unsupported fixture field")
        }
        val body = JSONObject().put("fields", JSONObject().apply { fields.forEach { (key, value) -> put(key, field(value)) } })
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().encodeToByteArray()) }
            assertEquals(200, connection.responseCode)
            connection.inputStream.close()
        } finally {
            connection.disconnect()
        }
    }
}
