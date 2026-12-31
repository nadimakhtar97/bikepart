package com.nadim.bikepart.sync

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class AdminGrantClientTest {
    private val context = AdminGrantContext("demo-bikepart-permissions","shop","admin",
        "00000000-0000-4000-8000-000000000010","00000000-0000-4000-8000-000000000011")
    private val command = AdminGrantCommand("staff","00000000-0000-4000-8000-000000000001",3,
        ShopRole.Staff,true,setOf(ShopPermission.ReadSales,ShopPermission.Checkout))
    private fun result() = JSONObject().put("role","staff").put("active",true)
        .put("permissions",JSONArray().put("checkout").put("readSales")).put("grantRevision",4)

    @Test fun directWireSendsOnlyExactCommandAndRequiresMatchingCanonicalResponse() = runBlocking {
        var sent: JSONObject? = null
        val client=AdminGrantClient(context) { data -> sent=data; result() }
        val confirmed=client.update(command)
        assertEquals(command,confirmed.command)
        assertEquals(4L,confirmed.grantRevision)
        assertEquals(setOf("subjectUid","mutationId","expectedGrantRevision","role","active","permissions"),sent!!.keys().asSequence().toSet())
        assertEquals("checkout",sent!!.getJSONArray("permissions").getString(0))
        assertEquals("readSales",sent!!.getJSONArray("permissions").getString(1))
        assertEquals(command,parseAdminGrantCommand(sent!!))
        for (response in listOf(
            result().put("extra",true), result().put("role","owner"), result().put("active",false),
            result().put("grantRevision","4"), result().put("grantRevision",5),
            result().put("permissions",JSONArray().put("checkout").put("checkout")),
            result().put("permissions",JSONArray().put("readSales").put("checkout")),
            result().put("permissions",JSONArray().put("unknown")),result().put("permissions",JSONArray())
        )) {
            val outcome=runCatching { AdminGrantClient(context) { response }.update(command) }
            assertTrue(outcome.isFailure)
        }
    }

    @Test fun commandRejectsAdminPendingSelfTargetViaBoundContextAndMalformedRevision() {
        for (candidate in listOf(command.copy(role=ShopRole.Admin),command.copy(role=ShopRole.PendingApproval),
            command.copy(subjectUid="bad/slash"),command.copy(mutationId="bad"),
            command.copy(expectedGrantRevision=-1),command.copy(expectedGrantRevision=9_007_199_254_740_991L))) {
            assertTrue(runCatching { candidate.json() }.isFailure)
        }
        assertTrue(runCatching { parseAdminGrantCommand(command.json().put("actorUid","admin")) }.isFailure)
        assertTrue(runCatching { parseAdminGrantCommand(command.json().put("expectedGrantRevision","3")) }.isFailure)
        assertTrue(runCatching { parseAdminGrantCommand(command.json().put("permissions",JSONArray().put("checkout").put("checkout"))) }.isFailure)
        assertTrue(runCatching { context.validate(command.copy(subjectUid=context.actorUid)) }.isFailure)
        assertEquals(0L,parseAdminGrantCommand(command.copy(expectedGrantRevision=0).json()).expectedGrantRevision)
    }

    @Test fun onlyExactCallableErrorStatusCanCertifyTerminalRejection() {
        assertEquals(4,parseAdminGrantCallableResponse(200,JSONObject().put("result",result())).getInt("grantRevision"))
        fun failure(status:Int,message:String,code:String,extra:Boolean=false): AdminGrantTransportFailure {
            val body=JSONObject().put("message",message).put("status",code)
            if(extra)body.put("unknown",true)
            return runCatching { parseAdminGrantCallableResponse(status,JSONObject().put("error",body)) }
                .exceptionOrNull() as AdminGrantTransportFailure
        }
        val stale=failure(400,"iam-grant-stale-revision","FAILED_PRECONDITION")
        assertEquals("stale-revision",stale.reason)
        assertTrue(stale.verifiedServerResponse)
        for(bad in listOf(failure(500,"iam-grant-stale-revision","FAILED_PRECONDITION"),
            failure(400,"iam-grant-stale-revision","INTERNAL"),
            failure(400,"iam-grant-stale-revision","FAILED_PRECONDITION",true),
            failure(400,"unknown","FAILED_PRECONDITION"))){
            assertEquals("retry",bad.reason)
            assertFalse(bad.verifiedServerResponse)
        }
    }

    @Test fun noSelfOrUnreviewedRevisionlessCommandReachesTransport() = runBlocking {
        var calls=0
        val client=AdminGrantClient(context) { calls++;result() }
        assertTrue(runCatching { client.update(command.copy(subjectUid=context.actorUid)) }.isFailure)
        assertTrue(runCatching { client.update(command.copy(expectedGrantRevision=0)) }.isFailure)
        assertEquals(0,calls)
        val transition=AdminGrantClient(context.copy(revisionlessTransitionVerified=true)) {
            calls++;result().put("grantRevision",1)
        }
        assertEquals(1L,transition.update(command.copy(expectedGrantRevision=0)).grantRevision)
        assertEquals(1,calls)
    }

    @Test fun retainedIntentSurvivesStoreRecreationAndOnlyExactOutcomeClears() = runBlocking {
        val root=File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,
            "synthetic-admin-grant-"+UUID.randomUUID())
        try {
            val store=AdminGrantIntentStore(root)
            assertNull(store.read(context))
            assertEquals(command,store.retain(context,command))
            val recreated=AdminGrantIntentStore(root)
            val newId=command.copy(mutationId="00000000-0000-4000-8000-000000000002")
            assertEquals(command,recreated.retain(context,newId))
            assertTrue(runCatching { recreated.retain(context,command.copy(active=false)) }.isFailure)
            assertNull(recreated.read(context.copy(actorUid="different")))
            assertTrue(runCatching { recreated.read(context.copy(liveEpoch="00000000-0000-4000-8000-000000000012")) }.isFailure)
            assertFalse(recreated.confirm(context,AdminGrantClient(context) { result() }.update(newId)))
            assertEquals(command,recreated.read(context))
            assertFalse(recreated.confirmRejected(context,command,"denied"))
            assertEquals(command,recreated.read(context))
            val confirmation=AdminGrantClient(context) { result() }.update(command)
            assertTrue(recreated.confirm(context,confirmation))
            assertNull(recreated.read(context))
        } finally { root.deleteRecursively() }
    }

    @Test fun verifiedStaleRejectionCanRetireOnlyExactCommand() {
        val root=File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,
            "synthetic-admin-grant-"+UUID.randomUUID())
        try {
            val store=AdminGrantIntentStore(root)
            store.retain(context,command)
            assertFalse(store.confirmRejected(context,command.copy(active=false),"stale-revision"))
            assertFalse(store.confirmRejected(context,command,"network"))
            assertTrue(store.confirmRejected(context,command,"stale-revision"))
            assertNull(store.read(context))
        } finally { root.deleteRecursively() }
    }
}
