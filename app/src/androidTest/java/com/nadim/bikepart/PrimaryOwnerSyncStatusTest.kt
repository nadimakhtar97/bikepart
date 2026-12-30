package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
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
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(20_000) { runCatching { compose.onAllNodesWithText("Quick actions").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
            compose.onNode(hasText("More") and hasClickAction()).performClick()
            compose.onNode(hasText("Sync status") and hasClickAction()).assertIsDisplayed().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Primary checkout phone").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Primary checkout phone").assertExists()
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
            release.complete(Unit)
            compose.waitUntil(10_000) { !model.setupBusy.value }
            compose.onNodeWithText("Rechecking access").assertDoesNotExist()
            compose.onNodeWithText("Primary checkout phone").assertExists()
        }
    }
}
