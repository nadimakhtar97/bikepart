package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.LiveSyncCheckpointRow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StockBaselineGateTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun verifiedZeroNeedsNoCommitAndAHeadNeedsItsOwnPublicCursor() = runBlocking {
        val name = "stock-baseline-${UUID.randomUUID()}.db"
        val epoch = UUID.randomUUID().toString()
        try {
            Shop.open(context, name).use { shop ->
                val session = LiveSyncSession(shop.snapshot().datasetId, epoch,
                    ShopMembership("synthetic-staff", ShopRole.Staff, emptySet()))
                assertTrue(shop.hasAppliedPublicStockBaseline(session, 0))
                assertFalse(shop.hasAppliedPublicStockBaseline(session, null))
                assertFalse(shop.hasAppliedPublicStockBaseline(session.copy(datasetId = UUID.randomUUID().toString()), 0))
                assertFalse(shop.hasAppliedPublicStockBaseline(session, 1))

                val db = Shop.openDatabase(context, name)
                try {
                    db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow(epoch, "private", 2))
                    db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow(UUID.randomUUID().toString(), "public", 2))
                    assertFalse(shop.hasAppliedPublicStockBaseline(session, 2))
                    db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow(epoch, "public", 1))
                    assertFalse(shop.hasAppliedPublicStockBaseline(session, 2))
                    assertFalse(shop.hasAppliedPublicStockBaseline(session, 0))
                    db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow(epoch, "public", 2))
                    assertTrue(shop.hasAppliedPublicStockBaseline(session, 2))
                } finally {
                    db.close()
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
