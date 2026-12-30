package com.nadim.bikepart

import android.content.Context
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.PrimaryLocalAuthorityRow
import com.nadim.bikepart.sync.*
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/** Test-only grant for exercising Room, not a replacement for verified enrollment. */
internal suspend fun bindSyntheticPrimary(shop: Shop, context: Context, name: String,
    epoch: String = UUID.randomUUID().toString()): Pair<PrimaryCheckoutScope, PrimaryCheckoutDeviceSigner> {
    val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    val signer = PrimaryCheckoutDeviceSigner(PrimaryCheckoutPublicKey.from(key.public), key.private)
    val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), epoch, 0L)
    val db = Shop.openDatabase(context, name)
    try {
        db.dao().putPrimaryAuthority(PrimaryLocalAuthorityRow(projectId = scope.projectId, shopId = scope.shopId,
            datasetId = scope.datasetId, liveEpoch = scope.liveEpoch, checkoutFence = scope.checkoutFence,
            authorityEpoch = 1L, installationId = signer.publicIdentity.installationId))
    } finally { db.close() }
    return scope to signer
}

/** A deterministic synthetic page exercises the same bounded projection as the verified client. */
internal suspend fun applySyntheticPrimaryStock(shop: Shop, epoch: String, product: String, quantity: Long, sequence: Long = 1): Long {
    val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), epoch, 0)
    val operation = UUID.randomUUID().toString()
    return shop.applyPrimaryProjectionPage(PrimaryProjectionPage(scope, 1, sequence - 1, sequence, sequence,
        listOf(PrimaryProjectionEvent(sequence, operation, listOf(product))),
        listOf(PrimaryStockProjection(product, scope, 1, sequence, quantity, operation)))) { true }
}
