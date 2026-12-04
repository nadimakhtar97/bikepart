package com.nadim.bikepart

import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owns the shared Room handle. Its identity changes whenever storage is replaced. */
@Singleton
internal class ShopRepository @Inject constructor(
    private val session: ShopSession,
    private val opener: ShopOpener,
    private val connectivity: ValidatedConnectivity,
    private val offlineDevice: Provider<OfflineCheckoutDevice>,
) {
    private val storageMutex = Mutex()
    private val _activeShop = MutableStateFlow<Shop?>(null)
    val activeShop = _activeShop.asStateFlow()
    private val _openFailure = MutableStateFlow<Exception?>(null)
    val openFailure = _openFailure.asStateFlow()
    val validatedConnectivity = connectivity.changes
    private var openedName: String? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val generationObserver = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        activeShop.flatMapLatest { it?.storageChanges ?: emptyFlow() }.collect {
            while (true) {
                try {
                    currentShop()
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    delay(30_000)
                }
            }
        }
    }

    /**
     * Returns a borrowed handle. Callers must leave it open and stop using it after replacement.
     * Shop transactions check the storage generation. Remote callers also use [isCurrent]
     * when starting a submission and when applying its outcome.
     */
    suspend fun currentShop(): Shop = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val name = session.databaseName
            val previous = activeShop.value
            if (previous != null && openedName == name && isCurrent(previous)) return@withLock previous

            // Finish publishing a replacement even if the caller leaves during the open.
            withContext(NonCancellable) {
                _activeShop.value = null
                previous?.close()
                try {
                    opener.open(name).also {
                        openedName = name
                        _openFailure.value = null
                        _activeShop.value = it
                    }
                } catch (error: Exception) {
                    _openFailure.value = error
                    throw error
                }
            }
        }
    }

    fun isCurrent(shop: Shop): Boolean {
        if (activeShop.value !== shop) return false
        return try {
            shop.checkActive()
            activeShop.value === shop
        } catch (_: ShopReplaced) {
            false
        }
    }

    /** Every SDK submission checks the borrowed Room handle and the caller's access again. */
    suspend fun <T> withRemoteSubmissions(
        shop: Shop,
        isCurrent: () -> Boolean,
        block: suspend () -> T,
    ): T = shop.withRemoteSubmissions({
        if (!this.isCurrent(shop) || !isCurrent()) throw CancellationException("Shop sync session changed")
    }, block)

    suspend fun checkout(
        shop: Shop,
        cartId: String,
        expectedVersion: Long,
        cash: String,
        actorUid: String,
        actorCurrent: () -> Boolean,
    ): Sale {
        shop.checkActive()
        check(isCurrent(shop) && actorCurrent()) { "Checkout session changed" }
        val online = connectivity.isValidated()
        val checkout = session.onlineCheckout()
        return when {
            checkout == null -> shop.checkoutNew(cartId, expectedVersion, cash)
            online -> withRemoteSubmissions(shop, actorCurrent) {
                checkout.submit(shop, cartId, expectedVersion, cash, actorUid) {
                    isCurrent(shop) && actorCurrent()
                }
            }
            else -> shop.checkoutOffline(cartId, expectedVersion, cash, offlineDevice.get().designationId, actorUid)
        }
    }

    suspend fun close() {
        generationObserver.cancelAndJoin()
        storageMutex.withLock {
            val opened = _activeShop.value
            _activeShop.value = null
            opened?.close()
        }
    }
}
