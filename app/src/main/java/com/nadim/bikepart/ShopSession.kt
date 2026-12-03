package com.nadim.bikepart

import android.content.Context
import com.google.android.gms.auth.api.identity.Identity
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.shop.DriveTransportFactory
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
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider

/** Opens a handle to the current storage generation. The caller owns that handle. */
internal class ShopOpener @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun open(): Shop = Shop.open(context)
}

internal interface ShopSession {
    suspend fun openShop(): Shop
    fun roomCatalogSync(): RoomCatalogSync?
    fun stockSync(): StockSync?
    fun privateProductPhotoSync(): PrivateProductPhotoSync?
    fun observeShopAccess(update: (ShopAccess) -> Unit): ShopAccessSubscription
}

internal class DefaultShopSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val opener: ShopOpener,
    private val sharedShop: SharedShop,
    private val auth: FirebaseAuth,
    private val offlineDevice: Provider<OfflineCheckoutDevice>,
    private val driveTransport: DriveTransportFactory,
) : ShopSession {
    override suspend fun openShop(): Shop = opener.open()

    override fun roomCatalogSync(): RoomCatalogSync =
        RoomCatalogSync(sharedShop.shop(), auth, adoptPristineDataset = true)

    override fun stockSync(): StockSync =
        StockSync(sharedShop.shop(), auth, offlineDevice = offlineDevice.get())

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
