package com.nadim.bikepart

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertFalse

@HiltAndroidTest
class AutomaticSyncWorkflowTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun retiredCatalogEntriesAreAbsent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val retiredClasses = listOf(
            "com.nadim.bikepart.ui.catalogsync.CatalogPublishKt",
            "com.nadim.bikepart.ui.catalogsync.LegacyCatalogControlsKt",
            "com.nadim.bikepart.ui.catalogsync.SharedCatalogKt",
            "com.nadim.bikepart.ui.catalogsync.CatalogSyncRouteKt",
            "com.nadim.bikepart.ui.backups.PrivatePhotoDriveControlsKt",
        )
        retiredClasses.forEach { name ->
            val present = try {
                Class.forName(name, false, context.classLoader)
                true
            } catch (_: ClassNotFoundException) {
                false
            }
            assertFalse("$name is still present in the app binary", present)
        }
        val retiredTexts = listOf(
            "Catalog sync",
            "Publish catalog",
            "Publish local catalog",
            "Open shared catalog",
            "Shared catalog",
            "Connect photo sync",
        )
        val databaseName = "automatic-sync-${UUID.randomUUID()}.db"
        shopSession.databaseName = databaseName
        var scenario: ActivityScenario<MainActivity>? = null

        fun await(text: String) {
            try {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
                }
            } catch (failure: Throwable) {
                throw AssertionError("Timed out waiting for \"$text\"", failure)
            }
        }

        fun assertNoRetiredControls() {
            retiredTexts.forEach { text ->
                compose.onAllNodesWithText(text).assertCountEquals(0)
            }
        }

        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("Stock")
            compose.onNodeWithText("More").performClick()
            await("Sync status")
            assertNoRetiredControls()
            compose.onNodeWithText("Sync status").performScrollTo().performClick()
            await("0 pending changes on this phone")
            assertNoRetiredControls()
        } finally {
            scenario?.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test fun normalUseRequiresNoCatalogOrPhotoSyncScreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "automatic-sync-${UUID.randomUUID()}.db"
        shopSession.databaseName = databaseName
        val productTitle = "Automatic sync fixture ${UUID.randomUUID()}"
        var scenario: ActivityScenario<MainActivity>? = null

        fun await(text: String) {
            try {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
                }
            } catch (failure: Throwable) {
                throw AssertionError("Timed out waiting for \"$text\"", failure)
            }
        }

        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("Stock")
            compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            await("Add product")
            compose.onNodeWithText("Add product").performClick()
            await("Save product")

            compose.onNodeWithContentDescription("Title (required)").performTextInput(productTitle)
            compose.onNodeWithContentDescription("Selling price (whole rupees)")
                .performScrollTo().performTextInput("100")
            compose.onNodeWithContentDescription("Search categories").performScrollTo().performClick()
            await("Brake pads")
            compose.onNodeWithText("Brake pads").performClick()
            compose.onNodeWithText("Save product").assertIsDisplayed().performClick()

            await("Edit details")
            await(productTitle)
            compose.waitUntil(15_000) {
                compose.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty()
            }
            scenario?.close()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await("Stock")
            compose.onNode(hasText("Stock") and hasClickAction()).performClick()
            await(productTitle)
            compose.onNodeWithText(productTitle).assertExists()

            compose.onNodeWithText("More").performClick()
            await("Sync status")
            compose.onNodeWithText("Sync status").performScrollTo().performClick()

            await("0 pending changes on this phone")
            compose.onNodeWithText("Offline checkout stock").performScrollTo().assertExists()
            compose.onNodeWithText("Photo access needed to back up product photos.")
                .performScrollTo().assertExists()
            listOf("Catalog sync", "Connect photo sync", "Publish catalog", "Start catalog").forEach { text ->
                compose.onAllNodesWithText(text).assertCountEquals(0)
            }
        } finally {
            scenario?.close()
            context.deleteDatabase(databaseName)
        }
    }
}
