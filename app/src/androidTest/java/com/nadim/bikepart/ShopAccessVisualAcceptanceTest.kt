package com.nadim.bikepart

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.sync.PendingShopAccessApprovalStatus
import com.nadim.bikepart.ui.approval.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import java.util.UUID
import org.junit.Rule
import org.junit.Test

/** Actual Compose screenshot evidence for the approved Shop Access surfaces.
 * Standard text keeps the primary actions pinned; large text allows vertical
 * scrolling, matching the previously approved shared approval pattern. */
class ShopAccessVisualAcceptanceTest {
    @get:Rule val compose = createComposeRule()
    private val request = ApprovalUiItem(UUID.randomUUID().toString(), 1, "Shop access", "Ravi Kumar", "", "I help manage the counter.",
        "", ApprovalUiStatus.Pending, icon = R.drawable.ic_person)

    @Test fun standardApplicantActionsStayVisibleAndScreenshotMatchesApprovedContent() {
        val state = mutableStateOf(ShopAccessApplicantView())
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                ShopAccessApplicantContent("Ravi Kumar", state.value, false, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText("Request shop access").assertIsDisplayed()
        compose.onNodeWithText("Send request").assertIsDisplayed()
        screenshot("request-light.png")
        compose.runOnIdle {
            state.value = ShopAccessApplicantView(record = PendingShopAccessApprovalStatus(request.id,
                "I help manage the counter.", "PENDING", 1, 1000, 1000, 2000, null, null, "NOT_STARTED"))
        }
        compose.onNodeWithText("Awaiting approval").assertIsDisplayed()
        compose.onNodeWithText("Refresh status").assertIsDisplayed()
        compose.onNodeWithText("Cancel request").assertIsDisplayed()
        screenshot("pending-light.png")
    }

    @Test fun standardAdminDecisionRemainsVisibleWhilePermissionsScroll() {
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                ShopAccessReviewContent(request, null, true, false, null, { _, _, _ -> }, {})
            }
        }
        compose.onNodeWithText("Approve access").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Owner").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Receive stock").performScrollTo().performClick()
        compose.onNodeWithText("Approve access").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Reject").assertIsDisplayed()
        screenshot("review-light.png")
    }

    @Test fun darkLargeTextReviewAndConfirmationRemainReachable() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                BikepartTheme(Appearance.Dark) {
                    Box(Modifier.width(320.dp)) {
                        ShopAccessReviewContent(request, null, true, false, null, { _, _, _ -> }, {})
                    }
                }
            }
        }
        compose.onNodeWithText("Owner").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Checkout").performScrollTo().assertIsOn().assertIsNotEnabled()
        screenshot("review-dark-large-text.png")
        compose.onNodeWithContentDescription("Receive stock").performScrollTo().performClick()
        compose.onNodeWithText("Reject").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Approve access").performScrollTo().performClick()
        compose.onNode(hasText("Confirm approval") and hasClickAction()).assertIsDisplayed()
        screenshot("confirm-dark-large-text.png")
    }

    private fun screenshot(name: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.filesDir, "shop-access-acceptance").apply { mkdirs() }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
