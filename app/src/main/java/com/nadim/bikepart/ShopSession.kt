package com.nadim.bikepart

import android.content.Context
import com.google.android.gms.auth.api.identity.Identity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.DriveTransportFactory
import com.nadim.bikepart.shop.productPhotoDriveAvailable
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.LiveMarker
import com.nadim.bikepart.sync.LiveMarkerReader
import com.nadim.bikepart.sync.LiveProductOutboxDrain
import com.nadim.bikepart.sync.LiveShopSync
import com.nadim.bikepart.sync.PrivateProductPhotoSync
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopAccessObserver
import com.nadim.bikepart.sync.ShopAccessSubscription
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.PhoneSetupDownloader
import com.nadim.bikepart.sync.VerifiedShop
import com.nadim.bikepart.sync.VerifiedShopReader
import com.nadim.bikepart.sync.ApprovalHubClient
import com.nadim.bikepart.sync.SignedCallableFamily
import com.nadim.bikepart.sync.PrimaryCheckoutClient
import com.nadim.bikepart.sync.PrimaryCheckoutConnection
import com.nadim.bikepart.sync.PrimaryCheckoutDeviceSigner
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import com.nadim.bikepart.sync.PrimaryCheckoutHttpTransport
import com.nadim.bikepart.sync.PrimaryCheckoutDeviceKeyStore
import com.nadim.bikepart.sync.PrimaryCheckoutDrainRunner
import com.nadim.bikepart.sync.PrimaryCheckoutWakeObserver
import com.nadim.bikepart.sync.SecondaryCheckoutClient
import com.nadim.bikepart.sync.SecondaryStockRequestClient
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.sync.privatePhotoAuthorization
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow

/** Opens a handle to the current storage generation. The caller owns that handle. */
internal class ShopOpener @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun open(name: String, primarySharedRuntime: Boolean): Shop = Shop.open(context, name, primarySharedRuntime)
}

/** Eligibility is transient UX metadata; the committed receipt itself is unchanged. */
internal data class CheckoutCompletion(val sale: Sale, val freshlyCommitted: Boolean)

internal interface ShopSession {
    val databaseName: String get() = "shop.db"
    /** A real Firebase shop never becomes a local demo when the deployment
     * flag is disabled. Only explicit local/test sessions may use local sale. */
    val sharedCheckoutShop: Boolean get() = false
    val primaryCheckoutEnabled: Boolean get() = false
    val approvalHubEnabled: Boolean get() = false
    fun approvalHubClient(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean): ApprovalHubClient? = null
    fun pendingShopAccessApprovalClient(uid: String, current: () -> Boolean): com.nadim.bikepart.sync.PendingShopAccessApprovalClient? = null
    val adminGrantEnabled: Boolean get() = false
    fun adminGrantBinding(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean): com.nadim.bikepart.sync.AdminGrantSessionBinding? = null
    fun primaryCheckoutWake(member: ShopMembership, current: () -> Boolean): Flow<Unit> = emptyFlow()
    fun primaryCheckoutDevice(): PrimaryCheckoutDeviceSigner? = null
    fun createPrimaryCheckoutDevice(): PrimaryCheckoutDeviceSigner = error("Primary checkout is not available")
    fun primaryCheckoutConnection(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean): PrimaryCheckoutConnection? = null
    fun primaryCheckoutRunner(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean): PrimaryCheckoutDrainRunner? =
        primaryCheckoutConnection(datasetId, marker, member, current)?.processor(member)
    fun liveProductOutboxRemote(): LiveProductOutboxDrain? = null
    fun liveShopSync(): LiveShopSync? = null
    fun customerContactSync(): com.nadim.bikepart.sync.CustomerContactSync? = null
    suspend fun liveMarker(datasetId: String): LiveMarker? = null
    /** Server-verified configured shop for setup gating (#156); null = unverifiable. */
    suspend fun verifiedShop(member: ShopMembership, current: () -> Boolean): VerifiedShop? = null
    /** Fresh-phone downloader (#156); null in test sessions without Firebase. */
    fun phoneSetupDownloader(): PhoneSetupDownloader? = null
    suspend fun hasLiveProductEnrollment(shop: Shop, actorUid: String): Boolean =
        shop.liveProductEnrollment(actorUid) != null
    val outboxActorChanges: Flow<String?> get() = emptyFlow()
    fun outboxActor(): OutboxActor? = null
    /** Authenticated actor for this session; authorization callbacks must still match this identity. */
    fun actorUid(): String? = null
    suspend fun verifyOutboxMembership(uid: String): ShopMembership? = error("Outbox sync is unavailable")
    val managedPhotosEnabled: Boolean get() = false
    suspend fun managedPhotoSync(datasetId: String, member: ShopMembership, current: () -> Boolean): com.nadim.bikepart.sync.ManagedPhotoSync? = null
    suspend fun managedPhotoAccountClient(datasetId: String, member: ShopMembership, current: () -> Boolean): com.nadim.bikepart.sync.ManagedPhotoClient? = null
    suspend fun portableBackupClient(datasetId: String, member: ShopMembership, current: () -> Boolean): Pair<com.nadim.bikepart.sync.ManagedPhotoScope, com.nadim.bikepart.sync.PortableBackupClient>? = null
    fun privateProductPhotoSync(): PrivateProductPhotoSync?
    fun observeShopAccess(update: (ShopAccess) -> Unit): ShopAccessSubscription
}

