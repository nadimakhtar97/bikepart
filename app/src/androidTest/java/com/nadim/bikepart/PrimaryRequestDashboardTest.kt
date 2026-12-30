package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.PrimaryLocalAuthorityRow
import com.nadim.bikepart.shop.SecondaryCheckoutRequestRow
import com.nadim.bikepart.shop.SecondaryStockRequestRow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.VerifiedShop
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.Assert.*

/** Real Room projection: recent rows are bounded, counts are exact and the
 * dashboard cannot expose another cashier's payload or grant. */
class PrimaryRequestDashboardTest {
    @Test fun dashboardScopesByGrantAndInstallationAndCountsBeyondRecentPage() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "dashboard-${UUID.randomUUID()}.db"
        val member = ShopMembership("synthetic-owner", ShopRole.Owner, setOf(ShopPermission.ReceiveStock))
        val installation = "a".repeat(64)
        val otherInstallation = "b".repeat(64)
        val epoch = UUID.randomUUID().toString()
        val project = "demo-bikepart-permissions"
        val shopId = "synthetic-shop"
        try {
            val identity = Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                VerifiedShop(shop.datasetId(), epoch).also { assertTrue(shop.recordWorkspaceAccessProof(member, it) { true }) }
            }
            fun checkout(actor: String = member.uid, device: String = installation, liveEpoch: String = epoch,
                direction: String = "outgoing", authorityEpoch: Long = 1L, state: String = "pending") =
                SecondaryCheckoutRequestRow(UUID.randomUUID().toString(), UUID.randomUUID().toString(), direction,
                    project, shopId, identity.datasetId, liveEpoch, 0, authorityEpoch, device, actor,
                    if (direction == "outgoing") actor else "synthetic-original-cashier", if (direction == "outgoing") device else otherInstallation, "PRIVATE synthetic customer and cash", "a".repeat(64), state)
            fun stock(kind: String, direction: String = "outgoing", state: String = "pending") =
                SecondaryStockRequestRow(UUID.randomUUID().toString(), kind, UUID.randomUUID().toString(), direction,
                    project, shopId, identity.datasetId, epoch, 0, 1L, installation, member.uid,
                    if (direction == "outgoing") member.uid else "synthetic-original-requester", if (direction == "outgoing") installation else otherInstallation, "PRIVATE synthetic buying cost", "a".repeat(64), state)
            val incoming = checkout(direction = "incoming", actor = "previous-primary-user", state = "local-sale")
            val oldPrimary = checkout(direction = "incoming", authorityEpoch = 99L)
            val forbidden = listOf(checkout(actor = "another-actor"), checkout(device = otherInstallation), checkout(liveEpoch = UUID.randomUUID().toString()), oldPrimary)
            val arrival = stock("arrival")
            val correction = stock("correction")
            val incomingStock = stock("correction", direction = "incoming", state = "confirmed")
            val incomingDelete = stock("delete", direction = "incoming", state = "claimed")
            val incomingRestore = stock("restore", direction = "incoming", state = "confirmed")
            val outgoingDelete = stock("delete")
            val outgoingRestore = stock("restore")
            val authority = PrimaryLocalAuthorityRow(projectId = project, shopId = shopId, datasetId = identity.datasetId,
                liveEpoch = epoch, checkoutFence = 0L, authorityEpoch = 1L, installationId = installation)
            val seeded = Shop.openDatabase(context, name)
            try {
                val db = seeded
                repeat(25) { db.dao().insertSecondaryCheckoutRequest(checkout()) }
                forbidden.forEach { db.dao().insertSecondaryCheckoutRequest(it) }
                db.dao().insertSecondaryCheckoutRequest(incoming)
                listOf(arrival, correction, incomingStock, incomingDelete, incomingRestore, outgoingDelete, outgoingRestore).forEach { db.dao().insertSecondaryStockRequest(it) }
                db.dao().putPrimaryAuthority(authority)
            } finally { seeded.close() }
            Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                val snapshot = shop.observePrimaryRequestDashboard(member, installation).first()
                assertEquals(30L, snapshot.counts.sumOf { it.count })
                assertEquals(20, snapshot.recent.count { it.kind == "checkout" && it.direction == "outgoing" })
                assertTrue(snapshot.recent.any { it.requestId == incoming.requestId && it.state == "local-sale" && !it.canCancel })
                assertTrue(snapshot.recent.any { it.requestId == arrival.requestId && it.canCancel })
                assertTrue(snapshot.recent.any { it.requestId == incomingStock.requestId && !it.canCancel })
                assertTrue(snapshot.recent.any { it.requestId == incomingDelete.requestId && !it.canCancel })
                assertTrue(snapshot.recent.any { it.requestId == incomingRestore.requestId && !it.canCancel })
                assertFalse(snapshot.recent.any { it.requestId in setOf(outgoingDelete.requestId, outgoingRestore.requestId) })
                assertFalse(snapshot.recent.any { item -> forbidden.any { it.requestId == item.requestId } || item.requestId == correction.requestId })
                assertFalse(snapshot.toString().contains("PRIVATE"))
                assertTrue(shop.observePrimaryRequestDashboard(member.copy(uid = "another-actor"), installation).first().recent.isEmpty())
                assertTrue(shop.observePrimaryRequestDashboard(member, "c".repeat(64)).first().recent.isEmpty())
            }
            val blocked = Shop.openDatabase(context, name)
            try { blocked.dao().putPrimaryAuthority(authority.copy(blocked = true)) } finally { blocked.close() }
            Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                val snapshot = shop.observePrimaryRequestDashboard(member, installation).first()
                assertEquals(26L, snapshot.counts.sumOf { it.count })
                assertTrue(snapshot.recent.none { it.direction == "incoming" })
            }
        } finally { context.deleteDatabase(name) }
    }
}
