package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.VerifiedShopReader
import com.nadim.bikepart.sync.awaitResult
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before

/** Uses DebugFirebaseInitializer's loopback clients and the same server verification as MainActivity. */
abstract class VerifiedActivityTest : HiltShopTest() {
    protected open val fixtureDatabase = "shop.db"
    internal open fun fixtureMembership(uid: String) = TestShopSession.admin.copy(uid = uid)
    private var fixtureAuth: FirebaseAuth? = null
    protected lateinit var fixtureMarkerPath: String

    @Before fun prepareVerifiedPhone() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shopSession.databaseName = fixtureDatabase
        val app = FirebaseApp.getInstance()
        check(context.packageName == "com.nadim.bikepart.debug" && app.options.projectId == "demo-bikepart-ci")
        val auth = FirebaseAuth.getInstance(app)
        fixtureAuth = auth
        withTimeout(30_000) {
            val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
            val member = fixtureMembership(uid)
            val dataset = Shop.open(context, shopSession.databaseName).use { it.datasetId() }
            val shop = FirebaseFirestore.getInstance(app).collection("shops").document()
            val root = "http://127.0.0.1:8080/v1/projects/demo-bikepart-ci/databases/(default)/documents/${shop.path}"
            PhoneSetupFixture.seed("$root/members/$uid", JSONObject().put("active", true)
                .put("role", member.role.wireName).put("permissions", JSONArray(member.permissions.map { it.wireName })))
            fixtureMarkerPath = "$root/sync/live"
            PhoneSetupFixture.seed(fixtureMarkerPath, JSONObject().put("schemaVersion", 2)
                .put("minimumClientProtocol", 2).put("state", "active").put("datasetId", dataset)
                .put("epoch", UUID.randomUUID().toString()))
            val reader = VerifiedShopReader(shop, auth)
            check(reader.verifiedShop(member) { auth.currentUser?.uid == uid }?.datasetId == dataset)
            shopSession.verifiedShopReader = reader
            shopSession.setTestAccess(ShopAccess(uid, member, ShopAccess.Status.Verified))
        }
    }

    @After fun signOutFixture() {
        fixtureAuth?.signOut()
    }
}
