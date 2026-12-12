package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.liveTablePolicies
import com.nadim.bikepart.sync.requireLiveTableCoverage
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Schema classification only; these assertions do not claim implemented transport coverage. */
class LiveSyncCoverageTest {
    @Test fun everyRegisteredRoomTableHasAnExplicitPolicy() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "live-coverage-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).close()
            val database = Shop.openDatabase(context, name)
            try {
                val tables = database.openHelper.writableDatabase.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table')")
                    .use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
                requireLiveTableCoverage(tables)
                assertEquals(39, tables.size)
            } finally { database.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test(expected = IllegalArgumentException::class)
    fun aFutureUnclassifiedTableFailsCoverage() {
        requireLiveTableCoverage(liveTablePolicies.keys + "synthetic_future_business_records")
    }
}
