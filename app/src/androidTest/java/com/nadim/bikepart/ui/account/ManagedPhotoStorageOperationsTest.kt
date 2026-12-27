package com.nadim.bikepart.ui.account

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nadim.bikepart.ManagedPhotoAccountSession
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ManagedPhotoStorageOperationsTest {
    @get:Rule val compose = createComposeRule()
    @Test fun movePreviewRequiresExplicitConfirmationBeforeAnyTransfer() {
        val source = UUID.randomUUID().toString(); val destination = UUID.randomUUID().toString()
        val accounts = listOf(ManagedPhotoAccount(source, true, true), ManagedPhotoAccount(destination, false, true))
        val scope = ManagedPhotoScope("demo-bikepart-permissions", "synthetic", UUID.randomUUID().toString(), UUID.randomUUID().toString())
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var jobId: String
        val hash = "a".repeat(64)
        fun report(state: String, assets: Boolean): JSONObject = JSONObject().put("jobId", jobId).put("sourceAccountKey", source)
            .put("destinationAccountKey", destination).put("state", state).put("assetCount", 1).put("totalBytes", 200)
            .put("verifiedCount", if (state == "complete") 1 else 0).put("conflictCount", 0).put("pendingCount", if (state == "complete") 0 else 1)
            .put("blockedReason", JSONObject.NULL).put("nextAfterSha256", JSONObject.NULL).apply {
                if (assets) put("assets", JSONArray().put(JSONObject().put("reference", JSONObject().put("sha256", hash).put("sizeBytes", 200))
                    .put("locationRevision", 1).put("state", "pending")))
            }
        val client = ManagedPhotoClient(scope, ManagedPhotoTransport { method, data ->
            calls += method
            when(method) {
                "ListMoveJobs" -> JSONObject().put("jobs", JSONArray()).put("nextAfterJobId", JSONObject.NULL)
                "PreviewMove" -> { jobId = data.getString("operationId"); report("preview", true) }
                "ConfirmMove" -> { assertEquals(hash, data.getJSONArray("selectedSha256").getString(0)); report("ready", true) }
                "RunMove" -> report("complete", false)
                else -> error("unexpected $method")
            }
        })
        compose.setContent { BikepartTheme { Column { ManagedPhotoMoveSettings(accounts, "synthetic") { ManagedPhotoAccountSession(client) { true } } } } }
        compose.waitForIdle(); assertFalse(calls.contains("RunMove"))
        compose.onNodeWithTag("managed-move-preview").performClick(); compose.waitForIdle()
        assertTrue(calls.contains("PreviewMove")); assertFalse(calls.contains("ConfirmMove")); assertFalse(calls.contains("RunMove"))
        compose.onNodeWithTag("managed-move-confirm").performClick(); compose.waitForIdle()
        assertFalse(calls.contains("ConfirmMove")); compose.onNodeWithText("Cancel").performClick(); compose.waitForIdle()
        assertFalse(calls.contains("RunMove"))
        compose.onNodeWithTag("managed-move-confirm").performClick(); compose.onNodeWithTag("managed-move-confirm-action").performClick(); compose.waitForIdle()
        assertEquals(1, calls.count { it == "ConfirmMove" }); assertEquals(1, calls.count { it == "RunMove" })
        compose.onNodeWithText("Batch verified. Original copies are retained.").assertExists()
    }
}
