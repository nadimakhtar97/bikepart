package com.nadim.bikepart.notifications

import org.junit.Assert.*
import org.junit.Test

class ApprovalNotificationHintTest {
    private val request = "12345678-1234-1234-1234-123456789abc"
    private val binding = "abcdef12-1234-1234-1234-abcdef123456"
    private fun payload(event: String = "$request-7", bound: String = binding) =
        mapOf("type" to "APPROVAL_HUB_CHANGED", "eventId" to event, "bindingId" to bound)

    @Test fun onlyExactOpaqueHintIsAccepted() {
        val hint = ApprovalNotificationHint.parse(payload())!!
        assertEquals(request, hint.requestId)
        assertEquals(7L, hint.revision)
        assertEquals(binding, hint.bindingId)
        assertNull(ApprovalNotificationHint.parse(payload() + ("description" to "private")))
        assertNull(ApprovalNotificationHint.parse(payload() - "bindingId"))
        assertNull(ApprovalNotificationHint.parse(payload().plus("type" to "PENDING_MEMBER_REVIEW")))
        assertNull(ApprovalNotificationHint.parse(payload(bound = "unknown")))
    }

    @Test fun invalidOrExcessiveRevisionsAreRejected() {
        for (event in listOf("$request-0", "$request-01", "$request--1", "$request-9007199254740992", "$request-1.0", "x-1", "$request-99999999999999999999999999999")) {
            assertNull(event, ApprovalNotificationHint.parse(payload(event)))
        }
        assertEquals(9_007_199_254_740_991L, ApprovalNotificationHint.parse(payload("$request-9007199254740991"))!!.revision)
    }
}
