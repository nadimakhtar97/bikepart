package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.UserProfileChangeRequest
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class GoogleAccountDashboardWorkflowTest : VerifiedActivityTest() {
    override val fixtureDatabase = "google-account-dashboard-${UUID.randomUUID()}.db"
    @get:Rule val compose = createEmptyComposeRule()
    private val createdMembers = mutableListOf<String>()
    @After fun removeSyntheticMemberFixtures() = runBlocking { createdMembers.forEach { removeSyntheticAccountMember(it) } }
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label) or hasContentDescription(label)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun click(label: String, scroll: Boolean = false) {
        await(label)
        val node = compose.onNode(hasText(label) and hasClickAction())
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    private fun capture(label: String) {
        compose.waitForIdle()
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(400)
        val file = java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "account-dashboard-$label.png")
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        instrumentation.uiAutomation.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/account-dashboard-$label.png")
            .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    }

    @Test fun actualAccountRouteSeparatesSignedInFromVerifiedAccessAndPreservesAdminActions() {
        grantNotificationPermission()
        val email = "demo-${UUID.randomUUID().toString().take(8)}@example.invalid"
        val actor = runBlocking {
            val account = requireNotNull(FirebaseAuth.getInstance().currentUser)
            account.updateProfile(UserProfileChangeRequest.Builder().setDisplayName("Synthetic account").build()).awaitResult()
            account.linkWithCredential(com.google.firebase.auth.EmailAuthProvider.getCredential(email, "synthetic-password-only")).awaitResult()
            account.uid
        }
        val staffUid = "synthetic-member-${UUID.randomUUID()}"
        val staffName = "Synthetic parts assistant ${staffUid.takeLast(6)}"
        createdMembers += actor
        createdMembers += staffUid
        val root = "http://127.0.0.1:8080/v1/projects/demo-bikepart-ci/databases/(default)/documents/shops/bikepart-shop/members"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click("More"); click("Google account", scroll = true)
            await(email)
            compose.onNodeWithText("Signed in").assertIsDisplayed()
            compose.onNodeWithText("Shop access").assertExists()
            compose.onNodeWithText("Access verified").assertExists()
            compose.onNodeWithText("Shop role: Admin").assertExists()
            capture("actual-admin")
            compose.onNodeWithText(staffName).assertDoesNotExist() // no automatic load
            click("Load shop members", scroll = true)
            await("Couldn’t manage permissions. Reload the members and try again.")
            compose.onNodeWithText(staffName).assertDoesNotExist()
            runBlocking { PhoneSetupFixture.seed("$root/$actor", JSONObject().put("active", true).put("role", "admin").put("permissions", JSONArray())) }
            click("Load shop members", scroll = true)
            await("No Owner or Staff members are set up.")
            runBlocking { PhoneSetupFixture.seed("$root/$staffUid", JSONObject().put("active", true).put("role", "staff").put("permissions", JSONArray()).put("displayName", staffName)) }
            click("Reload shop members", scroll = true)
            await(staffName)
            capture("actual-member-list")
            click(staffName, scroll = true)
            compose.onNodeWithText("Save permissions").performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText("Edit products").performScrollTo().performTouchInput { click() }
            compose.onNodeWithText("Save permissions").performScrollTo().assertIsEnabled()
            click("Save permissions", scroll = true)
            await("Shop permissions saved.")
            val saved = runBlocking { com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("shops")
                .document("bikepart-shop").collection("members").document(staffUid).get(com.google.firebase.firestore.Source.SERVER).awaitResult() }
            org.junit.Assert.assertTrue((saved.get("permissions") as List<*>).contains(com.nadim.bikepart.sync.ShopPermission.EditProducts.wireName))
            click(staffName, scroll = true)
            compose.onNodeWithText("Save permissions").assertExists()
            val member = fixtureMembership(actor)
            scenario.onActivity { shopSession.setTestAccess(ShopAccess(actor, member.copy(role = ShopRole.Staff), ShopAccess.Status.Offline)) }
            compose.waitUntil(20_000) { compose.onAllNodesWithText(staffName).fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() }
            compose.onNodeWithText("Save permissions").assertDoesNotExist()
            compose.onNodeWithText("Load shop members").assertDoesNotExist()
        }
    }
}

/** Deletes only this test's uniquely named member fixtures from the disposable loopback demo project. */
internal suspend fun removeSyntheticAccountMember(uid: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    require(com.google.firebase.FirebaseApp.getInstance().options.projectId == "demo-bikepart-ci")
    require(uid.matches(Regex("[A-Za-z0-9_-]+")))
    val connection = java.net.URI("http://127.0.0.1:8080/v1/projects/demo-bikepart-ci/databases/(default)/documents/shops/bikepart-shop/members/$uid")
        .toURL().openConnection() as java.net.HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.requestMethod = "DELETE"
        connection.setRequestProperty("Authorization", "Bearer owner")
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        org.junit.Assert.assertTrue(connection.responseCode in setOf(200, 404))
    } finally { connection.disconnect() }
}
