package com.nadim.bikepart

import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.shop.StockHistoryCursor
import com.nadim.bikepart.shop.StockHistoryPage
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

internal class StockHistoryReader(
    private val activeShop: StateFlow<Shop?>,
    private val access: StateFlow<ShopAccess>,
) {
    // Compose keys its page cursors to the open handle even when a restore keeps the dataset ID.
    val shopGeneration: StateFlow<Any?> = activeShop

    fun arrivals(productId: String, before: StockHistoryCursor? = null) =
        observe { it.observeArrivalHistory(productId, before) }

    fun corrections(productId: String, before: StockHistoryCursor? = null) =
        observe { it.observeCorrectionHistory(productId, before) }

    private fun <T> observe(query: (Shop) -> Flow<StockHistoryPage<T>>): Flow<StockHistoryPage<T>?> =
        observeShopHistory(activeShop, access, { it.role == ShopRole.Admin }, query)
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> observeShopHistory(
    activeShop: StateFlow<Shop?>,
    access: StateFlow<ShopAccess>,
    allowed: (ShopMembership) -> Boolean,
    query: (Shop) -> Flow<T>,
): Flow<T?> =
    combine(activeShop, access.map { it.uid to it.membership }.distinctUntilChanged()) { shop, account ->
        shop to account
    }.flatMapLatest { (shop, account) ->
        flow<T?> {
            emit(null)
            val (uid, member) = account
            if (shop == null || member == null || member.uid != uid || !allowed(member)) return@flow
            emitAll(query(shop).map { page ->
                val current = access.value
                if (shop === activeShop.value && current.uid == uid && current.membership == member) page else null
            })
        }.catch { error ->
            if (error is ShopReplaced || shop !== activeShop.value) emit(null) else throw error
        }
    }.distinctUntilChanged()
