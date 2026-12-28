package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.CorrectionKind
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
        val alias = "bikepart-primary-enrollment-test-" + UUID.randomUUID()
        val dbName = "primary-activation-" + UUID.randomUUID() + ".db"
        val localShop = Shop.open(context, dbName)
        try {
            withTimeout(90_000) {
                val owner = FirebaseAuth.getInstance(ownerApp).apply { useEmulator("127.0.0.1", authPort) }
                val admin = FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1", authPort) }
                val ownerUid = requireNotNull(owner.signInAnonymously().awaitResult().user).uid
                val adminUid = requireNotNull(admin.signInAnonymously().awaitResult().user).uid
                val scope = PrimaryCheckoutScope(project, shop, localShop.datasetId(), UUID.randomUUID().toString(), 0)
                val root = "http://127.0.0.1:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$shop"
                seed("$root/members/$ownerUid", mapOf("active" to true, "role" to "owner", "permissions" to listOf("editProducts")))
                seed("$root/members/$adminUid", mapOf("active" to true, "role" to "admin", "permissions" to emptyList<String>()))
                seed("$root/sync/live", mapOf("schemaVersion" to 2, "minimumClientProtocol" to 2,
                    "datasetId" to scope.datasetId, "epoch" to scope.liveEpoch, "state" to "active"))
                val ownerClient = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutHttpTransport(owner, ownerUid, project, functionPort))
                val adminClient = PrimaryCheckoutClient(scope, adminUid, PrimaryCheckoutHttpTransport(admin, adminUid, project, functionPort))
                assertEquals("unconfigured", ownerClient.status().state)
                assertNull(ownerClient.status().primaryInstallationId)
                val signer = PrimaryCheckoutDeviceKeyStore(alias).createForEnrollment()
                val installation = ownerClient.enroll(signer)
                assertEquals(signer.publicIdentity.installationId, installation)
                assertEquals("authority-denied", (runCatching { ownerClient.prepare(installation) }.exceptionOrNull() as PrimaryCheckoutFailure).reason)
                val prepared = adminClient.prepare(installation)
                assertEquals("preparing", prepared.state)
                assertEquals(installation, prepared.primaryInstallationId)
                assertEquals(1L, prepared.authorityEpoch)
                assertEquals(0L, prepared.lastConfirmedSequence)
                assertEquals(prepared, ownerClient.status())
                val ownerTransport = PrimaryCheckoutHttpTransport(owner, ownerUid, project, functionPort)
                val lostActivation = PrimaryCheckoutClient(scope, ownerUid, PrimaryCheckoutTransport { action, data ->
                    val result = ownerTransport.call(action, data)
                    if (action == "FinishActivation") throw PrimaryCheckoutFailure("retry")
                    result
                })
                assertTrue(runCatching { localShop.activatePrimaryCheckout(scope, lostActivation, signer) { true } }.isFailure)
                assertTrue(!localShop.hasLocalPrimaryAuthority())
                assertEquals("active", ownerClient.status().state)
                localShop.activatePrimaryCheckout(scope, ownerClient, signer) { true }
                assertTrue(localShop.hasLocalPrimaryAuthority())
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
                    "dependencies" to emptyList<String>()))
                val cart = localShop.createCart()
                val version = localShop.saveCart(cart, 0L, "Synthetic", mapOf(productId to "3"))
                val sale = localShop.checkoutAsPrimary(scope, signer, member,
                    cart, version, "100") { true }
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
                owner.signOut()
                assertTrue(runCatching { ownerClient.status() }.isFailure)
            }
        } finally {
            localShop.close()
            context.deleteDatabase(dbName)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            ownerApp.delete()
            adminApp.delete()
        }
    }

    private fun port(name: String): Int =
        requireNotNull(InstrumentationRegistry.getArguments().getString(name)?.toIntOrNull()?.takeIf { it in 1..65535 })

    private suspend fun serverString(url: String, key: String): String = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.setRequestProperty("Authorization", "Bearer owner")
            assertEquals(200, connection.responseCode)
            val result = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            result.getJSONObject("fields").getJSONObject(key).getString("stringValue")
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
