package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.SecondaryCheckoutRequestRow
import com.nadim.bikepart.sync.PrimaryCheckoutDeviceSigner
import com.nadim.bikepart.sync.PrimaryCheckoutPublicKey
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.runBlocking
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test

/** The selected owner uses the actual More route, not an isolated Admin-only component. */
@HiltAndroidTest
class PrimaryOwnerSyncStatusTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    override val fixtureDatabase = "owner-sync-status-${UUID.randomUUID()}.db"
    override fun fixtureMembership(uid: String) = ShopMembership(uid, ShopRole.Owner, emptySet())

    @Test fun ownerCanReachPrimaryControlsAndKeepsThemDuringSameGrantRecheck() {
        grantNotificationPermission()
        shopSession.primaryCheckoutEnabled = true
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val device = PrimaryCheckoutDeviceSigner(PrimaryCheckoutPublicKey.from(keys.public), keys.private)
        shopSession.primaryDeviceOverride = device
        runBlocking {
            val member = fixtureMembership(requireNotNull(shopSession.actorUid()))
            val marker = requireNotNull(shopSession.verifiedShopReader?.verifiedShop(member) { true })
            val installation = device.publicIdentity.installationId
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Shop.openDatabase(context, fixtureDatabase)
            try {
                db.dao().insertSecondaryCheckoutRequest(SecondaryCheckoutRequestRow(UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(), "outgoing", "demo-bikepart-ci", "synthetic-shop", marker.datasetId,
                    marker.epoch, 0L, 1L, installation, member.uid, member.uid, installation,
                    "PRIVATE synthetic request", "a".repeat(64), "pending"))
            } finally { db.close() }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(20_000) { runCatching { compose.onAllNodesWithText("Quick actions").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
            compose.onNode(hasText("More") and hasClickAction()).performClick()
            compose.onNode(hasText("Sync status") and hasClickAction()).assertIsDisplayed().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Primary checkout phone").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Primary checkout phone").assertExists()
            compose.onNodeWithText("Checkout & inventory requests").assertExists()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Waiting: 1").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Photo sync").assertDoesNotExist()
            compose.onNodeWithText("Offline stock allocation").assertDoesNotExist()
            val release = CompletableDeferred<Unit>()
            val started = AtomicBoolean(false)
            lateinit var model: ShopViewModel
            scenario.onActivity {
                model = ViewModelProvider(it)[ShopViewModel::class.java]
                val grant = model.access.value
                shopSession.beforeVerifiedShopRead = { started.set(true); release.await() }
                shopSession.setTestAccess(grant.copy(status = ShopAccess.Status.Offline))
                shopSession.setTestAccess(grant)
            }
            compose.waitUntil(10_000) { started.get() }
            compose.onNodeWithText("Primary checkout phone").assertExists()
            compose.onNodeWithText("Rechecking access").assertExists()
            compose.onNodeWithText("Waiting: 1").assertExists()
            release.complete(Unit)
            compose.waitUntil(10_000) { !model.setupBusy.value }
            compose.onNodeWithText("Rechecking access").assertDoesNotExist()
            compose.onNodeWithText("Primary checkout phone").assertExists()
        }
    }
}
