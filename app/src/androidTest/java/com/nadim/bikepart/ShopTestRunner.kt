package com.nadim.bikepart

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.PrivateProductPhotoSync
import com.nadim.bikepart.sync.RoomCatalogSync
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopAccessSubscription
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole

class ShopTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(javaClass.classLoader!!, TestShopApplication::class.java.name, context)
}

/** Local workflow tests exercise an Admin session without signing in to a live Firebase project. */
class TestShopApplication : ShopApplication() {
    internal var catalogReceiver: RoomCatalogSync? = null
    internal var photoReceiver: PrivateProductPhotoSync? = null
    internal var testShopName = "shop.db"

    internal override val shopSessionOverride: ShopSession = object : ShopSession {
        override suspend fun openShop() = Shop.open(this@TestShopApplication, testShopName)
        override fun roomCatalogSync() = catalogReceiver
        override fun stockSync() = null
        override fun privateProductPhotoSync() = photoReceiver
        override fun observeShopAccess(update: (ShopAccess) -> Unit) = observeTestAccess(update)
    }

    private val listeners = mutableSetOf<(ShopAccess) -> Unit>()
    private var current = adminAccess

    private fun observeTestAccess(update: (ShopAccess) -> Unit): ShopAccessSubscription {
        listeners.add(update)
        update(current)
        return object : ShopAccessSubscription {
            override fun refresh() = update(current)
            override fun close() { listeners.remove(update) }
        }
    }

    internal fun setTestAccess(access: ShopAccess = adminAccess) {
        current = access
        listeners.toList().forEach { it(access) }
    }

    companion object {
        private val adminAccess = ShopAccess("test-admin", ShopMembership("test-admin", ShopRole.Admin, emptySet()), ShopAccess.Status.Verified)
    }
}
