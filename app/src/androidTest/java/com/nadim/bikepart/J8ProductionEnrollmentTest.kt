package com.nadim.bikepart

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ActiveShopProtocol
import com.nadim.bikepart.sync.LiveProductOutboxDrain
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.sync.readLiveCheckoutFence
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * J8 diagnostic: resolves each step of production v2 enrollment against the
 * deployed project using the persisted production sign-in. Read-only against
 * Firestore; the only write is the local enrollment row.
 */
@RunWith(AndroidJUnit4::class)
class J8ProductionEnrollmentTest {
    @Test
    fun diagnoseProductionEnrollment() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val auth = FirebaseAuth.getInstance()
        val uid = auth.currentUser?.uid
        println("J8_UID=$uid")
        if (uid == null) { println("J8_FAIL=no-auth-user"); return@runBlocking }
        val store = FirebaseFirestore.getInstance()
        val remoteShop = store.collection("shops").document("bikepart-shop")
        val memberDoc = runCatching { remoteShop.collection("members").document(uid).get(Source.SERVER).awaitResult() }
            .onFailure { println("J8_MEMBER_ERROR=${it.javaClass.simpleName}:${it.message}") }
            .getOrNull()
        println("J8_MEMBER_EXISTS=${memberDoc?.exists()}")
        println("J8_MEMBER_ROLE=${memberDoc?.getString("role")}")
        println("J8_MEMBER_ACTIVE=${memberDoc?.getBoolean("active")}")
        val role = when (memberDoc?.getString("role")?.lowercase()) {
            "admin" -> ShopRole.Admin
            "owner" -> ShopRole.Owner
            "staff" -> ShopRole.Staff
            else -> null
        }
        println("J8_ROLE_ENUM=$role")

        val shop = Shop.open(context, "shop.db")
        try {
            val datasetId = shop.datasetId()
            println("J8_DATASET=$datasetId")

            val markerDoc = runCatching { remoteShop.collection("sync").document("live").get(Source.SERVER).awaitResult() }
                .onFailure { println("J8_MARKER_ERROR=${it.javaClass.simpleName}:${it.message}") }
                .getOrNull()
            println("J8_MARKER_EXISTS=${markerDoc?.exists()}")
            println("J8_MARKER_FROM_CACHE=${markerDoc?.metadata?.isFromCache}")
            println("J8_MARKER_PENDING=${markerDoc?.metadata?.hasPendingWrites()}")
            println("J8_MARKER_STATE=${markerDoc?.getString("state")}")
            println("J8_MARKER_EPOCH=${markerDoc?.getString("epoch")}")
            val fence = runCatching { readLiveCheckoutFence(markerDoc?.data, datasetId) }
                .onFailure { println("J8_FENCE_ERROR=${it.javaClass.simpleName}:${it.message}") }
            println("J8_FENCE=${fence.getOrNull()}")
            println("J8_FENCE_RAW=$fence")

            if (role == null) { println("J8_FAIL=no-role"); return@runBlocking }
            val member = ShopMembership(uid, role, emptySet())
            val session = runCatching { ActiveShopProtocol(remoteShop, auth).currentSession(datasetId, member) { true } }
                .onFailure { println("J8_SESSION_ERROR=${it.javaClass.simpleName}:${it.message}") }
            println("J8_SESSION_NON_NULL=${session.getOrNull() != null}")

            val drain = LiveProductOutboxDrain(remoteShop, auth)
            val enrolled = runCatching { drain.enrollActiveSession(shop, member) { true } }
                .onFailure { println("J8_ENROLL_ERROR=${it.javaClass.simpleName}:${it.message}") }
            println("J8_ENROLL_SESSION=${enrolled.getOrNull()}")
            println("J8_LOCAL_ENROLLMENT=${shop.liveProductEnrollment(uid)}")
        } finally {
            shop.close()
        }
    }
}
