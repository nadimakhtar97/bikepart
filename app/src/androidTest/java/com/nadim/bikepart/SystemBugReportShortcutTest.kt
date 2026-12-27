package com.nadim.bikepart

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import com.nadim.bikepart.diagnostics.SystemBugReportOutcome
import com.nadim.bikepart.diagnostics.prepareSystemBugReport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertSame
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.nadim.bikepart.diagnostics.openSystemBugReportSettings
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.settings.DeveloperOptionRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SystemBugReportShortcutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun authorizedActionOpensOnlyAndroidDeveloperSettings() {
        val launched = mutableListOf<Intent>()
        val start: (Intent) -> Unit = { launched.add(it) }
        for (build in listOf("debug", "staging", "release")) {
            assertTrue(openSystemBugReportSettings(ShopRole.Admin, build, unlocked = build == "release", start))
        }
        assertEquals(3, launched.size)
        launched.forEach {
            assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, it.action)
            assertEquals(null, it.data)
            assertEquals(null, it.extras)
            assertEquals(0, it.flags)
        }
    }

    @Test fun lockedReleaseAndNonAdminNeverLaunchAndUnavailableSettingsFailSafely() {
        val never: (Intent) -> Unit = { error("Unauthorized launch") }
        assertFalse(openSystemBugReportSettings(ShopRole.Admin, "release", false, never))
        for (role in listOf(null, ShopRole.Owner, ShopRole.Staff, ShopRole.PendingApproval)) {
            for (build in listOf("debug", "staging", "release")) {
                assertFalse(openSystemBugReportSettings(role, build, true, never))
            }
        }
        assertFalse(openSystemBugReportSettings(ShopRole.Admin, "debug", false, null))
        assertFalse(openSystemBugReportSettings(ShopRole.Admin, "debug", false) { throw ActivityNotFoundException() })
        assertFalse(openSystemBugReportSettings(ShopRole.Admin, "debug", false) { throw SecurityException() })
    }

    @Test fun freezesExactlyOneSnapshotBeforeOpeningSettingsAndKeepsItOnFallback() = runBlocking {
        val frozen = Uri.parse("content://test/snapshot")
        var retained: Uri? = null
        val calls = mutableListOf<String>()
        val result = prepareSystemBugReport(
            authorized = { true },
            capture = { calls.add("capture"); frozen },
            onCaptured = { calls.add("retain"); retained = it },
            openSettings = { calls.add("settings"); assertSame(frozen, retained); false },
        )
        assertEquals(listOf("capture", "retain", "settings"), calls)
        assertEquals(SystemBugReportOutcome.SettingsUnavailable, result)
        assertSame(frozen, retained)
    }

    @Test fun failureOrAccessChangeCannotOpenSettingsOrExposeSnapshot() = runBlocking {
        var authorized = true
        val neverRetain: (Uri) -> Unit = { error("Unexpected snapshot") }
        val neverOpen: () -> Boolean = { error("Unexpected launch") }
        assertEquals(SystemBugReportOutcome.CaptureFailed, prepareSystemBugReport(
            authorized = { true }, capture = { throw java.io.IOException() },
            onCaptured = neverRetain, openSettings = neverOpen,
        ))
        assertEquals(SystemBugReportOutcome.Denied, prepareSystemBugReport(
            authorized = { authorized },
            capture = { authorized = false; Uri.parse("content://test/snapshot") },
            onCaptured = neverRetain, openSettings = neverOpen,
        ))
        assertEquals(SystemBugReportOutcome.Denied, prepareSystemBugReport(
            authorized = { false }, capture = { error("Unexpected capture") },
            onCaptured = neverRetain, openSettings = neverOpen,
        ))
    }

    @Test fun diagnosticOnlyRouteShowsManualStepsAndPrivacyWarningWithoutTestTools() {
        var calls = 0
        var shares = 0
        val outcome = mutableStateOf<SystemBugReportOutcome?>(null)
        val captured = mutableStateOf(false)
        compose.setContent {
            DeveloperOptionRoute(
                busy = false, onFill = {}, allowTestTools = false,
                onCaptureSystemBugReport = {
                    calls++
                    captured.value = true
                    outcome.value = SystemBugReportOutcome.SettingsUnavailable
                },
                systemBugReportOutcome = outcome.value,
                onShareCaptured = if (captured.value) ({ shares++ }) else null,
            )
        }
        compose.onNodeWithText("Take and share bug report").performScrollTo().assertIsDisplayed()
        assertEquals(0, calls)
        compose.onNodeWithText("A system bug report can contain private information from this device and other apps. Review it before sharing.", substring = false)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Share captured app diagnostics").assertDoesNotExist()
        compose.onNodeWithText("Capture and open Android Developer options").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, calls) }
        compose.onNodeWithText("App diagnostics captured. Could not open Android Developer options. Open them manually in Settings.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Share captured app diagnostics").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, shares) }
        compose.onNodeWithText("Fill app with dummy data").assertDoesNotExist()
    }
}
