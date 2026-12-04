package com.nadim.bikepart

import android.content.Context
import com.google.android.gms.auth.api.identity.Identity
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.shop.DriveTransportFactory
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import com.nadim.bikepart.sync.PrivateProductPhotoSync
import com.nadim.bikepart.sync.RoomCatalogSync
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopAccessObserver
import com.nadim.bikepart.sync.ShopAccessSubscription
import com.nadim.bikepart.sync.StockSync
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

/** Opens a handle to the current storage generation. The caller owns that handle. */
internal class ShopOpener @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun open(name: String): Shop = Shop.open(context, name)
}

internal fun interface OnlineCheckout {
    suspend fun submit(shop: Shop, cartId: String, version: Long, cash: String,
        actorUid: String, actorCurrent: () -> Boolean): Sale
}

internal interface ShopSession {
    val databaseName: String get() = "shop.db"
    fun onlineCheckout(): OnlineCheckout? = stockSync()?.let { OnlineCheckout(it::checkoutOnline) }
    fun roomCatalogSync(): RoomCatalogSync?
    fun stockSync(): StockSync?
    fun privateProductPhotoSync(): PrivateProductPhotoSync?
    fun observeShopAccess(update: (ShopAccess) -> Unit): ShopAccessSubscription
}

internal class DefaultShopSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sharedShop: SharedShop,
    private val auth: FirebaseAuth,
    private val offlineDevice: Provider<OfflineCheckoutDevice>,
    private val driveTransport: DriveTransportFactory,
) : ShopSession {
    override fun roomCatalogSync(): RoomCatalogSync =
        RoomCatalogSync(sharedShop.shop(), auth, adoptPristineDataset = true)

    private val stockSync by lazy { StockSync(sharedShop.shop(), auth, offlineDevice = offlineDevice.get()) }

    override fun stockSync(): StockSync = stockSync

    override fun privateProductPhotoSync(): PrivateProductPhotoSync =
        PrivateProductPhotoSync(sharedShop.shop(), auth, { uid, active ->
            val account = auth.currentUser?.takeIf { it.uid == uid }?.email
            if (account == null || !active()) null else {
                val client = Identity.getAuthorizationClient(context)
                val result = client.authorize(privatePhotoAuthorization(account)).awaitResult()
                result.accessToken?.takeIf { !result.hasResolution() && active() }?.let { token ->
                    driveTransport.forProductPhotos(token) { check(active()) }
                }
            }
        })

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
