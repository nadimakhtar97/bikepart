package com.nadim.bikepart.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.PhoneSetupFixture
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real local Auth/Functions/Firestore and exact retry across a dropped
 * response, never a hosted project. The fixture admin token only seeds.
 * All assertions of access and mutation go through normal client identity. */
@RunWith(AndroidJUnit4::class)
class AdminGrantCallableEmulatorTest {
    @Test fun realCallablePersistsOnceAndOnlyVerifiedAdminCanMutate() = runBlocking {
        val appContext=ApplicationProvider.getApplicationContext<Context>()
        val project="demo-bikepart-ci"
        val options=FirebaseOptions.Builder().setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build()
        val adminApp=FirebaseApp.initializeApp(appContext,options,"iam-direct-admin-${UUID.randomUUID()}")
        val staffApp=FirebaseApp.initializeApp(appContext,options,"iam-direct-staff-${UUID.randomUUID()}")
        val root=File(appContext.cacheDir,"iam-direct-real-${UUID.randomUUID()}")
        try {
            withTimeout(60_000) {
                val adminAuth=FirebaseAuth.getInstance(adminApp).apply { useEmulator("127.0.0.1",9099) }
                val staffAuth=FirebaseAuth.getInstance(staffApp).apply { useEmulator("127.0.0.1",9099) }
                val actor=requireNotNull(adminAuth.signInAnonymously().awaitResult().user).uid
                val staff=requireNotNull(staffAuth.signInAnonymously().awaitResult().user).uid
                val member=UUID.randomUUID().toString()
                val context=AdminGrantContext(project,"bikepart-shop",actor,UUID.randomUUID().toString(),UUID.randomUUID().toString())
                val base="http://127.0.0.1:8080/v1/projects/$project/databases/(default)/documents/shops/bikepart-shop"
                fun fixture(role:String,grants:List<String>,revision:Long?=null)=JSONObject().put("active",true)
                    .put("role",role).put("permissions",JSONArray(grants)).apply { if(revision!=null)put("grantRevision",revision) }
                PhoneSetupFixture.seed(base,JSONObject().put("name","Synthetic shop"))
                PhoneSetupFixture.seed("$base/sync/live",JSONObject().put("schemaVersion",2).put("minimumClientProtocol",2)
                    .put("datasetId",context.datasetId).put("epoch",context.liveEpoch).put("state","active"))
                PhoneSetupFixture.seed("$base/members/$actor",fixture("admin",emptyList()))
                PhoneSetupFixture.seed("$base/members/$staff",fixture("staff",emptyList(),1))
                PhoneSetupFixture.seed("$base/members/$member",fixture("staff",listOf("readSales"),3))
                val firestore=FirebaseFirestore.getInstance(adminApp).apply { useEmulator("127.0.0.1",8080) }
                val ref=firestore.collection("shops").document("bikepart-shop").collection("members").document(member)
                suspend fun read(uid:String):AdminGrantMemberProjection? {
                    assertEquals(member,uid)
                    return projectVerifiedAdminGrantMember(ref.get(Source.SERVER).awaitResult(),false)
                }
                val transport=AdminGrantHttpTransport(adminAuth,context,{true},5001)
                val command=AdminGrantCommand(member,UUID.randomUUID().toString(),3,ShopRole.Staff,true,
                    setOf(ShopPermission.Checkout,ShopPermission.ReadSales))
                val intents=AdminGrantIntentStore(root)
                // The real server commits the first request, but the UI deliberately
                // loses its reply. An app restart must retry the exact retained ID.
                val dropping=AdminGrantClient(context,AdminGrantTransport { data ->
                    try { transport.update(data) } catch (error: Exception) {
                        throw AssertionError("The real request did not return before the simulated lost response", error)
                    }
                    throw AdminGrantTransportFailure("retry")
                })
                assertEquals(AdminGrantSubmissionOutcome.Unconfirmed,
                    AdminGrantWorkspace(context,dropping,intents,{true},::read).submit(command))
                assertEquals(command,intents.read(context))
                assertEquals(4L,read(member)?.grantRevision)
                val resumed=AdminGrantWorkspace(context,AdminGrantClient(context,transport),AdminGrantIntentStore(root),{true},::read)
                val saved=resumed.submit(command.copy(mutationId=UUID.randomUUID().toString())) as AdminGrantSubmissionOutcome.Saved
                assertEquals(4L,saved.member.grantRevision)
                assertEquals(command.permissions,saved.member.member.permissions)
                assertNull(intents.read(context))
                // A different stale command is denied with a verified rejection.
                assertEquals(AdminGrantSubmissionOutcome.Conflict,resumed.submit(command.copy(
                    mutationId=UUID.randomUUID().toString(),permissions=setOf(ShopPermission.ReceiveStock))))
                assertNull(intents.read(context))
                assertEquals(4L,read(member)?.grantRevision)
                // A Staff caller cannot borrow the exact valid Admin command.
                val staffContext=context.copy(actorUid=staff)
                val staffTransport=AdminGrantHttpTransport(staffAuth,staffContext,{true},5001)
                val denied=runCatching { AdminGrantClient(staffContext,staffTransport).update(command.copy(
                    mutationId=UUID.randomUUID().toString(),expectedGrantRevision=4,active=false)) }.exceptionOrNull()
                assertTrue(denied is AdminGrantTransportFailure && denied.verifiedServerResponse && denied.reason=="denied")
                assertEquals(4L,read(member)?.grantRevision)
                // Revocation is another revision-bound mutation, with no stock effects.
                val revoked=resumed.submit(command.copy(mutationId=UUID.randomUUID().toString(),
                    expectedGrantRevision=4,active=false)) as AdminGrantSubmissionOutcome.Saved
                assertEquals(5L,revoked.member.grantRevision); assertFalse(revoked.member.member.active)
            }
        } finally {
            FirebaseAuth.getInstance(adminApp).signOut(); FirebaseAuth.getInstance(staffApp).signOut()
            adminApp.delete(); staffApp.delete(); root.deleteRecursively()
        }
    }
}
