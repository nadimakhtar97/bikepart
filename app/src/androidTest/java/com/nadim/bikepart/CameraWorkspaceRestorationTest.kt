package com.nadim.bikepart

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.nadim.bikepart.ui.rememberAuthorizedWorkspaceState
import org.junit.Rule
import org.junit.Test

class CameraWorkspaceRestorationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun transientGateAndSavedStateRestoreKeepOnlyTheSameWorkspaceDraft() {
        val restoration = StateRestorationTester(compose)
        var workspace by mutableStateOf<String?>("shop:owner:Admin")
        var initialValue by mutableStateOf("New Product · captured-photo.jpg")
        restoration.setContent {
            val key = workspace
            val holder = rememberAuthorizedWorkspaceState(key, discardWorkspace = false)
            if (key == null) {
                Text("Checking")
            } else {
                holder.SaveableStateProvider(key) {
                    val draft = rememberSaveable { initialValue }
                    Text(draft)
                }
            }
        }
        compose.onNodeWithText("New Product · captured-photo.jpg").assertIsDisplayed()
        compose.runOnIdle {
            workspace = null
            initialValue = "Home"
        }
        compose.onNodeWithText("Checking").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { workspace = "shop:owner:Admin" }
        compose.onNodeWithText("New Product · captured-photo.jpg").assertIsDisplayed()
        compose.runOnIdle { workspace = "shop:owner:Staff" }
        compose.onNodeWithText("Home").assertIsDisplayed()
        compose.runOnIdle { workspace = "shop:owner:Admin" }
        compose.onNodeWithText("Home").assertIsDisplayed()
    }
}
