package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.UserProfileChangeRequest
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.*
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
        val auth = FirebaseAuth.getInstance()
        val db = com.google.firebase.firestore.FirebaseFirestore.getInstance()
        val members = db.collection("shops").document("bikepart-shop").collection("members")
        val marker = LiveMarker(UUID.randomUUID().toString(), 0)
        runBlocking {
            PhoneSetupFixture.seed(root.removeSuffix("/members"), JSONObject().put("name", "Synthetic shop"))
            PhoneSetupFixture.seed("$root/$actor", JSONObject().put("active", true).put("role", "admin").put("permissions", JSONArray()))
            PhoneSetupFixture.seed("$root/$staffUid", JSONObject().put("active", true).put("role", "staff").put("permissions", JSONArray()).put("displayName", staffName).put("grantRevision", 3))
        }
        shopSession.approvalHubEnabled = true
        shopSession.adminGrantEnabled = true
        shopSession.validated.value = true
        shopSession.liveMarkerOverride = marker
        shopSession.adminGrantFactory = { datasetId, currentMarker, member, current ->
            if (!current() || member.role != ShopRole.Admin) null else {
                val binding = AdminGrantContext("demo-bikepart-ci", "bikepart-shop", actor, datasetId, currentMarker.epoch)
                val client = AdminGrantClient(binding, AdminGrantHttpTransport(auth, binding, current, 5001))
                AdminGrantSessionBinding(binding, client,
                    listMembers = { listOf(actor, staffUid).map { id -> requireNotNull(projectVerifiedAdminGrantMember(
                        members.document(id).get(com.google.firebase.firestore.Source.SERVER).awaitResult(), false)) } },
                    readMember = { id -> projectVerifiedAdminGrantMember(members.document(id)
                        .get(com.google.firebase.firestore.Source.SERVER).awaitResult(), false) })
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click("More"); click("Google account", scroll = true)
            await(email)
            compose.onNodeWithText("Signed in").assertIsDisplayed()
            compose.onNodeWithText("Shop access").assertExists()
            compose.onNodeWithText("Access verified").assertExists()
            compose.onNodeWithText("Shop role: Admin").assertExists()
            capture("actual-admin")
            compose.onNodeWithText(staffName).assertDoesNotExist()
            click("Manage access", scroll = true)
            await(staffName)
            capture("actual-member-list")
            click(staffName, scroll = true)
            compose.onNodeWithText("Save changes").assertIsNotEnabled()
            compose.onNodeWithTag("iam_permission_editProducts").performScrollTo().performClick()
            compose.onNodeWithText("Save changes").assertIsEnabled()
            click("Save changes")
            await("Changes verified")
            val saved = runBlocking { members.document(staffUid).get(com.google.firebase.firestore.Source.SERVER).awaitResult() }
            org.junit.Assert.assertEquals(4L, saved.getLong("grantRevision"))
            org.junit.Assert.assertTrue((saved.get("permissions") as List<*>).contains(ShopPermission.EditProducts.wireName))
            val member = fixtureMembership(actor)
            scenario.onActivity { shopSession.setTestAccess(ShopAccess(actor, member.copy(role = ShopRole.Staff), ShopAccess.Status.Offline)) }
            compose.waitUntil(20_000) { compose.onAllNodesWithText(staffName).fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() }
            compose.onNodeWithText("Save changes").assertDoesNotExist()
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
