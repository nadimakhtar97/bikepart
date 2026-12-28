package com.nadim.bikepart

import com.nadim.bikepart.sync.*
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ManagedPhotoConsentTest {
    @Test fun explicitFlowUsesSingleServerAttemptAndOnlyCodeNotAccessToken(): Unit = runBlocking {
        val scope = ManagedPhotoScope("demo-bikepart-permissions", "synthetic", UUID.randomUUID().toString(), UUID.randomUUID().toString())
        val id = UUID.randomUUID().toString()
        val attempt = UUID.randomUUID().toString()
        val calls = mutableListOf<String>()
        val client = ManagedPhotoClient(scope, ManagedPhotoTransport { method, data ->
            calls += method
            when (method) {
                "BeginEnrollment" -> {
                    assertEquals(id, data.getString("accountKey"))
                    JSONObject().put("attemptId", attempt).put("serverClientId", "1234567890-synthetic.apps.googleusercontent.com")
                }
                "FinishEnrollment" -> {
                    assertEquals(setOf("scope", "attemptId", "code"), data.keys().asSequence().toSet())
                    assertEquals(attempt, data.getString("attemptId")); assertEquals("synthetic-code", data.getString("code"))
                    JSONObject().put("status", "connected").put("accountKey", id)
                }
                else -> error("Unexpected request")
            }
        })
        val account = ManagedPhotoAccount(id, true, true)
        assertTrue(calls.isEmpty())
        assertEquals(ManagedConsentOutcome.Connected, connectManagedStorage(client, account, { true }) { request, reconnect ->
            assertTrue(reconnect)
            assertEquals(attempt, request.attemptId)
            "synthetic-code"
        })
        assertEquals(listOf("BeginEnrollment", "FinishEnrollment"), calls)
        calls.clear()
        assertEquals(ManagedConsentOutcome.Cancelled, connectManagedStorage(client, account, { true }) { _, _ -> null })
        assertEquals(listOf("BeginEnrollment"), calls)
        calls.clear()
        var current = true
        assertEquals(ManagedConsentOutcome.SessionChanged, connectManagedStorage(client, account, { current }) { _, _ ->
            current = false; "synthetic-code"
        })
        assertEquals(listOf("BeginEnrollment"), calls)
    }
}
