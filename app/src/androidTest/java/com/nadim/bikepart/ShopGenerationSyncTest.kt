package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.sync.LiveSyncSession
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

@HiltAndroidTest
class ShopGenerationSyncTest : HiltShopTest() {
    @Inject internal lateinit var outboxCoordinator: OutboxSyncCoordinator

    @Test fun listenerAndWorkerUseOnlyCurrentRoomGeneration() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shopSession.databaseName = "generation-sync-${UUID.randomUUID()}.db"
        val oldShop = repository.currentShop()
        val productId = oldShop.createProduct(
            "Generation guard fixture", oldShop.snapshot().categories.first().id, "", "3", "50",
        )
        val datasetId = oldShop.snapshot().datasetId
        val capture = oldShop.captureLocalBackup()

        oldShop.validateLocalRestore(capture.file).use { staged ->
            oldShop.activateRestore(staged, confirmed = true)
        }

        val restored = withTimeout(5_000) {
            repository.currentShop().also { assertNotSame(oldShop, it) }
        }
        assertEquals("Restore keeps dataset identity", datasetId, restored.snapshot().datasetId)
        assertEquals(3L, restored.snapshot().products.single { it.id == productId }.quantity)
        assertFalse("Old handle must no longer represent the repository generation", repository.isCurrent(oldShop))

        val callbackResult = runCatching {
            oldShop.stageLiveCommit(
                "{}",
                LiveSyncSession(datasetId, "same-dataset-epoch", TestShopSession.admin),
                { repository.isCurrent(oldShop) },
            )
        }
        assertTrue("Late listener callback must be rejected", callbackResult.exceptionOrNull() is ShopReplaced)

        shopSession.outboxAccount.value = TestShopSession.admin
        assertFalse("Worker captured before restore must not drain the old Room handle",
            outboxCoordinator.drain(oldShop) { true })
        assertEquals(3L, restored.snapshot().products.single { it.id == productId }.quantity)
    }
}