internal class DefaultShopSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sharedShop: SharedShop,
    private val auth: FirebaseAuth,
    private val driveTransport: DriveTransportFactory,
) : ShopSession {
    override val sharedCheckoutShop: Boolean get() = true

    // Explicitly gated until matching reviewed Functions/rules are activated.
    // A disabled gate is not permission to return to legacy stock writes.
    override val primaryCheckoutEnabled get() = BuildConfig.PRIMARY_CHECKOUT_RUNTIME

    // These UI routes are deliberate local-only development surfaces until
    // the separately reviewed hosted approval protocol exists.
    override val approvalHubEnabled get() = BuildConfig.BUILD_TYPE == "debug" && primaryCheckoutEnabled
    override fun approvalHubClient(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean): ApprovalHubClient? {
        if (!approvalHubEnabled || !current() || auth.currentUser?.uid != member.uid) return null
        val project = FirebaseApp.getInstance().options.projectId ?: return null
        if (project != "demo-bikepart-ci") return null
        val scope = PrimaryCheckoutScope(project, sharedShop.shop().id, datasetId, marker.epoch, marker.checkoutRevision)
        return ApprovalHubClient(scope, member.uid, PrimaryCheckoutHttpTransport(auth, member.uid, project, 5001,
            SignedCallableFamily.ApprovalHub))
    }

    override fun pendingShopAccessApprovalClient(uid: String, current: () -> Boolean): com.nadim.bikepart.sync.PendingShopAccessApprovalClient? {
        // Pending users do not have a Room workspace, a private live marker,
        // or a checkout grant. The server derives the scope for this API.
        if (!approvalHubEnabled || !current() || auth.currentUser?.uid != uid) return null
        val project = FirebaseApp.getInstance().options.projectId ?: return null
        if (project != "demo-bikepart-ci") return null
        return com.nadim.bikepart.sync.PendingShopAccessApprovalClient(PrimaryCheckoutHttpTransport(auth, uid, project,
            5001, SignedCallableFamily.ApprovalHub))
    }

    // The complete mediated writer is deliberately local-only until matching
    // Rules are deployed first, then the separately approved hosted protocol.
    override val adminGrantEnabled get() = approvalHubEnabled

    override fun adminGrantBinding(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean): com.nadim.bikepart.sync.AdminGrantSessionBinding? {
        if(!adminGrantEnabled || !current() || member.role!=com.nadim.bikepart.sync.ShopRole.Admin ||
            auth.currentUser?.uid!=member.uid)return null
        val project=FirebaseApp.getInstance().options.projectId ?: return null
        if(project!="demo-bikepart-ci")return null
        // The synthetic local integration harness explicitly allows initial
        // revisionless fixture members. Hosted transition is a separate gate.
        val context=com.nadim.bikepart.sync.AdminGrantContext(project,sharedShop.shop().id,member.uid,
            datasetId,marker.epoch,revisionlessTransitionVerified=true)
        val client=com.nadim.bikepart.sync.AdminGrantClient(context,
            com.nadim.bikepart.sync.AdminGrantHttpTransport(auth,context,current,5001))
        return com.nadim.bikepart.sync.AdminGrantSessionBinding(context,client,
            listMembers={
                check(current())
                val result=sharedShop.memberships().awaitResult()
                check(current() && !result.metadata.isFromCache && !result.metadata.hasPendingWrites())
                result.documents.map {
                    requireNotNull(com.nadim.bikepart.sync.projectVerifiedAdminGrantMember(it,context.revisionlessTransitionVerified))
                }
            },
            readMember={ uid ->
                check(current())
                val result=sharedShop.membershipDocument(uid).get(Source.SERVER).awaitResult()
                check(current())
                com.nadim.bikepart.sync.projectVerifiedAdminGrantMember(result,context.revisionlessTransitionVerified)
            })
    }

    override fun primaryCheckoutWake(member: ShopMembership, current: () -> Boolean): Flow<Unit> =
        if (!primaryCheckoutEnabled) emptyFlow()
        else PrimaryCheckoutWakeObserver(sharedShop.shop(), auth, member.uid).observe(current)

    override fun primaryCheckoutDevice(): PrimaryCheckoutDeviceSigner? =
        if (primaryCheckoutEnabled) PrimaryCheckoutDeviceKeyStore().existing() else null

    override fun createPrimaryCheckoutDevice(): PrimaryCheckoutDeviceSigner {
        check(primaryCheckoutEnabled)
        return PrimaryCheckoutDeviceKeyStore().createForEnrollment()
    }

    override fun primaryCheckoutConnection(datasetId: String, marker: LiveMarker, member: ShopMembership,
        current: () -> Boolean): PrimaryCheckoutConnection? {
        if (!primaryCheckoutEnabled || !current() || auth.currentUser?.uid != member.uid) return null
        val project = requireNotNull(FirebaseApp.getInstance().options.projectId)
        val scope = PrimaryCheckoutScope(project, sharedShop.shop().id, datasetId, marker.epoch, marker.checkoutRevision)
        val transport = PrimaryCheckoutHttpTransport(auth, member.uid, project,
            if (BuildConfig.BUILD_TYPE == "debug") 5001 else null)
        return PrimaryCheckoutConnection(PrimaryCheckoutClient(scope, member.uid, transport),
            SecondaryCheckoutClient(scope, member.uid, transport), primaryCheckoutDevice(),
            SecondaryStockRequestClient(scope, member.uid, transport))
    }

    override fun liveProductOutboxRemote(): LiveProductOutboxDrain = LiveProductOutboxDrain(sharedShop.shop(), auth,
        privatePhotoBlobs = { shop, session, records, current ->
            privateProductPhotoSync().cacheInboundHeads(shop, session.member, records, current)
        })

    override fun customerContactSync() = com.nadim.bikepart.sync.CustomerContactSync(sharedShop.shop(), auth)

    override fun liveShopSync(): LiveShopSync = LiveShopSync(sharedShop.shop(), auth,
        privatePhotoBlobs = { shop, session, records, current ->
            privateProductPhotoSync().cacheInboundHeads(shop, session.member, records, current)
        })

    override suspend fun liveMarker(datasetId: String): LiveMarker? =
        LiveMarkerReader(sharedShop.shop(), auth).read(datasetId)

    override suspend fun verifiedShop(member: ShopMembership, current: () -> Boolean): VerifiedShop? =
        VerifiedShopReader(sharedShop.shop(), auth).verifiedShop(member, current)

    override fun phoneSetupDownloader(): PhoneSetupDownloader? =
        if (!primaryCheckoutEnabled) null else PhoneSetupDownloader(context, sharedShop.shop(), auth, stagingPhotoCache =
            if (BuildConfig.CONNECTED_STAGING && productPhotoDriveAvailable(context)) {
                { staged, session, records, current ->
                    privateProductPhotoSync().cacheSetupHeads(staged, session, records, current)
                }
            } else null,
            primaryProjectionFactory = { verified, member, current ->
                    val marker = liveMarker(verified.datasetId)
                    if (marker == null || marker.epoch != verified.epoch || !current()) null
                    else primaryCheckoutConnection(verified.datasetId, marker, member, current)?.let {
                        com.nadim.bikepart.sync.PrimaryFreshSetupProjection(it.client, member)
                    }
                })

    override val outboxActorChanges: Flow<String?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { source -> trySend(source.currentUser?.uid) }
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }

    override fun outboxActor(): OutboxActor? {
        val user = auth.currentUser ?: return null
        return OutboxActor(user.uid) { auth.currentUser === user }
    }

    override fun actorUid(): String? = auth.currentUser?.uid

    override suspend fun verifyOutboxMembership(uid: String): ShopMembership? {
        val document = sharedShop.membershipDocument(uid).get(Source.SERVER).awaitResult()
        if (document.metadata.isFromCache || document.metadata.hasPendingWrites()) {
            throw FirebaseFirestoreException("Server membership is unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        if (!document.exists() || document.get("active") == false) return null
        return checkNotNull(sharedShop.member(document)?.membership()) { "Invalid server membership" }
    }

    override val managedPhotosEnabled: Boolean get() = BuildConfig.MANAGED_PHOTO_SYNC

    private suspend fun managedPhotoClient(datasetId: String, member: ShopMembership, current: () -> Boolean): Pair<com.nadim.bikepart.sync.ManagedPhotoScope, com.nadim.bikepart.sync.ManagedPhotoClient>? {
        if (!managedPhotosEnabled || !com.nadim.bikepart.shop.connectedStagingDriveIdentity(context) ||
            auth.currentUser?.uid != member.uid || !current()) return null
        val marker = liveMarker(datasetId) ?: return null
        if (auth.currentUser?.uid != member.uid || !current()) return null
        val scope = com.nadim.bikepart.sync.ManagedPhotoScope("bikepart-staging-97", sharedShop.shop().id, datasetId, marker.epoch)
        return scope to com.nadim.bikepart.sync.ManagedPhotoClient(scope,
            com.nadim.bikepart.sync.ManagedPhotoStagingTransport(auth, member.uid, scope.projectId))
    }

    override suspend fun managedPhotoSync(datasetId: String, member: ShopMembership, current: () -> Boolean): com.nadim.bikepart.sync.ManagedPhotoSync? =
        managedPhotoClient(datasetId, member, current)?.let { (scope, client) -> com.nadim.bikepart.sync.ManagedPhotoSync(scope, client) }

    override suspend fun managedPhotoAccountClient(datasetId: String, member: ShopMembership, current: () -> Boolean): com.nadim.bikepart.sync.ManagedPhotoClient? {
        if (member.role != com.nadim.bikepart.sync.ShopRole.Admin) return null
        return managedPhotoClient(datasetId, member, current)?.second
    }

    override suspend fun portableBackupClient(datasetId: String, member: ShopMembership, current: () -> Boolean): Pair<com.nadim.bikepart.sync.ManagedPhotoScope, com.nadim.bikepart.sync.PortableBackupClient>? {
        if (!managedPhotosEnabled || member.role != com.nadim.bikepart.sync.ShopRole.Admin ||
            !com.nadim.bikepart.shop.connectedStagingDriveIdentity(context) || auth.currentUser?.uid != member.uid || !current()) return null
        val marker = liveMarker(datasetId) ?: return null
        if (!current() || auth.currentUser?.uid != member.uid) return null
        val scope = com.nadim.bikepart.sync.ManagedPhotoScope("bikepart-staging-97", sharedShop.shop().id, datasetId, marker.epoch)
        val backupScope = com.nadim.bikepart.sync.PortableBackupScope(scope.projectId, scope.shopId)
        return scope to com.nadim.bikepart.sync.PortableBackupClient(backupScope,
            com.nadim.bikepart.sync.PortableBackupStagingTransport(auth, member.uid, scope.projectId))
    }

    override fun privateProductPhotoSync(): PrivateProductPhotoSync =
        PrivateProductPhotoSync(sharedShop.shop(), auth, { uid, datasetId, active ->
            val account = auth.currentUser?.takeIf { it.uid == uid }?.email
            if (!productPhotoDriveAvailable(context) || account == null || !active()) null else {
                val client = Identity.getAuthorizationClient(context)
                val result = client.authorize(privatePhotoAuthorization(account)).awaitResult()
                result.accessToken?.takeIf { !result.hasResolution() && active() }?.let { token ->
                    driveTransport.forProductPhotos(token, datasetId, uid, account) { check(active()) }
                }
            }
        }, liveMarker = { datasetId -> liveMarker(datasetId) }, stagingPhotoSync = BuildConfig.CONNECTED_STAGING)

    override fun observeShopAccess(update: (ShopAccess) -> Unit): ShopAccessSubscription =
        ShopAccessObserver(context, auth, sharedShop, update)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ShopSessionModule {
    @Binds @Singleton
    abstract fun shopSession(production: DefaultShopSession): ShopSession

    @Binds
    abstract fun validatedConnectivity(production: AndroidValidatedConnectivity): ValidatedConnectivity
}
