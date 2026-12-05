package com.nadim.bikepart

import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.CatalogCutoverReceipt
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.ConfirmedSellingPrice
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.shop.CatalogSearch
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.ProductFilter
import com.nadim.bikepart.shop.ScanTarget
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.resolveScan
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class RoomCatalogSyncTest {
    @Test fun independentPhoneReopensWithTheSameCatalogIdentitiesAndConfirmedStock() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Shop.open(context, "catalog-source-${UUID.randomUUID()}.db").use { source ->
            val category = source.snapshot().categories.first()
            val field = source.snapshot().attributes.first { it.categoryId == category.id }
            val option = source.snapshot().options.first { it.definitionId == field.id }
            val values = mapOf(field.id to AttributeValue.Choices(setOf(option.id)))
            val make = source.createMake("Honda")
            val model = source.createModel(make, "Road 125")
            val location = source.createLocation("Shelf 7")
            val productId = source.createProduct("Front Pad", category.id, "", "7", "120",
                attributes = values, modelIds = setOf(model), locationIds = setOf(location), buyingPriceRupees = "74")
            val template = source.saveTemplate(CatalogDraft("Front Pad template", category.id, attributes = values, modelIds = setOf(model)))
            source.linkBarcode("PAD-TEMPLATE", BarcodeTarget(BarcodeTargetKind.Template, template))
            source.linkBarcode("PAD-7", BarcodeTarget(BarcodeTargetKind.Product, productId))
            val snapshot = source.snapshot()
            val label = ItemQr.product(snapshot.datasetId, productId)
            val receivingName = "catalog-recipient-${UUID.randomUUID()}.db"
            Shop.open(context, receivingName).use { receiving ->
                receiving.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(snapshot, 1), adoptPristineDataset = true)
            }
            Shop.open(context, receivingName).use { receiving ->
                val catalog = receiving.snapshot()
                val details = catalog.products.single()
                assertEquals(snapshot.products.single().sku, details.sku)
                assertEquals(7L, details.quantity)
                assertEquals(0L, details.buyingPriceRupees)
                assertEquals(values, details.attributes)
                assertEquals(setOf(model), details.modelIds)
                assertEquals(setOf(location), details.locationIds)
                assertEquals(template, (catalog.resolveScan("PAD-TEMPLATE") as ScanTarget.Template).template.id)
                assertEquals(details, CatalogSearch(catalog).find(ProductFilter(query = details.sku)).single())
                assertEquals(details, (catalog.resolveScan(label) as ScanTarget.StockedProduct).product)
                assertEquals(details, (catalog.resolveScan("PAD-7") as ScanTarget.StockedProduct).product)
                assertTrue(catalog.openings.isEmpty())
                val previousAlias = snapshot.barcodeAliases.single { it.code == "PAD-7" }
                source.linkBarcode("PAD-7", BarcodeTarget(BarcodeTargetKind.Template, template),
                    expectedAssignmentRevision = previousAlias.revision)
                receiving.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(source.snapshot(), 2), false)
                val reassigned = receiving.snapshot()
                assertEquals(template, (reassigned.resolveScan("PAD-7") as ScanTarget.Template).template.id)
                val assignments = receiving.observeBarcodeHistory("PAD-7").first().rows
                assertEquals(productId, assignments.last().previousTarget?.id)
                val backup = receiving.captureLocalBackup()
                receiving.validateLocalRestore(backup.file).use { restored ->
                    assertEquals(7L, restored.snapshot.products.single().quantity)
                    assertTrue(restored.snapshot.openings.isEmpty())
                }
            }
        }
    }


    @Test fun cutoverPreservesIndependentRoomRecordsAndBothPrintedLabelsAfterReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val names = List(2) { "catalog-cutover-${UUID.randomUUID()}.db" }
        try {
            val seed = Shop.open(context, names[0]).use { source ->
                val category = source.snapshot().categories.first().id
                source.createProduct("Shared pads", category, "", "7", "120")
                ConfirmedCatalog.fromSnapshot(source.snapshot(), 1)
            }
            val original = Shop.open(context, names[1]).use { target ->
                val category = target.snapshot().categories.first().id
                target.createProduct("Unmatched pads", category, "", "3", "90", buyingPriceRupees = "55")
                target.snapshot()
            }
            Shop.open(context, names[1]).use { target ->
                assertTrue(target.applyConfirmedCatalog(seed, false, cutover =
                    CatalogCutoverReceipt(original.datasetId, original.revision)))
            }
            Shop.open(context, names[1]).use { target ->
                val applied = target.snapshot()
                val local = original.products.single()
                val shared = seed.products.single()
                assertEquals(seed.datasetId, applied.datasetId)
                assertEquals(local, applied.products.single { it.id == local.id })
                assertEquals(local, (applied.resolveScan(ItemQr.product(original.datasetId, local.id))
                    as ScanTarget.StockedProduct).product)
                val downloaded = (applied.resolveScan(ItemQr.product(seed.datasetId, shared.id))
                    as ScanTarget.StockedProduct).product
                assertEquals(shared.price.sku, downloaded.sku)
                assertEquals(7L, downloaded.quantity)
                assertEquals(setOf(local.id), target.catalogMutations().single().edits()
                    .filter { it.key.startsWith("products-") }.map { it.key.removePrefix("products-") }.toSet())
                target.validateLocalRestore(target.captureLocalBackup().file).use { recovery ->
                    assertEquals(applied.products, recovery.snapshot.products)
                    assertEquals(applied.openings, recovery.snapshot.openings)
                }
            }
        } finally {
            names.forEach(context::deleteDatabase)
        }
    }

    @Test fun editsAlreadyInTheTrustedSeedDoNotMaskLaterConfirmedChanges() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "catalog-seed-edit-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val id = shop.createProduct("Brake pads", category, "", "4", "80")
                shop.editProduct(id, "Front brake pads", category, "", sellingPriceRupees = "90")
                val seed = ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1)
                assertTrue(shop.applyConfirmedCatalog(seed, false))
                val product = seed.products.single()
                val update = seed.copy(products = listOf(product.copy(
                    details = product.details.copy(title = "Front brake pads, revised"),
                    price = product.price.copy(priceRupees = 120, version = 1, operationId = "remote-edit"),
                )))
                assertTrue(shop.applyConfirmedCatalog(update, false, liveRevision = 1))
                assertEquals("Front brake pads, revised", shop.snapshot().products.single().title)
                assertEquals(120L, shop.snapshot().products.single().priceRupees)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun cartOverflowRollsBackThePublicationAndANewerPriceSurvivesAnOlderCatalog() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Shop.open(context, "catalog-cart-${UUID.randomUUID()}.db").use { shop ->
            val category = shop.snapshot().categories.first().id
            val productId = shop.createProduct("Brake pad", category, "", "4", "80")
            val initial = shop.snapshot()
            val full = ConfirmedCatalog.fromSnapshot(initial, 1)
            val remote = full.products.single()
            val cart = shop.createCart()
            shop.saveCart(cart, 0, "", mapOf(productId to "3"))
            val before = shop.snapshot()
            val invalidPrice = remote.price.copy(priceRupees = Long.MAX_VALUE, version = 1, operationId = "overflow")
            val impossible = remote.copy(price = invalidPrice, details = remote.details.copy(title = "Changed"))
            val failed = runCatching { shop.applyConfirmedCatalog(full.copy(products = listOf(impossible)), false) }
            assertTrue(failed.isFailure)
            assertEquals(before, shop.snapshot())

            shop.applyConfirmedSellingPrice(ConfirmedSellingPrice(productId, remote.price.sku, 100, 2, "confirmed"))
            shop.setSellingPrice(productId, "110", actorUid = "admin")
            val pending = shop.pendingCatalogSync()
            val update = full.copy(products = listOf(remote.copy(quantity = 2)))
            assertTrue(shop.applyConfirmedCatalog(update, false))
            assertFalse(shop.applyConfirmedCatalog(update, false))
            val applied = shop.snapshot()
            assertEquals(2L, applied.products.single().quantity)
            assertEquals(110L, applied.products.single().priceRupees)
            assertEquals(110L, applied.carts.single().lines.single().quotedPriceRupees)
            assertEquals(2L, applied.carts.single().lines.single().quantity)
            assertEquals(pending, shop.pendingCatalogSync())
        }
    }
}
