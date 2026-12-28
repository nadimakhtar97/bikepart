package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.UserProfileChangeRequest
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class GoogleAccountStaffWorkflowTest : VerifiedActivityTest() {
    override val fixtureDatabase = "google-account-staff-${UUID.randomUUID()}.db"
    override fun fixtureMembership(uid: String) = ShopMembership(uid, ShopRole.Staff, emptySet())
    @get:Rule val compose = createEmptyComposeRule()
    private var createdMember: String? = null
    @After fun removeMember() = runBlocking { createdMember?.let { removeSyntheticAccountMember(it) }; Unit }
    private fun await(label: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    @Test fun verifiedStaffCanInspectOwnAccountButNeverLoadMemberList() {
        grantNotificationPermission()
        val uid = runBlocking {
            val user = requireNotNull(FirebaseAuth.getInstance().currentUser)
            user.updateProfile(UserProfileChangeRequest.Builder().setDisplayName("Synthetic staff account").build()).awaitResult()
            user.uid
        }
        createdMember = uid
        runBlocking { PhoneSetupFixture.seed("http://127.0.0.1:8080/v1/projects/demo-bikepart-ci/databases/(default)/documents/shops/bikepart-shop/members/$uid",
            JSONObject().put("active", true).put("role", "staff").put("permissions", JSONArray())) }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("More"); compose.onNode(hasText("More") and hasClickAction()).performClick()
            await("Google account"); compose.onNode(hasText("Google account") and hasClickAction()).performScrollTo().performClick()
            await("Synthetic staff account")
            compose.onNodeWithText("Access verified").assertExists()
            compose.onNodeWithText("Shop role: Staff").assertExists()
            compose.onNodeWithText("Shop members").assertDoesNotExist()
            compose.onNodeWithText("Load shop members").assertDoesNotExist()
            compose.onNodeWithText("Sign out").performScrollTo().assertIsDisplayed()
            val failed = runBlocking { runCatching { com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("shops").document("bikepart-shop")
                .collection("members").get(com.google.firebase.firestore.Source.SERVER).awaitResult() }.exceptionOrNull() }
            assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED,
                (failed as? com.google.firebase.firestore.FirebaseFirestoreException)?.code)
            compose.onNodeWithText("Refresh shop access").performScrollTo().performClick()
            await("Shop role: Staff")
            compose.onNodeWithText("Sign out").performScrollTo().performClick()
            compose.waitUntil(15_000) { FirebaseAuth.getInstance().currentUser == null }
            await("Not signed in")
            compose.onNodeWithText("Sign in with Google").assertExists()
        }
    }
}
