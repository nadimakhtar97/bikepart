package com.nadim.bikepart

import com.nadim.bikepart.sync.ApprovalEndpointKind
import com.nadim.bikepart.sync.ApprovalRuntimeConfiguration
import org.junit.Assert.*
import org.junit.Test

class ApprovalRuntimeBoundaryTest {
    private val stagingId="1:202691708342:android:a3c876068a92a59cafad17"
    private val staging=ApprovalRuntimeConfiguration("staging",true,true,true,"bikepart-staging-97",stagingId,stagingId)
    private val debug=ApprovalRuntimeConfiguration("debug",false,true,false,"demo-bikepart-ci","synthetic","")
    @Test fun onlyExplicitSignedConnectedStagingUsesExactHostedEndpoints() {
        assertEquals("https://asia-south2-bikepart-staging-97.cloudfunctions.net/approvalHub",staging.endpoint(ApprovalEndpointKind.Hub,"bikepart-staging-97",null))
        assertEquals("https://asia-south2-bikepart-staging-97.cloudfunctions.net/iamUpdateGrant",staging.endpoint(ApprovalEndpointKind.Iam,"bikepart-staging-97",null))
        assertTrue(staging.sessionEnabled)
        assertTrue(staging.hostedNotificationsEnabled)
        assertFalse(staging.revisionlessTransitionVerified)
        for (bad in listOf(staging.copy(optedIn=false),staging.copy(connectedStaging=false),staging.copy(primaryCheckout=false),
            staging.copy(buildType="debug"),staging.copy(buildType="release"),staging.copy(authProject="bikepart-e0528"),
            staging.copy(authAppId="wrong-app"),staging.copy(stagingAppId=""))) {
            assertNull(bad.endpoint(ApprovalEndpointKind.Hub,"bikepart-staging-97",null))
            assertNull(bad.endpoint(ApprovalEndpointKind.Iam,"bikepart-staging-97",null))
            assertFalse(bad.sessionEnabled)
            assertFalse(bad.hostedNotificationsEnabled)
        }
        assertNull(staging.endpoint(ApprovalEndpointKind.Hub,"bikepart-e0528",null))
        assertNull(staging.endpoint(ApprovalEndpointKind.Iam,"bikepart-staging-97",5001))
    }
    @Test fun localDebugHarnessCannotBecomeHostedOrUseWrongProject() {
        assertEquals("http://127.0.0.1:5001/demo-bikepart-ci/asia-south2/approvalHub",debug.endpoint(ApprovalEndpointKind.Hub,"demo-bikepart-ci",5001))
        assertEquals("http://127.0.0.1:5001/demo-bikepart-ci/asia-south2/iamUpdateGrant",debug.endpoint(ApprovalEndpointKind.Iam,"demo-bikepart-ci",5001))
        assertTrue(debug.sessionEnabled); assertTrue(debug.revisionlessTransitionVerified); assertFalse(debug.hostedNotificationsEnabled)
        assertNull(debug.endpoint(ApprovalEndpointKind.Hub,"demo-bikepart-ci",null))
        assertNull(debug.endpoint(ApprovalEndpointKind.Iam,"demo-bikepart-ci",5002))
        assertNull(debug.endpoint(ApprovalEndpointKind.Iam,"bikepart-staging-97",null))
        assertNull(debug.copy(primaryCheckout=false).endpoint(ApprovalEndpointKind.Hub,"demo-bikepart-ci",5001))
        val synthetic=debug.copy(authProject="demo-bikepart-permissions",primaryCheckout=false)
        assertEquals("http://127.0.0.1:8387/demo-bikepart-permissions/asia-south2/approvalHub",synthetic.endpoint(ApprovalEndpointKind.Hub,"demo-bikepart-permissions",8387))
        assertNull(synthetic.endpoint(ApprovalEndpointKind.Hub,"demo-bikepart-permissions",8388))
        assertFalse(synthetic.sessionEnabled)
    }
}
