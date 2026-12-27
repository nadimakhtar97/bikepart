package com.nadim.bikepart

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun pendingCameraResultIsDeliveredOnceAfterReturningToRestoredWorkspace() {
        val restoration = StateRestorationTester(compose)
        var workspace by mutableStateOf<String?>("shop:owner:Admin")
        val registry = object : ActivityResultRegistry() {
            var requestCode: Int? = null
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                options: ActivityOptionsCompat?,
            ) {
                this.requestCode = requestCode
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        var callbackCount = 0
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                val key = workspace
                val holder = rememberAuthorizedWorkspaceState(key, discardWorkspace = false)
                if (key == null) Text("Checking")
                else holder.SaveableStateProvider(key) {
                    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
                    var selectedPath by rememberSaveable { mutableStateOf<String?>(null) }
                    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                        callbackCount++
                        if (result.resultCode == Activity.RESULT_OK) selectedPath = pendingPath
                        pendingPath = null
                    }
                    Button(onClick = {
                        pendingPath = "capture_test.jpg"
                        launcher.launch(Intent("test.camera"))
                    }) { Text("Take photo") }
                    selectedPath?.let { Text(it) }
                }
            }
        }
        compose.onNodeWithText("Take photo").performClick()
        compose.runOnIdle { workspace = null }
        compose.onNodeWithText("Checking").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(registry.dispatchResult(requireNotNull(registry.requestCode), Activity.RESULT_OK, Intent()))
            assertEquals(0, callbackCount)
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { workspace = "shop:owner:Admin" }
        compose.onNodeWithText("capture_test.jpg").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, callbackCount); workspace = null }
        compose.onNodeWithText("Checking").assertIsDisplayed()
        compose.runOnIdle { workspace = "shop:owner:Admin" }
        compose.onNodeWithText("capture_test.jpg").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, callbackCount) }
    }
}
