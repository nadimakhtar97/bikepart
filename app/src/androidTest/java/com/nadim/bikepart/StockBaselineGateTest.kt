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

    @Test fun strictSetupRequiresExactAudienceAndEpochCheckpoint() = runBlocking {
        val name = "stock-baseline-${UUID.randomUUID()}.db"
        val epoch = UUID.randomUUID().toString()
        try {
            Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                val session = LiveSyncSession(shop.snapshot().datasetId, epoch,
                    ShopMembership("synthetic-staff", ShopRole.Staff, emptySet()))
                assertFalse(shop.hasExactSetupCatalogCheckpoint(session, "public", 0))
                assertTrue(runCatching { shop.hasExactSetupCatalogCheckpoint(session.copy(datasetId = UUID.randomUUID().toString()), "public", 0) }.isFailure)
                assertFalse(shop.hasExactSetupCatalogCheckpoint(session, "public", 1))

                val db = Shop.openDatabase(context, name)
                try {
                    db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow(epoch, "private", 2))
                    db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow(UUID.randomUUID().toString(), "public", 2))
                    assertFalse(shop.hasExactSetupCatalogCheckpoint(session, "public", 2))
                    db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow(epoch, "public", 1))
                    assertTrue(runCatching { shop.hasExactSetupCatalogCheckpoint(session, "public", 2) }.isFailure)
                    assertTrue(runCatching { shop.hasExactSetupCatalogCheckpoint(session, "public", 0) }.isFailure)
                    db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow(epoch, "public", 2))
                    assertTrue(shop.hasExactSetupCatalogCheckpoint(session, "public", 2))
                } finally {
                    db.close()
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
