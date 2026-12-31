package com.nadim.bikepart

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.account.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Synthetic presentation only; no runtime route or Firebase mutation. */
class AdminPermissionsPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val admin = ShopAccess("admin", ShopMembership("admin", ShopRole.Admin, emptySet()), ShopAccess.Status.Verified)
    private val access = mutableStateOf(admin)
    private fun subject(uid: String, name: String, role: ShopRole, permissions: Set<ShopPermission> = emptySet(), active: Boolean = true) =
        AdminPermissionSubject(ShopMember(uid, active, role, permissions, displayName = name), 3L)
    private val owner = subject("owner", "Ravi Kumar", ShopRole.Owner, setOf(ShopPermission.EditProducts))
    private val staff = subject("staff", "Asha Singh", ShopRole.Staff, setOf(ShopPermission.Checkout))
    private val draft = mutableStateOf(AdminPermissionDraft.open(admin, owner)!!)
    private val state = mutableStateOf(AdminPermissionSaveState.Editing)
    private var saves = 0
    private var reviews = 0
    private var refreshes = 0
    private var returnedDraft: AdminPermissionDraft? = null

    private fun renderEditor(width: Int = 412, scale: Float = 1f, mode: Appearance = Appearance.Light) {
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density * maxWidth.value / width, scale)) {
                    BikepartTheme(mode) {
                        AdminPermissionsEditorContent(access.value, draft.value, state.value,
                            onChange = { draft.value = it }, onSave = { saves++; returnedDraft = it },
                            onReviewRevocation = { reviews++; returnedDraft = it }, onRefresh = { refreshes++ },
                            onDismissConflict = {})
                    }
                }
            }
        }
    }

    private fun capture(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), "$name.png")
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun listShowsCurrentMembersAndProtectedAdminAndApprovalHub() {
        var opened: AdminPermissionSubject? = null
        var hub = 0
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                AdminPermissionsListContent(admin,
                    listOf(owner, staff, subject("inactive","Manoj Khan",ShopRole.Staff,active=false),
                        subject("admin","Admin",ShopRole.Admin), subject("pending","Pending",ShopRole.PendingApproval,active=false)),
                    approvalHubAvailable = true, verifiedPendingCount = 1, busy = false, failed = false,
                    onRefresh = {}, onOpen = { opened = it }, onApprovalHub = { hub++ })
            }
        }
        compose.onNodeWithText("1 pending access request").assertExists()
        capture("iam-admin-list-light")
        compose.onNode(hasText("Approval Hub") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(1, hub) }
        compose.onNode(hasText("Ravi Kumar") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(owner, opened) }
        compose.onNodeWithText("Protected accounts").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("You") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithText("Pending").assertDoesNotExist()
    }

    @Test fun ownerDefaultLockedExplicitGrantChangesAndSavedOnlyFromHost() {
        renderEditor()
        compose.onNodeWithTag("iam_permission_checkout").performScrollTo().assertIsOn().assertIsNotEnabled()
        compose.onNodeWithText("Save changes").assertIsNotEnabled()
        compose.onNodeWithTag("iam_permission_receiveStock").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText("Save changes").assertIsEnabled()
        capture("iam-admin-editor-light")
        compose.onNodeWithText("Save changes").performClick()
        compose.runOnIdle {
            assertEquals(1,saves); assertEquals(0,reviews)
            assertEquals(setOf(ShopPermission.EditProducts,ShopPermission.ReceiveStock),returnedDraft!!.permissions)
        }
        compose.onNodeWithText("Changes verified").assertDoesNotExist()
        compose.runOnIdle { state.value = AdminPermissionSaveState.Saved }
        compose.onNodeWithText("Changes verified").assertIsDisplayed()
        capture("iam-admin-editor-saved-light")
    }

    @Test fun revocationRequiresReviewAndUnconfirmedRetryDoesNotEdit() {
        draft.value = AdminPermissionDraft.open(admin,staff)!!
        renderEditor()
        compose.onNodeWithTag("iam_permission_checkout").performScrollTo().performClick()
        compose.onNodeWithText("Save changes").performClick()
        compose.runOnIdle { assertEquals(0,saves); assertEquals(1,reviews) }
        val original = draft.value
        compose.runOnIdle { state.value = AdminPermissionSaveState.Unconfirmed }
        compose.onNodeWithTag("iam_permission_receiveStock").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Retry save").performClick()
        compose.runOnIdle { assertEquals(1,saves); assertSame(original,returnedDraft) }
    }

    @Test fun conflictRefreshAndAccessLossCannotSubmit() {
        draft.value = draft.value.withPermission(ShopPermission.ReceiveStock,true)
        state.value = AdminPermissionSaveState.Conflict
        renderEditor()
        compose.onNodeWithText("Access was changed").assertIsDisplayed()
        compose.onNodeWithText("Refresh permissions").performClick()
        compose.runOnIdle { assertEquals(1,refreshes); assertEquals(0,saves); access.value = admin.copy(status=ShopAccess.Status.Checking) }
        compose.onNodeWithText("Connect and verify Admin access to manage permissions.").assertIsDisplayed()
        compose.onNodeWithText("Save changes").assertDoesNotExist()
        compose.onNodeWithText("Ravi Kumar").assertDoesNotExist()
    }

    @Test fun narrowDarkLargeTextKeepsScrollAndSaveReachable() {
        renderEditor(320,2f,Appearance.Dark)
        compose.onNodeWithText("User permissions").assertDoesNotExist()
        assertTrue(compose.onAllNodesWithText("Permissions").fetchSemanticsNodes().isNotEmpty())
        capture("iam-admin-editor-dark-large-top")
        compose.onNodeWithTag("iam_permission_readSales").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Save changes").assertIsDisplayed().assertIsEnabled()
        capture("iam-admin-editor-dark-large")
    }

    @Test fun revocationReviewConfirmsOnlyWhileVerified() {
        val revoked=AdminPermissionDraft.open(admin,staff)!!.withPermission(ShopPermission.Checkout,false)
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                AdminPermissionRevocationContent(access.value,revoked,onConfirm={saves++},onBack={})
            }
        }
        compose.onNodeWithText("Remove checkout access?").assertIsDisplayed()
        compose.onNodeWithText("Confirm revocation").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1,saves); access.value = admin.copy(status=ShopAccess.Status.Offline) }
        compose.onNodeWithText("Confirm revocation").assertDoesNotExist()
    }
}
