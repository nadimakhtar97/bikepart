package com.nadim.bikepart

import com.nadim.bikepart.sync.PrivateProductPhotoSync
import com.nadim.bikepart.sync.LiveMarker
import com.nadim.bikepart.sync.LiveProductOutboxDrain
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopAccessSubscription
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import dagger.Binds
import dagger.Module
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import java.util.concurrent.CopyOnWriteArraySet
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule

abstract class HiltShopTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @Inject internal lateinit var shopSession: TestShopSession
    @Inject internal lateinit var repository: ShopRepository

    @Before fun injectShop() { hilt.inject() }

    protected fun grantNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS,
            )
        }
    }

    @After fun closeShop() = runBlocking {
        if (::repository.isInitialized) repository.close()
    }
}

@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [ShopSessionModule::class])
internal abstract class TestShopModule {
    @Binds
    abstract fun shopSession(session: TestShopSession): ShopSession

    @Binds
    abstract fun validatedConnectivity(session: TestShopSession): ValidatedConnectivity
}

/** Local workflow tests use real Room and an Admin session supplied by Hilt. */
@Singleton
internal class TestShopSession @Inject constructor() : ShopSession, ValidatedConnectivity {
    var photoReceiver: PrivateProductPhotoSync? = null
    override var managedPhotosEnabled: Boolean = false
    override var sharedCheckoutShop: Boolean = false
    override var primaryCheckoutEnabled: Boolean = false
    override var approvalHubEnabled: Boolean = false
    override var adminGrantEnabled: Boolean = false
    var adminGrantFactory: ((String, LiveMarker, ShopMembership, () -> Boolean) -> com.nadim.bikepart.sync.AdminGrantSessionBinding?)? = null
    override fun adminGrantBinding(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean) = adminGrantFactory?.invoke(datasetId, marker, member, current)
    var approvalHubFactory: ((String, LiveMarker, ShopMembership, () -> Boolean) -> com.nadim.bikepart.sync.ApprovalHubClient?)? = null
    override fun approvalHubClient(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean) = approvalHubFactory?.invoke(datasetId, marker, member, current)
    var pendingApprovalFactory: ((String, () -> Boolean) -> com.nadim.bikepart.sync.PendingShopAccessApprovalClient?)? = null
    override fun pendingShopAccessApprovalClient(uid: String, current: () -> Boolean) =
        pendingApprovalFactory?.invoke(uid, current)
    var primaryDeviceOverride: com.nadim.bikepart.sync.PrimaryCheckoutDeviceSigner? = null
    override fun primaryCheckoutDevice() = primaryDeviceOverride
    override fun createPrimaryCheckoutDevice() = requireNotNull(primaryDeviceOverride)
    var primaryConnectionFactory: ((String, LiveMarker, ShopMembership, () -> Boolean) -> com.nadim.bikepart.sync.PrimaryCheckoutConnection?)? = null
    override fun primaryCheckoutConnection(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean) = primaryConnectionFactory?.invoke(datasetId, marker, member, current)
    var primaryCheckoutRunner: com.nadim.bikepart.sync.PrimaryCheckoutDrainRunner? = null
    override fun primaryCheckoutRunner(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean) = primaryCheckoutRunner
    var managedPhotoFactory: (suspend (String, ShopMembership, () -> Boolean) -> com.nadim.bikepart.sync.ManagedPhotoSync?)? = null
    override suspend fun managedPhotoSync(datasetId: String, member: ShopMembership, current: () -> Boolean) =
        managedPhotoFactory?.invoke(datasetId, member, current)
    @Volatile override var databaseName = "shop.db"
    val validated = MutableStateFlow(false)
    override val changes = validated
    override fun isValidated() = validated.value


    var liveProductRemote: LiveProductOutboxDrain? = null
    override fun liveProductOutboxRemote() = liveProductRemote
    var verifiedShopReader: com.nadim.bikepart.sync.VerifiedShopReader? = null
    var beforeVerifiedShopRead: (suspend () -> Unit)? = null
    override suspend fun verifiedShop(member: ShopMembership, current: () -> Boolean): com.nadim.bikepart.sync.VerifiedShop? {
        beforeVerifiedShopRead?.invoke()
        return verifiedShopReader?.verifiedShop(member, current)
    }

    var liveMarkerOverride: LiveMarker? = null
    var liveMarkerReader: (suspend (String) -> LiveMarker?)? = null
    var liveEnrollmentOverride: Boolean? = null
    override suspend fun liveMarker(datasetId: String) =
        liveMarkerReader?.invoke(datasetId) ?: liveMarkerOverride
    override suspend fun hasLiveProductEnrollment(shop: com.nadim.bikepart.shop.Shop, actorUid: String) =
        liveEnrollmentOverride ?: shop.liveProductEnrollment(actorUid) != null
    val outboxAccount = MutableStateFlow<ShopMembership?>(null)
    var serverMembership: suspend (String) -> ShopMembership? = { uid ->
        outboxAccount.value?.takeIf { it.uid == uid }
    }

    override val outboxActorChanges = outboxAccount.map { it?.uid }
    override fun outboxActor(): OutboxActor? {
        val actor = outboxAccount.value ?: return null
        return OutboxActor(actor.uid) { outboxAccount.value === actor }
    }
    override fun actorUid() = current.uid
    override suspend fun verifyOutboxMembership(uid: String) = serverMembership(uid)
    override fun privateProductPhotoSync() = photoReceiver

    private val listeners = CopyOnWriteArraySet<(ShopAccess) -> Unit>()
    @Volatile private var current = adminAccess

    var accessObserverFactory: (((ShopAccess) -> Unit) -> ShopAccessSubscription)? = null
    override fun observeShopAccess(update: (ShopAccess) -> Unit): ShopAccessSubscription {
        accessObserverFactory?.let { return it(update) }
        listeners.add(update)
        update(current)
        return object : ShopAccessSubscription {
            override fun refresh() = update(current)
            override fun close() { listeners.remove(update) }
        }
    }

    fun setTestAccess(access: ShopAccess = adminAccess) {
        current = access
        listeners.forEach { it(access) }
    }

    companion object {
        val admin = ShopMembership("test-admin", ShopRole.Admin, emptySet())
        private val adminAccess = ShopAccess(admin.uid, admin, ShopAccess.Status.Verified)
    }
}
