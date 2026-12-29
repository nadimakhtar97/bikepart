package com.nadim.bikepart

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.diagnostics.DiagnosticEvent
import com.nadim.bikepart.diagnostics.captureDiagnosticState
import com.nadim.bikepart.diagnostics.diagnosticEvents
import com.nadim.bikepart.diagnostics.diagnosticShareIntent
import com.nadim.bikepart.diagnostics.diagnosticShareUri
import com.nadim.bikepart.diagnostics.diagnosticSnapshotAvailable
import java.io.File
import com.nadim.bikepart.diagnostics.primaryDiagnosticOverview
import com.nadim.bikepart.sync.PrimaryCheckoutDrain
import com.nadim.bikepart.sync.PrimaryRequestDashboard
import com.nadim.bikepart.sync.PrimaryRequestCount
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.ShopAccess
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticExportTest {
    @Test fun sharesOnlyRedactedAggregatesViaSingleReadOnlyContentUri() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val privateDashboard = PrimaryRequestDashboard(TestShopSession.admin.copy(uid = "PRIVATE-ACCOUNT"), "PRIVATE-SHOP", counts = listOf(
            PrimaryRequestCount("checkout", "outgoing", "pending", 3),
            PrimaryRequestCount("checkout", "outgoing", "unknown-review", 1)))
        diagnosticEvents.clear()
        diagnosticEvents.record(DiagnosticEvent.CAMERA_RECEIVED)
        val state = captureDiagnosticState(
            context, ShopAccess.Status.Offline, primaryDiagnosticOverview(PrimaryCheckoutDrain("blocked", blockedReason = "PRIVATE-UNKNOWN-REASON"), privateDashboard),
            LiveSyncOverview(), ProductPhotoSyncStatus.Retry,
        )
        val uri = diagnosticShareUri(context, state)
        try {
            assertTrue(diagnosticSnapshotAvailable(context, uri))
            assertEquals("content", uri.scheme)
            val share = diagnosticShareIntent(uri)
            assertEquals(Intent.ACTION_SEND, share.action)
            assertEquals("application/json", share.type)
            assertTrue(share.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(0, share.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            assertEquals(uri, share.clipData?.getItemAt(0)?.uri)
            val exported = context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            assertFalse(exported.contains("PRIVATE-"))
            val json = JSONObject(exported)
            val primary = json.getJSONObject("primaryCheckout")
            assertEquals(3, primary.getInt("waiting"))
            assertEquals(1, primary.getInt("attention"))
            assertEquals("other", primary.getString("blockedReason"))
            assertEquals("CAMERA_RECEIVED", json.getJSONArray("recentEvents").getString(0))
            // Returning from system settings must share this exact captured snapshot, not live state.
            diagnosticEvents.record(DiagnosticEvent.CAMERA_CANCELLED)
            assertEquals(exported, context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
            val file = File(File(context.cacheDir, "diagnostic_exports"), requireNotNull(uri.lastPathSegment))
            assertTrue(file.setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000))
            assertFalse(diagnosticSnapshotAvailable(context, uri))
        } finally {
            context.contentResolver.delete(uri, null, null)
            diagnosticEvents.clear()
        }
    }
}
