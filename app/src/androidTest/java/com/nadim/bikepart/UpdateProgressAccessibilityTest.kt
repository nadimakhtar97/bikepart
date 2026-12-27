package com.nadim.bikepart

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.ui.settings.UpdateControls
import com.nadim.bikepart.ui.theme.BikepartTheme
import com.nadim.bikepart.updates.AvailableUpdate
import com.nadim.bikepart.updates.DownloadState
import com.nadim.bikepart.updates.InstalledApp
import com.nadim.bikepart.updates.UpdateState
import java.text.NumberFormat
import org.junit.Rule
import org.junit.Test

class UpdateProgressAccessibilityTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun changingByteCountsStayReadableWithoutALiveRegion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val installed = InstalledApp(context.packageName, 1, "1.0", 33)
        val megabyte = 1_048_576L
        val release = AvailableUpdate(2, 2, "2.0", 4 * megabyte, "Sample update", "unused", "a".repeat(64), 33)
        val download = mutableStateOf<DownloadState>(DownloadState.Downloading(release, megabyte))
        val liveRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        val decimalFormat = NumberFormat.getNumberInstance().apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 1
        }

        compose.setContent {
            BikepartTheme(Appearance.Light) {
                UpdateControls(
                    installed = installed,
                    state = UpdateState.Available(release),
                    download = download.value,
                    check = {},
                    startDownload = {},
                    cancelDownload = {},
                )
            }
        }

        fun assertQuietProgress(percent: Int, megabytes: Int) {
            val label = context.getString(R.string.update_downloading, percent,
                decimalFormat.format(megabytes), decimalFormat.format(4))
            compose.onNode(hasText(label), useUnmergedTree = true)
                .assert(!(liveRegion or hasAnyAncestor(liveRegion)))
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
                .assertExists()
        }

        assertQuietProgress(25, 1)
        compose.runOnIdle { download.value = DownloadState.Downloading(release, 2 * megabyte) }
        assertQuietProgress(50, 2)

        compose.runOnIdle { download.value = DownloadState.Verifying(release) }
        compose.onNode(hasText(context.getString(R.string.update_verifying)), useUnmergedTree = true)
            .assert(liveRegion or hasAnyAncestor(liveRegion))
    }
}
