package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.PrimaryLocalAuthorityRow
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.sync.PrimaryAuthorityStatus
import com.nadim.bikepart.sync.PrimaryCheckoutDeviceSigner
import com.nadim.bikepart.sync.PrimaryCheckoutPublicKey
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.SecondaryCheckoutCart
import com.nadim.bikepart.sync.SecondaryCheckoutClient
import com.nadim.bikepart.sync.PrimaryCheckoutTransport
import com.nadim.bikepart.sync.SecondaryCheckoutSummary
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimaryCheckoutLedgerTest {
    private val owner = ShopMembership("owner", ShopRole.Owner, emptySet())
    private val staff = ShopMembership("staff", ShopRole.Staff, emptySet())

    private fun signer(): PrimaryCheckoutDeviceSigner {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        return PrimaryCheckoutDeviceSigner(PrimaryCheckoutPublicKey.from(keys.public), keys.private)
    }

    private suspend fun bind(shop: Shop, context: Context, name: String, device: PrimaryCheckoutDeviceSigner): PrimaryCheckoutScope {
        val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
        // Ledger-only synthetic fixture, not the real empty-shop activation path.
        val db = Shop.openDatabase(context, name)
        try {
            db.dao().putPrimaryAuthority(PrimaryLocalAuthorityRow(projectId = scope.projectId, shopId = scope.shopId,
                datasetId = scope.datasetId, liveEpoch = scope.liveEpoch, checkoutFence = scope.checkoutFence,
                authorityEpoch = 1L, installationId = device.publicIdentity.installationId))
        } finally { db.close() }
        return scope
    }

    @Test fun fullVerifiedStockCanBeSoldWithoutAllocationAndRetrySurvivesReopen() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic pad", shop.snapshot().categories.first().id, "", "10", "80")
            val device = signer()
            val scope = bind(shop, context, name, device)
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0, "", mapOf(product to "10"))
            val sale = shop.checkoutAsPrimary(scope, device, owner, cart, version, "800") { true }
            assertEquals(cart, sale.id)
            assertEquals(0L, shop.snapshot().products.single { it.id == product }.quantity)
            assertTrue(shop.snapshot().offlineStockAllocations.isEmpty())
            assertTrue(shop.stockSyncOutbox().isEmpty()) // legacy route must not also upload.
            val row = shop.pendingPrimaryLedger().single()
            assertEquals(1L, row.sequence)
            assertEquals(cart, row.operationId)
            assertEquals(owner.uid, row.actorUid)
            assertTrue(row.signature.isNotBlank())
            Shop.open(context, name).use { reopened ->
                assertEquals(sale.id, reopened.checkoutAsPrimary(scope, device, owner, cart, version, "800") { true }.id)
                assertEquals(row, reopened.pendingPrimaryLedger().single())
                assertEquals(1, reopened.salesForTest().size)
                assertTrue(runCatching {
                    reopened.checkoutAsPrimary(scope, signer(), owner, cart, version, "800") { true }
                }.isFailure)
                // An old or out-of-order acknowledgement must leave the journal intact.
                assertTrue(!reopened.acknowledgePrimaryLedger(scope, 1L, 2L, cart, row.payloadSha256))
                assertTrue(!reopened.acknowledgePrimaryLedger(scope, 1L, 1L, cart, "0".repeat(64)))
                assertEquals(1, reopened.pendingPrimaryLedger().size)
                assertTrue(reopened.acknowledgePrimaryLedger(scope, 1L, 1L, cart, row.payloadSha256))
                assertTrue(reopened.pendingPrimaryLedger().isEmpty())
                assertEquals(1, reopened.salesForTest().size)
            }
        }
    }

    @Test fun twoCompetingPrimaryCartsCannotSellLastPieceAndLegacyPathIsBlocked() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Last part", shop.snapshot().categories.first().id, "", "1", "80")
            val device = signer()
            val scope = bind(shop, context, name, device)
            val a = shop.createCart(); val b = shop.createCart()
            val av = shop.saveCart(a, 0, "", mapOf(product to "1"))
            val bv = shop.saveCart(b, 0, "", mapOf(product to "1"))
            assertTrue(runCatching { shop.checkoutNew(a, av, "80", owner.uid) }.isFailure)
            assertTrue(runCatching { shop.prepareOnlineCheckout(a, av, "80", owner.uid) }.isFailure)
            assertTrue(runCatching { shop.checkoutAsPrimary(scope, device, staff, a, av, "80") { true } }.isFailure)
            assertTrue(runCatching { shop.checkoutAsPrimary(scope, device, owner, a, av, "80") { false } }.isFailure)
            val outcomes = coroutineScope {
                listOf(async { runCatching { shop.checkoutAsPrimary(scope, device, owner, a, av, "80") { true } } },
                    async { runCatching { shop.checkoutAsPrimary(scope, device, owner, b, bv, "80") { true } } }).map { it.await() }
            }
            assertEquals(1, outcomes.count { it.isSuccess })
            assertEquals(1, shop.salesForTest().size)
            assertEquals(1, shop.pendingPrimaryLedger().size)
            assertEquals(0L, shop.snapshot().products.single { it.id == product }.quantity)
        }
    }

    @Test fun ledgerInsertFailureRollsBackReceiptStockCartAndSequence() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic rollback", shop.snapshot().categories.first().id, "", "2", "80")
            val device = signer()
            val scope = bind(shop, context, name, device)
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0, "", mapOf(product to "1"))
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
                db.execSQL("CREATE TRIGGER reject_primary_ledger BEFORE INSERT ON primary_stock_ledger BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END")
            }
            val before = shop.snapshot()
            assertTrue(runCatching { shop.checkoutAsPrimary(scope, device, owner, cart, version, "80") { true } }.isFailure)
            assertEquals(before, shop.snapshot())
            assertNull(shop.receipt(cart))
            assertTrue(shop.pendingPrimaryLedger().isEmpty())
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
                db.execSQL("DROP TRIGGER reject_primary_ledger")
            }
            shop.checkoutAsPrimary(scope, device, owner, cart, version, "80") { true }
            assertEquals(1L, shop.pendingPrimaryLedger().single().sequence)
            assertEquals(1L, shop.snapshot().products.single { it.id == product }.quantity)
        }
    }


    @Test fun remoteLegacyStockHistoryCannotCreatePrimaryStockAndBackupNeverCopiesAuthority() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic stock", shop.snapshot().categories.first().id, "", "10", "80")
            val device = signer()
            val scope = bind(shop, context, name, device)
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0, "", mapOf(product to "2"))
            shop.checkoutAsPrimary(scope, device, owner, cart, version, "160") { true }
            assertTrue(!shop.applyConfirmedStock(scope.datasetId, product, 10L, 0L, "old-confirmation"))
            val accepted = shop.applyConfirmedStockOperation(scope.datasetId, UUID.randomUUID().toString(), owner.uid,
                "arrival", product, """{"quantity":1,"recordedAt":0,"unitCostRupees":0}""", 8L, 9L)
            assertTrue("Old arrival must not mutate primary ledger", !accepted)
            assertEquals(8L, shop.snapshot().products.single { it.id == product }.quantity)
            assertTrue(runCatching { shop.receiveStock(UUID.randomUUID().toString(), product, "1", "5", actorUid = owner.uid) }.isFailure)
            assertTrue(runCatching { shop.createProduct("Unjournaled stock", shop.snapshot().categories.first().id, "", "1", "80") }.isFailure)
            val directory = java.io.File(context.cacheDir, "primary-backup-${UUID.randomUUID()}")
            try {
                val contents = LocalBackup.read(context, shop.captureLocalBackup(directory).file)
                assertEquals(1, contents.tables.getValue("sales").records.size)
                assertTrue("Authority and signatures must be excluded from portable backup",
                    "primary_local_authority" !in contents.tables && "primary_stock_ledger" !in contents.tables)
            } finally {
                directory.deleteRecursively()
            }
        }
    }


    @Test fun fullLongAmountsAreCanonicalDecimalStringsInNewSignedPayload() = runBlocking {
        withShop { shop, context, name ->
            val max = Long.MAX_VALUE.toString()
            val product = shop.createProduct("Exact amount", shop.snapshot().categories.first().id, "", "1", max)
            val device = signer()
            val scope = bind(shop, context, name, device)
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0, "", mapOf(product to "1"))
            assertEquals(Long.MAX_VALUE, shop.checkoutAsPrimary(scope, device, owner, cart, version, max) { true }.cashRupees)
            val row = shop.pendingPrimaryLedger().single()
            val payload = org.json.JSONObject(row.payload)
            assertEquals(max, payload.get("cashRupees"))
            assertEquals(max, payload.get("totalRupees"))
            assertEquals(max, payload.getJSONArray("lines").getJSONObject(0).get("quotedPriceRupees"))
            assertEquals("1", payload.getJSONArray("lines").getJSONObject(0).get("quantity"))
            assertEquals(LocalBackup.hash(row.payload.encodeToByteArray()), row.payloadSha256)
        }
    }

    @Test fun verifiedAuthorityDenialPersistsAcrossReopenAndNeverFallsBackToLegacy() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic block", shop.snapshot().categories.first().id, "", "2", "80")
            val device = signer()
            val scope = bind(shop, context, name, device)
            val first = shop.createCart()
            val v1 = shop.saveCart(first, 0, "", mapOf(product to "1"))
            shop.checkoutAsPrimary(scope, device, owner, first, v1, "80") { true }
            val second = shop.createCart()
            val v2 = shop.saveCart(second, 0, "", mapOf(product to "1"))
            assertTrue(shop.blockLocalPrimaryAuthority(scope, 1L))
            Shop.open(context, name).use { reopened ->
                assertTrue(runCatching { reopened.checkoutAsPrimary(scope, device, owner, second, v2, "80") { true } }.isFailure)
                assertTrue(runCatching { reopened.checkoutNew(second, v2, "80", owner.uid) }.isFailure)
                assertTrue(runCatching { reopened.acceptVerifiedPrimaryAuthority(scope,
                    PrimaryAuthorityStatus("active", device.publicIdentity.installationId, 1L, 0L), device) }.isFailure)
                assertEquals(1, reopened.pendingPrimaryLedger().size)
                assertEquals(1, reopened.salesForTest().size)
                assertEquals(1L, reopened.snapshot().products.single { it.id == product }.quantity)
            }
        }
    }

    @Test fun primaryStockMovementsShareSaleSequenceAndPreserveRolePermissions() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic movement", shop.snapshot().categories.first().id, "", "10", "80")
            val device = signer()
            val scope = bind(shop, context, name, device)
            val authorized = owner.copy(permissions = setOf(ShopPermission.ReceiveStock, ShopPermission.CorrectStock))
            val arrival = UUID.randomUUID().toString()
            val correction = UUID.randomUUID().toString()
            assertTrue(runCatching { shop.receiveStockAsPrimary(scope, device, owner, arrival, product, "3", "20") { true } }.isFailure)
            shop.receiveStockAsPrimary(scope, device, authorized, arrival, product, "3", "20") { true }
            shop.receiveStockAsPrimary(scope, device, authorized, arrival, product, "3", "20") { true }
            assertEquals(13L, shop.snapshot().products.single().quantity)
            val arrivalWire = org.json.JSONObject(shop.pendingPrimaryLedger().single().payload)
            assertEquals("3", arrivalWire.getString("quantity"))
            assertTrue(!arrivalWire.has("unitCostRupees"))
            assertTrue(runCatching { shop.correctStockAsPrimary(scope, device, owner, correction, product,
                CorrectionKind.Damage, "2", "Synthetic damage") { true } }.isFailure)
            shop.correctStockAsPrimary(scope, device, authorized, correction, product,
                CorrectionKind.Damage, "2", "Synthetic damage") { true }
            shop.correctStockAsPrimary(scope, device, authorized, correction, product,
                CorrectionKind.Damage, "2", "Synthetic damage") { true }
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0L, "", mapOf(product to "1"))
            shop.checkoutAsPrimary(scope, device, authorized, cart, version, "80") { true }
            val journal = shop.pendingPrimaryLedger()
            assertEquals(listOf("arrival", "correction", "sale"), journal.map { it.kind })
            assertEquals(listOf(1L, 2L, 3L), journal.map { it.sequence })
            assertEquals(10L, shop.snapshot().products.single().quantity)
            assertTrue(shop.stockSyncOutbox().isEmpty())
            assertTrue(runCatching { shop.receiveStockAsPrimary(scope, device, authorized, arrival, product, "4", "20") { true } }.isFailure)
        }
    }

    @Test fun primaryCorrectionAndSaleCompeteForLastPieceAndOnlyOneCommits() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic last", shop.snapshot().categories.first().id, "", "1", "80")
            val device = signer()
            val scope = bind(shop, context, name, device)
            val authorized = owner.copy(permissions = setOf(ShopPermission.CorrectStock))
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0L, "", mapOf(product to "1"))
            val outcomes = coroutineScope {
                listOf(async { runCatching { shop.checkoutAsPrimary(scope, device, authorized, cart, version, "80") { true } } },
                    async { runCatching { shop.correctStockAsPrimary(scope, device, authorized, UUID.randomUUID().toString(), product,
                        CorrectionKind.Damage, "1", "Synthetic damage") { true } } }).map { it.await() }
            }
            assertEquals(1, outcomes.count { it.isSuccess })
            assertEquals(1, shop.pendingPrimaryLedger().size)
            assertEquals(0L, shop.snapshot().products.single().quantity)
        }
    }

    @Test fun primaryArrivalCapturesOnlyAuthorizedPriceMetadataAndPrivateAdminCost() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic cost", shop.snapshot().categories.first().id, "", "10", "80")
            val device = signer()
            val scope = bind(shop, context, name, device)
            val admin = ShopMembership("admin", ShopRole.Admin, emptySet())
            val receivingStaff = staff.copy(permissions = setOf(ShopPermission.ReceiveStock))
            val arrival = UUID.randomUUID().toString()
            assertTrue(runCatching { shop.receiveStockAsPrimary(scope, device, receivingStaff, arrival, product,
                "2", "30", "90") { true } }.isFailure)
            assertEquals(10L, shop.snapshot().products.single().quantity)
            shop.receiveStockAsPrimary(scope, device, admin, arrival, product, "2", "30", "90") { true }
            val productAfter = shop.snapshot().products.single()
            assertEquals(12L, productAfter.quantity)
            assertEquals(90L, productAfter.priceRupees)
            assertEquals(30L, productAfter.buyingPriceRupees)
            val wire = org.json.JSONObject(shop.pendingPrimaryLedger().single().payload)
            assertEquals("30", wire.getString("unitCostRupees"))
            val db = Shop.openDatabase(context, name)
            try {
                val capture = requireNotNull(db.dao().liveSyncOperation(arrival))
                val changes = org.json.JSONObject(capture.payloadJson).getJSONArray("changes")
                assertEquals(2, changes.length())
                assertEquals("products-$product", changes.getJSONObject(0).getString("recordKey"))
                assertEquals("90", changes.getJSONObject(0).getJSONObject("fields").getString("priceRupees"))
                assertEquals("productCosts-$product", changes.getJSONObject(1).getString("recordKey"))
                assertEquals("30", changes.getJSONObject(1).getJSONObject("fields").getString("buyingPrice"))
                assertEquals("private", changes.getJSONObject(1).getString("audience"))
            } finally { db.close() }
            shop.receiveStockAsPrimary(scope, device, receivingStaff, UUID.randomUUID().toString(), product, "1", "40") { true }
            assertEquals(13L, shop.snapshot().products.single().quantity)
            assertTrue(!org.json.JSONObject(shop.pendingPrimaryLedger().last().payload).has("unitCostRupees"))
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0L, "", mapOf(product to "1"))
            assertTrue(runCatching { shop.checkoutAsPrimary(scope, device, receivingStaff, cart, version, "90") { true } }.isFailure)
            assertEquals(13L, shop.snapshot().products.single().quantity)
            assertTrue(shop.stockSyncOutbox().isEmpty())
        }
    }

    @Test fun emptyPrimaryCanOpenProductAndSellBeforeAnyCloudPublication() = runBlocking {
        withShop { shop, _, _ ->
            val device = signer()
            val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
            shop.acceptVerifiedPrimaryAuthority(scope, PrimaryAuthorityStatus("active", device.publicIdentity.installationId, 1L, 0L), device)
            val member = owner.copy(permissions = setOf(ShopPermission.EditProducts))
            val category = shop.snapshot().categories.first().id
            val openingId = UUID.randomUUID().toString()
            assertTrue(runCatching { shop.createProductAsPrimary(scope, device, owner, openingId, "Synthetic opening", category,
                "", "10", "80") { true } }.isFailure)
            val product = shop.createProductAsPrimary(scope, device, member, openingId, "Synthetic opening", category,
                "", "10", "80") { true }
            assertEquals(product, shop.createProductAsPrimary(scope, device, member, openingId, "Synthetic opening", category,
                "", "10", "80") { true })
            assertTrue(runCatching { shop.createProductAsPrimary(scope, device, member, openingId, "Synthetic opening", category,
                "", "11", "80") { true } }.isFailure)
            assertTrue(runCatching { shop.createProductAsPrimary(scope, device, member, UUID.randomUUID().toString(), "x".repeat(4097),
                category, "", "10", "80") { true } }.isFailure)
            assertEquals(1, shop.pendingPrimaryLedger().size)
            assertEquals("catalog-stock", shop.pendingPrimaryLedger().single().kind)
            assertEquals(10L, shop.snapshot().products.single().quantity)
            assertEquals(10L, shop.openingHistory(product).single().quantity)
            assertTrue(runCatching { shop.createProduct("Legacy opening", category, "", "1", "80") }.isFailure)
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0L, "", mapOf(product to "3"))
            shop.checkoutAsPrimary(scope, device, member, cart, version, "240") { true }
            assertEquals(7L, shop.snapshot().products.single().quantity)
            assertEquals(listOf("catalog-stock", "sale"), shop.pendingPrimaryLedger().map { it.kind })
            assertEquals(listOf(1L, 2L), shop.pendingPrimaryLedger().map { it.sequence })
            assertTrue(shop.stockSyncOutbox().isEmpty())
        }
    }

    @Test fun primaryDeleteRestoreAndArchiveAreOrderedAndKeepPhysicalStock() = runBlocking {
        withShop { shop, _, _ ->
            val device = signer()
            val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
            shop.acceptVerifiedPrimaryAuthority(scope, PrimaryAuthorityStatus("active", device.publicIdentity.installationId, 1L, 0L), device)
            val member = owner.copy(permissions = setOf(ShopPermission.EditProducts, ShopPermission.CorrectStock))
            val category = shop.snapshot().categories.first().id
            val product = shop.createProductAsPrimary(scope, device, member, UUID.randomUUID().toString(), "Synthetic lifecycle",
                category, "", "2", "80") { true }
            assertTrue(runCatching { shop.archiveProductAsPrimary(scope, device, member, UUID.randomUUID().toString(), product) { true } }.isFailure)
            val deletion = UUID.randomUUID().toString()
            shop.deleteProductAsPrimary(scope, device, member, deletion, product) { true }
            shop.deleteProductAsPrimary(scope, device, member, deletion, product) { true }
            assertTrue(shop.snapshot().products.single().deleted)
            assertEquals(2L, shop.snapshot().products.single().quantity)
            val restore = UUID.randomUUID().toString()
            assertTrue(runCatching { shop.restoreProductAsPrimary(scope, device, member, restore, product) { true } }.isFailure)
            shop.restoreProductAsPrimary(scope, device, member.copy(role = ShopRole.Admin), restore, product) { true }
            assertTrue(!shop.snapshot().products.single().deleted)
            assertEquals(2L, shop.snapshot().products.single().quantity)
            shop.correctStockAsPrimary(scope, device, member, UUID.randomUUID().toString(), product, CorrectionKind.PhysicalCount,
                "0", "Synthetic count") { true }
            shop.archiveProductAsPrimary(scope, device, member, UUID.randomUUID().toString(), product) { true }
            assertTrue(shop.snapshot().products.single().archived)
            assertEquals(0L, shop.snapshot().products.single().quantity)
            assertEquals(listOf("catalog-stock", "catalog-stock", "catalog-stock", "correction", "catalog-stock"),
                shop.pendingPrimaryLedger().map { it.kind })
            assertEquals(listOf(1L, 2L, 3L, 4L, 5L), shop.pendingPrimaryLedger().map { it.sequence })
        }
    }

    @Test fun alreadySoldDraftClosesOnlyWithVerifiedTerminalAndNeverCreatesForeignReceipt() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic", shop.snapshot().categories.first().id, "", "5", "25")
            val device = signer()
            val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(),
                UUID.randomUUID().toString(), 0L)
            val status = PrimaryAuthorityStatus("active", signer().publicIdentity.installationId, 1L, 0L)
            val cart = shop.createDailyDraft()
            val version = shop.saveCart(cart, 0, "", mapOf(product to "2"))
            val id = UUID.randomUUID().toString()
            val request = shop.captureSecondaryCheckoutRequest(scope, status, device, owner, id, cart, version, "100") { true }
            fun result(state: String) = JSONObject().put("requestId", id).put("cartId", cart)
                .put("state", state).put("authorityEpoch", 1L).put("payloadSha256", request.payloadSha256)
            val pending = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ -> result("pending") })
            shop.submitSecondaryCheckoutRequest(id, pending, device, owner) { true }
            val missing = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                result("rejected").put("rejectionReason", "cart-already-sold")
            })
            assertTrue(runCatching { shop.refreshSecondaryCheckoutRequest(id, missing, device, owner) { true } }.isFailure)
            assertEquals("pending", shop.secondaryCheckoutRequest(id)?.state)
            assertTrue(runCatching { shop.discardCart(cart, version) }.isFailure)
            val confirmed = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                result("rejected").put("rejectionReason", "cart-already-sold").put("terminal",
                    JSONObject().put("saleId", cart).put("sequence", 1L).put("payloadSha256", "a".repeat(64)))
            })
            val rejected = shop.refreshSecondaryCheckoutRequest(id, confirmed, device, owner) { true }
            assertEquals("rejected", rejected.state)
            assertTrue(runCatching { shop.discardCart(cart, version) }.isFailure)
            Shop.open(context, name).use { reopened ->
                assertTrue(runCatching { reopened.closeSecondaryAlreadySoldCart(id, scope, signer(), owner) { true } }.isFailure)
                assertTrue(runCatching { reopened.closeSecondaryAlreadySoldCart(id, scope, device, owner) { false } }.isFailure)
                assertEquals("terminal-closed", reopened.closeSecondaryAlreadySoldCart(id, scope, device, owner) { true }.state)
                assertEquals("terminal-closed", reopened.closeSecondaryAlreadySoldCart(id, scope, device, owner) { true }.state)
                assertTrue(reopened.snapshot().carts.none { it.id == cart })
                assertTrue(reopened.salesForTest().isEmpty())
                assertEquals(5L, reopened.snapshot().products.single().quantity)
            }
        }
    }

    @Test fun unknownLostCartClosesOnlyAfterExactReviewWithoutReceiptOrStockChange() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic count", shop.snapshot().categories.first().id, "", "5", "25")
            val device = signer()
            val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(),
                UUID.randomUUID().toString(), 0L)
            val status = PrimaryAuthorityStatus("active", signer().publicIdentity.installationId, 1L, 0L)
            val cart = shop.createDailyDraft()
            val version = shop.saveCart(cart, 0, "", mapOf(product to "2"))
            val id = UUID.randomUUID().toString()
            val request = shop.captureSecondaryCheckoutRequest(scope, status, device, owner, id, cart, version, "100") { true }
            fun result(state: String) = JSONObject().put("requestId", id).put("cartId", cart)
                .put("state", state).put("authorityEpoch", 1L).put("payloadSha256", request.payloadSha256)
            val pending = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ -> result("pending") })
            shop.submitSecondaryCheckoutRequest(id, pending, device, owner) { true }
            val unknown = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                result("rejected").put("rejectionReason", "primary-lost-review")
            })
            val rejected = shop.recoverHistoricalCheckoutRequest(id, 2L, unknown, device, owner, current = { true })
            assertEquals("rejected", rejected.state)
            assertTrue(runCatching { shop.discardCart(cart, version) }.isFailure)
            val exact = unknown.historicalStatus(device, rejected.summary())
            Shop.open(context, name).use { reopened ->
                assertTrue(runCatching { reopened.closeLostReviewedSecondaryCart(id, scope, signer(), owner, exact) { true } }.isFailure)
                assertTrue(runCatching { reopened.closeLostReviewedSecondaryCart(id, scope, device, owner, exact) { false } }.isFailure)
                val wrong = exact.copy(summary = exact.summary.copy(payloadSha256 = "a".repeat(64)))
                assertTrue(runCatching { reopened.closeLostReviewedSecondaryCart(id, scope, device, owner, wrong) { true } }.isFailure)
                assertEquals("terminal-closed", reopened.closeLostReviewedSecondaryCart(id, scope, device, owner, exact) { true }.state)
                assertEquals("terminal-closed", reopened.closeLostReviewedSecondaryCart(id, scope, device, owner, exact) { true }.state)
                assertTrue(reopened.snapshot().carts.none { it.id == cart })
                assertTrue(reopened.salesForTest().isEmpty())
                assertTrue(reopened.customerContactOutbox().isEmpty())
                assertEquals(5L, reopened.snapshot().products.single().quantity)
            }
        }
    }

    @Test fun secondaryIntentSurvivesReopenAndFreezesDraftUntilVerifiedCancellation() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic part", shop.snapshot().categories.first().id, "", "5", "25")
            val device = signer()
            val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
            val status = PrimaryAuthorityStatus("active", signer().publicIdentity.installationId, 1L, 0L)
            val cart = shop.createDailyDraft()
            val version = shop.saveCart(cart, 0L, "Customer", mapOf(product to "2"))
            val id = UUID.randomUUID().toString()
            val row = shop.captureSecondaryCheckoutRequest(scope, status, device, owner, id, cart, version, "100") { true }
            assertEquals("unsent", row.state)
            assertEquals(row, shop.captureSecondaryCheckoutRequest(scope, status, device, owner, id, cart, version, "100") { true })
            assertTrue(runCatching { shop.captureSecondaryCheckoutRequest(scope, status, device, owner, UUID.randomUUID().toString(),
                cart, version, "100") { true } }.isFailure)
            assertTrue(runCatching { shop.saveCart(cart, version, "Modified", mapOf(product to "1")) }.isFailure)
            assertTrue(runCatching { shop.discardCart(cart, version) }.isFailure)
            assertTrue(runCatching { shop.checkout(cart, version, "100") }.isFailure)
            assertEquals(5L, shop.snapshot().products.single().quantity)
            shop.setSellingPrice(product, "30")
            assertEquals(25L, SecondaryCheckoutCart.read(row.payload).lines.single().quotedPriceRupees)
            val lost = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ -> error("lost response") })
            assertTrue(runCatching { shop.submitSecondaryCheckoutRequest(row.requestId, lost, device, owner) { true } }.isFailure)
            val attempted = shop.secondaryCheckoutRequest(id)!!
            val directory = java.io.File(context.cacheDir, "secondary-backup-${UUID.randomUUID()}")
            try {
                val contents = LocalBackup.read(context, shop.captureLocalBackup(directory).file)
                assertTrue("Device-only requests must not be portable",
                    "secondary_checkout_requests" !in contents.tables.keys)
            } finally { directory.deleteRecursively() }
            assertEquals("submit-pending", attempted.state)
            assertEquals(row.payload, attempted.payload)
            assertTrue(runCatching { shop.cancelUnsentSecondaryCheckoutRequest(id, scope, device, owner) { true } }.isFailure)
            Shop.open(context, name).use { reopened ->
                assertEquals(attempted, reopened.secondaryCheckoutRequest(id))
                assertTrue(runCatching { reopened.saveCart(cart, version, "Modified", mapOf(product to "1")) }.isFailure)
                val reply = JSONObject().put("requestId", id).put("cartId", cart).put("state", "pending")
                    .put("authorityEpoch", 1L).put("payloadSha256", row.payloadSha256)
                val client = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, data ->
                    assertEquals(row.payload, data.getString("payload")); reply
                })
                assertEquals("pending", reopened.submitSecondaryCheckoutRequest(id, client, device, owner) { true }.state)
                assertTrue(runCatching { reopened.submitSecondaryCheckoutRequest(id, client, signer(), owner) { true } }.isFailure)
                assertTrue(runCatching { reopened.submitSecondaryCheckoutRequest(id, client, device, owner.copy(uid = "other")) { true } }.isFailure)
                var current = true
                val stale = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                    current = false
                    JSONObject(reply.toString()).put("state", "cancelled")
                })
                assertTrue(runCatching { reopened.cancelSecondaryCheckoutRequest(id, stale, device, owner) { current } }.isFailure)
                assertEquals("pending", reopened.secondaryCheckoutRequest(id)?.state)
                val cancelled = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                    JSONObject(reply.toString()).put("state", "cancelled")
                })
                val final = reopened.cancelSecondaryCheckoutRequest(id, cancelled, device, owner) { true }
                assertEquals("cancelled", final.state)
                assertTrue(reopened.saveCart(cart, version, "Modified", mapOf(product to "1")) > version)
                assertEquals(5L, reopened.snapshot().products.single().quantity)
                val newCart = reopened.createCart()
                val newVersion = reopened.saveCart(newCart, 0L, "", mapOf(product to "1"))
                val newRequest = reopened.captureSecondaryCheckoutRequest(scope, status, device, owner, UUID.randomUUID().toString(),
                    newCart, newVersion, "100") { true }
                assertEquals("cancelled", reopened.cancelUnsentSecondaryCheckoutRequest(newRequest.requestId, scope, device, owner) { true }.state)
                reopened.discardCart(newCart, newVersion)
            }
        }
    }

    @Test fun primaryClaimPersistsExactOriginalCashierAndNoStockMovement() = runBlocking {
        withShop { shop, context, name ->
            val device = signer()
            val scope = bind(shop, context, name, device)
            val secondary = signer()
            val product = UUID.randomUUID().toString()
            val cart = com.nadim.bikepart.sync.SecondaryCheckoutCart(UUID.randomUUID().toString(), 3L, 1L,
                UUID.randomUUID().toString(), "Secondary", "Customer", "", "", 10L,
                listOf(com.nadim.bikepart.sync.SecondaryCheckoutLine(product, 1L, 10L)))
            val body = cart.payload()
            val hash = com.nadim.bikepart.sync.secondaryPayloadHash(body)
            val summary = SecondaryCheckoutSummary(UUID.randomUUID().toString(), cart.cartId, "pending", 1L, hash)
            val client = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                JSONObject().put("requestId", summary.requestId).put("cartId", cart.cartId).put("state", "claimed")
                    .put("authorityEpoch", 1L).put("payloadSha256", hash).put("payload", body)
                    .put("cashierUid", "secondary-cashier").put("originInstallationId", secondary.publicIdentity.installationId)
            })
            val row = shop.claimSecondaryCheckoutRequest(summary, client, device, owner) { true }
            assertEquals("claimed", row.state)
            assertEquals("secondary-cashier", row.cashierUid)
            assertEquals(owner.uid, row.actorUid)
            assertEquals(row, shop.claimSecondaryCheckoutRequest(summary, client, device, owner) { true })
            assertTrue(shop.pendingPrimaryLedger().isEmpty())
            assertTrue(shop.salesForTest().isEmpty())
            Shop.open(context, name).use { reopened -> assertEquals(row, reopened.secondaryCheckoutRequest(summary.requestId)) }
        }
    }

    @Test fun twoClaimedRequestsCompeteForOnePieceOnlyOneReceiptAndDurableRejection() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Last synthetic piece", shop.snapshot().categories.first().id, "", "1", "25")
            val device = signer()
            val scope = bind(shop, context, name, device)
            suspend fun claim(cashier: String, cartId: String = UUID.randomUUID().toString()): String {
                val origin = signer().publicIdentity.installationId
                val cart = SecondaryCheckoutCart(cartId, 3L, 1L, UUID.randomUUID().toString(), "Secondary",
                    "Customer", "", "", 50L, listOf(com.nadim.bikepart.sync.SecondaryCheckoutLine(product, 1L, 25L)),
                    com.nadim.bikepart.sync.SecondaryDraftDisplay("2026-12-29", 3L))
                val payload = cart.payload()
                val hash = com.nadim.bikepart.sync.secondaryPayloadHash(payload)
                val summary = SecondaryCheckoutSummary(UUID.randomUUID().toString(), cartId, "pending", 1L, hash)
                val client = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                    JSONObject().put("requestId", summary.requestId).put("cartId", cartId).put("state", "claimed")
                        .put("authorityEpoch", 1L).put("payloadSha256", hash).put("payload", payload)
                        .put("cashierUid", cashier).put("originInstallationId", origin)
                })
                return shop.claimSecondaryCheckoutRequest(summary, client, device, owner) { true }.requestId
            }
            val first = claim("cashier-a")
            val second = claim("cashier-b")
            val results = coroutineScope {
                listOf(async { shop.executeClaimedSecondaryCheckout(first, scope, device, owner) { true } },
                    async { shop.executeClaimedSecondaryCheckout(second, scope, device, owner) { true } }).map { it.await() }
            }
            assertEquals(setOf("local-sale", "local-rejected"), results.map { it.state }.toSet())
            val sold = results.single { it.state == "local-sale" }
            val rejected = results.single { it.state == "local-rejected" }
            assertEquals("insufficient-stock", rejected.rejectionReason)
            assertEquals(0L, shop.snapshot().products.single().quantity)
            val receipt = shop.salesForTest().single()
            assertEquals(sold.cartId, receipt.id)
            assertEquals(sold.cashierUid, receipt.cashierUid)
            assertEquals(3L, receipt.displayNumber)
            val journal = shop.pendingPrimaryLedger().single()
            assertEquals(owner.uid, journal.actorUid)
            val sale = JSONObject(journal.payload)
            assertEquals(sold.cashierUid, sale.getString("cashierUid"))
            assertEquals(sold.requestId, sale.getJSONObject("secondaryRequest").getString("requestId"))
            assertTrue(shop.stockSyncOutbox().isEmpty())
            val backup = java.io.File(context.cacheDir, "mediated-backup-${UUID.randomUUID()}")
            try {
                val contents = LocalBackup.read(context, shop.captureLocalBackup(backup).file)
                assertEquals(sold.cashierUid, contents.tables.getValue("sales").records.single()["cashierUid"])
            } finally { backup.deleteRecursively() }
            Shop.open(context, name).use { reopened ->
                assertEquals(sold, reopened.executeClaimedSecondaryCheckout(sold.requestId, scope, device, owner) { true })
                assertEquals(rejected, reopened.executeClaimedSecondaryCheckout(rejected.requestId, scope, device, owner) { true })
                assertEquals(1, reopened.salesForTest().size)
                val client = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                    JSONObject().put("requestId", rejected.requestId).put("cartId", rejected.cartId).put("state", "rejected")
                        .put("rejectionReason", "insufficient-stock").put("authorityEpoch", 1L).put("payloadSha256", rejected.payloadSha256)
                })
                assertEquals("rejected", reopened.publishPrimaryCheckoutRejection(rejected.requestId, client, device, owner) { true }.state)
                assertTrue(reopened.acknowledgePrimaryLedger(scope, 1L, journal.sequence, journal.operationId, journal.payloadSha256))
                assertEquals("applied", reopened.secondaryCheckoutRequest(sold.requestId)?.state)
            }
        }
    }

    @Test fun directPrimaryReceiptWinsSameCartAndClaimNeverCreatesAnotherSale() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Last synthetic piece", shop.snapshot().categories.first().id, "", "1", "25")
            val device = signer()
            val scope = bind(shop, context, name, device)
            val cartId = shop.createCart()
            val version = shop.saveCart(cartId, 0L, "", mapOf(product to "1"))
            shop.checkoutAsPrimary(scope, device, owner, cartId, version, "50") { true }
            val cart = SecondaryCheckoutCart(cartId, 1L, 1L, UUID.randomUUID().toString(), "Secondary",
                "", "", "", 50L, listOf(com.nadim.bikepart.sync.SecondaryCheckoutLine(product, 1L, 25L)))
            val payload = cart.payload()
            val hash = com.nadim.bikepart.sync.secondaryPayloadHash(payload)
            val summary = SecondaryCheckoutSummary(UUID.randomUUID().toString(), cartId, "pending", 1L, hash)
            val otherKey = signer().publicIdentity.installationId
            val client = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                JSONObject().put("requestId", summary.requestId).put("cartId", cartId).put("state", "claimed")
                    .put("authorityEpoch", 1L).put("payloadSha256", hash).put("payload", payload)
                    .put("cashierUid", "secondary-cashier").put("originInstallationId", otherKey)
            })
            val claimed = shop.claimSecondaryCheckoutRequest(summary, client, device, owner) { true }
            val rejected = shop.executeClaimedSecondaryCheckout(claimed.requestId, scope, device, owner) { true }
            assertEquals("cart-already-sold", rejected.rejectionReason)
            assertEquals("local-rejected", rejected.state)
            assertEquals(owner.uid, shop.salesForTest().single().cashierUid)
            assertEquals(1, shop.pendingPrimaryLedger().size)
            assertEquals(0L, shop.snapshot().products.single().quantity)
        }
    }

    @Test fun firstActivationRejectsNonemptyRoomEvenWithoutLegacyQueue() = runBlocking {
        withShop { shop, _, _ ->
            val device = signer()
            val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString(), 0L)
            val active = PrimaryAuthorityStatus("active", device.publicIdentity.installationId, 1L, 0L)
            assertTrue(!shop.hasLocalPrimaryAuthority())
            shop.createProduct("Existing test product", shop.snapshot().categories.first().id, "", "0", "80")
            assertTrue(runCatching { shop.acceptVerifiedPrimaryAuthority(scope, active, device) }.isFailure)
            assertTrue(!shop.hasLocalPrimaryAuthority())
        }
    }

    @Test fun drainingPersistsOfflineFenceButAdmittedClaimAndExactLedgerCanFinishBeforeIrreversibleSeal() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Synthetic drain part", shop.snapshot().categories.first().id, "", "10", "25")
            val device = signer(); val scope = bind(shop, context, name, device)
            val local = shop.createCart(); val version = shop.saveCart(local, 0, "", mapOf(product to "1"))
            shop.checkoutAsPrimary(scope, device, owner, local, version, "25") { true }
            val pending = shop.pendingPrimaryLedger().single()
            assertTrue(shop.markLocalPrimaryDraining(scope, 1L, device.publicIdentity.installationId))
            val next = shop.createCart(); val nextVersion = shop.saveCart(next, 0, "", mapOf(product to "1"))
            assertTrue(runCatching { shop.checkoutAsPrimary(scope, device, owner, next, nextVersion, "25") { true } }.isFailure)
            val stockMember = owner.copy(permissions = setOf(ShopPermission.ReceiveStock))
            assertTrue(runCatching { shop.receiveStockAsPrimary(scope, device, stockMember, UUID.randomUUID().toString(), product, "1", "0") { true } }.isFailure)
            val correctionMember = owner.copy(permissions = setOf(ShopPermission.CorrectStock))
            assertTrue(runCatching { shop.correctStockAsPrimary(scope, device, correctionMember, UUID.randomUUID().toString(),
                product, CorrectionKind.PhysicalCount, "9", "Synthetic count") { true } }.isFailure)
            val catalogMember = ShopMembership("catalog-admin", ShopRole.Admin, emptySet())
            assertTrue(runCatching { shop.createProductAsPrimary(scope, device, catalogMember, UUID.randomUUID().toString(),
                "Synthetic blocked opening", shop.snapshot().categories.first().id, "", "1", "25") { true } }.isFailure)
            assertEquals(9L, shop.snapshot().products.single().quantity)
            Shop.open(context, name).use { reopened ->
                assertEquals("draining", reopened.primaryLocalAuthority()?.drainState)
                assertTrue(runCatching { reopened.checkoutAsPrimary(scope, device, owner, next, nextVersion, "25") { true } }.isFailure)
            }
            val sealId = UUID.randomUUID().toString()
            fun challenge(sequence: Long) = com.nadim.bikepart.sync.PrimarySealChallenge(scope, sealId, owner.uid,
                device.publicIdentity.installationId, 1L, sequence)
            assertTrue(!shop.sealLocalPrimaryAuthority(challenge(0)) { true })
            assertTrue(shop.acknowledgePrimaryLedger(scope, 1L, 1L, pending.operationId, pending.payloadSha256))
            val secondary = signer()
            val cart = SecondaryCheckoutCart(UUID.randomUUID().toString(), 2L, 1L, UUID.randomUUID().toString(), "Secondary",
                "", "", "", 25L, listOf(com.nadim.bikepart.sync.SecondaryCheckoutLine(product, 1L, 25L)))
            val raw = cart.payload(); val hash = com.nadim.bikepart.sync.secondaryPayloadHash(raw)
            val summary = SecondaryCheckoutSummary(UUID.randomUUID().toString(), cart.cartId, "pending", 1L, hash)
            val client = SecondaryCheckoutClient(scope, owner.uid, PrimaryCheckoutTransport { _, _ ->
                JSONObject().put("requestId", summary.requestId).put("cartId", cart.cartId).put("state", "claimed")
                    .put("authorityEpoch", 1L).put("payloadSha256", hash).put("payload", raw)
                    .put("cashierUid", "secondary-cashier").put("originInstallationId", secondary.publicIdentity.installationId)
            })
            shop.claimSecondaryCheckoutRequest(summary, client, device, owner) { true }
            assertTrue(!shop.sealLocalPrimaryAuthority(challenge(1)) { true })
            assertEquals("local-sale", shop.executeClaimedSecondaryCheckout(summary.requestId, scope, device, owner) { true }.state)
            val delegated = shop.pendingPrimaryLedger().single()
            assertTrue(shop.acknowledgePrimaryLedger(scope, 1L, 2L, delegated.operationId, delegated.payloadSha256))
            assertTrue(shop.sealLocalPrimaryAuthority(challenge(2)) { true })
            assertEquals("sealed", shop.primaryLocalAuthority()?.drainState)
            Shop.open(context, name).use { reopened ->
                assertEquals("sealed", reopened.primaryLocalAuthority()?.drainState)
                assertTrue(reopened.markLocalPrimaryDraining(scope, 1L, device.publicIdentity.installationId))
                assertEquals("sealed", reopened.primaryLocalAuthority()?.drainState)
                assertTrue(reopened.sealLocalPrimaryAuthority(challenge(2)) { true })
                assertTrue(!reopened.sealLocalPrimaryAuthority(challenge(2).copy(drainId = UUID.randomUUID().toString())) { true })
                assertTrue(runCatching { reopened.checkoutAsPrimary(scope, device, owner, next, nextVersion, "25") { true } }.isFailure)
                assertEquals(8L, reopened.snapshot().products.single().quantity)
                assertEquals(2, reopened.salesForTest().size)
            }
        }
    }

    private suspend fun withShop(action: suspend (Shop, Context, String) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "primary-ledger-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { action(it, context, name) } }
        finally { context.deleteDatabase(name) }
    }
}
