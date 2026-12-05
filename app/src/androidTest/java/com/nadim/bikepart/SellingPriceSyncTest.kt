package com.nadim.bikepart

import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.nadim.bikepart.shop.SellingPriceSyncStatus
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.SellingPriceSync
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

class SellingPriceSyncTest {
    @Test fun twoRoomClientsRecoverLostUploadAndKeepTheStalePriceProposal() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("sellingPriceAuthPort")?.toIntOrNull()
        val configuredFirestorePort = arguments.getString("sellingPriceFirestorePort")?.toIntOrNull()
        assumeTrue("Requires local Auth and Firestore emulators", authPort != null && configuredFirestorePort != null)
        val firestorePort = requireNotNull(configuredFirestorePort)
        val context = instrumentation.targetContext
        val testId = UUID.randomUUID().toString()
        val project = "demo-bikepart-permissions"
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val firstApp = FirebaseApp.initializeApp(context, options, "first-$testId")
        val secondApp = FirebaseApp.initializeApp(context, options, "second-$testId")
        val firstName = "first-$testId.db"
        val secondName = "second-$testId.db"
        try {
            withTimeout(45_000) {
                val firstAuth = emulatorAuth(firstApp, requireNotNull(authPort))
                val firstUid = requireNotNull(firstAuth.signInAnonymously().awaitResult().user).uid
                val secondAuth = emulatorAuth(secondApp, authPort)
                val secondUid = requireNotNull(secondAuth.signInAnonymously().awaitResult().user).uid
                val firstStore = FirebaseFirestore.getInstance(firstApp).apply { useEmulator("127.0.0.1", firestorePort) }
                val secondStore = FirebaseFirestore.getInstance(secondApp).apply { useEmulator("127.0.0.1", firestorePort) }
                val firstSync = SellingPriceSync(firstStore.collection("shops").document(testId), firstAuth)
                val secondSync = SellingPriceSync(secondStore.collection("shops").document(testId), secondAuth)
                val root = "http://127.0.0.1:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$testId"
                firstStore.disableNetwork().awaitResult()
                val datasetId: String
                val productId: String
                Shop.open(context, firstName).use { first ->
                    productId = first.createProduct("Brake pad", first.snapshot().categories.first().id, "", "4", "80")
                    val snapshot = first.snapshot()
                    datasetId = snapshot.datasetId
                    val product = snapshot.products.single()
                    for (uid in listOf(firstUid, secondUid)) {
                        seed("$root/members/$uid", """{"active":{"booleanValue":true},"role":{"stringValue":"admin"},"permissions":{"arrayValue":{}}}""")
                    }
                    seed("$root/sync/sellingPrices", """{"datasetId":{"stringValue":"$datasetId"}}""")
                    seed("$root/catalog/$productId", """{"sku":{"stringValue":"${product.sku}"},"title":{"stringValue":"Brake pad"},"priceRupees":{"integerValue":"80"},"onHand":{"integerValue":"4"},"locationNames":{"arrayValue":{}}}""")
                    val cart = first.createCart()
                    first.saveCart(cart, 0, "", mapOf(productId to "2"))
                    val capture = first.captureLocalBackup()
                    Shop.open(context, secondName).use { second ->
                        second.validateLocalRestore(capture.file).use { second.activateRestore(it, confirmed = true) }
                    }
                    first.editProduct(productId, product.title, product.categoryId, product.description,
                        sellingPriceRupees = "120", actorUid = firstUid)
                }
                Shop.open(context, firstName).use { first ->
                    Shop.open(context, secondName).use { second ->
                        val edit = first.observeSellingPriceEdits(firstUid).first().single()
                        assertEquals(120L, first.snapshot().products.single().priceRupees)
                        firstStore.enableNetwork().awaitResult()
                        // Commit and discard the reply before the outbox can be acknowledged.
                        requireNotNull(firstSync.upload(firstUid, datasetId, edit))
                        val replay = requireNotNull(firstSync.upload(firstUid, datasetId, edit))
                        assertEquals(1L, replay.first.version)
                        val sender = launch { firstSync.run(first, ShopMembership(firstUid, ShopRole.Admin, emptySet())) }
                        val receiver = launch { secondSync.run(second, ShopMembership(secondUid, ShopRole.Admin, emptySet())) }
                        try {
                            first.observeSellingPriceEdits(firstUid).first { it.isEmpty() }
                            val confirmed = second.snapshots.first { it.products.single().priceRupees == 120L }
                            val product = confirmed.products.single()
                            assertEquals(productId, product.id)
                            assertEquals(4L, product.quantity)
                            assertEquals(120L, confirmed.carts.single().lines.single().quotedPriceRupees)
                            second.editProduct(productId, product.title, product.categoryId, product.description,
                                sellingPriceRupees = "95", actorUid = secondUid,
                                baseSellingPriceRupees = 80, baseSellingPriceOperationId = "")
                            second.sellingPriceStatuses(secondUid, admin = true).first {
                                it[productId] == SellingPriceSyncStatus.Conflict
                            }
                            assertEquals(120L, second.snapshot().products.single().priceRupees)
                            assertTrue(second.pendingCatalogSync().any {
                                JSONObject(it.afterJson).getLong("priceRupees") == 95L
                            })
                        } finally {
                            sender.cancelAndJoin()
                            receiver.cancelAndJoin()
                        }
                    }
                }
            }
        } finally {
            firstApp.delete()
            secondApp.delete()
            context.deleteDatabase(firstName)
            context.deleteDatabase(secondName)
        }
    }

    private fun emulatorAuth(app: FirebaseApp, port: Int) =
        FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", port) }

    // The admin token is meaningful only to the loopback Firestore emulator.
    private fun seed(url: String, fields: String) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            connection.outputStream.use { it.write("""{"fields":$fields}""".toByteArray()) }
            assertEquals(200, connection.responseCode)
        } finally {
            connection.disconnect()
        }
    }
}
