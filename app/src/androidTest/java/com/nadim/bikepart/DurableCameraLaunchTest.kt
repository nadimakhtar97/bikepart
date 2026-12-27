package com.nadim.bikepart

import android.Manifest
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.ui.components.PhotoField
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class DurableCameraLaunchTest {
    @get:Rule val compose = createComposeRule()

    @Test fun journalCommitsBeforeExternalLaunchAndCancelDeletesPendingFile() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
            context.packageName, Manifest.permission.CAMERA)
        var persistedName: String? = null
        var commits = 0
        var selected = 0
        val registry = object : ActivityResultRegistry() {
            var pendingRequest: Int? = null
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                assertNotNull("durable snapshot must precede camera intent", persistedName)
                assertEquals(1, commits)
                assertTrue(File(File(context.filesDir, "product-camera-drafts"), persistedName!!).isFile)
                assertEquals(android.provider.MediaStore.ACTION_IMAGE_CAPTURE, (input as Intent).action)
                pendingRequest = requestCode
            }
        }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        compose.setContent {
            BikepartTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    PhotoField(null, null, false, false, { null }, select = { selected += it.size },
                        remove = {}, multipleUris = emptyList(), removeSelected = {},
                        persistCameraDraft = { name, _, _ -> persistedName = name; commits++; true })
                }
            }
        }
        compose.onNodeWithText("Add photos").performClick()
        compose.onNodeWithText("Take photo").performClick()
        compose.waitUntil(5_000) { registry.pendingRequest != null }
        val original = requireNotNull(persistedName)
        compose.runOnIdle {
            assertTrue(registry.dispatchResult(requireNotNull(registry.pendingRequest), Activity.RESULT_CANCELED, Intent()))
        }
        compose.runOnIdle {
            assertEquals(2, commits)
            assertNull(persistedName)
            assertEquals(0, selected)
            assertFalse(File(File(context.filesDir, "product-camera-drafts"), original).exists())
        }
    }
    @Test fun unavailablePriorGalleryImagePreventsExternalCameraLaunch() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
            context.packageName, Manifest.permission.CAMERA)
        var started = false
        var finished = false
        var persisted = 0
        var launched = 0
        var selected = 0
        val original = "content://com.nadim.bikepart.synthetic-unavailable-gallery/photo"
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) { launched++ }
        }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        compose.setContent {
            BikepartTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    PhotoField(null, original, false, false, { null }, select = { selected += it.size },
                        remove = {}, multipleUris = listOf(original), removeSelected = {},
                        persistCameraDraft = { _, _, _ -> persisted++; true },
                        onPreparingCamera = { preparing -> if (preparing) started = true else finished = true })
                }
            }
        }
        compose.onNodeWithText("Add photos").performClick()
        compose.onNodeWithText("Take photo").performClick()
        compose.waitUntil(5_000) { started && finished }
        compose.runOnIdle {
            assertEquals(0, launched)
            assertEquals(0, persisted)
            assertEquals(0, selected)
        }
    }
}
