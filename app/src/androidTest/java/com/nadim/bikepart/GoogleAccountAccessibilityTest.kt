package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.account.AccountIdentityCard
import com.nadim.bikepart.ui.account.AccountSignOutAction
import com.nadim.bikepart.ui.account.ShopAccessCard
import com.nadim.bikepart.ui.theme.BikepartTheme
import com.nadim.bikepart.ui.components.ShopRouteColumn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class GoogleAccountAccessibilityTest(private val appearance: Appearance, private val fontScale: Float) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}-{1}")
        fun configurations() = listOf(Appearance.Light, Appearance.Dark).flatMap { appearance ->
            listOf(1f, 2f).map { scale -> arrayOf<Any>(appearance, scale) }
        }
    }
    @get:Rule val compose = createComposeRule()
    private val email = "synthetic.very.long.account.for.accessibility@example.invalid"
    private val member = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
    @Test fun identityAccessAndSessionStayDistinctAtNarrowAndLargeText() {
        val access = mutableStateOf(ShopAccess(member.uid, member, ShopAccess.Status.Verified))
        val signedIn = mutableStateOf(true)
        val busy = mutableStateOf(false)
        var refreshes = 0
        var signOuts = 0
        compose.setContent {
            BikepartTheme(appearance) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            Box(Modifier.width(if (fontScale >= 2f) 320.dp else 400.dp).fillMaxHeight()) {
                                ShopRouteColumn {
                                    AccountIdentityCard(email.takeIf { signedIn.value }, signedIn.value)
                                    if (signedIn.value) {
                                        ShopAccessCard(access.value, busy.value) { refreshes++ }
                                        AccountSignOutAction(busy.value) { signOuts++ }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText(email).performScrollTo().assertIsDisplayed()
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithText(email, useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("Full long identity must wrap without ellipsis or clipping", layouts.isNotEmpty() && layouts.all { !it.hasVisualOverflow })
        compose.onNodeWithText("Access verified").assertExists()
        compose.onNodeWithText("Shop role: Admin").assertExists()
        capture("verified")
        compose.onNodeWithText("Refresh shop access").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, refreshes)
        compose.onNodeWithText("Sign out").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, signOuts)
        compose.runOnIdle { busy.value = true; access.value = ShopAccess(member.uid, member, ShopAccess.Status.Offline) }
        compose.onNodeWithText("Offline access").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Using your last verified shop permissions while offline.").assertExists()
        compose.onNodeWithText("Access verified").assertDoesNotExist()
        compose.onNodeWithText("Refresh shop access").assertIsNotEnabled()
        compose.onNodeWithText("Signing out…").assertIsNotEnabled()
        capture("offline")
        compose.runOnIdle { busy.value = false; access.value = ShopAccess(member.uid, status = ShopAccess.Status.Checking) }
        compose.onNodeWithText("Checking shop access…").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Refresh shop access").assertDoesNotExist()
        compose.onNodeWithText("Shop role: Admin").assertDoesNotExist()
        compose.runOnIdle { access.value = ShopAccess(member.uid, status = ShopAccess.Status.Missing) }
        compose.onNodeWithText("No active membership").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("This Google account has no active shop membership.").assertExists()
        compose.runOnIdle { access.value = ShopAccess(member.uid, status = ShopAccess.Status.Failed) }
        compose.onNodeWithText("Access not confirmed").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Couldn’t check shop access. Check your connection and try again.").assertExists()
        compose.runOnIdle { access.value = ShopAccess(member.uid, status = ShopAccess.Status.Verified,
            pendingMember = ShopMember(member.uid, false, ShopRole.PendingApproval, emptySet())) }
        compose.onNodeWithText("Waiting for approval").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Access verified").assertDoesNotExist()
        compose.runOnIdle { access.value = ShopAccess(member.uid, member.copy(role = ShopRole.Staff), ShopAccess.Status.Verified) }
        compose.onNodeWithText("Shop role: Staff").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Shop role: Admin").assertDoesNotExist()
        compose.runOnIdle { signedIn.value = false }
        compose.onNodeWithText("Not signed in").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(email).assertDoesNotExist()
        compose.onNodeWithText("Access verified").assertDoesNotExist()
        compose.onNodeWithText("Sign out").assertDoesNotExist()
    }
    private fun capture(label: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(400)
        val name = "account-dashboard-$label-${appearance.name}-${fontScale.toInt()}"
        val file = java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png")
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        instrumentation.uiAutomation.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/$name.png")
            .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    }
}
