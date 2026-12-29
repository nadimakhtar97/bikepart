package com.nadim.bikepart.diagnostics

import com.nadim.bikepart.sync.ShopRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticStateTest {
    @Test fun releaseRequiresSevenTapsAndAdminInCurrentSession() {
        val session = DiagnosticUnlock()
        repeat(6) { assertFalse(session.tap()) }
        assertFalse(diagnosticAllowed(ShopRole.Admin, "release", session.unlocked))
        assertTrue(session.tap())
        assertTrue(diagnosticAllowed(ShopRole.Admin, "release", session.unlocked))
        for (role in listOf(null, ShopRole.Owner, ShopRole.Staff, ShopRole.PendingApproval)) {
            for (type in listOf("release", "debug", "staging")) {
                assertFalse(diagnosticAllowed(role, type, true))
            }
        }
        assertFalse(diagnosticAllowed(ShopRole.Admin, "release", DiagnosticUnlock().unlocked))
        assertTrue(diagnosticAllowed(ShopRole.Admin, "debug", false))
        assertTrue(diagnosticAllowed(ShopRole.Admin, "staging", false))
        assertFalse(diagnosticAllowed(ShopRole.Admin, "unknown", true))
        assertFalse(diagnosticTestToolsAllowed(ShopRole.Admin, "release", false))
        assertFalse(diagnosticTestToolsAllowed(ShopRole.Admin, "staging", true))
        assertTrue(diagnosticTestToolsAllowed(ShopRole.Admin, "staging", false))
        assertTrue(diagnosticTestToolsAllowed(ShopRole.Admin, "debug", false))
        assertFalse(diagnosticTestToolsAllowed(ShopRole.Staff, "debug", false))
    }

    @Test fun boundedEventBufferKeepsNewestAndClears() {
        val buffer = DiagnosticEventBuffer(capacity = 2)
        buffer.record(DiagnosticEvent.CAMERA_LAUNCHED)
        buffer.record(DiagnosticEvent.ACCESS_CHECKING)
        buffer.record(DiagnosticEvent.CAMERA_RECEIVED)
        assertEquals(listOf(DiagnosticEvent.ACCESS_CHECKING, DiagnosticEvent.CAMERA_RECEIVED), buffer.snapshot())
        buffer.clear()
        assertTrue(buffer.snapshot().isEmpty())
    }

    @Test fun rawReasonsAndStateAreReplacedWithFixedCodes() {
        val result = primaryDiagnosticOverview(com.nadim.bikepart.sync.PrimaryCheckoutDrain(
            "PRIVATE-STATE", retry = true, blockedReason = "PRIVATE-CUSTOMER-LOCATION"), null)
        assertEquals("unavailable", result.state)
        assertEquals("other", result.blockedReason)
        assertEquals(null, result.waiting)
        assertTrue(result.retry)
        assertFalse(result.toString().contains("PRIVATE-"))
    }
}
