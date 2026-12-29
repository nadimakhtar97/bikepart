package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.DrivePhoto
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import com.google.android.gms.tasks.TaskCompletionSource
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.sync.submitTrackedFirestoreWrite
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class RestoreActivationTest {
    @Test fun restoreDefersUntilTheSubmittedWriteSettlesEvenAfterItsCallerIsCancelled() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-submission-${UUID.randomUUID()}.db"
        Shop.open(context, name).use { shop ->
            val capture = shop.captureLocalBackup()
            val submitted = TaskCompletionSource<Unit>()
            val write = launch(start = CoroutineStart.UNDISPATCHED) {
                shop.withRemoteSubmissions {
                    submitTrackedFirestoreWrite { submitted.task }.awaitResult()
                }
            }
            write.cancelAndJoin()

            shop.validateLocalRestore(capture.file).use { staged ->
                val before = shop.snapshot()
                val failure = runCatching {
                    withTimeout(10_000) { shop.activateRestore(staged, confirmed = true) }
                }.exceptionOrNull()
                assertTrue(failure is RestoreSubmissionPending)
                assertEquals(before, shop.snapshot())

                submitted.setResult(Unit)
                val queuedResult = CompletableDeferred<Throwable?>()
                var queuedWriteStarted = false
                shop.activateRestore(staged, confirmed = true) { boundary ->
                    if (boundary == RestoreBoundary.SafetySaved) {
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            queuedResult.complete(runCatching {
                                shop.withRemoteSubmissions {
                                    submitTrackedFirestoreWrite {
                                        queuedWriteStarted = true
                                        submitted.task
                                    }.awaitResult()
                                }
                            }.exceptionOrNull())
                        }
                        assertFalse(queuedWriteStarted)
                        assertFalse(queuedResult.isCompleted)
                    }
                }
                assertTrue(withTimeout(5_000) { queuedResult.await() } is ShopReplaced)
                assertFalse(queuedWriteStarted)
                assertTrue(runCatching { shop.snapshot() }.exceptionOrNull() is ShopReplaced)
            }
        }
        Shop.open(context, name).use { restored ->
            val recovery = requireNotNull(restored.restoreRecoveryCopy())
            restored.validateLocalRestore(recovery.file).use { staged ->
                restored.activateRestore(staged, confirmed = true) { boundary ->
                    if (boundary == RestoreBoundary.JournalWritten) {
                        // Observers may still be checking the old handle before the journal rename.
                        restored.checkActive()
                    }
                }
                assertTrue(runCatching { restored.snapshot() }.exceptionOrNull() is ShopReplaced)
            }
        }
    }

    @Test fun activationRejectsIndividuallyValidChangesToEachHistory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-history-${UUID.randomUUID()}.db"
        Shop.open(context, name).use { shop ->
            val product = recordHistory(shop)
            val capture = shop.captureLocalBackup()
            val changes = listOf(
                Triple("sales", "customer", "Other customer"),
                Triple("sale_lines", "description", "Different receipt text"),
                Triple("stock_arrivals", "requestedSellingPriceRupees", "61"),
                Triple("stock_corrections", "reason", "Recounted"),
                Triple("barcode_assignments", "recordedAt", "1"),
            )
            for ((table, field, value) in changes) {
                shop.validateLocalRestore(capture.file).use { staged ->
                    val input = File(staged.directory, "capture.zip")
                    val changed = File(staged.directory, "changed-history.zip")
                    changeHistory(context, input, changed, table, field, value)
                    shop.validateLocalRestore(changed).use { other ->
                        if (table == "stock_arrivals") assertEquals(staged.snapshot, other.snapshot)
                    }
                    changed.copyTo(input, overwrite = true)

                    val error = runCatching { shop.activateRestore(staged, confirmed = true) }.exceptionOrNull()
                    assertTrue("$table must prevent activation", error is IllegalStateException)
                    assertEquals(context.getString(R.string.validated_restore_changed_select_and_validate), error?.message)
                }
            }
            shop.setSellingPrice(product, "75")
        }
        Shop.open(context, name).use { reopened ->
            assertEquals(75L, reopened.snapshot().products.single().priceRupees)
        }
    }

    @Test fun activationRejectsAnIndividuallyValidSafetyCopyWithDifferentHistory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-safety-history-${UUID.randomUUID()}.db"
        Shop.open(context, name).use { shop ->
            val product = recordHistory(shop)
            val capture = shop.captureLocalBackup()
            shop.setSellingPrice(product, "75")
            shop.validateLocalRestore(capture.file).use { staged ->
                val error = runCatching {
                    shop.activateRestore(staged, confirmed = true) { boundary ->
                        if (boundary == RestoreBoundary.SafetySaved) {
                            val key = LocalBackup.hash(name.toByteArray())
                            val safety = File(context.filesDir, "shop-activations/$key/recovery")
                                .listFiles().orEmpty().single { it.extension == "zip" }
                            val changed = File(staged.directory, "changed-safety.zip")
                            changeHistory(context, safety, changed, "stock_arrivals", "requestedSellingPriceRupees", "61")
                            shop.validateLocalRestore(changed).use { assertEquals(shop.snapshot().copy(localOriginDeviceId = ""), it.snapshot) }
                            changed.copyTo(safety, overwrite = true)
                        }
                    }
                }.exceptionOrNull()
                assertTrue(error is IllegalStateException)
                assertEquals(context.getString(R.string.recovery_copy_verification_failed), error?.message)
            }
        }
        Shop.open(context, name).use { reopened ->
            assertEquals(75L, reopened.snapshot().products.single().priceRupees)
        }
    }

    @Test fun activationKeepsCompleteHistoryInTheRestoredShopAndTheSafetyCopy() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-complete-history-${UUID.randomUUID()}.db"
        val selected = Shop.open(context, name).use { shop ->
            val product = recordHistory(shop)
            val capture = shop.captureLocalBackup()
            shop.receiveStock("later-arrival", product, "3", "25", "70")
            val before = LocalBackup.read(context, shop.captureLocalBackup().file)
            shop.validateLocalRestore(capture.file).use { staged ->
                val safety = shop.activateRestore(staged, confirmed = true)
                val recovered = LocalBackup.read(context, safety.file)
                for (table in historyTables) assertEquals(before.tables.getValue(table), recovered.tables.getValue(table))
            }
            LocalBackup.read(context, capture.file)
        }
        Shop.open(context, name).use { reopened ->
            val restored = LocalBackup.read(context, reopened.captureLocalBackup().file)
            for (table in historyTables) {
                assertTrue(selected.tables.getValue(table).records.isNotEmpty())
                assertEquals(selected.tables.getValue(table), restored.tables.getValue(table))
            }
        }
    }

    private val historyTables = listOf("sales", "sale_lines", "stock_arrivals", "stock_corrections", "barcode_assignments")

    private suspend fun recordHistory(shop: Shop): String {
        val product = shop.createProduct("Brake pads", shop.snapshot().categories.first().id, "Receipt text", "10", "50")
        shop.receiveStock("arrival-1", product, "2", "20", "60")
        shop.correctStock("correction-1", product, CorrectionKind.PhysicalCount, "11", "Counted")
        val cart = shop.createCart()
        val version = shop.saveCart(cart, 0, "Customer", mapOf(product to "2"))
        shop.checkout(cart, version, "200")
        shop.linkBarcode("8901234567890", BarcodeTarget(BarcodeTargetKind.Product, product))
        return product
    }

    private fun changeHistory(context: Context, source: File, target: File, table: String, field: String, value: String) {
        val history = LocalBackup.read(context, source).tables.getValue(table)
        val record = history.records.single()
        assertNotEquals(value, record.getValue(field))
        val updated = record + (field to value)
        rewriteCapture(source, target) { entries, _, _ ->
            entries["tables/$table.csv"] = LocalBackup.csv(listOf(history.columns, history.columns.map(updated::getValue)))
        }
    }

    @Test fun unfinishedJournalCannotReplaceAnAlreadyRestoredGeneration() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-journal-${UUID.randomUUID()}.db"
        val capture = Shop.open(context, name).use { shop ->
            shop.createProduct("Keep selected generation", shop.snapshot().categories.first().id, "", "8", "10")
            shop.captureLocalBackup().also { capture ->
                shop.validateLocalRestore(capture.file).use { shop.activateRestore(it, true) }
            }
        }
        Shop.open(context, name).use { shop ->
            shop.setSellingPrice(shop.snapshot().products.single().id, "20")
            shop.validateLocalRestore(capture.file).use { staged ->
                try {
                    shop.activateRestore(staged, true) { if (it == RestoreBoundary.JournalWritten) throw IOException("Lost journal write") }
                    fail("Missing journal interruption")
                } catch (_: IOException) { }
            }
        }
        // Death can retain an unfinished AtomicFile .new entry beside the selected journal.
        val key = LocalBackup.hash(name.toByteArray())
        File(context.filesDir, "shop-activations/$key/active.json.new").writeText("unfinished replacement")
        Shop.open(context, name).use { reopened ->
            assertEquals(20L, reopened.snapshot().products.single().priceRupees)
            assertEquals(8L, reopened.snapshot().products.single().quantity)
            reopened.setSellingPrice(reopened.snapshot().products.single().id, "30")
        }
    }

    @Test fun migratedRestoreDropsOldJobsCoverageAndWriterAuthorityAndRetainsProvenance() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-writer-${UUID.randomUUID()}.db"
        val drive = MemoryDrive()
        val target = DriveTarget("owner@example.com", "generation-folder", "Shop backups")
        lateinit var expected: ShopSnapshot
        Shop.open(context, name).use { shop ->
            shop.createProduct("Preserved", shop.snapshot().categories.first().id, "", "4", "50")
            shop.driveBackup.connect(target)
            shop.driveBackup.publish(drive)
            val preview = shop.driveBackup.restorePoints(drive).single()
            expected = shop.snapshot()
            // A failed subsequent upload leaves real durable work and coverage behind.
            shop.setSellingPrice(expected.products.single().id, "60")
            drive.interrupt = true
            try { shop.driveBackup.publish(drive); fail("Expected interrupted upload") } catch (_: IOException) { }
            assertTrue(shop.driveBackup.status().pending)
            shop.driveBackup.validateRestore(drive, preview).use { staged -> shop.activateRestore(staged, true) }
            try { shop.setAppearance(Appearance.Dark); fail("Stale writer accepted") } catch (_: ShopReplaced) { }
            try { shop.driveBackup.publish(drive); fail("Stale publisher accepted") } catch (_: ShopReplaced) { }
        }
        Shop.open(context, name).use { restored ->
            assertEquals(expected, restored.snapshot())
            assertEquals(target, restored.driveBackup.status().target)
            assertFalse(restored.driveBackup.status().pending)
            assertNull(restored.driveBackup.status().coveredRevision)
            val filesBefore = drive.files.mapValues { it.value.toList() }
            try { restored.driveBackup.publish(drive); fail("Restored generation stole phone authority") }
            catch (error: IllegalStateException) { assertTrue(error.message!!.contains("active shop phone")) }
            assertEquals(filesBefore, drive.files.mapValues { it.value.toList() })
            val key = LocalBackup.hash(name.toByteArray())
            val journal = org.json.JSONObject(File(context.filesDir, "shop-activations/$key/active.json").readText())
            assertEquals(expected.datasetId, journal.getString("sourceDataset"))
            assertTrue(journal.has("sourceWriter"))
            assertNotEquals(journal.getString("sourceWriter"), journal.getString("generation"))
            restored.setSellingPrice(expected.products.single().id, "70")
            assertEquals(expected.revision + 1, restored.snapshot().revision)
        }
    }

    @Test fun stagedDatabaseIoFailureNeverReplacesTheShop() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-staging-${UUID.randomUUID()}.db"
        Shop.open(context, name).use { shop ->
            shop.createProduct("Staged product", shop.snapshot().categories.first().id, "", "4", "50")
            val expected = shop.snapshot()
            val capture = shop.captureLocalBackup()
            shop.setSellingPrice(expected.products.single().id, "60")
            val before = shop.snapshot()
            shop.validateLocalRestore(capture.file).use { staged ->
                try {
                    shop.activateRestore(staged, true) { boundary ->
                        if (boundary == RestoreBoundary.StagedDatabaseOpening) {
                            // Real filesystem failure when Room opens the staging database.
                            staged.directory.parentFile!!.listFiles()!!.filter { it != staged.directory && File(it, "shop.db").isFile }.forEach {
                                val file = File(it, "shop.db")
                                check(file.delete()); check(file.mkdir())
                            }
                        }
                    }
                    fail("Staged database I/O failure accepted")
                } catch (_: IllegalArgumentException) { }
                assertEquals(before, shop.snapshot())
                shop.activateRestore(staged, true)
            }
            Shop.open(context, name).use { assertEquals(expected, it.snapshot()) }
        }
    }

    @Test fun everyInterruptedBoundaryReopensWholeStockReceiptsCartsPhotosAndQrIdentity() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = "activation-source-${UUID.randomUUID()}.db"
        lateinit var expected: ShopSnapshot
        lateinit var expectedSale: Sale
        val capture = Shop.open(context, source).use { shop ->
            val category = shop.snapshot().categories.first().id
            val id = shop.createProduct("पुर्जा", category, "Receipt text", "12", "80",
                photo = PhotoChange.Import { "source photo".byteInputStream() })
            shop.receiveStock("delivery", id, "3", "40")
            shop.correctStock("count", id, CorrectionKind.PhysicalCount, "14", "Counted")
            val sold = shop.createCart()
            val version = shop.saveCart(sold, 0, "Customer", mapOf(id to "2"))
            expectedSale = shop.checkout(sold, version, "200")
            val unfinished = shop.createCart()
            shop.saveCart(unfinished, 0, "Waiting", mapOf(id to "3"))
            expected = shop.snapshot()
            shop.captureLocalBackup()
        }
        val qr = ItemQr.product(expected.datasetId, expected.products.single().id)
        for (stop in RestoreBoundary.entries) {
            val name = "activation-$stop-${UUID.randomUUID()}.db"
            lateinit var before: ShopSnapshot
            Shop.open(context, name).use { shop ->
                shop.createProduct("Local only", shop.snapshot().categories.first().id, "", "7", "99",
                    photo = PhotoChange.Import { "local photo".byteInputStream() })
                before = shop.snapshot()
                shop.validateLocalRestore(capture.file).use { staged ->
                    try {
                        shop.activateRestore(staged, true) { if (it == stop) throw IOException("Simulated process death at $stop") }
                        fail("Missing interruption at $stop")
                    } catch (_: IOException) { }
                    catch (error: IllegalArgumentException) { assertTrue(error.cause is IOException) }
                }
            }
            Shop.open(context, name).use { reopened ->
                if (stop in setOf(RestoreBoundary.JournalCommitted, RestoreBoundary.Activated)) {
                    assertEquals(expected.copy(localOriginDeviceId = ""), reopened.snapshot())
                    assertEquals("", reopened.snapshot().localOriginDeviceId)
                    assertEquals(12L, reopened.snapshot().products.single().quantity)
                    assertEquals(expectedSale, reopened.receipt(expectedSale.cartId))
                    assertEquals(3L, reopened.snapshot().carts.single().lines.single().quantity)
                    assertEquals(expected.products.single(), (reopened.snapshot().resolveScan(qr) as ScanTarget.StockedProduct).product)
                    assertArrayEquals("source photo".toByteArray(), reopened.readPhoto(expected.products.single().photo!!))
                    assertNull(reopened.driveBackup.status().coveredRevision)
                } else {
                    assertEquals(before, reopened.snapshot())
                    assertArrayEquals("local photo".toByteArray(), reopened.readPhoto(before.products.single().photo!!))
                }
            }
        }
    }

    @Test fun safetyStorageFailureAndChangedStagingLeaveTheCurrentShopWritable() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-failure-${UUID.randomUUID()}.db"
        Shop.open(context, name).use { shop ->
            val id = shop.createProduct("Keep", shop.snapshot().categories.first().id, "", "6", "10")
            val capture = shop.captureLocalBackup()
            shop.validateLocalRestore(capture.file).use { staged ->
                val base = File(context.filesDir, "shop-activations/${LocalBackup.hash(name.toByteArray())}").apply { mkdirs() }
                val blocked = File(base, "recovery").apply { writeText("full storage fixture") }
                try { shop.activateRestore(staged, true); fail("Missing safety copy accepted") }
                catch (_: IllegalStateException) { }
                blocked.delete()
                shop.setSellingPrice(id, "11")
                val before = shop.snapshot()
                // The retained input is rechecked rather than trusting a previous preview result.
                val input = File(staged.directory, "capture.zip")
                rewriteCapture(input, File(staged.directory, "unsupported.zip")) { _, manifest, _ -> manifest.put("exportVersion", 99) }.copyTo(input, overwrite = true)
                try { shop.activateRestore(staged, true); fail("Unsupported staged input accepted") }
                catch (_: IllegalArgumentException) { }
                assertEquals(before, shop.snapshot())
                shop.setSellingPrice(id, "12")
            }
        }
        Shop.open(context, name).use { assertEquals(12L, it.snapshot().products.single().priceRupees) }
    }

    @Test fun replacementRequiresConfirmationAndKeepsAUsableRecoveryCopy() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-${UUID.randomUUID()}.db"
        Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val id = shop.createProduct("Original", category, "", "10", "50",
                photo = PhotoChange.Import { "original photo".byteInputStream() })
            val capture = shop.captureLocalBackup()
            shop.setSellingPrice(id, "75")
            val before = shop.snapshot()
            shop.validateLocalRestore(capture.file).use { staged ->
                try { shop.activateRestore(staged, confirmed = false); fail("Unconfirmed replacement") }
                catch (_: IllegalArgumentException) { }
                assertEquals(before, shop.snapshot())
                val recovery = shop.activateRestore(staged, confirmed = true)
                shop.validateLocalRestore(recovery.file).use { assertEquals(before, it.snapshot) }
            }
        }
        Shop.open(context, name).use { reopened ->
            assertEquals(50L, reopened.snapshot().products.single().priceRupees)
            assertArrayEquals("original photo".toByteArray(), reopened.readPhoto(reopened.snapshot().products.single().photo!!))
            assertNull(reopened.driveBackup.status().coveredRevision)
        }
    }

    @Test fun driveBackupRestorePreservesV2PrivatePhotoHeadAndSyncState() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "activation-private-photo-${UUID.randomUUID()}.db"
        val drive = MemoryDrive()
        val target = DriveTarget("owner@example.com", "photo-folder-${UUID.randomUUID()}", "Shop backups")
        lateinit var datasetId: String
        lateinit var productId: String
        lateinit var reference: PhotoReference
        lateinit var admin: ShopMembership
        lateinit var session: LiveSyncSession
        lateinit var headJson: String
        lateinit var photoBytes: ByteArray
        try {
            Shop.open(context, name).use { shop ->
                photoBytes = png(Color.MAGENTA)
                val category = shop.snapshot().categories.first().id
                admin = ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())
                productId = shop.createProduct("Private photo restore", category, "", "1", "10",
                    photo = PhotoChange.Import { photoBytes.inputStream() }, photoActorUid = admin.uid)
                datasetId = shop.snapshot().datasetId
                reference = requireNotNull(shop.snapshot().products.single { it.id == productId }.photo)
                session = LiveSyncSession(datasetId, UUID.randomUUID().toString(), admin)
                val pending = requireNotNull(shop.photoSyncRows(datasetId)[productId])
                val operationId = requireNotNull(pending.pendingId)
                shop.settleProductPhotos(productId, operationId, 1, false) { true }
                assertEquals(1L, shop.photoSyncRows(datasetId).getValue(productId).version)

                headJson = photoCommitJson(session, productId, 1, 2, reference, "file-private-photo", admin.uid)
                shop.stageLiveCommit(headJson, session) { true }
                assertEquals(2L, shop.photoSyncRows(datasetId).getValue(productId).version)
                assertArrayEquals(photoBytes, shop.readPhoto(reference))

                shop.driveBackup.connect(target)
                shop.driveBackup.publish(drive)
                val point = shop.driveBackup.restorePoints(drive).single()
                assertTrue("Drive restore point must carry the private photo blob", point.photos >= 1)
                shop.driveBackup.validateRestore(drive, point).use { shop.activateRestore(it, true) }
            }
            Shop.open(context, name).use { restored ->
                assertEquals(datasetId, restored.snapshot().datasetId)
                assertEquals(reference, restored.snapshot().products.single { it.id == productId }.photo)
                assertArrayEquals(photoBytes, restored.readPhoto(reference))

                val capture = restored.captureLocalBackup()
                val captured = LocalBackup.read(context, capture.file)
                assertArrayEquals("The Drive cycle must preserve the private head blob",
                    photoBytes, captured.blobs.getValue(reference.sha256))

                val evidence = liveRecordRaw(name, productId)
                assertEquals(1L, evidence.first)
                assertEquals("2", JSONObject(evidence.second).getString("version"))
                assertTrue("Device intent and enrollment tables are intentionally not restored",
                    restored.photoSyncRows(datasetId).isEmpty())

                restored.stageLiveCommit(headJson, session) { true }
                assertEquals(2L, restored.photoSyncRows(datasetId).getValue(productId).version)
                assertArrayEquals(photoBytes, restored.readPhoto(reference))

                val older = photoCommitJson(session, productId, 2, 1, reference, "file-private-photo", admin.uid,
                    stampMillis = 50)
                restored.stageLiveCommit(older, session) { true }
                assertEquals(reference, restored.snapshot().products.single { it.id == productId }.photo)
                assertArrayEquals(photoBytes, restored.readPhoto(reference))
                assertEquals("2", JSONObject(liveRecordRaw(name, productId).second).getString("version"))

                val photos = listOf(DrivePhoto("file-private-photo-3", reference))
                val freshOperation = UUID.randomUUID().toString()
                assertTrue(restored.publishProductPhotosHead(datasetId, productId, freshOperation, 3, photos, admin) { true })
                assertEquals(listOf(freshOperation), outboxOperationIds(name, productId))
                assertTrue(restored.publishProductPhotosHead(datasetId, productId, freshOperation, 3, photos, admin) { true })
                assertEquals(listOf(freshOperation), outboxOperationIds(name, productId))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun png(color: Int) = ByteArrayOutputStream().use { bytes ->
        Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            .compress(Bitmap.CompressFormat.PNG, 100, bytes)
        bytes.toByteArray()
    }

    private fun referenceOf(bytes: ByteArray): PhotoReference = PhotoReference(
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        bytes.size.toLong(),
    )

    private fun photoCommitJson(session: LiveSyncSession, productId: String, revision: Long, version: Long,
        reference: PhotoReference, fileId: String, actorUid: String, stampMillis: Long = 100L * revision,
    ): String {
        val operationId = UUID.randomUUID().toString()
        val recordKey = "productPhotos-$productId"
        val stamp = JSONObject().put("editedAtMillis", stampMillis.toString()).put("counter", "0")
            .put("actorId", actorUid).put("operationId", operationId)
        val photos = JSONArray().put(JSONObject().put("fileId", fileId).put("sha256", reference.sha256)
            .put("sizeBytes", reference.sizeBytes.toString()))
        val fields = JSONObject().put("productId", productId).put("operationId", operationId)
            .put("version", version.toString()).put("photos", photos)
        val stamps = JSONObject().apply {
            for (field in listOf("productId", "operationId", "version", "photos")) put(field, JSONObject(stamp.toString()))
        }
        val dependencies = JSONArray().put("products-$productId")
        val change = JSONObject().put("recordKey", recordKey).put("fields", fields).put("stamps", stamps)
            .put("deleted", false).put("dependencies", dependencies)
        val unsigned = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
            .put("epoch", session.epoch).put("revision", revision).put("operationId", operationId)
            .put("audience", "private").put("complete", true)
            .put("chunks", JSONArray().put(JSONObject().put("id", "0").put("changes", JSONArray().put(change))))
            .put("dependencies", JSONArray().put("products-$productId"))
        val digest = LocalBackup.hash(canonicalLiveJson(unsigned).toByteArray(Charsets.UTF_8))
        return canonicalLiveJson(JSONObject(unsigned.toString()).put("digest", digest))
    }

    private fun liveRecordRaw(name: String, productId: String): Pair<Long, String> =
        activeDatabase(name).use { db -> db.rawQuery(
            "SELECT acceptedRevision, payloadJson FROM live_record_versions WHERE audience = 'private' AND recordKey = ?",
            arrayOf("productPhotos-$productId"),
        ).use { rows ->
            assertTrue(rows.moveToFirst())
            rows.getLong(0) to rows.getString(1)
        } }

    private fun outboxOperationIds(name: String, productId: String): List<String> =
        activeDatabase(name).use { db -> db.rawQuery(
            "SELECT operationId FROM live_sync_outbox WHERE payloadJson LIKE ? ORDER BY operationId",
            arrayOf("%productPhotos-$productId%"),
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } } }

    private fun activeDatabase(name: String): SQLiteDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = ShopStorage(context, name)
        return SQLiteDatabase.openDatabase(storage.database(storage.active), null, SQLiteDatabase.OPEN_READONLY)
    }
}
