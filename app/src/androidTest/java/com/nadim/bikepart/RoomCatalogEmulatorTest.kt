package com.nadim.bikepart

import android.util.Base64
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.RoomCatalogSync
import com.nadim.bikepart.sync.RoomCatalogWire
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.sync.visibleTo
import com.nadim.bikepart.ui.ShopApp
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

class RoomCatalogEmulatorTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun staffReopensOfflineAndReceivesOnlyCompletePublicationsOnReconnect() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val authPort = arguments.getString("catalogAuthPort")?.toIntOrNull()
        val storePort = arguments.getString("catalogFirestorePort")?.toIntOrNull()
        assumeTrue("Requires loopback Auth and Firestore emulators", authPort != null && storePort != null)
        val host = "127.0.0.1"
        val project = "demo-bikepart-permissions"
        val fixture = UUID.randomUUID().toString()
        val options = FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId(project).setApplicationId("1:123456789:android:123456789").build()
        val app = FirebaseApp.initializeApp(context, options, "staff-$fixture")
        val sourceName = "source-$fixture.db"
        val targetName = "target-$fixture.db"
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, requireNotNull(authPort)) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, requireNotNull(storePort)) }
                val remote = store.collection("shops").document(fixture)
                val root = "http://$host:$storePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
                val staff = ShopMembership(uid, ShopRole.Staff, emptySet())
                val admin = ShopMembership("fixture-admin", ShopRole.Admin, emptySet())
                seed("$root/members/$uid", """{"active":{"booleanValue":true},"role":{"stringValue":"staff"},"permissions":{"arrayValue":{}}}""")
                val receiver = RoomCatalogSync(remote, auth, adoptPristineDataset = true)
                val initial = Shop.open(context, sourceName).use { source ->
                    val category = source.snapshot().categories.first().id
                    source.createProduct("Catalog brake pad", category, "", "7", "120", buyingPriceRupees = "74")
                    ConfirmedCatalog.fromSnapshot(source.snapshot(), 1)
                }
                publish(root, initial)
                Shop.open(context, targetName).use { target ->
                    val running = launch { receiver.run(target, staff) { true } }
                    try {
                        target.snapshots.first { it.products.singleOrNull()?.quantity == 7L }
                        val product = target.snapshot().products.single()
                        target.editProduct(product.id, product.title, product.categoryId, product.description, buyingPriceRupees = "55")
                        store.disableNetwork().awaitResult()
                    } finally {
                        running.cancelAndJoin()
                    }
                }
                val update = initial.copy(sequence = 2, products = listOf(initial.products.single().copy(quantity = 3)))
                publish(root, update, missingLastPage = true)
                Shop.open(context, targetName).use { target ->
                    val running = launch { receiver.run(target, staff) { true } }
                    try {
                        assertEquals(7L, target.snapshot().products.single().quantity)
                        store.enableNetwork().awaitResult()
                        // The server confirms the newer manifest but its missing page leaves Room intact.
                        delay(1_500)
                        assertEquals(7L, target.snapshot().products.single().quantity)
                        publish(root, update.copy(sequence = 3), corruptFingerprint = true)
                        delay(1_500)
                        assertEquals(7L, target.snapshot().products.single().quantity)
                        publish(root, update.copy(sequence = 4))
                        val confirmed = target.snapshots.first { it.products.single().quantity == 3L }
                        val public = requireNotNull(confirmed.visibleTo(staff))
                        assertEquals(0L, public.products.single().buyingPriceRupees)
                        assertEquals(55L, confirmed.visibleTo(admin)?.products?.single()?.buyingPriceRupees)
                        assertEquals(initial.products.single().price.sku, public.products.single().sku)
                        assertTrue(public.openings.isEmpty())
                    } finally {
                        running.cancelAndJoin()
                    }
                }
                val testApplication = context.applicationContext as TestShopApplication
                val screenUpdate = update.copy(sequence = 5, products = listOf(update.products.single().copy(quantity = 9)))
                verifyNativeScreens(testApplication, targetName, receiver, staff, screenUpdate) { publish(root, screenUpdate) }
            }
        } finally {
            app.delete()
        }
    }

    private fun verifyNativeScreens(
        application: TestShopApplication,
        databaseName: String,
        receiver: RoomCatalogSync,
        staff: ShopMembership,
        publication: ConfirmedCatalog,
        publish: () -> Unit,
    ) {
        application.testShopName = databaseName
        application.catalogReceiver = receiver
        application.setTestAccess(ShopAccess(staff.uid, staff, ShopAccess.Status.Verified))
        var frame: ((String) -> Unit)? = null
        fun await(text: String) = compose.waitUntil(15_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ShopApp(camera = { result, _ ->
                            SideEffect { frame = result }
                            Text("Fixture scanner")
                        })
                    }
                }
                await("Stock")
                compose.onNodeWithText("Stock").performClick()
                val product = publication.products.single()
                await(product.details.title)
                publish()
                val search = compose.onNodeWithContentDescription("Search products")
                search.performTextInput(product.price.sku)
                search.performImeAction()
                await(product.details.title)
                compose.onNodeWithText(product.details.title).performScrollTo().performClick()
                await("9 pieces")
                compose.onNodeWithText("9 pieces").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Buying price", substring = true).assertDoesNotExist()
                compose.onNodeWithContentDescription("Back").performClick()
                compose.onNodeWithContentDescription("Scan stock").performClick()
                await("Fixture scanner")
                compose.runOnIdle { requireNotNull(frame)(ItemQr.product(publication.datasetId, product.id)) }
                await(product.details.title)
                await("On hand: 9 pieces")
                compose.onNodeWithText(product.price.sku).assertIsDisplayed()
            }
        } finally {
            application.setTestAccess()
            application.catalogReceiver = null
            application.testShopName = "shop.db"
        }
    }

    private fun publish(root: String, catalog: ConfirmedCatalog, missingLastPage: Boolean = false,
        corruptFingerprint: Boolean = false,
    ) {
        val generation = UUID.randomUUID()
        val bytes = RoomCatalogWire.encode(catalog)
        val fingerprint = if (corruptFingerprint) "0".repeat(64) else {
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }
        val midpoint = bytes.size / 2
        val pages = listOf(bytes.copyOfRange(0, midpoint), bytes.copyOfRange(midpoint, bytes.size))
        for ((index, page) in pages.withIndex()) {
            if (missingLastPage && index == pages.lastIndex) break
            val value = Base64.encodeToString(page, Base64.NO_WRAP)
            seed("$root/roomCatalogGenerations/$generation/pages/$index", """{"payload":{"bytesValue":"$value"}}""")
        }
        seed("$root/roomCatalog/active", """
            {"wireVersion":{"integerValue":"1"},"datasetId":{"stringValue":"${catalog.datasetId}"},
            "generation":{"stringValue":"$generation"},"sequence":{"integerValue":"${catalog.sequence}"},
            "pageCount":{"integerValue":"${pages.size}"},"size":{"integerValue":"${bytes.size}"},"sha256":{"stringValue":"$fingerprint"}}
        """.trimIndent())
    }

    private fun seed(url: String, fields: String) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            val body = JSONObject().put("fields", JSONObject(fields)).toString()
            connection.outputStream.use { it.write(body.toByteArray()) }
            assertEquals(200, connection.responseCode)
        } finally {
            connection.disconnect()
        }
    }
}
