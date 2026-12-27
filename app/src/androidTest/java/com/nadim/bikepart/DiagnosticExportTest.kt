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
import com.nadim.bikepart.shop.StockSyncOutboxRow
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
        val privateRow = StockSyncOutboxRow(
            operationId = "PRIVATE-OP", productId = "PRIVATE-PRODUCT", actorUid = "PRIVATE-ACCOUNT",
            datasetId = "PRIVATE-SHOP", kind = "sale", payload = "PRIVATE-PRICE-CUSTOMER",
            revision = 5, conflict = "PRIVATE-UNKNOWN-REASON", remoteBalance = 81,
        )
        diagnosticEvents.clear()
        diagnosticEvents.record(DiagnosticEvent.CAMERA_RECEIVED)
        val state = captureDiagnosticState(
            context, ShopAccess.Status.Offline, StockSyncOverview(pending = 3, conflicts = listOf(privateRow)),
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
            assertEquals(3, json.getInt("stockPending"))
            assertEquals(1, json.getInt("stockRejected"))
            assertEquals(1, json.getJSONObject("stockConflictReasons").getInt("other"))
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
