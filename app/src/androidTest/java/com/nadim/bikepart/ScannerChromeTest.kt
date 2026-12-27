package com.nadim.bikepart

import android.Manifest
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.rule.GrantPermissionRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.ui.scanner.ContextualScanner
import com.nadim.bikepart.ui.scanner.ScanPurpose
import kotlinx.coroutines.flow.MutableStateFlow
import com.nadim.bikepart.ui.scanner.ScanCamera
import com.nadim.bikepart.ui.scanner.ScannerChrome
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ScannerChromeTest {
    @get:Rule val cameraPermission = GrantPermissionRule.grant(Manifest.permission.CAMERA)
    @get:Rule val compose = createComposeRule()

    @Test fun emptyScannerRestartsButResultsAndErrorsSurviveRecreation() {
        val dataset = "10000000-0000-4000-8000-000000000001"
        val category = Category("10000000-0000-4000-8000-000000000002", "Synthetic category")
        val product = Product("10000000-0000-4000-8000-000000000003", "TEST", "Synthetic part", category.id, "", 80, 3)
        val snapshot = ShopSnapshot(listOf(category), listOf(product), 1, Appearance.Light, datasetId = dataset)
        val payload = ItemQr.product(dataset, product.id)
        val history = BarcodeHistoryReader(MutableStateFlow(null), MutableStateFlow(ShopAccess()))
        val visible = mutableStateOf(true)
        var result: ((String) -> Unit)? = null
        var failure: ((String) -> Unit)? = null
        var adds = 0
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            BikepartTheme {
                ContextualScanner(
                    snapshot, ScanPurpose.Sale, busy = false, error = null,
                    camera = { success, failed ->
                        SideEffect { result = success; failure = failed }
                        Box(Modifier.fillMaxSize().testTag("substituted-camera"))
                    },
                    manual = { visible.value = false }, onChange = {},
                    add = { _, _ -> adds++ }, receive = {}, open = {}, copy = {},
                    barcodeHistory = history, link = { _, _, _, _ -> }, visible = { visible.value },
                )
            }
        }
        val camera = compose.onNodeWithTag("substituted-camera")
        camera.assertIsDisplayed()
        val first = requireNotNull(result)
        compose.onNodeWithText("Manual search").performClick()
        compose.runOnIdle { first(payload) }
        camera.assertDoesNotExist()
        compose.runOnIdle { visible.value = true; first(payload) }
        camera.assertIsDisplayed()
        compose.onNodeWithText("Recognition paused").assertDoesNotExist()
        val beforeRestore = requireNotNull(result)
        restoration.emulateSavedInstanceStateRestore()
        camera.assertIsDisplayed()
        compose.runOnIdle { first(payload); beforeRestore(payload) }
        camera.assertIsDisplayed()
        val current = requireNotNull(result)
        compose.runOnIdle { current(payload); current(payload) }
        compose.onNodeWithText(product.title).assertIsDisplayed()
        compose.onNodeWithContentDescription("Pieces to add").performTextReplacement("2")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText(product.title).assertIsDisplayed()
        compose.onNodeWithContentDescription("Pieces to add").assertTextContains("2")
        camera.assertDoesNotExist()
        compose.onNodeWithText("Resume scanning").performScrollTo().performClick()
        camera.assertIsDisplayed()
        compose.runOnIdle { current(payload); requireNotNull(failure)("Synthetic camera error") }
        compose.onNodeWithText("Synthetic camera error").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Synthetic camera error").assertExists()
        compose.onNodeWithText("Resume scanning").performScrollTo().performClick()
        camera.assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, adds) }
    }

    @Test fun realCameraTransportUsesOnlyTheScreenGuideAndInstruction() {
        compose.setContent {
            BikepartTheme {
                ScannerChrome(busy = false, manual = {}) {
                    ScanCamera(onPayload = {}, onFailure = {})
                }
            }
        }
        compose.onAllNodesWithTag("scanner-alignment-guide").assertCountEquals(1)
        compose.onAllNodesWithText("Position barcode within the frame", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Manual search").assertIsDisplayed()
    }

    @Test fun oneGuideAndInstructionDoNotOverlapAtLargeText() {
        var manualSearches = 0
        compose.setContent {
            BikepartTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    Box(Modifier.size(260.dp, 420.dp)) {
                        ScannerChrome(busy = false, manual = { manualSearches++ }) {
                            Box(Modifier.fillMaxSize().testTag("substituted-preview"))
                        }
                    }
                }
            }
        }
        val guide = compose.onNodeWithTag("scanner-alignment-guide")
        compose.onAllNodesWithTag("scanner-alignment-guide").assertCountEquals(1)
        compose.onAllNodesWithText("Position barcode within the frame").assertCountEquals(1)
        val hint = compose.onNodeWithText("Position barcode within the frame")
        val preview = compose.onNodeWithTag("substituted-preview")
        val manual = compose.onNodeWithText("Manual search")
        guide.assertIsDisplayed()
        preview.assertIsDisplayed()
        hint.assertIsDisplayed()
        manual.assertIsDisplayed()
        assertEquals(preview.getUnclippedBoundsInRoot(), guide.getUnclippedBoundsInRoot())
        assertTrue(guide.getUnclippedBoundsInRoot().bottom <= hint.getUnclippedBoundsInRoot().top)
        assertTrue(hint.getUnclippedBoundsInRoot().bottom <= manual.getUnclippedBoundsInRoot().top)
        manual.performClick()
        compose.runOnIdle { assertEquals(1, manualSearches) }
    }
}
