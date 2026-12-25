package com.nadim.bikepart

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import com.nadim.bikepart.ui.settings.PrTestBuilds
import org.junit.Rule
import org.junit.Test

class PrTestBuildsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun manualDownloadRequiresAValidPrNumber() {
        compose.setContent { Column { PrTestBuilds(busy = false) } }
        compose.onNodeWithText("PR Test Builds").assertIsDisplayed()
        compose.onNodeWithText("Check build").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Pull request number").performTextInput("251")
        compose.onNodeWithText("Open PR checks in GitHub").assertIsDisplayed()
    }
}
