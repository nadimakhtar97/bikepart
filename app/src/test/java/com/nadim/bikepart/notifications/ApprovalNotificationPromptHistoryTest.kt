package com.nadim.bikepart.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApprovalNotificationPromptHistoryTest {
    @Test fun returningAccountAndRepeatedRechecksAreNotPromptedAgain() {
        val original = arrayListOf<String>()
        val first = nextApprovalNotificationPromptHistory(original, "account-a")!!
        assertEquals(emptyList<String>(), original)
        assertNull(nextApprovalNotificationPromptHistory(first, "account-a"))

        val second = nextApprovalNotificationPromptHistory(first, "account-b")!!
        assertEquals(listOf("account-a"), first)
        assertEquals(listOf("account-a", "account-b"), second)
        assertNull(nextApprovalNotificationPromptHistory(second, "account-a"))
        assertNull(nextApprovalNotificationPromptHistory(second, "account-b"))
    }
}
