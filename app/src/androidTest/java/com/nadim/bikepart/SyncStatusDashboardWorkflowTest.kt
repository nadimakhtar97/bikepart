package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.LiveMarker
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class SyncStatusDashboardWorkflowTest : VerifiedActivityTest() {
    override val fixtureDatabase = "sync-dashboard-${UUID.randomUUID()}.db"
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label) or hasContentDescription(label))
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    @Test fun actualSyncPageDistinguishes51HeldEditsFromConnectionAndEnrollment() {
        grantNotificationPermission()
        shopSession.liveMarkerOverride = LiveMarker(UUID.randomUUID().toString(), 0L)
        // Read actual enrollment from the fixture Room database. It is deliberately absent.
        shopSession.liveEnrollmentOverride = null
        val before = runBlocking { Shop.open(context, fixtureDatabase).use { shop ->
            val actor = requireNotNull(shopSession.actorUid())
            repeat(51) { index -> shop.writeCatalog(actor) { createCategory("Synthetic held edit $index") } }
            assertEquals(null, shop.liveProductEnrollment(actor))
            assertEquals(false, shopSession.hasLiveProductEnrollment(shop, actor))
            shop.snapshot()
        } }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("More"); compose.onNode(hasText("More") and hasClickAction()).performClick()
            await("Sync status"); compose.onNodeWithText("Sync status").performScrollTo().performClick()
            val held = "51 edits saved on this phone, not sent"
            await(held)
            compose.onNodeWithContentDescription(held).assertIsDisplayed()
            compose.onNodeWithContentDescription("Live sync is active.").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("This phone is not set up to send product edits yet.").assertExists()
            compose.onAllNodesWithText("All synced", substring = true).assertCountEquals(0)
            assertEquals(before, runBlocking { Shop.open(context, fixtureDatabase).use { shop -> shop.snapshot() } })
        }
    }
}
