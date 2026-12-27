package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.hasText
import androidx.core.content.FileProvider
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.lifecycle.ViewModelProvider
import com.nadim.bikepart.sync.PhoneSetup
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.encode
import com.nadim.bikepart.ui.products.CameraFormState
import com.nadim.bikepart.ui.products.CameraRecoveryDraft
import com.nadim.bikepart.ui.products.CameraRecoveryStore
import com.nadim.bikepart.ui.products.ProductFormMode
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Cold-start harness: journal written as dead process, MainActivity starts with
 * no prior task/saved ActivityResult or Compose state and drives real ShopApp. */
@HiltAndroidTest
class DurableCameraRouteTest : HiltShopTest() {
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun seed(workspaceOverride: String? = null, selected: List<String> = emptyList()): File {
        val (dataset, category) = runBlocking {
            Shop.open(context).use { it.datasetId() to it.snapshot().categories.first().id }
        }
        val directory = File(context.filesDir, "product-camera-drafts").apply { mkdirs() }
        val output = File(directory, "capture_${UUID.randomUUID()}.jpg")
        Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).let { bitmap ->
            output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
        }
        val form = CameraFormState(CatalogDraft(title = "Recovered unsaved brake pad", categoryId = category,
            description = "Unsaved notes").encode(), "12", "150", "73", null, false, false,
            emptyMap(), emptySet(), selected, false, null)
        val old = CameraRecoveryStore(File(context.noBackupFilesDir, "product-camera-recovery.json"),
            directory, "dead-process", "${context.packageName}.fileprovider")
        assertTrue(old.write(CameraRecoveryDraft(workspaceOverride ?: "$dataset:test-admin:admin:",
            ProductFormMode.Create, "", null, null, form, output.name, null,
            System.currentTimeMillis(), old.process)))
        return output
    }

    @Test fun freshActivityRestoresFormAndExplicitCaptureReviewThenDiscardsWithoutSaving() {
        grantNotificationPermission()
        val output = seed()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                readyGate(scenario)
                await("Recover camera photo?")
                compose.onNodeWithText("Recover camera photo?").assertIsDisplayed()
                compose.onNodeWithText("Discard capture").performClick()
                await("New product")
                compose.onNodeWithText("Recovered unsaved brake pad").assertExists()
                assertFalse(output.exists())
                assertTrue(runBlocking { Shop.open(context).use { shop ->
                    shop.snapshot().products.none { it.title == "Recovered unsaved brake pad" }
                } })
                androidx.test.espresso.Espresso.pressBack()
                await("Stock")
            }
            assertNull(CameraRecoveryStore(context).forRestart("foreign", System.currentTimeMillis()))
        } finally { CameraRecoveryStore(context).discard(); output.delete() }
    }

    @Test fun acceptingRecoveredCapturePreservesEarlierPhotoExactlyOnce() {
        grantNotificationPermission()
        val directory = File(context.filesDir, "product-camera-drafts").apply { mkdirs() }
        val earlier = File(directory, "capture_${UUID.randomUUID()}.jpg")
        Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).let { bitmap ->
            earlier.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            bitmap.recycle()
        }
        val earlierUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", earlier).toString()
        val pending = seed(selected = listOf(earlierUri))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                readyGate(scenario)
                await("Recover camera photo?")
                compose.waitUntil(5_000) { compose.onAllNodes(hasText("Use photo") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Use photo").performClick()
                await("New product")
                compose.onNodeWithContentDescription("Remove photo 1").assertExists()
                compose.onNodeWithContentDescription("Remove photo 2").assertExists()
                compose.onNodeWithContentDescription("Remove photo 3").assertDoesNotExist()
                assertTrue(earlier.exists())
                assertTrue(pending.exists())
                androidx.test.espresso.Espresso.pressBack()
                await("Stock")
                compose.waitUntil(5_000) { !earlier.exists() && !pending.exists() }
            }
        } finally { CameraRecoveryStore(context).discard(); earlier.delete(); pending.delete() }
    }

    @Test fun foreignWorkspaceCannotShowRecoveredDraft() {
        grantNotificationPermission()
        val output = seed("foreign-dataset:test-admin:admin:")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                readyGate(scenario)
                await("Stock")
                compose.onNodeWithText("Recover camera photo?").assertDoesNotExist()
                compose.onNodeWithText("Recovered unsaved brake pad").assertDoesNotExist()
                compose.waitUntil(5_000) { !output.exists() }
            }
        } finally { CameraRecoveryStore(context).discard(); output.delete() }
    }

    @Test fun sameAccountWithChangedRoleCannotRestoreAdminDraft() {
        grantNotificationPermission()
        val output = seed()
        val staff = ShopMembership(TestShopSession.admin.uid, ShopRole.Staff, setOf(ShopPermission.EditProducts))
        shopSession.setTestAccess(ShopAccess(staff.uid, staff, ShopAccess.Status.Verified))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                readyGate(scenario, staff)
                await("Stock")
                compose.onNodeWithText("Recover camera photo?").assertDoesNotExist()
                compose.onNodeWithText("Recovered unsaved brake pad").assertDoesNotExist()
                compose.waitUntil(5_000) { !output.exists() }
            }
        } finally { CameraRecoveryStore(context).discard(); output.delete(); shopSession.setTestAccess() }
    }

    private fun readyGate(scenario: ActivityScenario<MainActivity>, member: ShopMembership = TestShopSession.admin) {
        lateinit var model: ShopViewModel
        scenario.onActivity { model = ViewModelProvider(it)[ShopViewModel::class.java] }
        compose.waitUntil(15_000) {
            model.access.value.membership == member &&
                model.state.value?.datasetId?.isNotBlank() == true && !model.setupBusy.value
        }
        // TestShopSession supplies a verified synthetic Admin but not Firebase
        // Auth credentials. Exercise the real post-verification UI gate without
        // contacting a server or weakening production authorization.
        scenario.onActivity { model.phoneSetup.value = PhoneSetup.Ready }
    }

    private fun await(text: String) {
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: AssertionError) {
            throw AssertionError("Waiting for $text: ${compose.onRoot().printToString()}", failure)
        }
    }
}
