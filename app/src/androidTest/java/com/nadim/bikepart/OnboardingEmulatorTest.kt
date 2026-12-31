package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopAccessObserver
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Emulator-only end-to-end onboarding tracer; never touches a live Firebase project. */
class OnboardingEmulatorTest {

    @Test fun pendingSubmitObserverEmissionAndLiveApprovalUnlock() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        fun port(name: String): Int = requireNotNull(arguments.getString(name)?.toIntOrNull()
            ?.takeIf { it in 1..65535 }) { "Required emulator instrumentation argument: $name" }
        val authPort = port("liveAuthPort")
        val firestorePort = port("liveFirestorePort")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = UUID.randomUUID().toString()
        val project = "demo-bikepart-permissions"
        val host = "127.0.0.1"
        val shopId = "bikepart-shop"
        val root = "http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$shopId"
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
            .setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build(), "onboarding-emulator-$fixture")
        val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, firestorePort) }
        val emissions = CopyOnWriteArrayList<ShopAccess>()
        var auth: FirebaseAuth? = null
        var observer: ShopAccessObserver? = null
        var uidRef: String? = null
        // Unique per run: the Auth emulator is long-lived/shared, so a fixed
        // email fails with EMAIL_EXISTS on rerun (fixture is also a random shop
        // in sibling tests; here the shop id is the hardcoded production one).
        val email = "onboarding-new-$fixture@example.com"
        val displayName = "Synthetic User"
        val phone = "+919876543210"
        try {
            withTimeout(120_000) {
                val authInstance = FirebaseAuth.getInstance(app).apply { useEmulator(host, authPort) }
                auth = authInstance
                val uid = requireNotNull(
                    authInstance.createUserWithEmailAndPassword(email, "synthetic-password-1")
                        .awaitResult().user
                ).uid
                uidRef = uid
                ensureLocalShopExists(root)
                val sharedShop = SharedShop(authInstance, store)
                val user = requireNotNull(authInstance.currentUser)
                assertFalse(user.isEmailVerified)
                val unverified = runCatching {
                    sharedShop.submitPendingProfile(uid, displayName, phone, email)
                }.exceptionOrNull()
                assertTrue("Unverified email must be denied by Firestore", unverified is FirebaseFirestoreException)
                assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED,
                    (unverified as FirebaseFirestoreException).code)
                assertFalse(sharedShop.membershipDocument(uid).get(Source.SERVER).awaitResult().exists())

                // Email/password is synthetic test authentication only. Complete an actual
                // local Auth-emulator email action before requesting shop membership.
                user.sendEmailVerification().awaitResult()
                val code = localEmailVerificationCode("http://$host:$authPort/emulator/v1/projects/$project/oobCodes", email)
                authInstance.applyActionCode(code).awaitResult()
                user.reload().awaitResult()
                user.getIdToken(true).awaitResult()
                assertTrue(requireNotNull(authInstance.currentUser).isEmailVerified)

                observer = ShopAccessObserver(context, authInstance, sharedShop) { access ->
                    emissions.add(access)
                }
                sharedShop.submitPendingProfile(uid, displayName, phone, email)
                val pending = awaitEmission(emissions, "pending PendingApproval emission for uid=$uid") { access ->
                    access.uid == uid &&
                        access.pendingMember?.uid == uid &&
                        access.pendingMember?.role == ShopRole.PendingApproval &&
                        access.pendingMember?.active == false &&
                        access.membership == null &&
                        access.status == ShopAccess.Status.Verified
                }
                val pendingMember = requireNotNull(pending.pendingMember)
                assertEquals(displayName, pendingMember.displayName)
                assertEquals(phone, pendingMember.phone)
                assertEquals(email, pendingMember.email)
                assertEquals(emptySet<ShopPermission>(), pendingMember.permissions)

                val snapshot = sharedShop.membershipDocument(uid).get(Source.SERVER).awaitResult()
                assertTrue("Pending member doc must exist on the server", snapshot.exists())
                assertFalse(snapshot.metadata.isFromCache)
                assertFalse(snapshot.metadata.hasPendingWrites())
                assertEquals(false, snapshot.getBoolean("active"))
                assertEquals("pendingApproval", snapshot.getString("role"))
                assertEquals(emptyList<String>(), snapshot.get("permissions"))
                assertEquals(displayName, snapshot.getString("displayName"))
                assertEquals(phone, snapshot.getString("phone"))
                assertEquals(email, snapshot.getString("email"))
                assertNotNull("createdAt must be present", snapshot.getTimestamp("createdAt"))

                val prefs = context.getSharedPreferences(
                    "bikepart_verified_memberships", Context.MODE_PRIVATE,
                )
                assertTrue(
                    "Pending member must leave no grantable SharedPreferences entry for uid=$uid; " +
                        "entries=${prefs.getStringSet(uid, null)}",
                    prefs.getStringSet(uid, null) == null,
                )

                val createdAtTimestamp = restCreatedAtTimestampValue("$root/members/$uid")
                patchApprovedMember("$root/members/$uid", displayName, phone, email, createdAtTimestamp)

                val approved = awaitEmission(emissions, "live Staff approval emission for uid=$uid") { access ->
                    access.uid == uid && access.membership?.role == ShopRole.Staff
                }
                val membership = requireNotNull(approved.membership)
                assertEquals(uid, membership.uid)
                assertEquals(setOf(ShopPermission.Checkout), membership.permissions)
                assertTrue(membership.allows(ShopPermission.Checkout))
                val cached = prefs.getStringSet(uid, null)
                assertTrue(
                    "Approved staff must be cached in SharedPreferences for uid=$uid; entries=$cached",
                    cached != null && "role:Staff" in cached && "checkout" in cached,
                )
            }
        } finally {
            try { observer?.close() } catch (ignored: Exception) { }
            try { auth?.signOut() } catch (ignored: Exception) { }
            uidRef?.let { uid ->
                runCatching { deleteMember("$root/members/$uid") }
                context.getSharedPreferences("bikepart_verified_memberships", Context.MODE_PRIVATE)
                    .edit().remove(uid).apply()
            }
            try { store.terminate().awaitResult() } catch (ignored: Exception) { }
            try { app.delete() } catch (ignored: Exception) { }
        }
    }

    private suspend fun awaitEmission(
        emissions: List<ShopAccess>,
        description: String,
        predicate: (ShopAccess) -> Boolean,
    ): ShopAccess {
        try {
            return withTimeout(30_000) {
                var match: ShopAccess? = null
                while (match == null) {
                    match = emissions.firstOrNull(predicate)
                    if (match == null) delay(100)
                }
                match!!
            }
        } catch (failure: TimeoutCancellationException) {
            assertTrue("Timed out waiting for $description; emissions=$emissions", false)
            throw failure
        }
    }

    // Only called with the isolated test shop URL; create it if the emulator has no root.
    private suspend fun ensureLocalShopExists(url: String) = withContext(Dispatchers.IO) {
        val read = URI(url).toURL().openConnection() as HttpURLConnection
        val status = try {
            read.requestMethod = "GET"
            read.setRequestProperty("Authorization", "Bearer owner")
            read.connectTimeout = 5_000
            read.readTimeout = 5_000
            read.responseCode
        } finally { read.disconnect() }
        if (status == 200) return@withContext
        assertEquals(404, status)
        val create = URI("$url?currentDocument.exists=false").toURL().openConnection() as HttpURLConnection
        try {
            create.requestMethod = "PATCH"
            create.setRequestProperty("Authorization", "Bearer owner")
            create.setRequestProperty("Content-Type", "application/json")
            create.connectTimeout = 5_000
            create.readTimeout = 5_000
            create.doOutput = true
            create.outputStream.use { it.write("{\"fields\":{}}".toByteArray(Charsets.UTF_8)) }
            assertEquals("Synthetic shop bootstrap failed", 200, create.responseCode)
        } finally { create.disconnect() }
    }

    // Auth emulator exposes locally generated codes; never sends or reads real email.
    private suspend fun localEmailVerificationCode(url: String, email: String): String =
        withContext(Dispatchers.IO) {
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                assertEquals(200, connection.responseCode)
                val codes = JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }).getJSONArray("oobCodes")
                (0 until codes.length()).map { codes.getJSONObject(it) }
                    .single { it.getString("email") == email && it.getString("requestType") == "VERIFY_EMAIL" }
                    .getString("oobCode")
            } finally { connection.disconnect() }
        }

    private suspend fun restCreatedAtTimestampValue(url: String): String =
        withContext(Dispatchers.IO) {
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.setRequestProperty("Authorization", "Bearer owner")
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                assertEquals("Emulator Admin read failed", 200, connection.responseCode)
                val body = JSONObject(
                    connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() },
                )
                body.getJSONObject("fields").getJSONObject("createdAt").getString("timestampValue")
            } finally {
                connection.disconnect()
            }
        }

    private suspend fun patchApprovedMember(
        url: String,
        displayName: String,
        phone: String,
        email: String,
        createdAtTimestampValue: String,
    ) = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            val fields = JSONObject()
                .put("active", JSONObject().put("booleanValue", true))
                .put("role", JSONObject().put("stringValue", "staff"))
                .put("permissions", JSONObject().put("arrayValue", JSONObject().put(
                    "values", JSONArray().put(JSONObject().put("stringValue", "checkout")),
                )))
                .put("displayName", JSONObject().put("stringValue", displayName))
                .put("phone", JSONObject().put("stringValue", phone))
                .put("email", JSONObject().put("stringValue", email))
                .put("createdAt", JSONObject().put("timestampValue", createdAtTimestampValue))
            val body = JSONObject().put("fields", fields).toString().toByteArray(Charsets.UTF_8)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            val responseBody = if (status in 200..299) {
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            }
            assertEquals("Admin approval PATCH failed: $responseBody", 200, status)
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun deleteMember(url: String) = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "DELETE"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }
}