package com.nadim.bikepart.sync

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class AdminGrantWorkspaceTest {
    private val context=AdminGrantContext("demo-bikepart-permissions","shop","admin",
        "00000000-0000-4000-8000-000000000010","00000000-0000-4000-8000-000000000011")
    private val command=AdminGrantCommand("staff","00000000-0000-4000-8000-000000000001",3,
        ShopRole.Staff,true,setOf(ShopPermission.Checkout))
    private val result=JSONObject().put("role","staff").put("active",true)
        .put("permissions",JSONArray().put("checkout")).put("grantRevision",4L)
    private val member=AdminGrantMemberProjection(ShopMember("staff",true,ShopRole.Staff,setOf(ShopPermission.Checkout)),4L)

    @Test fun strictProjectionNeverNormalizesUnknownOrDuplicateGrantAndRequiresExplicitMissingRevision() {
        val base=mapOf("active" to true,"role" to "owner","permissions" to listOf("readSales","checkout"),"grantRevision" to 3L)
        assertEquals(3L,parseAdminGrantMember("staff",base,false)!!.grantRevision)
        for(bad in listOf(base+("permissions" to listOf("unknown")),base+("permissions" to listOf("checkout","checkout")),
            base+("active" to 1),base+("role" to "unknown"))) assertNull(parseAdminGrantMember("staff",bad,true))
        for(bad in listOf(base+("grantRevision" to 0),base+("grantRevision" to "3"),base+("grantRevision" to null),
            base+("grantRevision" to 9_007_199_254_740_991L))) assertNull(parseAdminGrantMember("staff",bad,true)!!.grantRevision)
        assertNull(parseAdminGrantMember("staff",base-"grantRevision",false)!!.grantRevision)
        assertEquals(0L,parseAdminGrantMember("staff",base-"grantRevision",true)!!.grantRevision)
        assertNull(parseAdminGrantMember("staff",base+("role" to "admin"),true)!!.grantRevision)
    }

    @Test fun savedRequiresExactCurrentAuthoritativeReadOtherwiseRefreshNotReapply() = runBlocking {
        val root=File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,"synthetic-iam-workspace-"+UUID.randomUUID())
        try{
            var fresh: AdminGrantMemberProjection?=member
            val store=AdminGrantIntentStore(root)
            val workspace=AdminGrantWorkspace(context,AdminGrantClient(context){result},store,{true},{fresh})
            assertEquals(AdminGrantSubmissionOutcome.Saved(member),workspace.submit(command))
            assertNull(store.read(context))
            fresh=member.copy(grantRevision=5)
            assertEquals(AdminGrantSubmissionOutcome.RefreshRequired,workspace.submit(command.copy(mutationId=UUID.randomUUID().toString())))
            assertNull(store.read(context))
        }finally{root.deleteRecursively()}
    }

    @Test fun authoritativeStaleRetiresButNetworkUnknownAndAccessChangeRetainExactRetry() = runBlocking {
        val root=File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,"synthetic-iam-workspace-"+UUID.randomUUID())
        try {
            var current=true
            var fail: AdminGrantTransportFailure?=AdminGrantTransportFailure("retry")
            var sent: AdminGrantCommand?=null
            val store=AdminGrantIntentStore(root)
            val workspace=AdminGrantWorkspace(context,AdminGrantClient(context){
                sent=parseAdminGrantCommand(it);fail?.let { f->throw f };result
            },store,{current},{member})
            assertEquals(AdminGrantSubmissionOutcome.Unconfirmed,workspace.submit(command))
            assertEquals(command,store.read(context))
            fail=AdminGrantTransportFailure("denied",true)
            assertEquals(AdminGrantSubmissionOutcome.Unconfirmed,workspace.submit(command.copy(mutationId=UUID.randomUUID().toString())))
            assertEquals(command,sent)
            assertEquals(command,store.read(context))
            current=false
            assertEquals(AdminGrantSubmissionOutcome.Unconfirmed,workspace.submit(command))
            current=true
            fail=AdminGrantTransportFailure("stale-revision",true)
            assertEquals(AdminGrantSubmissionOutcome.Conflict,workspace.submit(command))
            assertNull(store.read(context))
        }finally{root.deleteRecursively()}
    }
}
