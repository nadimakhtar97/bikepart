package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.LiveSyncCheckpointRow
import com.nadim.bikepart.shop.Shop
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L1: the stock baseline gate must read the v2 `live_sync_checkpoints` table, not the legacy
 * `catalog_receive_checkpoint` row that `Shop.writeCatalog` used to maintain.
 */
class StockBaselineGateTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun gateIsFalseBeforeAnyLiveCommit() = runBlocking {
        val name = "gate-empty-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { assertFalse(it.observeCatalogReady().first()) }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun gateTurnsTrueAfterOneLiveCheckpoint() = runBlocking {
        val name = "gate-one-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { }
            val db = Shop.openDatabase(context, name)
            try {
                db.dao().putLiveSyncCheckpoint(
                    LiveSyncCheckpointRow(epoch = "e1", audience = "public", appliedRevision = 1))
            } finally {
                db.close()
            }
            Shop.open(context, name).use { assertTrue(it.observeCatalogReady().first()) }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
