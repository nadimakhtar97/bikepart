package com.nadim.bikepart

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.PhoneSetup
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.ui.ShopApp
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Real MainActivity with verified synthetic local Firebase fixture. Pause
 * only the existing proof state to exercise the UI recheck, not access policy. */
@HiltAndroidTest
class ShopNavigationAccessRecheckTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    override val fixtureDatabase = "motion-recheck-${UUID.randomUUID()}.db"

    @Test fun checkingHidesShopAndRestoresSameRouteButRevocationDiscardsWorkspace() {
        grantNotificationPermission()
        val context = ApplicationProvider.getApplicationContext<Context>()
        runBlocking {
            Shop.open(context, fixtureDatabase).use { shop ->
                val category = shop.createCategory("Synthetic motion category")
                shop.createProduct("recheck-query synthetic product", category, "", "1", "100")
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Cold launch may briefly have no Compose tree at all.
            compose.waitUntil(20_000) { runCatching { compose.onAllNodesWithText("Quick actions").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
            compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            compose.waitUntil(15_000) { runCatching { compose.onAllNodesWithContentDescription("Search products").fetchSemanticsNodes().size == 1 }.getOrDefault(false) }
            val search = compose.onNodeWithContentDescription("Search products")
            search.performTextInput("recheck-query")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            search.assertTextContains("recheck-query")
            scenario.onActivity { ViewModelProvider(it)[ShopViewModel::class.java].phoneSetup.value = null }
            compose.onNodeWithText("Checking this phone…").assertIsDisplayed()
            search.assertDoesNotExist()
            compose.onNode(hasText("Stock") and hasClickAction()).assertDoesNotExist()
            scenario.onActivity { ViewModelProvider(it)[ShopViewModel::class.java].phoneSetup.value = PhoneSetup.Ready }
            search.assertTextContains("recheck-query")
            scenario.onActivity {
                val access = ViewModelProvider(it)[ShopViewModel::class.java].access.value
                shopSession.setTestAccess(ShopAccess(access.uid, null, ShopAccess.Status.Missing))
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Search products").fetchSemanticsNodes().isEmpty() }
            search.assertDoesNotExist()
            compose.onNodeWithText("Checking this phone…").assertDoesNotExist()
            compose.onNode(hasText("Stock") and hasClickAction()).assertDoesNotExist()
        }
    }
    @Test fun sameGrantReconnectPreservesSearchAndLocalWritesUntilEpochChanges() {
        grantNotificationPermission()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dataset = runBlocking {
            Shop.open(context, fixtureDatabase).use { shop ->
                val category = shop.createCategory("Synthetic reconnect category")
                shop.createProduct("still-here synthetic product", category, "", "2", "100")
                shop.datasetId()
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(20_000) { runCatching { compose.onAllNodesWithText("Quick actions").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
            compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Search products").fetchSemanticsNodes().size == 1 }
            val search = compose.onNodeWithContentDescription("Search products")
            search.performTextInput("still-here")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            val started = AtomicBoolean(false)
            val written = AtomicBoolean(false)
            val release = CompletableDeferred<Unit>()
            lateinit var model: ShopViewModel
            lateinit var original: ShopAccess
            scenario.onActivity {
                model = ViewModelProvider(it)[ShopViewModel::class.java]
                original = model.access.value
                shopSession.beforeVerifiedShopRead = { started.set(true); release.await() }
                shopSession.setTestAccess(original.copy(status = ShopAccess.Status.Offline))
                shopSession.setTestAccess(original)
            }
            compose.waitUntil(10_000) { started.get() }
            search.assertTextContains("still-here")
            compose.onNodeWithText("Checking this phone…").assertDoesNotExist()
            scenario.onActivity { model.write({ createCategory("during recheck") }, done = { written.set(true) }) }
            compose.waitUntil(10_000) { written.get() }
            release.complete(Unit)
            compose.waitUntil(10_000) { !model.setupBusy.value }
            search.assertTextContains("still-here")
            runBlocking {
                PhoneSetupFixture.seed(fixtureMarkerPath, JSONObject().put("schemaVersion", 2)
                    .put("minimumClientProtocol", 2).put("state", "active").put("datasetId", dataset)
                    .put("epoch", UUID.randomUUID().toString()))
            }
            scenario.onActivity {
                shopSession.beforeVerifiedShopRead = null
                shopSession.setTestAccess(original.copy(status = ShopAccess.Status.Offline))
                shopSession.setTestAccess(original)
            }
            compose.waitUntil(15_000) { model.phoneSetup.value == PhoneSetup.BlockedDifferentDataset }
            search.assertDoesNotExist()
            scenario.onActivity { shopSession.setTestAccess(original.copy(status = ShopAccess.Status.Offline)) }
            compose.waitUntil(10_000) { !model.setupBusy.value }
            assertEquals(PhoneSetup.BlockedDifferentDataset, model.phoneSetup.value)
            search.assertDoesNotExist()
        }
    }
    @Test fun scannerExitAndLateFramesCannotAddAnotherItem() {
        grantNotificationPermission()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (id, payload) = runBlocking {
            Shop.open(context, fixtureDatabase).use { shop ->
                val category = shop.createCategory("Synthetic scanner category")
                val product = shop.createProduct("Synthetic scanner bolt", category, "", "4", "80")
                product to ItemQr.product(shop.datasetId(), product)
            }
        }
        fun snapshot() = runBlocking { Shop.open(context, fixtureDatabase).use { it.snapshot() } }
        fun await(text: String) = compose.waitUntil(20_000) {
            runCatching { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
        fun click(text: String) {
            val node = compose.onNode((hasText(text) or hasContentDescription(text)) and hasClickAction())
            // Fixed FABs and app-bar actions are already visible, not scroll descendants.
            if (!node.isDisplayed()) node.performScrollTo()
            node.performClick()
        }
        var frame: ((String) -> Unit)? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                ShopApp(camera = { result, _ ->
                    SideEffect { frame = result }
                    Text("Synthetic camera transport")
                })
            } }
            await("New sale"); click("New sale"); await("Add items")
            click("Add items"); click("Scan for sale"); await("Synthetic camera transport")
            val stale = requireNotNull(frame)
            compose.runOnIdle { stale(payload); stale(payload) }
            await("Recognition paused")
            compose.onNodeWithContentDescription("Pieces to add").performScrollTo().performTextReplacement("1")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            click("Add to draft"); await("Saved on this phone")
            val accepted = snapshot()
            assertEquals(1L, accepted.carts.single().lines.single { it.productId == id }.quantity)
            assertEquals(4L, accepted.products.single { it.id == id }.quantity)
            compose.runOnIdle { stale(payload); stale(payload) }
            assertEquals(accepted, snapshot())
            click("Add items"); click("Scan for sale"); await("Recognition paused")
            click("Resume scanning"); await("Synthetic camera transport")
            val exiting = requireNotNull(frame)
            click("Back"); compose.onNodeWithText("Synthetic camera transport").assertDoesNotExist()
            compose.runOnIdle { exiting(payload); exiting(payload) }
            assertEquals(accepted, snapshot())
        }
    }
}
