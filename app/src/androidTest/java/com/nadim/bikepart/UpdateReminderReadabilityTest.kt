package com.nadim.bikepart

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.ui.settings.UpdateReminderDialog
import com.nadim.bikepart.ui.theme.BikepartTheme
import com.nadim.bikepart.updates.AvailableUpdate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class UpdateReminderReadabilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fullReleaseSummaryCanBeReadBeforeChoosingUpdateOrLater() {
        // The discovery parser supplies at most 320 characters, not arbitrary release bodies.
        val summary = ("Improve stock search and barcode selection. Keep draft details readable. "
            .repeat(5)).take(285).trimEnd() + " Verify the saved receipt."
        val release = AvailableUpdate(2, 2, "2.0", 4 * 1_048_576L, summary,
            "unused", "a".repeat(64), 33)
        val appearance = mutableStateOf(Appearance.Light)
        val shown = mutableStateOf(true)
        val selections = mutableListOf<String>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val font = context.resources.configuration.fontScale
        fun capture(name: String) {
            // Platform dialog window animation is independent of the Compose clock.
            compose.waitForIdle()
            SystemClock.sleep(300)
            instrumentation.uiAutomation.takeScreenshot().let { screenshot ->
                File(context.getExternalFilesDir(null), name).outputStream().use {
                    screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                screenshot.recycle()
            }
        }
        compose.setContent {
            BikepartTheme(appearance.value) {
                Box(Modifier.fillMaxSize()) {
                    if (shown.value) UpdateReminderDialog(release,
                        onUpdate = { selections += "update"; shown.value = false },
                        onDismiss = { selections += "later"; shown.value = false })
                }
            }
        }
        for (theme in listOf(Appearance.Light, Appearance.Dark)) {
            compose.runOnIdle { appearance.value = theme }
            if (theme == Appearance.Light && font >= 1.9f) {
                capture("update-reminder-light-large-start.png")
            }
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(summary, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("Release summary must not be truncated at $theme/$font",
                layouts.isNotEmpty() && layouts.all { layout ->
                    !layout.didOverflowHeight &&
                        layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) == summary.length &&
                        (0 until layout.lineCount).all { line -> !layout.isLineEllipsized(line) }
                })
            val scrolling = compose.onNode(hasScrollAction())
            val range = scrolling.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            // On a large screen the complete summary may already fit. On compact phones it
            // must be possible to scroll to the final lines without moving the two actions.
            if (range.maxValue() > 0f) {
                scrolling.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
                compose.waitUntil(5_000) { range.value() >= range.maxValue() - 1f }
            }
            compose.onNodeWithText(context.getString(R.string.update_dialog_later)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.update_dialog_update)).assertIsDisplayed()
            if (theme == Appearance.Dark && font >= 1.9f) {
                capture("update-reminder-dark-large-end.png")
            }
        }
        compose.onNodeWithText(context.getString(R.string.update_dialog_later)).performClick()
        compose.runOnIdle { assertEquals(listOf("later"), selections); shown.value = true }
        compose.onNodeWithText(context.getString(R.string.update_dialog_update)).performClick()
        compose.runOnIdle { assertEquals(listOf("later", "update"), selections) }
    }
}
