package com.nadim.bikepart

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.ui.scanner.ScannerTorchToggle
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ScannerTorchToggleTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun toggleRequestsAChangeButReflectsOnlyConfirmedCameraState() {
        val confirmed = mutableStateOf(false)
        val requests = mutableListOf<Boolean>()
        compose.setContent {
            BikepartTheme {
                ScannerTorchToggle(confirmed.value, { requests.add(it) })
            }
        }

        val label = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.camera_flash)
        val toggle = compose.onNodeWithContentDescription(label)
        toggle.assertIsOff().performClick().assertIsOff()
        compose.runOnIdle {
            assertEquals(listOf(true), requests)
            confirmed.value = true
        }

        toggle.assertIsOn().performClick().assertIsOn()
        compose.runOnIdle {
            assertEquals(listOf(true, false), requests)
            confirmed.value = false
        }
        toggle.assertIsOff()
    }
}
