package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.PhoneSetup
import com.nadim.bikepart.sync.PhoneSetupSession
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.VerifiedShop
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** No portable catalog or cached membership alone authorizes a new-mode cold start. */
class WorkspaceProofDeviceTest {
    private val member = ShopMembership("synthetic-owner", ShopRole.Owner, setOf(ShopPermission.ReceiveStock))
    private val online = ShopAccess(member.uid, member, ShopAccess.Status.Verified)
    private val offline = online.copy(status = ShopAccess.Status.Offline)

    @Test fun verifiedExactGrantSurvivesColdReopenButOtherGrantsAndCopiesDoNot() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "workspace-proof-${UUID.randomUUID()}.db"
        val copy = "workspace-copy-${UUID.randomUUID()}.db"
        val directory = java.io.File(context.cacheDir, "workspace-backup-${UUID.randomUUID()}")
        try {
            val verified = Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                val identity = VerifiedShop(shop.datasetId(), UUID.randomUUID().toString())
                assertEquals(PhoneSetup.NeedsSetup, PhoneSetupSession().checkPhoneSetup(offline, shop, false, { true }) { error("offline read") }?.setup)
                assertEquals(PhoneSetup.Ready, PhoneSetupSession().checkPhoneSetup(online, shop, false, { true }) { identity }?.setup)
                identity
            }
            Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                val cold = PhoneSetupSession()
                assertEquals(PhoneSetup.Ready, cold.checkPhoneSetup(offline, shop, false, { true }) { error("offline read") }?.setup)
                val roleChanged = member.copy(role = ShopRole.Admin)
                val grantChanged = member.copy(permissions = emptySet())
                val another = member.copy(uid = "synthetic-other")
                for (different in listOf(roleChanged, grantChanged, another)) {
                    val cached = ShopAccess(different.uid, different, ShopAccess.Status.Offline)
                    assertEquals(PhoneSetup.NeedsSetup, PhoneSetupSession().checkPhoneSetup(cached, shop, false, { true }) { error("offline read") }?.setup)
                }
                val portable = LocalBackup.read(context, shop.captureLocalBackup(directory).file)
                assertFalse("Device grant must not be portable", "workspace_access_proof" in portable.tables)
            }
            Shop.open(context, copy, primarySharedRuntime = true).use { shop ->
                shop.retargetDatasetForSetup(verified.datasetId)
                assertEquals(PhoneSetup.NeedsSetup, PhoneSetupSession().checkPhoneSetup(offline, shop, false, { true }) { error("offline read") }?.setup)
            }
        } finally { directory.deleteRecursively(); context.deleteDatabase(name); context.deleteDatabase(copy) }
    }

    @Test fun negativeVerificationAndEpochChangeInvalidateDurableProof() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "workspace-revocation-${UUID.randomUUID()}.db"
        try {
            val identity = Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                val marker = VerifiedShop(shop.datasetId(), UUID.randomUUID().toString())
                assertEquals(PhoneSetup.Ready, PhoneSetupSession().checkPhoneSetup(online, shop, false, { true }) { marker }?.setup)
                assertEquals(PhoneSetup.NeedsSetup, PhoneSetupSession().checkPhoneSetup(online, shop, false, { true }) { null }?.setup)
                marker
            }
            Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                assertEquals(PhoneSetup.NeedsSetup, PhoneSetupSession().checkPhoneSetup(offline, shop, false, { true }) { error("offline read") }?.setup)
                assertEquals(PhoneSetup.Ready, PhoneSetupSession().checkPhoneSetup(online, shop, false, { true }) { identity }?.setup)
            }
            Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                val changed = identity.copy(epoch = UUID.randomUUID().toString())
                assertEquals(PhoneSetup.BlockedDifferentDataset, PhoneSetupSession().checkPhoneSetup(online, shop, false, { true }) { changed }?.setup)
            }
            Shop.open(context, name, primarySharedRuntime = true).use { shop ->
                assertEquals(PhoneSetup.BlockedDifferentDataset, PhoneSetupSession().checkPhoneSetup(offline, shop, false, { true }) { error("offline read") }?.setup)
                assertEquals(PhoneSetup.BlockedDifferentDataset, PhoneSetupSession().checkPhoneSetup(online, shop, false, { true }) { identity }?.setup)
            }
        } finally { context.deleteDatabase(name) }
    }
}
