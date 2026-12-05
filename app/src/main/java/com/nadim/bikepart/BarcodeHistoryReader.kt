package com.nadim.bikepart

import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.ui.scanner.ScanPurpose
import com.nadim.bikepart.ui.scanner.canScan
import kotlinx.coroutines.flow.StateFlow

internal class BarcodeHistoryReader(
    private val activeShop: StateFlow<Shop?>,
    private val access: StateFlow<ShopAccess>,
) {
    val shopGeneration: StateFlow<Any?> = activeShop

    fun assignments(code: String, purpose: ScanPurpose, after: Long) =
        observeShopHistory(activeShop, access, { it.canScan(purpose) }) { shop ->
            shop.observeBarcodeHistory(code, after)
        }
}
