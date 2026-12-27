package com.nadim.bikepart

import android.Manifest
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.rule.GrantPermissionRule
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
