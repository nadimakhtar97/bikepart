package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.DraftField
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.shop.DriveEntry
import com.nadim.bikepart.sync.DrivePhoto
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.copyCatalog
import com.nadim.bikepart.shop.liveAliasId
import com.nadim.bikepart.shop.prefillTemplate
import com.nadim.bikepart.sync.LiveProductOutboxDrain
import com.nadim.bikepart.sync.LiveRecord
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.LiveShopSync
import com.nadim.bikepart.sync.PhotoBlobCache
import com.nadim.bikepart.sync.PrivatePhotoDrive
import com.nadim.bikepart.sync.PrivateProductPhotoSync
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.sync.toCatalogMap
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Isolated real backend tracer. No production fallback and no project-wide reset. */
@HiltAndroidTest
class LiveProductOutboundTest : HiltShopTest() {
    @Inject internal lateinit var scheduler: OutboxSyncScheduler
    @Inject internal lateinit var coordinator: OutboxSyncCoordinator
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun await(text: String) {
        try {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("Waiting for $text\n${compose.onRoot().printToString()}", error)
        }
    }

    private fun tab(text: String) {
        compose.onNode(hasText(text) and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.Role,
            androidx.compose.ui.semantics.Role.Tab,
        )).performClick()
    }

    private fun outboxCount(databaseName: String): Long =
        SQLiteDatabase.openDatabase(context.getDatabasePath(databaseName).path, null,
            SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM live_sync_outbox", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getLong(0)
            }
        }

    @Test fun publishedPhotoCreatesExactlyOnePrivateHead() = runBlocking {
        withFixture(role = ShopRole.Admin) {
            val product = shop.snapshot().products.single { it.id == productId }
            val bytes = png(Color.RED)
            shop.editProduct(productId, product.title, product.categoryId, product.description,
                photo = upload(bytes), photoActorUid = session.member.uid)
            val reference = requireNotNull(shop.snapshot().products.single { it.id == productId }.photo)
            val drive = MapPhotoDrive()
            val sender = PrivateProductPhotoSync(remoteShop, auth, { _, _, _ -> drive }, 200)
            assertFalse(sender.drainPending(shop, session.member, sessionCurrent = { true }))

            val remote = LiveProductOutboxDrain(remoteShop, auth, privatePhotoBlobs = { s, sess, records, current ->
                sender.cacheInboundHeads(s, sess.member, records, current)
            })
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            withTimeout(30_000) {
                while (intents().isNotEmpty()) {
                    remote.run(shop, session) { true }
                    delay(25)
                }
            }

            val key = "productPhotos-$productId"
            val head = base.collection("privateHeads").document(key).get(Source.SERVER).awaitResult()
            assertTrue("Private photo head was not published", head.exists())
            val fields = requireNotNull(head.get("fields") as? Map<*, *>)
            assertEquals(setOf("productId", "operationId", "version", "photos"), fields.keys)
            assertEquals(productId, fields["productId"])
            assertEquals("1", fields["version"])
            val photos = requireNotNull(fields["photos"] as? List<*>)
            val photo = requireNotNull(photos.single() as? Map<*, *>)
            assertEquals(reference.sha256, photo["sha256"])
            assertEquals(reference.sizeBytes.toString(), photo["sizeBytes"])
            assertEquals(listOf("products-$productId"), head.get("dependencies"))
            assertFalse(base.collection("publicHeads").document(key).get(Source.SERVER).awaitResult().exists())
            val commits = base.collection("privateCommits").get(Source.SERVER).awaitResult().size()
            assertEquals(1, commits)

            val manifest = remoteShop.collection("photoSync").document(session.datasetId)
                .collection("products").document(productId).get(Source.SERVER).awaitResult()
            val manifestPhotos = publishedPhotos(manifest)
            val operation = manifest.getString("operationId")
            val version = requireNotNull(manifest.getLong("version"))
            assertTrue(shop.publishProductPhotosHead(session.datasetId, productId, requireNotNull(operation), version,
                manifestPhotos, session.member) { true })
            assertEquals(commits, base.collection("privateCommits").get(Source.SERVER).awaitResult().size())
            assertEquals(head.data, base.collection("privateHeads").document(key).get(Source.SERVER).awaitResult().data)
            assertFalse(base.collection("publicHeads").document(key).get(Source.SERVER).awaitResult().exists())
        }
    }

    @Test fun secondPhoneAppliesPhotoHeadOnlyAfterVerifiedBlobDownload() = runBlocking {
        withFixture(role = ShopRole.Admin) {
            val receiverName = "live-photo-receiver-${UUID.randomUUID()}.db"
            try {
                Shop.open(context, receiverName).use { receiver ->
                    val product = shop.snapshot().products.single { it.id == productId }
                    val oldBytes = png(Color.GREEN)
                    shop.editProduct(productId, product.title, product.categoryId, product.description, photo = upload(oldBytes))
                    seedCatalog(context, receiverName, shop.snapshot())
                    receiver.editProduct(productId, product.title, product.categoryId, product.description, photo = upload(oldBytes))
                    val oldReference = requireNotNull(receiver.snapshot().products.single { it.id == productId }.photo)

                    val newBytes = png(Color.BLUE)
                    shop.editProduct(productId, product.title, product.categoryId, product.description,
                        photo = upload(newBytes), photoActorUid = session.member.uid)
                    val newReference = requireNotNull(shop.snapshot().products.single { it.id == productId }.photo)
                    val senderDrive = MapPhotoDrive()
                    val sender = PrivateProductPhotoSync(remoteShop, auth, { _, _, _ -> senderDrive }, 200)
                    assertFalse(sender.drainPending(shop, session.member, sessionCurrent = { true }))

                    val remote = LiveProductOutboxDrain(remoteShop, auth, privatePhotoBlobs = { s, sess, records, current ->
                        sender.cacheInboundHeads(s, sess.member, records, current)
                    })
                    assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
                    withTimeout(30_000) {
                        while (intents().isNotEmpty()) {
                            remote.run(shop, session) { true }
                            delay(25)
                        }
                    }

                    val key = "productPhotos-$productId"
                    val manifest = remoteShop.collection("photoSync").document(session.datasetId)
                        .collection("products").document(productId).get(Source.SERVER).awaitResult()
                    val manifestVersion = requireNotNull(manifest.getLong("version"))
                    val manifestPhotos = publishedPhotos(manifest)
                    assertEquals(newReference, manifestPhotos.single().reference)

                    val receiverDrive = MapPhotoDrive(senderDrive.files)
                    receiverDrive.downloadMode = PhotoDownload.Missing
                    val receiverSync = PrivateProductPhotoSync(remoteShop, auth, { _, _, _ -> receiverDrive }, 200)
                    val listening = launch {
                        LiveShopSync(remoteShop, auth, privatePhotoBlobs = { s, sess, records, current ->
                            receiverSync.cacheInboundHeads(s, sess.member, records, current)
                        }, photoBlobRetryDelayMillis = 50).listen(receiver, session) { true }
                    }
                    try {
                        withTimeout(10_000) { while (receiverDrive.downloads.get() == 0) delay(20) }
                        delay(250)
                        assertEquals("A missing blob must keep the previous image", listOf(oldReference), photosOf(receiver, productId))
                        assertEquals(0L, receiver.photoSyncRows(session.datasetId)[productId]?.version ?: 0L)

                        receiverDrive.downloadMode = PhotoDownload.Corrupt
                        val attempts = receiverDrive.downloads.get()
                        withTimeout(10_000) { while (receiverDrive.downloads.get() <= attempts) delay(20) }
                        delay(250)
                        assertEquals("A corrupt blob must keep the previous image", listOf(oldReference), photosOf(receiver, productId))
                        assertEquals(0L, receiver.photoSyncRows(session.datasetId)[productId]?.version ?: 0L)

                        receiverDrive.downloadMode = PhotoDownload.Normal
                        withTimeout(20_000) { while (photosOf(receiver, productId) != listOf(newReference)) delay(25) }
                        assertArrayEquals(newBytes, receiver.readPhoto(newReference))
                        assertEquals(manifestVersion, receiver.photoSyncRows(session.datasetId).getValue(productId).version)
                    } finally {
                        listening.cancelAndJoin()
                    }

                    assertFalse(base.collection("publicHeads").document(key).get(Source.SERVER).awaitResult().exists())
                    val settingsPath = "$root/photoSync/${session.datasetId}"
                    val originalSettings = remoteShop.collection("photoSync").document(session.datasetId)
                        .get(Source.SERVER).awaitResult().data
                    val deniedRecord = photoRecord(productId, manifest,
                        listOf(DrivePhoto("uncached-photo", PhotoReference("ab".repeat(32), 7))))
                    val deniedDrive = MapPhotoDrive(senderDrive.files)
                    val deniedSync = PrivateProductPhotoSync(remoteShop, auth, { _, _, _ -> deniedDrive }, 200)
                    try {
                        seed(settingsPath, JSONObject().put("folderId", requireNotNull(originalSettings?.get("folderId") as? String))
                            .put("ownerUid", "foreign-photo-owner"))
                        assertEquals(PhotoBlobCache.Denied,
                            deniedSync.cacheInboundHeads(receiver, session.member, listOf(deniedRecord)) { true })
                        assertEquals(0, deniedDrive.newIds.get())
                        assertEquals(0, deniedDrive.ensured.get())
                    } finally {
                        if (originalSettings != null) seed(settingsPath, JSONObject(originalSettings))
                    }
                    val staff = ShopMembership(session.member.uid, ShopRole.Staff, setOf(ShopPermission.EditProducts))
                    assertEquals(PhotoBlobCache.Denied,
                        deniedSync.cacheInboundHeads(receiver, staff, listOf(deniedRecord)) { true })
                    assertEquals(0, deniedDrive.newIds.get())
                    assertEquals(0, deniedDrive.ensured.get())
                    assertFalse(base.collection("publicHeads").document(key).get(Source.SERVER).awaitResult().exists())
                }
            } finally {
                context.deleteDatabase(receiverName)
            }
        }
    }

    @Test fun templatePublicDetailsReachSecondRoomWithoutPrivatePhotoWireAndCopyGetsNewIdentity() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            withSchemaReceiver(session) { receiver ->
                val snapshot = shop.snapshot()
                val category = snapshot.products.firstOrNull { product ->
                    snapshot.categories.any { it.id == product.categoryId }
                }?.categoryId ?: snapshot.categories.firstOrNull()?.id
                    ?: error("Fixture requires at least one category")
                val sourceProduct = shop.createFromCatalog(CatalogDraft("Photo source", category, "Source description"), "0", "90",
                    photo = PhotoChange.Import { "private-photo".byteInputStream() })
                val privateTemplateDraft = shop.snapshot().copyCatalog(sourceProduct).copy(title = "Synthetic template", description = "Public template description",
                    customFields = listOf(DraftField(UUID.randomUUID().toString(), "Synthetic public attribute", AttributeType.Text, false, "")))
                val templateId = shop.writeCatalog(session.member.uid) {
                    saveTemplate(privateTemplateDraft)
                }
                assertNotNull(
                    "Source Room template photo missing immediately after saveTemplate; " +
                        "privateTemplateDraft.photoPresent=${privateTemplateDraft.photo != null}",
                    shop.snapshot().templates.single { it.id == templateId }.catalog.photo,
                )
                val intent = intents().single()
                assertTrue("A template mutation must be durable before transport", intent["state"] in setOf("pending", "awaiting-enrollment"))
                assertFalse("Template photos are private and must not enter the public intent", intent["payloadJson"].orEmpty().contains("photo"))
                assertTrue("Template public data must be represented by an editable live record", intent["payloadJson"].orEmpty().contains("templates-$templateId"))
                remote.run(shop, session) { true }
                awaitSchema("accepted template public record") {
                    intents().isEmpty() && remoteShop.collection("liveGenerations").document(session.epoch)
                        .collection("publicHeads").document("templates-$templateId").get(Source.SERVER).awaitResult().exists()
                }
                awaitSchema("template reaches second Room") {
                    receiver.snapshot().templates.singleOrNull { it.id == templateId }?.let { template ->
                        template.catalog.description == "Public template description" && template.catalog.customFields.single().name == "Synthetic public attribute"
                    } == true
                }
                assertNotNull("The source Room retains its private template photo", shop.snapshot().templates.single { it.id == templateId }.catalog.photo)
                assertNull("The public receiver must not receive the private template photo", receiver.snapshot().templates.single { it.id == templateId }.catalog.photo)
                val copiedProduct = shop.createFromCatalog(shop.snapshot().prefillTemplate(templateId), "0", "90")
                assertNotEquals("Copying a template must allocate a product identity", templateId, copiedProduct)
            }
        }
    }

    @Test fun barcodeReassignmentConvergesAndAcceptedAssignmentHistoryIsAppendOnly() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            withSchemaReceiver(session) { receiver ->
                val category = shop.snapshot().products.single { it.id == productId }.categoryId
                val templateB = shop.writeCatalog(session.member.uid) {
                    saveTemplate(CatalogDraft("Synthetic alias template", category))
                }
                drainSchema(remote, session)
                awaitSchema("template target reaches the receiver before alias assignment") {
                    receiver.snapshot().templates.any { it.id == templateB }
                }

                val code = "synthetic-alias-${UUID.randomUUID()}"
                val productA = BarcodeTarget(BarcodeTargetKind.Product, productId)
                val targetB = BarcodeTarget(BarcodeTargetKind.Template, templateB)
                shop.writeCatalog(session.member.uid) { linkBarcode(code, targetB) }
                val createIntent = intents().single()
                val createPayload = JSONObject(requireNotNull(createIntent["payloadJson"]))
                val aliasKey = "aliases-${liveAliasId("external", code)}"
                val createChange = createPayload.getJSONArray("changes").getJSONObject(0)
                assertEquals(aliasKey, createChange.getString("recordKey"))
                assertEquals("external", createChange.getJSONObject("fields").getString("namespace"))
                assertEquals(code, createChange.getJSONObject("fields").getString("code"))
                assertEquals("Template", createChange.getJSONObject("fields").getString("targetKind"))
                assertEquals(templateB, createChange.getJSONObject("fields").getString("targetId"))
                assertFalse(createPayload.toString().contains("photo"))
                assertFalse(createPayload.toString().contains("buyingPrice"))
                drainSchema(remote, session)
                awaitSchema("first alias assignment reaches the second Room") {
                    receiver.snapshot().barcodeAliases.singleOrNull { it.namespace == "external" && it.code == code }?.target == targetB &&
                        receiver.observeBarcodeHistory(code).first().rows.size == 1
                }

                val currentAliasRevision = shop.snapshot().barcodeAliases
                    .single { it.namespace == "external" && it.code == code }.revision
                shop.writeCatalog(session.member.uid) {
                    linkBarcode(code, productA, expectedAssignmentRevision = currentAliasRevision)
                }
                val reassignment = intents().single()
                assertEquals("edit", reassignment["kind"])
                val reassignmentOperation = requireNotNull(reassignment["operationId"])
                drainSchema(remote, session)
                awaitSchema("reassignment reaches the second Room with exactly one accepted transition") {
                    receiver.snapshot().barcodeAliases.single { it.namespace == "external" && it.code == code }.target == productA &&
                        receiver.observeBarcodeHistory(code).first().rows.size == 2
                }
                val assignments = receiver.observeBarcodeHistory(code).first().rows
                assertEquals(listOf(targetB, productA), assignments.map { it.target })
                assertEquals(targetB, assignments.last().previousTarget)

                val result = base.collection("results").document(reassignmentOperation).get(Source.SERVER).awaitResult()
                val revision = requireNotNull(result.getLong("revisions.public"))
                val commit = base.collection("publicCommits").document(revision.toString().padStart(16, '0'))
                    .get(Source.SERVER).awaitResult()
                val acceptedPayload = JSONObject(requireNotNull(commit.data)).toString()
                assertFalse("Replaying an already-applied accepted commit must be a no-op",
                    receiver.stageLiveCommit(acceptedPayload, session) { true })
                assertEquals(2, receiver.observeBarcodeHistory(code).first().rows.size)

                seed("$root/liveGenerations/${session.epoch}/publicRecords/$aliasKey", JSONObject()
                    .put("namespace", "external").put("code", code)
                    .put("targetKind", "Template").put("targetId", templateB))
                awaitSchema("console alias edit reaches the second Room through the real trigger") {
                    receiver.snapshot().barcodeAliases.single { it.namespace == "external" && it.code == code }.target == targetB &&
                        receiver.observeBarcodeHistory(code).first().rows.size == 3
                }
                assertEquals(templateB, base.collection("publicHeads").document(aliasKey)
                    .get(Source.SERVER).awaitResult().getString("fields.targetId"))
                val history = receiver.observeBarcodeHistory(code).first().rows
                assertEquals(listOf(targetB, productA, targetB), history.map { it.target })
                assertEquals(listOf(null, targetB, productA), history.map { it.previousTarget })
            }
        }
    }

    @Test fun enrollmentBindsOnlyOwnedExistingEditsWithoutRestampingTheirBody() = runBlocking {
        withFixture {
            shop.writeCatalog(session.member.uid) {
                editProduct(productId, "Offline edited title", snapshot().products.single().categoryId, "Offline description")
            }
            val original = intents().single()
            assertNull(original["epoch"])
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue("Explicit verified enrollment for an accepted existing product must succeed",
                remote.enrollExistingProductEdits(shop, session) { true })
            val bound = intents().single()
            assertEquals(session.epoch, bound["epoch"])
            assertEquals("pending", bound["state"])
            for (field in listOf("operationId", "payloadJson", "payloadDigest", "editedAtMillis", "counter", "actorUid", "deviceId")) {
                assertEquals("Enrollment must preserve $field", original[field], bound[field])
            }
            assertEquals("Offline edited title", shop.snapshot().products.single().title)
            assertEquals(0L, shop.snapshot().products.single().quantity)
        }
    }

    @Test fun approvedEnrollmentQueuesNextScalarEditAfterReopenWithoutAnotherApproval() = runBlocking {
        withFixture {
            assertTrue(LiveProductOutboxDrain(remoteShop, auth).enrollExistingProductEdits(shop, session) { true })
            Shop.open(context, name).use { reopened ->
                reopened.writeCatalog(session.member.uid) {
                    setSellingPrice(productId, "90")
                }
            }
            val next = intents().single()
            assertEquals("An approved same-actor edit must be eligible after reopening Room", session.epoch, next["epoch"])
            assertEquals("pending", next["state"])
            assertEquals(session.epoch, JSONObject(requireNotNull(next["payloadJson"])).getString("epoch"))
        }
    }

    @Test fun existingEditSubmitsOnceAndRetiresOnlyAfterAcceptedRoomState() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val original = intents().single()
            val operation = requireNotNull(original["operationId"])
            remote.run(shop, session) { true }
            assertTrue("A committed eligible intent must be submitted to its immutable server request",
                exists("$root/liveGenerations/${session.epoch}/requests/$operation"))
            val request = base.collection("requests").document(operation).get(Source.SERVER).awaitResult()
            assertTrue(request.exists())
            assertFalse(request.metadata.hasPendingWrites())
            assertEquals(operation, request.getString("operationId"))
            assertEquals(original["editedAtMillis"], request.getString("editedAtMillis"))
            assertEquals(original["counter"], request.getString("counter"))
            withTimeout(20_000) {
                while (intents().isNotEmpty()) { remote.run(shop, session) { true }; delay(50) }
            }
            val result = base.collection("results").document(operation).get(Source.SERVER).awaitResult()
            assertEquals("applied", result.getString("status"))
            assertEquals("90", base.collection("publicHeads").document("products-$productId")
                .get(Source.SERVER).awaitResult().getString("fields.priceRupees"))
            assertTrue(requireNotNull(shop.liveSyncAppliedRevision(session)) >= requireNotNull(result.getLong("revisions.public")))
            assertEquals(90L, shop.snapshot().products.single().priceRupees)
            val applied = shop.snapshot()
            assertFalse(remote.run(shop, session) { true })
            assertEquals(applied, shop.snapshot())
            assertEquals(0L, applied.products.single().quantity)
        }
    }

    @Test fun supersededEditRestoresAcceptedValueEvenWhenCursorWasAlreadyCurrent() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val operation = UUID.randomUUID().toString()
            seed("$root/liveGenerations/${session.epoch}/requests/$operation", JSONObject()
                .put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
                .put("operationId", operation).put("actorUid", session.member.uid).put("deviceId", "synthetic-other-phone")
                .put("kind", "edit").put("editedAtMillis", (System.currentTimeMillis() + 60_000).toString()).put("counter", "0")
                .put("changes", JSONArray(listOf(JSONObject().put("audience", "public").put("recordKey", "products-$productId")
                    .put("fields", JSONObject().put("priceRupees", "100")).put("dependencies", JSONArray())))))
            withTimeout(20_000) {
                while (base.collection("results").document(operation).get(Source.SERVER).awaitResult().getString("status") != "applied") delay(50)
            }
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            assertEquals(100L, shop.snapshot().products.single().priceRupees)
            val checkpoint = shop.liveSyncAppliedRevision(session)
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val localOperation = requireNotNull(intents().single()["operationId"])
            withTimeout(20_000) {
                while (intents().isNotEmpty()) { remote.run(shop, session) { true }; delay(50) }
            }
            assertEquals("superseded", base.collection("results").document(localOperation).get(Source.SERVER).awaitResult().getString("status"))
            assertEquals(checkpoint, shop.liveSyncAppliedRevision(session))
            assertEquals("A superseded optimistic edit must not remain visible after its intent is retired", 100L,
                shop.snapshot().products.single().priceRupees)
        }
    }

    @Test fun workerRecoversCommittedEditWithoutAViewModelOrForegroundDrain() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val operation = requireNotNull(intents().single()["operationId"])
            shopSession.databaseName = name
            shopSession.outboxAccount.value = session.member
            shopSession.liveProductRemote = remote
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            try {
                repository.currentShop()
                val previousIds = manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get().map { it.id }.toSet()
                fun scheduled() = manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get().filter { it.id !in previousIds }
                scheduler.enqueue()
                withTimeout(60_000) {
                    while (scheduled().none { it.state.isFinished }) delay(50)
                }
                assertTrue(scheduled().any { it.state == WorkInfo.State.SUCCEEDED })
                assertTrue("Worker-only recovery must submit the committed live intent",
                    exists("$root/liveGenerations/${session.epoch}/requests/$operation"))
                assertTrue(intents().isEmpty())
                assertEquals("applied", base.collection("results").document(operation).get(Source.SERVER).awaitResult().getString("status"))
                assertEquals(90L, repository.currentShop().snapshot().products.single().priceRupees)
            } finally {
                manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
                manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            }
        }
    }

    @Test fun liveIntentSchedulesRecoveryAfterTheStartupWorkerHasFinished() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shopSession.databaseName = name
            shopSession.outboxAccount.value = session.member
            shopSession.liveProductRemote = remote
            repository.currentShop()
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            val prior = manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get().map { it.id }.toSet()
            val observing = launch { scheduler.observe() }
            try {
                withTimeout(20_000) {
                    while (manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get()
                        .filter { it.id !in prior }.let { it.isEmpty() || it.any { !it.state.isFinished } }) delay(25)
                }
                val startup = manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get().map { it.id }.toSet()
                repository.currentShop().writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
                assertNotNull("A live intent committed after startup must enqueue existing recovery work", withTimeoutOrNull(5_000) {
                    while (manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get().none { it.id !in startup }) delay(25)
                    true
                })
                withTimeout(60_000) { while (intents().isNotEmpty()) delay(25) }
                assertEquals(90L, repository.currentShop().snapshot().products.single().priceRupees)
            } finally {
                observing.cancelAndJoin()
                manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
                manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            }
        }
    }

    // Post-change boundary verification; these are not claimed as test-first RED cycles.
    @Test fun sdkOfflineReopenKeepsOriginalIntentAndReconnectDrainsIt() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            remoteShop.firestore.disableNetwork().awaitResult()
            try {
                shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
                val original = intents().single()
                Shop.open(context, name).use { reopened ->
                    try { remote.run(reopened, session) { true } } catch (offline: FirebaseFirestoreException) {
                        assertEquals(FirebaseFirestoreException.Code.UNAVAILABLE, offline.code)
                    }
                    assertEquals(original, intents().single())
                    assertEquals(90L, reopened.snapshot().products.single().priceRupees)
                    assertFalse(exists("$root/liveGenerations/${session.epoch}/requests/${original["operationId"]}"))
                    remoteShop.firestore.enableNetwork().awaitResult()
                    withTimeout(20_000) { while (intents().isNotEmpty()) { remote.run(reopened, session) { true }; delay(25) } }
                    val request = base.collection("requests").document(requireNotNull(original["operationId"])).get(Source.SERVER).awaitResult()
                    assertEquals(original["editedAtMillis"], request.getString("editedAtMillis"))
                    assertEquals(original["counter"], request.getString("counter"))
                    assertEquals(90L, reopened.snapshot().products.single().priceRupees)
                }
            } finally { remoteShop.firestore.enableNetwork().awaitResult() }
        }
    }

    @Test fun revokedMembershipRetainsWorkAndRestoredPermissionResumesSameOperation() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val original = intents().single()
            seed("$root/members/${session.member.uid}", JSONObject().put("active", false).put("role", "staff")
                .put("permissions", JSONArray(listOf("editProducts"))))
            assertFalse(remote.run(shop, session) { true })
            assertEquals(original, intents().single())
            assertFalse(exists("$root/liveGenerations/${session.epoch}/requests/${original["operationId"]}"))
            seed("$root/members/${session.member.uid}", JSONObject().put("active", true).put("role", "staff")
                .put("permissions", JSONArray(listOf("editProducts"))))
            withTimeout(20_000) { while (intents().isNotEmpty()) { remote.run(shop, session) { true }; delay(25) } }
            assertEquals(original["editedAtMillis"], base.collection("requests").document(requireNotNull(original["operationId"]))
                .get(Source.SERVER).awaitResult().getString("editedAtMillis"))
        }
    }

    @Test fun reopenReusesAcceptedRequestWithoutAddingAnotherCommit() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val original = intents().single()
            val operation = requireNotNull(original["operationId"])
            // Commit the real request, deliberately leave its real result unapplied locally (lost acknowledgment).
            base.collection("requests").document(operation).set(JSONObject(requireNotNull(original["payloadJson"])).toCatalogMap()).awaitResult()
            withTimeout(20_000) {
                while (base.collection("results").document(operation).get(Source.SERVER).awaitResult().getString("status") != "applied") delay(25)
            }
            val accepted = base.collection("head").document("public").get(Source.SERVER).awaitResult().getLong("revision")
            assertEquals(original, intents().single())
            Shop.open(context, name).use { reopened ->
                assertFalse(remote.run(reopened, session) { true })
                assertTrue(intents().isEmpty())
                assertEquals(90L, reopened.snapshot().products.single().priceRupees)
                assertFalse(remote.run(reopened, session) { true })
            }
            assertEquals(accepted, base.collection("head").document("public").get(Source.SERVER).awaitResult().getLong("revision"))
        }
    }

    @Test fun acknowledgingFirstEditPreservesSecondIntentAndItsOptimisticValue() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val first = shop.liveProductOutbox(session).single()
            base.collection("requests").document(first.operationId).set(JSONObject(first.payloadJson).toCatalogMap()).awaitResult()
            withTimeout(20_000) {
                while (base.collection("results").document(first.operationId).get(Source.SERVER).awaitResult().getString("status") != "applied") delay(25)
            }
            val revision = requireNotNull(base.collection("results").document(first.operationId).get(Source.SERVER).awaitResult().getLong("revisions.public"))
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "100") }
            val second = intents().last()
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            assertFalse(shop.acknowledgeLiveProduct(first.copy(payloadDigest = "0".repeat(64)), remoteShop.path, session, revision) { true })
            assertEquals(2, intents().size)
            assertTrue(shop.acknowledgeLiveProduct(first, remoteShop.path, session, revision) { true })
            assertEquals(second, intents().single())
            assertEquals(100L, shop.snapshot().products.single().priceRupees)
            withTimeout(20_000) { while (intents().isNotEmpty()) { remote.run(shop, session) { true }; delay(25) } }
            assertEquals(100L, shop.snapshot().products.single().priceRupees)
        }
    }

    @Test fun clockRejectedPriceIsRetainedButCannotDriveCartQuotesOrMaskLaterAcceptedPrice() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shop.receiveStock("synthetic-arrival", productId, "2", "4")
            val completed = shop.createCart()
            shop.saveCart(completed, 0, "Synthetic receipt", mapOf(productId to "1"))
            val receipt = shop.checkoutNew(completed, 1, "80")
            val cart = shop.createCart()
            shop.saveCart(cart, 0, "Synthetic unfinished cart", mapOf(productId to "1"))
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("UPDATE live_sync_clock SET lastIssuedMillis = ? WHERE id = 1",
                    arrayOf(Math.addExact(System.currentTimeMillis(), 600_000L)))
            }
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val captured = intents().single()
            assertEquals(90L, shop.snapshot().carts.single().lines.single().quotedPriceRupees)
            withTimeout(20_000) {
                while (intents().single()["state"] != "rejected") { remote.run(shop, session) { true }; delay(25) }
            }
            val rejected = intents().single()
            assertEquals("clock-skew", rejected["errorCode"])
            for (field in listOf("operationId", "payloadJson", "payloadDigest", "editedAtMillis", "counter")) {
                assertEquals("Rejected evidence must remain durable: $field", captured[field], rejected[field])
            }
            assertEquals("Rejected future optimism must not remain the selling price", 80L, shop.snapshot().products.single().priceRupees)
            assertEquals(80L, shop.snapshot().carts.single().lines.single().quotedPriceRupees)
            assertEquals(receipt, shop.receipt(completed))
            assertEquals(1L, shop.snapshot().products.single().quantity)
            val accepted = base.collection("publicHeads").document("products-$productId").get(Source.SERVER).awaitResult()
            seed("$root/liveGenerations/${session.epoch}/publicRecords/products-$productId",
                JSONObject(accepted.get("fields") as Map<*, *>).put("priceRupees", "100"))
            withTimeout(20_000) {
                while (base.collection("publicHeads").document("products-$productId").get(Source.SERVER).awaitResult()
                    .getString("fields.priceRupees") != "100") delay(25)
            }
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            assertEquals(100L, shop.snapshot().products.single().priceRupees)
            assertEquals(100L, shop.snapshot().carts.single().lines.single().quotedPriceRupees)
            assertEquals(rejected, intents().single())
            assertEquals(receipt, shop.receipt(completed))
        }
    }

    @Test fun catchUpEpochChangeAfterPageFetchCannotMutateRoomOrEnroll() = runBlocking {
        interruptedEnrollment {
            seed("$root/sync/live", JSONObject().put("schemaVersion", 2).put("minimumClientProtocol", 2)
                .put("datasetId", session.datasetId).put("epoch", UUID.randomUUID().toString()).put("state", "active"))
        }
    }

    @Test fun catchUpMembershipRevocationAfterPageFetchCannotMutateRoomOrEnroll() = runBlocking {
        interruptedEnrollment {
            seed("$root/members/${session.member.uid}", JSONObject().put("active", false).put("role", "staff")
                .put("permissions", JSONArray(listOf("editProducts"))))
        }
    }

    @Test fun catchUpSignOutAfterPageFetchCannotMutateRoomOrEnroll() = runBlocking {
        interruptedEnrollment { auth.signOut() }
    }

    private suspend fun interruptedEnrollment(invalidate: suspend Fixture.() -> Unit) = coroutineScope {
        withFixture {
            val fetched = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val remote = LiveProductOutboxDrain(remoteShop, auth, pageFetched = { fetched.complete(Unit); release.await() })
            val before = shop.snapshot()
            val enrolling = async { remote.enrollExistingProductEdits(shop, session) { true } }
            try {
                withTimeout(20_000) { fetched.await() }
                invalidate()
                release.complete(Unit)
                assertFalse(enrolling.await())
                assertEquals("An old fetched page cannot become visible after epoch invalidation", before, shop.snapshot())
                assertEquals(0L, shop.liveSyncAppliedRevision(session))
                assertNull(shop.liveProductEnrollment(session))
            } finally { release.complete(Unit); enrolling.cancelAndJoin() }
        }
    }

    @Test fun mismatchedResultDigestCannotRetireTheOriginalIntent() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val original = intents().single()
            val operation = requireNotNull(original["operationId"])
            base.collection("requests").document(operation).set(JSONObject(requireNotNull(original["payloadJson"])).toCatalogMap()).awaitResult()
            withTimeout(20_000) {
                while (base.collection("results").document(operation).get(Source.SERVER).awaitResult().getString("status") != "applied") delay(25)
            }
            val realResult = base.collection("results").document(operation).get(Source.SERVER).awaitResult()
            seed("$root/liveGenerations/${session.epoch}/results/$operation",
                JSONObject(requireNotNull(realResult.data)).put("requestDigest", "0".repeat(64)))
            try {
                remote.run(shop, session) { true }
                fail("A nonmatching result must fail closed")
            } catch (mismatch: IllegalArgumentException) { assertEquals("result-identity-mismatch", mismatch.message) }
            val retained = intents().single()
            for (field in listOf("operationId", "payloadJson", "payloadDigest", "editedAtMillis", "counter")) {
                assertEquals(original[field], retained[field])
            }
            assertEquals(90L, shop.snapshot().products.single().priceRupees)
        }
    }

    @Test fun foregroundAndRealWorkerShareTheDrainMutexAndPublishOneCommit() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shopSession.databaseName = name
            shopSession.outboxAccount.value = session.member
            shopSession.liveProductRemote = remote
            val borrowed = repository.currentShop()
            borrowed.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val beforeRevision = requireNotNull(shop.liveSyncAppliedRevision(session))
            val operation = requireNotNull(intents().single()["operationId"])
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            val previous = manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get().map { it.id }.toSet()
            val locked = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val holder = launch { coordinator.withDrainLock { locked.complete(Unit); release.await() } }
            try {
                locked.await()
                scheduler.enqueue()
                withTimeout(20_000) {
                    while (manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get()
                        .none { it.id !in previous && it.state == WorkInfo.State.RUNNING }) delay(25)
                }
                val foreground = async(start = CoroutineStart.UNDISPATCHED) { coordinator.drain(borrowed) }
                assertFalse("Foreground must wait on the same drain mutex", foreground.isCompleted)
                assertFalse(exists("$root/liveGenerations/${session.epoch}/requests/$operation"))
                release.complete(Unit)
                foreground.await()
                withTimeout(60_000) { while (intents().isNotEmpty()) { coordinator.drain(borrowed); delay(25) } }
                assertEquals(Math.addExact(beforeRevision, 1L), base.collection("head").document("public")
                    .get(Source.SERVER).awaitResult().getLong("revision"))
                assertEquals("applied", base.collection("results").document(operation).get(Source.SERVER).awaitResult().getString("status"))
                assertEquals(0L, borrowed.snapshot().products.single().quantity)
            } finally {
                release.complete(Unit)
                holder.cancelAndJoin()
                manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
                manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
            }
        }
    }

    @Test fun twoInstancesPropagateThroughRoomBackedScreens() = runBlocking {
        withFixture {
            val propagated = "Two-instance propagated title"
            val receiverName = "live-two-instance-receiver-${UUID.randomUUID()}.db"
            val arguments = InstrumentationRegistry.getArguments()
            val firestorePort = requireNotNull(arguments.getString("liveFirestorePort")?.toIntOrNull())
            val authPort = requireNotNull(arguments.getString("liveAuthPort")?.toIntOrNull())
            val phoneBApp = FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
                .setApiKey("local-emulator-api-key").setProjectId("demo-bikepart-permissions")
                .setApplicationId("1:123456789:android:123456789").build(), "live-two-instance-${UUID.randomUUID()}")
            val phoneBStore = FirebaseFirestore.getInstance(phoneBApp).apply { useEmulator("127.0.0.1", firestorePort) }
            try {
                val authB = FirebaseAuth.getInstance(phoneBApp).apply { useEmulator("127.0.0.1", authPort) }
                val uidB = requireNotNull(authB.signInAnonymously().awaitResult().user).uid
                seed("$root/members/$uidB", JSONObject().put("active", true).put("role", "staff")
                    .put("permissions", JSONArray(listOf("editProducts"))))
                val phoneB = session.copy(member = ShopMembership(uidB, ShopRole.Staff, setOf(ShopPermission.EditProducts)))
                val phoneBShop = phoneBStore.collection("shops").document(remoteShop.id)
                Shop.open(context, receiverName).use { receiver ->
                    // Same shop/dataset on a second phone: the accepted product baseline is adopted locally.
                    seedCatalog(context, receiverName, shop.snapshot())
                    val listening = launch { LiveShopSync(phoneBShop, authB).listen(receiver, phoneB) { true } }
                    try {
                        // A: real outbound intent -> Functions trigger -> accepted commit.
                        val remote = LiveProductOutboxDrain(remoteShop, auth)
                        assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
                        val product = shop.snapshot().products.single { it.id == productId }
                        shop.writeCatalog(session.member.uid) {
                            editProduct(productId, propagated, product.categoryId, "Two-instance description")
                        }
                        val intent = intents().single()
                        assertEquals("pending", intent["state"])
                        val drained = withTimeoutOrNull(30_000) {
                            while (intents().isNotEmpty()) { remote.run(shop, session) { true }; delay(25) }
                            true
                        }
                        if (drained == null) {
                            val row = intents().first()
                            val operation = row["operationId"]
                            val result = operation?.let { base.collection("results").document(it).get(Source.SERVER).awaitResult() }
                            fail("A intent did not settle: count=${intents().size} state=${row["state"]} kind=${row["kind"]} " +
                                "errorCode=${row["errorCode"]} operation=$operation resultExists=${result?.exists()} result=${result?.data}")
                        }
                        assertEquals("applied", base.collection("results")
                            .document(requireNotNull(intent["operationId"])).get(Source.SERVER).awaitResult().getString("status"))
                        assertEquals(propagated, shop.snapshot().products.single { it.id == productId }.title)
                        // B: the real listener applied A's accepted commit into B's own Room.
                        val applied = withTimeoutOrNull(30_000) {
                            while (receiver.snapshot().products.single { it.id == productId }.title != propagated) delay(25)
                            true
                        }
                        if (applied == null) {
                            val commits = base.collection("publicCommits").get(Source.SERVER).awaitResult()
                            fail("B Room did not apply A's commit: listenerActive=${listening.isActive} " +
                                "cursor=${receiver.liveSyncAppliedRevision(phoneB)} " +
                                "title=${receiver.snapshot().products.single { it.id == productId }.title} " +
                                "commits=${commits.size()} commitIds=${commits.documents.map { it.id }} " +
                                "dataset=${receiver.snapshot().datasetId} head=${base.collection("head").document("public").get(Source.SERVER).awaitResult().data}")
                        }
                        assertEquals("An applied remote commit must not echo an editable intent on B", 0L, outboxCount(receiverName))
                    } finally { listening.cancelAndJoin() }
                }
                // B's shipped screen reads B's Room (the listener has already written the row).
                shopSession.databaseName = receiverName
                ActivityScenario.launch(MainActivity::class.java).use {
                    await("New sale")
                    tab("Stock")
                    await(propagated)
                    compose.onNodeWithText(propagated).assertExists()
                }
            } finally {
                try { phoneBStore.terminate().awaitResult() } finally { phoneBApp.delete(); context.deleteDatabase(receiverName) }
            }
        }
    }

    @Test fun newOfflineProductAndOpeningReachSecondRoomWithoutCatalogPublication() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val receiverName = "live-created-receiver-${UUID.randomUUID()}.db"
            try { Shop.open(context, receiverName).use { receiver ->
                // Explicit same-dataset fixture enrollment; no remote legacy publication/checkpoint is created.
                seedCatalog(context, receiverName, shop.snapshot())
                val listening = launch { LiveShopSync(remoteShop, auth).listen(receiver, session) { true } }
                try {
                    withTimeout(20_000) { while ((receiver.liveSyncAppliedRevision(session) ?: 0L) < requireNotNull(shop.liveSyncAppliedRevision(session))) delay(25) }
                    remoteShop.firestore.disableNetwork().awaitResult()
                    val id = shop.writeCatalog(session.member.uid) {
                        createProduct("Synthetic offline creation", createCategory("Synthetic created category"), "Local first", "3", "80", buyingPriceRupees = "41")
                    }
                    val original = intents().single()
                    assertEquals("create-product", original["kind"])
                    assertEquals("pending", original["state"])
                    assertEquals(3L, shop.snapshot().products.single { it.id == id }.quantity)
                    assertFalse(exists("$root/stockBalances/$id"))
                    Shop.open(context, name).use { reopened ->
                        assertEquals(original, intents().single())
                        remoteShop.firestore.enableNetwork().awaitResult()
                        withTimeout(20_000) { while (intents().isNotEmpty()) { remote.run(reopened, session) { true }; delay(25) } }
                    }
                    withTimeout(20_000) { while (receiver.snapshot().products.none { it.id == id }) delay(25) }
                    val first = shop.snapshot().products.single { it.id == id }
                    val second = receiver.snapshot().products.single { it.id == id }
                    assertEquals(first.sku, second.sku)
                    assertEquals(first.categoryId, second.categoryId)
                    assertEquals(3L, second.quantity)
                    assertEquals(0L, second.buyingPriceRupees)
                    assertEquals(1, shop.openingHistory(id).size)
                    assertEquals(1, receiver.openingHistory(id).size)
                    assertEquals(shop.openingHistory(id).single().quantity, receiver.openingHistory(id).single().quantity)
                    assertEquals(original["operationId"], remoteShop.collection("stockBalances").document(id).get(Source.SERVER).awaitResult().getString("operationId"))
                    assertEquals(3L, remoteShop.collection("stockBalances").document(id).get(Source.SERVER).awaitResult().getLong("onHand"))
                    assertFalse(exists("$root/roomCatalog/active"))
                    val after = shop.snapshot()
                    assertFalse(remote.run(shop, session) { true })
                    assertEquals(after, shop.snapshot())
                } finally { remoteShop.firestore.enableNetwork().awaitResult(); listening.cancelAndJoin() }
            } } finally { context.deleteDatabase(receiverName) }
        }
    }

    @Test fun adminCreationSyncsCurrentAndHistoricalBuyingCostsSeparately() = runBlocking {
        withFixture(role = ShopRole.Admin) {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val receiverName = "live-private-cost-receiver-${UUID.randomUUID()}.db"
            try { Shop.open(context, receiverName).use { receiver ->
                val initial = shop.snapshot()
                seedCatalog(context, receiverName, initial)
                val listening = launch { LiveShopSync(remoteShop, auth).listen(receiver, session) { true } }
                try {
                    withTimeout(20_000) { while ((receiver.liveSyncAppliedRevision(session) ?: 0L) < requireNotNull(shop.liveSyncAppliedRevision(session))) delay(25) }
                    remoteShop.firestore.disableNetwork().awaitResult()
                    val category = shop.snapshot().categories.first().id
                    val id = shop.writeCatalog(session.member) {
                        createProduct("Synthetic Admin cost", category, "", "3", "150", buyingPriceRupees = "100")
                    }
                    val original = intents()
                    assertEquals(2, original.size)
                    val creationId = original.single { it["kind"] == "create-product" }["operationId"]
                    Shop.open(context, name).use { reopened ->
                        assertEquals(original, intents())
                        remoteShop.firestore.enableNetwork().awaitResult()
                        withTimeout(30_000) { while (intents().isNotEmpty()) { remote.run(reopened, session) { true }; delay(25) } }
                    }
                    withTimeout(30_000) {
                        while (receiver.snapshot().products.none { it.id == id && it.buyingPriceRupees == 100L } ||
                            receiver.openingHistory(id).singleOrNull()?.buyingPriceRupees != 100L) delay(25)
                    }
                    assertEquals(3L, receiver.snapshot().products.single { it.id == id }.quantity)
                    // Deterministically reverse delivery in a separate synthetic Room.
                    val reverseName = "live-private-before-public-${UUID.randomUUID()}.db"
                    try { Shop.open(context, reverseName).use { reverse ->
                        seedCatalog(context, reverseName, initial)
                        val base = remoteShop.collection("liveGenerations").document(session.epoch)
                        val privateDocs = base.collection("privateCommits").get(Source.SERVER).awaitResult().documents
                            .sortedBy { it.id.toLong() }
                        assertEquals(1, privateDocs.size)
                        val privatePayload = JSONObject(requireNotNull(privateDocs.single().data)).toString()
                        assertFalse(reverse.stageLiveCommit(privatePayload, session) { true })
                        assertEquals(0L, reverse.liveSyncAppliedRevision(session, "private"))
                        assertFalse(reverse.retryDeferredPrivateCost(session) { true })
                        assertEquals(0L, reverse.liveSyncAppliedRevision(session, "private"))
                        val staff = session.copy(member = ShopMembership("synthetic-staff", ShopRole.Staff, emptySet()))
                        assertFalse(reverse.retryDeferredPrivateCost(staff) { true })
                        val publicDocs = base.collection("publicCommits").get(Source.SERVER).awaitResult().documents
                            .sortedBy { it.id.toLong() }
                        for (document in publicDocs) reverse.stageLiveCommit(JSONObject(requireNotNull(document.data)).toString(), session) { true }
                        assertTrue(reverse.retryDeferredPrivateCost(session) { true })
                        assertEquals(1L, reverse.liveSyncAppliedRevision(session, "private"))
                        assertEquals(100L, reverse.snapshot().products.single { it.id == id }.buyingPriceRupees)
                        assertEquals(100L, reverse.openingHistory(id).single().buyingPriceRupees)
                        assertEquals(3L, reverse.snapshot().products.single { it.id == id }.quantity)
                        assertFalse(reverse.retryDeferredPrivateCost(session) { true })
                    } } finally { context.deleteDatabase(reverseName) }
                    shop.writeCatalog(session.member) {
                        editProduct(id, "Synthetic Admin cost", category, "", buyingPriceRupees = "180")
                    }
                    withTimeout(30_000) { while (intents().isNotEmpty()) { remote.run(shop, session) { true }; delay(25) } }
                    withTimeout(30_000) { while (receiver.snapshot().products.single { it.id == id }.buyingPriceRupees != 180L) delay(25) }
                    assertEquals(100L, receiver.openingHistory(id).single().buyingPriceRupees)
                    assertEquals(3L, receiver.openingHistory(id).single().quantity)
                    assertEquals(3L, receiver.snapshot().products.single { it.id == id }.quantity)
                    assertEquals(creationId, remoteShop.collection("stockBalances").document(id).get(Source.SERVER).awaitResult().getString("operationId"))
                    assertEquals(3L, remoteShop.collection("stockBalances").document(id).get(Source.SERVER).awaitResult().getLong("onHand"))
                    // The fixture's pre-existing product was imported through console records, not
                    // a create-product opening command. For fresh setup, represent its real seeded
                    // baseline (category + product) explicitly; only the new product comes from
                    // replayed create-product/stockInitializations, so no opening proof is invented.
                    for (key in listOf("categories-$category", "products-$productId")) {
                        val prior = base.collection("publicHeads").document(key).get(Source.SERVER).awaitResult()
                        seed("$root/liveGenerations/${session.epoch}/publicHeads/$key",
                            JSONObject(requireNotNull(prior.data)).put("recordedAtMillis", 1_000L))
                    }
                    seed("$root/stockBalances/$productId", JSONObject().put("datasetId", session.datasetId)
                        .put("onHand", 0).put("revision", 0).put("operationId", "")
                        .put("allocationDesignationId", "").put("allocatedQuantity", 0))
                    val freshName = "live-private-fresh-${UUID.randomUUID()}.db"
                    try { Shop.open(context, freshName).use { fresh ->
                        val downloader = com.nadim.bikepart.sync.PhoneSetupDownloader(context, remoteShop, auth)
                        val result = downloader.setup(
                            target = fresh, member = session.member, sessionCurrent = { true },
                            expected = com.nadim.bikepart.sync.VerifiedShop(session.datasetId, session.epoch),
                            stagedShopFactory = { downloader.productionStagedShop(it) },
                            validateAndActivate = { staged, verified ->
                                assertEquals(180L, staged.snapshot().products.single { it.id == id }.buyingPriceRupees)
                                assertEquals(100L, staged.openingHistory(id).single().buyingPriceRupees)
                                val capture = staged.captureLocalBackup()
                                try { staged.validateLocalRestore(capture.file).use { restored ->
                                    assertEquals(180L, restored.snapshot.products.single { it.id == id }.buyingPriceRupees)
                                    assertEquals(100L, restored.snapshot.openings.getValue(id).buyingPriceRupees)
                                    assertEquals(3L, restored.snapshot.products.single { it.id == id }.quantity)
                                    fresh.activateStagedRestore(restored, confirmed = true, expectedDatasetId = verified.datasetId)
                                } } finally { capture.file.delete() }
                            },
                        )
                        assertTrue("fresh Admin setup: $result", result == com.nadim.bikepart.sync.SetupResult.Ready)
                    } } finally { context.deleteDatabase(freshName) }
                } finally { remoteShop.firestore.enableNetwork().awaitResult(); listening.cancelAndJoin() }
            } } finally { context.deleteDatabase(receiverName) }
        }
    }

    @Test fun freshAdminSetupKeepsNewerPrivateBuyingPriceAfterHistoricalArrival() = runBlocking {
        withFixture(role = ShopRole.Admin) {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val category = shop.snapshot().categories.first().id
            val id = shop.writeCatalog(session.member) {
                createProduct("Synthetic cost after receipt", category, "", "3", "250", buyingPriceRupees = "100")
            }
            suspend fun drain() = withTimeout(30_000) {
                while (intents().isNotEmpty()) { remote.run(shop, session) { true }; delay(25) }
            }
            suspend fun currentRemoteCost() = base.collection("privateHeads").document("productCosts-$id")
                .get(Source.SERVER).awaitResult().getString("fields.buyingPrice")
            suspend fun openingRemoteCost() = base.collection("privateHeads").document("openingCosts-$id")
                .get(Source.SERVER).awaitResult().getString("fields.buyingPrice")
            drain()
            assertEquals("100", currentRemoteCost())
            assertEquals("100", openingRemoteCost())
            val balanceRef = remoteShop.collection("stockBalances").document(id)
            assertEquals(3L, balanceRef.get(Source.SERVER).awaitResult().getLong("onHand"))

            val arrival = UUID.randomUUID().toString()
            shop.receiveStock(arrival, id, "2", "120", actorUid = session.member.uid, sharePrivateCost = true)
            assertEquals(120L, shop.snapshot().products.single { it.id == id }.buyingPriceRupees)
            val movement = shop.stockSyncOutbox().single { it.operationId == arrival }
            assertEquals(120L, JSONObject(movement.payload).getLong("unitCostRupees"))
            val stock = com.nadim.bikepart.sync.StockSync(remoteShop, auth)
            assertTrue(stock.uploadStockMovement(movement) is com.nadim.bikepart.sync.MovementUploadResult.Confirmed)
            // Real repeated upload must be acknowledged without applying another deduction/delivery.
            assertTrue(stock.uploadStockMovement(movement) is com.nadim.bikepart.sync.MovementUploadResult.Confirmed)
            shop.acknowledgeStockSync(arrival)
            drain()
            val receipt = remoteShop.collection("stockOperations").document(arrival).get(Source.SERVER).awaitResult()
            assertEquals("confirmed", receipt.getString("outcome"))
            assertEquals(120L, JSONObject(requireNotNull(receipt.getString("payloadJson"))).getLong("unitCostRupees"))
            assertEquals(3L, receipt.getLong("beforeBalance"))
            assertEquals(5L, receipt.getLong("resultBalance"))
            assertEquals(5L, balanceRef.get(Source.SERVER).awaitResult().getLong("onHand"))
            assertEquals("120", currentRemoteCost())
            assertEquals("100", openingRemoteCost())

            shop.writeCatalog(session.member) {
                editProduct(id, "Synthetic cost after receipt", category, "", buyingPriceRupees = "180")
            }
            drain()
            assertEquals("180", currentRemoteCost())
            assertEquals("100", openingRemoteCost())
            assertEquals(180L, shop.snapshot().products.single { it.id == id }.buyingPriceRupees)
            assertEquals(120L, shop.observeArrivalHistory(id).first().rows.single().unitCostRupees)
            assertEquals(100L, shop.openingHistory(id).single().buyingPriceRupees)
            assertTrue(shop.stockSyncOutbox().isEmpty())
            val confirmedHistory = remoteShop.collection("stockOperations").whereEqualTo("productId", id)
                .get(Source.SERVER).awaitResult().documents
            assertEquals(listOf("arrival", "opening"), confirmedHistory.map { it.getString("kind") }.sortedBy { it })
            assertEquals(arrival, confirmedHistory.single { it.getString("kind") == "arrival" }.id)
            val publicRevision = base.collection("head").document("public").get(Source.SERVER).awaitResult().getLong("revision")
            val privateRevision = base.collection("head").document("private").get(Source.SERVER).awaitResult().getLong("revision")
            assertNotNull(publicRevision)
            assertNotNull(privateRevision)

            // Same seeded baseline evidence as the existing #264 test: only the
            // new product has an opening created via a real committed command.
            for (key in listOf("categories-$category", "products-$productId")) {
                val prior = base.collection("publicHeads").document(key).get(Source.SERVER).awaitResult()
                seed("$root/liveGenerations/${session.epoch}/publicHeads/$key",
                    JSONObject(requireNotNull(prior.data)).put("recordedAtMillis", 1_000L))
            }
            seed("$root/stockBalances/$productId", JSONObject().put("datasetId", session.datasetId)
                .put("onHand", 0).put("revision", 0).put("operationId", "")
                .put("allocationDesignationId", "").put("allocatedQuantity", 0))

            val freshName = "fresh-cost-arrival-${UUID.randomUUID()}.db"
            try { Shop.open(context, freshName).use { fresh ->
                assertTrue(fresh.isUnsetLocalSeed())
                val downloader = com.nadim.bikepart.sync.PhoneSetupDownloader(context, remoteShop, auth)
                lateinit var staging: Shop
                var beforeHistory: Long? = null
                var afterHistory: Long? = null
                val result = downloader.setup(
                    target = fresh, member = session.member, sessionCurrent = { true },
                    expected = com.nadim.bikepart.sync.VerifiedShop(session.datasetId, session.epoch),
                    stagedShopFactory = { dataset -> downloader.productionStagedShop(dataset).also { staging = it } },
                    onStage = { stage ->
                        if (stage == com.nadim.bikepart.sync.SetupStage.History) runBlocking {
                            beforeHistory = staging.snapshot().products.single { it.id == id }.buyingPriceRupees
                            assertEquals("verified private current cost before stock replay", 180L, beforeHistory)
                            assertEquals(privateRevision, staging.liveSyncAppliedRevision(session, "private"))
                            assertEquals(publicRevision, staging.liveSyncAppliedRevision(session))
                        }
                    },
                    validateAndActivate = { staged, verified ->
                        afterHistory = staged.snapshot().products.single { it.id == id }.buyingPriceRupees
                        assertEquals(120L, staged.observeArrivalHistory(id).first().rows.single().unitCostRupees)
                        assertEquals(100L, staged.openingHistory(id).single().buyingPriceRupees)
                        val capture = staged.captureLocalBackup()
                        try { staged.validateLocalRestore(capture.file).use { restored ->
                            fresh.activateStagedRestore(restored, confirmed = true, expectedDatasetId = verified.datasetId)
                        } } finally { capture.file.delete() }
                    },
                )
                assertEquals("fresh setup result; verified before history=$beforeHistory, after history=$afterHistory", com.nadim.bikepart.sync.SetupResult.Ready, result)
                assertEquals(180L, beforeHistory)
                Shop.open(context, freshName).use { reopened ->
                    assertEquals(5L, reopened.snapshot().products.single { it.id == id }.quantity)
                    assertEquals(120L, reopened.observeArrivalHistory(id).first().rows.single().unitCostRupees)
                    assertEquals(100L, reopened.openingHistory(id).single().buyingPriceRupees)
                    assertEquals(3L, reopened.openingHistory(id).single().quantity)
                    assertTrue(reopened.stockSyncOutbox().isEmpty())
                    assertEquals("fresh activation: private cost before history=$beforeHistory, after history=$afterHistory; arrival=120, opening=100, stock=5, one receipt",
                        180L, reopened.snapshot().products.single { it.id == id }.buyingPriceRupees)
                }
            } } finally { context.deleteDatabase(freshName) }
        }
    }

    @Test fun delayedStockHistoryCannotReplaceAnAcceptedZeroBuyingPrice() = runBlocking {
        withFixture(role = ShopRole.Admin) {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val initial = shop.snapshot()
            val category = initial.categories.first().id
            val id = shop.writeCatalog(session.member) {
                createProduct("Synthetic late arrival", category, "", "3", "250", buyingPriceRupees = "100")
            }
            suspend fun drain() = withTimeout(30_000) {
                while (intents().isNotEmpty()) { remote.run(shop, session) { true }; delay(25) }
            }
            drain()
            val arrival = UUID.randomUUID().toString()
            shop.receiveStock(arrival, id, "2", "120", actorUid = session.member.uid, sharePrivateCost = true)
            assertEquals(120L, shop.snapshot().products.single { it.id == id }.buyingPriceRupees)
            val movement = shop.stockSyncOutbox().single { it.operationId == arrival }
            val stock = com.nadim.bikepart.sync.StockSync(remoteShop, auth)
            assertTrue(stock.uploadStockMovement(movement) is com.nadim.bikepart.sync.MovementUploadResult.Confirmed)
            shop.acknowledgeStockSync(arrival)
            drain()
            shop.writeCatalog(session.member) {
                editProduct(id, "Synthetic late arrival", category, "", buyingPriceRupees = "0")
            }
            drain()
            val currentHead = base.collection("privateHeads").document("productCosts-$id").get(Source.SERVER).awaitResult()
            assertEquals("0", currentHead.getString("fields.buyingPrice"))
            val privateRevision = requireNotNull(base.collection("head").document("private")
                .get(Source.SERVER).awaitResult().getLong("revision"))
            assertTrue(privateRevision > 0)

            // Real receiver first sees the accepted private cost; only after
            // that do we start its stock-history listener to force late delivery.
            val receiverName = "live-delayed-cost-${UUID.randomUUID()}.db"
            try { Shop.open(context, receiverName).use { receiver ->
                seedCatalog(context, receiverName, initial)
                val catalogListener = launch { LiveShopSync(remoteShop, auth).listen(receiver, session) { true } }
                try {
                    withTimeout(30_000) {
                        while (receiver.snapshot().products.none { it.id == id } ||
                            receiver.liveSyncAppliedRevision(session, "private") != privateRevision) delay(25)
                    }
                    assertEquals(0L, receiver.snapshot().products.single { it.id == id }.buyingPriceRupees)
                    assertEquals(100L, receiver.openingHistory(id).single().buyingPriceRupees)
                    assertTrue(receiver.observeArrivalHistory(id).first().rows.isEmpty())
                    suspend fun verifyLateHistory() {
                        val stockListener = launch { stock.listen(receiver, session.member) { true } }
                        try {
                            withTimeout(15_000) {
                                receiver.observeArrivalHistory(id).first { it.rows.size == 1 }
                                while (receiver.snapshot().products.single { it.id == id }.quantity != 5L) delay(25)
                            }
                            assertEquals(120L, receiver.observeArrivalHistory(id).first().rows.single().unitCostRupees)
                            assertEquals(100L, receiver.openingHistory(id).single().buyingPriceRupees)
                            assertEquals("accepted zero must survive late historical arrival", 0L,
                                receiver.snapshot().products.single { it.id == id }.buyingPriceRupees)
                        } finally { stockListener.cancelAndJoin() }
                    }
                    verifyLateHistory()
                    verifyLateHistory()
                } finally { catalogListener.cancelAndJoin() }
            } } finally { context.deleteDatabase(receiverName) }
        }
    }

    @Test fun acceptedCreationLostAcknowledgmentReopensWithoutAddingOpeningTwice() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val id = shop.writeCatalog(session.member.uid) {
                createProduct("Synthetic lost creation response", createCategory("Synthetic created category"), "", "3", "80")
            }
            val original = intents().single()
            val operation = requireNotNull(original["operationId"])
            base.collection("requests").document(operation).set(JSONObject(requireNotNull(original["payloadJson"])).toCatalogMap()).awaitResult()
            withTimeout(20_000) { while (base.collection("results").document(operation).get(Source.SERVER).awaitResult().getString("status") != "applied") delay(25) }
            val revision = base.collection("head").document("public").get(Source.SERVER).awaitResult().getLong("revision")
            assertEquals(original, intents().single())
            Shop.open(context, name).use { reopened ->
                assertFalse(remote.run(reopened, session) { true })
                assertTrue(intents().isEmpty())
                assertEquals(3L, reopened.snapshot().products.single { it.id == id }.quantity)
                assertEquals(1, reopened.openingHistory(id).size)
                assertFalse(remote.run(reopened, session) { true })
            }
            assertEquals(revision, base.collection("head").document("public").get(Source.SERVER).awaitResult().getLong("revision"))
            assertEquals(3L, remoteShop.collection("stockBalances").document(id).get(Source.SERVER).awaitResult().getLong("onHand"))
        }
    }

    @Test fun editQueuedBeforeCreationAcceptanceBecomesUploadableWithoutAnotherEnrollmentAction() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val id = shop.writeCatalog(session.member.uid) {
                createProduct("Synthetic created then edited", createCategory("Synthetic created category"), "", "3", "80")
            }
            val creation = requireNotNull(intents().single()["operationId"])
            shop.writeCatalog(session.member.uid) { setSellingPrice(id, "90") }
            val edit = intents().single { it["operationId"] != creation }
            assertEquals("awaiting-enrollment", edit["state"])
            withTimeout(20_000) { while (intents().any { it["operationId"] == creation }) { remote.run(shop, session) { true }; delay(25) } }
            val remaining = intents().single()
            assertEquals("Accepting creation must release its dependent edit without manual enrollment", "pending", remaining["state"])
            for (field in listOf("operationId", "payloadJson", "payloadDigest", "editedAtMillis", "counter")) assertEquals(edit[field], remaining[field])
            assertEquals(90L, shop.snapshot().products.single { it.id == id }.priceRupees)
            withTimeout(20_000) { while (intents().isNotEmpty()) { remote.run(shop, session) { true }; delay(25) } }
            assertEquals("90", base.collection("publicHeads").document("products-$id").get(Source.SERVER).awaitResult().getString("fields.priceRupees"))
            assertEquals(3L, remoteShop.collection("stockBalances").document(id).get(Source.SERVER).awaitResult().getLong("onHand"))
            assertEquals(1, shop.openingHistory(id).size)
        }
    }

    @Test fun durableDeleteAndExplicitAdminRestoreConvergeThroughRealBackendAndSecondRoom() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val receiverName = "live-lifecycle-receiver-${UUID.randomUUID()}.db"
            try { Shop.open(context, receiverName).use { receiver ->
                seedCatalog(context, receiverName, shop.snapshot())
                val listening = launch { LiveShopSync(remoteShop, auth).listen(receiver, session) { true } }
                try {
                    shop.deleteProduct(productId, session.member)
                    val deletion = intents().single()
                    assertEquals("pending", deletion["state"])
                    Shop.open(context, name).use { reopened ->
                        assertTrue(reopened.snapshot().products.single().deleted)
                        assertEquals(deletion, intents().single())
                        withTimeout(20_000) { while (intents().isNotEmpty()) { remote.run(reopened, session) { true }; delay(25) } }
                    }
                    withTimeout(20_000) { while (!receiver.snapshot().products.single().deleted) delay(25) }
                    val deletedHead = base.collection("publicHeads").document("products-$productId").get(Source.SERVER).awaitResult()
                    assertEquals(true, deletedHead.getBoolean("deleted"))
                    assertEquals(deletion["operationId"], deletedHead.getString("stamps.\$deleted.operationId"))
                    assertEquals(deletion["editedAtMillis"], deletedHead.getString("stamps.\$deleted.editedAtMillis"))
                    val tombstoneRevision = base.collection("head").document("public").get(Source.SERVER).awaitResult().getLong("revision")
                    assertFalse(remote.run(shop, session) { true })
                    assertEquals(tombstoneRevision, base.collection("head").document("public").get(Source.SERVER).awaitResult().getLong("revision"))
                } finally { listening.cancelAndJoin() }
                // Only a currently verified Admin can explicitly restore; no ownership/ID rewrite.
                seed("$root/members/${session.member.uid}", JSONObject().put("active", true).put("role", "admin").put("permissions", JSONArray()))
                val adminSession = session.copy(member = ShopMembership(session.member.uid, ShopRole.Admin, emptySet()))
                assertTrue(remote.enrollExistingProductEdits(shop, adminSession) { true })
                val restorationListening = launch { LiveShopSync(remoteShop, auth).listen(receiver, adminSession) { true } }
                try {
                    shop.restoreProduct(productId, adminSession.member)
                    val restoration = intents().single()
                    assertEquals("restore", restoration["kind"])
                    assertEquals("pending", restoration["state"])
                    withTimeout(20_000) { while (intents().isNotEmpty()) { remote.run(shop, adminSession) { true }; delay(25) } }
                    withTimeout(20_000) { while (receiver.snapshot().products.single().deleted) delay(25) }
                    assertFalse(shop.snapshot().products.single().deleted)
                    assertEquals(productId, receiver.snapshot().products.single().id)
                    assertEquals(shop.snapshot().products.single().sku, receiver.snapshot().products.single().sku)
                    assertEquals(false, base.collection("publicHeads").document("products-$productId").get(Source.SERVER).awaitResult().getBoolean("deleted"))
                    assertEquals(0L, receiver.snapshot().products.single().quantity)
                    assertFalse(exists("$root/stockBalances/$productId"))
                } finally { restorationListening.cancelAndJoin() }
            } } finally { context.deleteDatabase(receiverName) }
        }
    }

    @Test fun staleOfflineEditUploadedAfterConsoleDeleteIsRejectedWithoutResurrection() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            shop.writeCatalog(session.member.uid) { setSellingPrice(productId, "90") }
            val edit = intents().single()
            withContext(Dispatchers.IO) {
                val connection = URI("$root/liveGenerations/${session.epoch}/publicRecords/products-$productId").toURL().openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "DELETE"
                    connection.setRequestProperty("Authorization", "Bearer owner")
                    connection.connectTimeout = 5_000; connection.readTimeout = 5_000
                    assertEquals(200, connection.responseCode)
                } finally { connection.disconnect() }
            }
            withTimeout(20_000) {
                while (base.collection("publicHeads").document("products-$productId").get(Source.SERVER).awaitResult().getBoolean("deleted") != true) delay(25)
            }
            withTimeout(20_000) {
                while (intents().single()["state"] != "rejected") { remote.run(shop, session) { true }; delay(25) }
            }
            val rejected = intents().single()
            assertEquals("product-deleted", rejected["errorCode"])
            for (field in listOf("operationId", "payloadJson", "payloadDigest", "editedAtMillis", "counter")) assertEquals(edit[field], rejected[field])
            assertTrue(shop.snapshot().products.single().deleted)
            assertEquals(80L, shop.snapshot().products.single().priceRupees)
            assertEquals("rejected", base.collection("results").document(requireNotNull(edit["operationId"])).get(Source.SERVER).awaitResult().getString("status"))
            assertFalse(exists("$root/stockBalances/$productId"))
        }
    }

    @Test fun completedContactAcrossTwoRoomsUsesActualReceiptAndPrivateProjection() = runBlocking {
        withFixture(role = ShopRole.Admin) {
            fencedCheckoutRow(7) // seeds the existing accepted catalog and authoritative stock head
            shop.correctStock(UUID.randomUUID().toString(), productId,
                com.nadim.bikepart.shop.CorrectionKind.PhysicalCount, "3", "Synthetic stock setup")
            val cart = shop.createSaleDraft()
            val version = shop.saveCart(cart, 0L, "Synthetic buyer", mapOf(productId to "1"),
                customerPhone = "+1 202 555 0100", customerAddress = "Synthetic contact lane")
            val attempt = shop.prepareOnlineCheckout(cart, version, "80", session.member.uid)
            val transport = com.nadim.bikepart.sync.CustomerContactSync(remoteShop, auth)
            assertTrue(shop.customerContactOutbox().isEmpty())
            val result = com.nadim.bikepart.sync.StagedStockCheckout(remoteShop).upload(attempt, online = true)
                as com.nadim.bikepart.sync.SaleUploadResult.Confirmed
            assertTrue(shop.applyConfirmedSale(session.datasetId, result.payload, result.saleLines,
                settleStock = true, acknowledgeQueuedSale = true, confirmedActorUid = session.member.uid))
            assertTrue(shop.applyConfirmedSale(session.datasetId, result.payload, result.saleLines,
                settleStock = true, acknowledgeQueuedSale = true, confirmedActorUid = session.member.uid))
            assertEquals(1, shop.customerContactOutbox().size)
            withTimeout(30_000) {
                while (shop.customerContactOutbox().isNotEmpty()) { transport.drain(shop, session) { true }; delay(100) }
            }
            val remoteReceipt = remoteShop.collection("sales").document(cart).get(Source.SERVER).awaitResult()
            assertFalse(remoteReceipt.data.toString().contains("Synthetic contact lane"))
            assertEquals(1, remoteShop.collection("sales").get(Source.SERVER).awaitResult().size())
            assertEquals(2L, remoteShop.collection("stockBalances").document(productId).get(Source.SERVER).awaitResult().getLong("onHand"))
            val receiverName = "contact-receiver-${UUID.randomUUID()}.db"
            try {
                seedCatalog(context, receiverName, shop.snapshot())
                Shop.open(context, receiverName).use { receiver ->
                    val records = requireNotNull(transport.read(session) { true })
                    assertTrue(receiver.applyCustomerContacts(records, session) { true })
                    assertEquals("Synthetic contact lane", receiver.findCustomerContacts("5550100").single().address)
                    assertEquals("Synthetic buyer", receiver.findCustomerContacts("5550100").single().name)
                }
            } finally { context.deleteDatabase(receiverName) }
        }
    }

    @Test fun onlineAttemptCapturesTheAuthoritativeLifecycleFenceBeforeStaging() = runBlocking {
        withFixture {
            val row = fencedCheckoutRow(7)
            val result = runCatching { com.nadim.bikepart.sync.StagedStockCheckout(remoteShop) {
                if (it == com.nadim.bikepart.sync.StagedCheckoutBoundary.HoldStaged) throw CheckoutFencePaused()
            }.upload(row, online = true) }
            assertTrue("A current v2 checkout must stage with the captured fence, not fail admission: $result",
                result.exceptionOrNull() is CheckoutFencePaused)
            val attempt = remoteShop.collection("stockCheckoutAttempts").document(row.operationId).get(Source.SERVER).awaitResult()
            assertEquals(session.epoch, attempt.getString("lifecycleEpoch"))
            assertEquals(7L, attempt.getLong("lifecycleFence"))
            assertFalse(remoteShop.collection("sales").document(row.operationId).get(Source.SERVER).awaitResult().exists())
        }
    }

    @Test fun unrelatedDeletionAfterStagingCancelsHoldsAndRequiresExplicitFreshAttempt() = runBlocking {
        withFixture {
            val row = fencedCheckoutRow(7)
            val staged = com.nadim.bikepart.sync.StagedStockCheckout(remoteShop) {
                if (it == com.nadim.bikepart.sync.StagedCheckoutBoundary.HoldStaged) acceptUnrelatedDeletion()
            }
            val outcome = runCatching { staged.upload(row, online = true) }
            assertTrue("A fenced checkout must return a reload conflict and release its holds: $outcome", outcome.isSuccess)
            assertEquals(com.nadim.bikepart.sync.SaleUploadResult.Conflict("product-lifecycle-changed"), outcome.getOrThrow())
            val attemptRef = remoteShop.collection("stockCheckoutAttempts").document(row.operationId)
            val canceled = attemptRef.get(Source.SERVER).awaitResult()
            assertEquals("canceled", canceled.getString("state"))
            assertEquals(7L, canceled.getLong("lifecycleFence"))
            val oldId = canceled.getString("attemptId")
            val balance = remoteShop.collection("stockBalances").document(productId).get(Source.SERVER).awaitResult()
            assertEquals(3L, balance.getLong("onHand"))
            assertNull(balance.get("checkoutHold"))
            assertFalse(remoteShop.collection("sales").document(row.operationId).get(Source.SERVER).awaitResult().exists())
            // A separate explicit retry may capture the new barrier; no automatic
            // retry of the invalidated in-flight sale is allowed above.
            assertTrue(com.nadim.bikepart.sync.StagedStockCheckout(remoteShop).upload(row, online = true)
                is com.nadim.bikepart.sync.SaleUploadResult.Confirmed)
            val fresh = attemptRef.get(Source.SERVER).awaitResult()
            assertEquals(8L, fresh.getLong("lifecycleFence"))
            assertNotEquals(oldId, fresh.getString("attemptId"))
            assertEquals(2L, remoteShop.collection("stockBalances").document(productId).get(Source.SERVER).awaitResult().getLong("onHand"))
        }
    }

    @Test fun resumedStagedAttemptCannotSilentlyRefreshItsFenceAfterDeletion() = runBlocking {
        withFixture {
            val row = fencedCheckoutRow(7)
            val paused = runCatching { com.nadim.bikepart.sync.StagedStockCheckout(remoteShop) {
                if (it == com.nadim.bikepart.sync.StagedCheckoutBoundary.HoldStaged) throw CheckoutFencePaused()
            }.upload(row, online = true) }
            assertTrue(paused.exceptionOrNull() is CheckoutFencePaused)
            val reference = remoteShop.collection("stockCheckoutAttempts").document(row.operationId)
            val prior = reference.get(Source.SERVER).awaitResult()
            acceptUnrelatedDeletion()
            assertEquals(com.nadim.bikepart.sync.SaleUploadResult.Conflict("product-lifecycle-changed"),
                com.nadim.bikepart.sync.StagedStockCheckout(remoteShop).upload(row, online = true))
            val canceled = reference.get(Source.SERVER).awaitResult()
            assertEquals("canceled", canceled.getString("state"))
            assertEquals(prior.getString("attemptId"), canceled.getString("attemptId"))
            assertEquals(7L, canceled.getLong("lifecycleFence"))
            assertNull(remoteShop.collection("stockBalances").document(productId).get(Source.SERVER).awaitResult().get("checkoutHold"))
            assertFalse(remoteShop.collection("sales").document(row.operationId).get(Source.SERVER).awaitResult().exists())
        }
    }

    @Test fun committedReceiptWithLostAcknowledgmentStillRecoversAfterFenceAdvances() = runBlocking {
        withFixture {
            val row = fencedCheckoutRow(7)
            val paused = runCatching { com.nadim.bikepart.sync.StagedStockCheckout(remoteShop) {
                if (it == com.nadim.bikepart.sync.StagedCheckoutBoundary.ReceiptCommitted) throw CheckoutFencePaused()
            }.upload(row, online = true) }
            assertTrue(paused.exceptionOrNull() is CheckoutFencePaused)
            acceptUnrelatedDeletion()
            val replay = com.nadim.bikepart.sync.StagedStockCheckout(remoteShop)
            assertTrue(replay.upload(row, online = true) is com.nadim.bikepart.sync.SaleUploadResult.Confirmed)
            assertTrue(replay.upload(row, online = true) is com.nadim.bikepart.sync.SaleUploadResult.Confirmed)
            assertEquals(1, remoteShop.collection("sales").get(Source.SERVER).awaitResult().size())
            assertEquals(2L, remoteShop.collection("stockBalances").document(productId).get(Source.SERVER).awaitResult().getLong("onHand"))
            assertNull(remoteShop.collection("stockBalances").document(productId).get(Source.SERVER).awaitResult().get("checkoutHold"))
        }
    }

    @Test fun verifiedAdminReviewReplacesAnOriginalPendingOfflineAttemptWithoutDoubleDeduction() = runBlocking {
        withFixture {
            val baseRow = fencedCheckoutRow(7)
            val device = com.nadim.bikepart.sync.OfflineCheckoutDevice.create()
            val payload = JSONObject(baseRow.payload).put("designationId", device.designationId).toString()
            val row = baseRow.copy(kind = "sale", payload = payload)
            seed("$root/offlineCheckout/current", JSONObject().put("datasetId", session.datasetId).put("designationId", device.designationId))
            seed("$root/stockBalances/$productId", JSONObject().put("datasetId", session.datasetId).put("onHand", 3)
                .put("revision", 0).put("operationId", "").put("allocationDesignationId", device.designationId).put("allocatedQuantity", 1))
            val paused = runCatching { com.nadim.bikepart.sync.StagedStockCheckout(remoteShop) {
                if (it == com.nadim.bikepart.sync.StagedCheckoutBoundary.HoldStaged) throw CheckoutFencePaused()
            }.upload(row, online = false, offlineDevice = device) }
            assertTrue(paused.exceptionOrNull() is CheckoutFencePaused)
            val attempt = remoteShop.collection("stockCheckoutAttempts").document(row.operationId)
            val originalAttempt = attempt.get(Source.SERVER).awaitResult().getString("attemptId")
            seed("$root/members/${session.member.uid}", JSONObject().put("active", false).put("role", "staff").put("permissions", JSONArray()))
            assertTrue(com.nadim.bikepart.sync.StagedStockCheckout(remoteShop).submitOfflineSaleForReview(row, device))
            auth.signOut()
            val reviewer = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
            seed("$root/members/$reviewer", JSONObject().put("active", true).put("role", "admin").put("permissions", JSONArray()))
            val reviewRef = remoteShop.collection("offlineSaleReviews").document(row.operationId)
            val reviewAttempt = reviewRef.get(Source.SERVER).awaitResult().getString("attemptId")
            assertNotEquals(originalAttempt, reviewAttempt)
            val checkout = com.nadim.bikepart.sync.StagedStockCheckout(remoteShop)
            assertTrue(checkout.upload(row, online = false, reconciliationId = row.operationId, reviewerUid = reviewer)
                is com.nadim.bikepart.sync.SaleUploadResult.Confirmed)
            assertEquals(reviewAttempt, attempt.get(Source.SERVER).awaitResult().getString("attemptId"))
            assertEquals("confirmed", reviewRef.get(Source.SERVER).awaitResult().getString("state"))
            assertTrue(checkout.upload(row, online = false, reconciliationId = row.operationId, reviewerUid = reviewer)
                is com.nadim.bikepart.sync.SaleUploadResult.Confirmed)
            assertEquals(1, remoteShop.collection("sales").get(Source.SERVER).awaitResult().size())
            val balance = remoteShop.collection("stockBalances").document(productId).get(Source.SERVER).awaitResult()
            assertEquals(2L, balance.getLong("onHand"))
            assertEquals(0L, balance.getLong("allocatedQuantity"))
            assertNull(balance.get("checkoutHold"))
        }
    }

    private suspend fun Fixture.acceptUnrelatedDeletion() {
        val other = UUID.randomUUID().toString()
        val product = shop.snapshot().products.single()
        seed("$root/liveGenerations/${session.epoch}/publicRecords/products-$other", JSONObject()
            .put("title", "Synthetic unrelated deleted product").put("description", "")
            .put("sku", "BP-${other.uppercase(java.util.Locale.ROOT)}").put("priceRupees", "10")
            .put("threshold", JSONObject.NULL).put("archived", false)
            .put("categoryAttributes", JSONObject().put("categoryId", product.categoryId).put("attributes", JSONObject())))
        withTimeout(20_000) { while (!base.collection("publicHeads").document("products-$other").get(Source.SERVER).awaitResult().exists()) delay(25) }
        val operation = UUID.randomUUID().toString()
        val request = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
            .put("operationId", operation).put("actorUid", session.member.uid).put("deviceId", "synthetic-fence-device")
            .put("kind", "delete").put("editedAtMillis", System.currentTimeMillis().toString()).put("counter", "0")
            .put("changes", JSONArray(listOf(JSONObject().put("audience", "public").put("recordKey", "products-$other")
                .put("fields", JSONObject()).put("dependencies", JSONArray()))))
        base.collection("requests").document(operation).set(request.toCatalogMap()).awaitResult()
        withTimeout(20_000) { while (!base.collection("results").document(operation).get(Source.SERVER).awaitResult().exists()) delay(25) }
        assertEquals("applied", base.collection("results").document(operation).get(Source.SERVER).awaitResult().getString("status"))
        assertEquals(8L, remoteShop.collection("sync").document("live").get(Source.SERVER).awaitResult().getLong("checkoutFence"))
    }

    private class CheckoutFencePaused : IllegalStateException("synthetic checkout boundary")

    private suspend fun Fixture.fencedCheckoutRow(fence: Long): com.nadim.bikepart.shop.StockSyncOutboxRow {
        seed("$root/members/${session.member.uid}", JSONObject().put("active", true).put("role", "admin").put("permissions", JSONArray()))
        seed("$root/sync/live", JSONObject().put("schemaVersion", 2).put("minimumClientProtocol", 2)
            .put("datasetId", session.datasetId).put("epoch", session.epoch).put("state", "active").put("checkoutFence", fence))
        // Current staged financial engine still uses its deployed dataset binding.
        // This is not a claim that the separate v2-only stock cutover is complete.
        seed("$root/roomCatalog/active", JSONObject().put("datasetId", session.datasetId))
        seed("$root/stockBalances/$productId", JSONObject().put("datasetId", session.datasetId).put("onHand", 3)
            .put("revision", 0).put("operationId", "").put("allocationDesignationId", "").put("allocatedQuantity", 0))
        val product = shop.snapshot().products.single()
        val operation = UUID.randomUUID().toString()
        val payload = JSONObject().put("saleId", operation).put("cartId", operation).put("cartNumber", 1)
            .put("customer", "Synthetic fenced sale").put("recordedAt", System.currentTimeMillis())
            .put("cashRupees", 80).put("totalRupees", 80).put("changeRupees", 0)
            .put("lines", JSONArray(listOf(JSONObject().put("productId", productId).put("quantity", 1)
                .put("sku", product.sku).put("title", product.title).put("category", shop.snapshot().categories.first().name)
                .put("description", product.description).put("fitment", "Unknown").put("quotedPriceRupees", 80))))
        return com.nadim.bikepart.shop.StockSyncOutboxRow(operation, productId, session.member.uid, session.datasetId,
            com.nadim.bikepart.shop.ONLINE_CHECKOUT_ATTEMPT, payload.toString(), 1)
    }

    @Test fun standaloneCategoryRoundTripConsoleOrderingDeletionAndExplicitRestoreConverge() = runBlocking {
        withFixture {
            seed("$root/members/${session.member.uid}", JSONObject().put("active", true).put("role", "admin").put("permissions", JSONArray()))
            val active = session.copy(member = ShopMembership(session.member.uid, ShopRole.Admin, emptySet()))
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, active) { true })
            val retainedProducts = shop.snapshot().products
            withSchemaReceiver(active) { receiver ->
                val category = shop.writeCatalog(active.member.uid) { createCategory("சோதனை வகை") }
                drainSchema(remote, active)
                awaitSchema("category creation") { receiver.snapshot().categories.any { it.id == category && it.name == "சோதனை வகை" } }
                shop.writeCatalog(active.member.uid) { renameCategory(category, "Synthetic renamed category") }
                drainSchema(remote, active)
                awaitSchema("category local rename") { receiver.snapshot().categories.single { it.id == category }.name == "Synthetic renamed category" }
                seed("$root/liveGenerations/${session.epoch}/publicRecords/categories-$category", JSONObject().put("name", "Synthetic console category").put("position", "0"))
                awaitSchema("category console rename") { receiver.snapshot().categories.single { it.id == category }.name == "Synthetic console category" }
                assertTrue(receiver.snapshot().categories.indexOfFirst { it.id == category } < receiver.snapshot().categories.lastIndex)
                removeConsole("$root/liveGenerations/${session.epoch}/publicRecords/categories-$category")
                awaitSchema("category console tombstone on both Rooms") { receiver.snapshot().categories.single { it.id == category }.deleted &&
                    shop.snapshot().categories.single { it.id == category }.deleted }
                shop.restoreCategory(category, active.member)
                drainSchema(remote, active)
                awaitSchema("category explicit local restoration") { !receiver.snapshot().categories.single { it.id == category }.deleted }
                shop.deleteCategory(category, active.member)
                drainSchema(remote, active)
                awaitSchema("category local tombstone") { receiver.snapshot().categories.single { it.id == category }.deleted }
                assertEquals(retainedProducts, shop.snapshot().products)
                assertEquals(0L, remoteShop.collection("sync").document("live").get(Source.SERVER).awaitResult().getLong("checkoutFence") ?: 0L)
            }
        }
    }

    @Test fun typedAttributesOptionsProductValuesAndExplicitClearsReachSecondRoom() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            withSchemaReceiver(session) { receiver ->
                val product = shop.snapshot().products.single()
                val fields = linkedMapOf<com.nadim.bikepart.shop.AttributeType, String>()
                for (type in com.nadim.bikepart.shop.AttributeType.entries) {
                    fields[type] = shop.writeCatalog(session.member.uid) { createAttribute(product.categoryId, "Synthetic synced ${type.name}", type) }
                    drainSchema(remote, session)
                }
                val choice = fields.getValue(com.nadim.bikepart.shop.AttributeType.SingleChoice)
                val multiple = fields.getValue(com.nadim.bikepart.shop.AttributeType.MultipleChoice)
                val one = shop.writeCatalog(session.member.uid) { createOption(choice, "Synthetic single option") }
                drainSchema(remote, session)
                val many = shop.writeCatalog(session.member.uid) { createOption(multiple, "Synthetic multiple option") }
                drainSchema(remote, session)
                val values = mapOf(
                    fields.getValue(com.nadim.bikepart.shop.AttributeType.Text) to com.nadim.bikepart.shop.AttributeValue.Text("Synthetic தமிழ் marking"),
                    fields.getValue(com.nadim.bikepart.shop.AttributeType.Decimal) to com.nadim.bikepart.shop.AttributeValue.Decimal("+000000000000000001.000000000001"),
                    choice to com.nadim.bikepart.shop.AttributeValue.Choices(setOf(one)),
                    multiple to com.nadim.bikepart.shop.AttributeValue.Choices(setOf(many)))
                shop.writeCatalog(session.member.uid) { editProduct(productId, product.title, product.categoryId, "Typed values", attributes = values) }
                assertEquals("A coherent product-value group must be uploadable after its schema is accepted", "pending", intents().single()["state"])
                drainSchema(remote, session)
                withTimeout(20_000) { while (receiver.snapshot().products.single().attributes != values) delay(25) }
                assertEquals(0L, receiver.snapshot().products.single().quantity)
                shop.writeCatalog(session.member.uid) { retireOption(one) }
                drainSchema(remote, session)
                withTimeout(20_000) { while (receiver.snapshot().options.single { it.id == one }.retired != true) delay(25) }
                assertEquals(values, receiver.snapshot().products.single().attributes)
                val accepted = base.collection("publicHeads").document("products-$productId").get(Source.SERVER).awaitResult()
                val cleared = JSONObject(requireNotNull(accepted.get("fields") as? Map<*, *>))
                cleared.getJSONObject("categoryAttributes").put("attributes", JSONObject()).put("historicalAttributes", JSONArray())
                seed("$root/liveGenerations/${session.epoch}/publicRecords/products-$productId", cleared)
                withTimeout(20_000) { while (receiver.snapshot().products.single().attributes.isNotEmpty()) delay(25) }
                assertEquals(fields.values.toSet(), receiver.snapshot().attributes.filter { it.id in fields.values }.map { it.id }.toSet())
                assertEquals(0L, receiver.snapshot().products.single().quantity)
            }
        }
    }

    @Test fun customDefinitionAndValueCreatedTogetherReachSecondRoom() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            withSchemaReceiver(session) { receiver ->
                val product = shop.snapshot().products.single()
                val definition = shop.writeCatalog(session.member.uid) {
                    val field = createCustomAttribute(productId, "Synthetic custom marking", com.nadim.bikepart.shop.AttributeType.Text)
                    editProduct(productId, product.title, product.categoryId, product.description,
                        attributes = mapOf(field to com.nadim.bikepart.shop.AttributeValue.Text("Synthetic original value")))
                    field
                }
                assertEquals("A custom schema and its value must be one uploadable aggregate", "pending", intents().single()["state"])
                drainSchema(remote, session)
                withTimeout(20_000) { while (receiver.snapshot().products.single().attributes[definition] !=
                    com.nadim.bikepart.shop.AttributeValue.Text("Synthetic original value")) delay(25) }
                assertEquals(productId, receiver.snapshot().attributes.single { it.id == definition }.productId)
                shop.writeCatalog(session.member.uid) { promoteCustomAttribute(definition, "Synthetic promoted marking") }
                drainSchema(remote, session)
                withTimeout(20_000) { while (receiver.snapshot().attributes.single { it.id == definition }.productId != null) delay(25) }
                shop.writeCatalog(session.member.uid) { setAttributeRequired(definition, true) }
                drainSchema(remote, session)
                withTimeout(20_000) { while (!receiver.snapshot().attributes.single { it.id == definition }.required) delay(25) }
                val replacement = shop.writeCatalog(session.member.uid) {
                    replaceAttribute(definition, "Synthetic replacement decimal", com.nadim.bikepart.shop.AttributeType.Decimal)
                }
                drainSchema(remote, session)
                withTimeout(20_000) { while (receiver.snapshot().attributes.none { it.id == replacement } ||
                    !receiver.snapshot().attributes.single { it.id == definition }.retired) delay(25) }
                assertEquals(com.nadim.bikepart.shop.AttributeValue.Text("Synthetic original value"),
                    receiver.snapshot().products.single().attributes[definition])
                assertEquals(0L, receiver.snapshot().products.single().quantity)
            }
        }
    }

    @Test fun newProductCustomChoiceGraphAndOpeningReachSecondRoomAtomically() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            withSchemaReceiver(session) { receiver ->
                val field = UUID.randomUUID().toString()
                val option = UUID.randomUUID().toString()
                val created = shop.writeCatalog(session.member.uid) {
                    val category = createCategory("Synthetic custom product category")
                    createFromCatalog(com.nadim.bikepart.shop.CatalogDraft(title = "Synthetic custom choice product", categoryId = category,
                        attributes = mapOf(field to com.nadim.bikepart.shop.AttributeValue.Choices(setOf(option))),
                        customFields = listOf(com.nadim.bikepart.shop.DraftField(field, "Synthetic custom choice",
                            com.nadim.bikepart.shop.AttributeType.SingleChoice, false, "", listOf(
                                com.nadim.bikepart.shop.AttributeOption(option, field, "Synthetic accepted choice"))))), "3", "90")
                }
                val expected = shop.snapshot().products.single { it.id == created }
                assertEquals("New product, custom schema, option and opening must be one uploadable aggregate", "pending", intents().single()["state"])
                drainSchema(remote, session)
                withTimeout(20_000) { while (receiver.snapshot().products.none { it.id == created }) delay(25) }
                val actual = receiver.snapshot().products.single { it.id == created }
                assertEquals(expected, actual)
                val custom = actual.attributes.keys.single()
                assertEquals(created, receiver.snapshot().attributes.single { it.id == custom }.productId)
                val choices = (actual.attributes.getValue(custom) as com.nadim.bikepart.shop.AttributeValue.Choices).optionIds
                assertEquals(choices, receiver.snapshot().options.filter { it.definitionId == custom }.map { it.id }.toSet())
                assertEquals(3L, actual.quantity)
                remote.run(shop, session) { true }
                assertEquals(3L, receiver.snapshot().products.single { it.id == created }.quantity)
            }
        }
    }

    @Test fun categoryMovePreservesCustomScopeAndHistoricalValuesOnSecondRoom() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            withSchemaReceiver(session) { receiver ->
                val original = shop.snapshot().products.single()
                val (shared, custom) = shop.writeCatalog(session.member.uid) {
                    val shared = createAttribute(original.categoryId, "Synthetic previous category meaning", com.nadim.bikepart.shop.AttributeType.Text)
                    val custom = createCustomAttribute(productId, "Synthetic retained custom meaning", com.nadim.bikepart.shop.AttributeType.Text)
                    editProduct(productId, original.title, original.categoryId, original.description, attributes = mapOf(
                        shared to com.nadim.bikepart.shop.AttributeValue.Text("Synthetic historical value"),
                        custom to com.nadim.bikepart.shop.AttributeValue.Text("Synthetic retained value")))
                    shared to custom
                }
                drainSchema(remote, session)
                val destination = shop.writeCatalog(session.member.uid) { createCategory("Synthetic move destination") }
                drainSchema(remote, session)
                shop.writeCatalog(session.member.uid) { editProduct(productId, original.title, destination, original.description) }
                val expected = shop.snapshot().products.single()
                drainSchema(remote, session)
                awaitSchema("category move with complete historical and custom groups") { receiver.snapshot().products.single() == expected }
                assertEquals(original.categoryId, receiver.snapshot().attributes.single { it.id == custom }.categoryId)
                assertEquals(com.nadim.bikepart.shop.AttributeValue.Text("Synthetic retained value"), expected.attributes[custom])
                assertTrue(expected.historicalAttributes.any { it.definitionId == shared && it.value ==
                    com.nadim.bikepart.shop.AttributeValue.Text("Synthetic historical value") })
                shop.writeCatalog(session.member.uid) { promoteCustomAttribute(custom, "Synthetic promoted after move") }
                drainSchema(remote, session)
                awaitSchema("promotion into the current category after a move") {
                    receiver.snapshot().attributes.single { it.id == custom }.let { it.productId == null && it.categoryId == destination }
                }
                assertEquals(expected, receiver.snapshot().products.single())
            }
        }
    }

    @Test fun consoleSchemaRenameAndOptionDeletionPreserveSelectedHistory() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            withSchemaReceiver(session) { receiver ->
                val product = shop.snapshot().products.single()
                val (definition, option) = shop.writeCatalog(session.member.uid) {
                    val definition = createAttribute(product.categoryId, "Synthetic console schema", com.nadim.bikepart.shop.AttributeType.SingleChoice)
                    val option = createOption(definition, "Synthetic selected option")
                    editProduct(productId, product.title, product.categoryId, product.description, attributes = mapOf(
                        definition to com.nadim.bikepart.shop.AttributeValue.Choices(setOf(option))))
                    definition to option
                }
                drainSchema(remote, session)
                val base = remoteShop.collection("liveGenerations").document(session.epoch)
                val accepted = base.collection("publicHeads").document("attributes-$definition").get(Source.SERVER).awaitResult()
                val business = JSONObject(requireNotNull(accepted.get("fields") as? Map<*, *>))
                    .put("name", "Synthetic console-renamed schema").put("required", true)
                seed("$root/liveGenerations/${session.epoch}/publicRecords/attributes-$definition", business)
                awaitSchema("console attribute rename and required flag") {
                    receiver.snapshot().attributes.single { it.id == definition }.let { it.name == "Synthetic console-renamed schema" && it.required }
                }
                removeConsole("$root/liveGenerations/${session.epoch}/publicRecords/options-$option")
                awaitSchema("console option deletion retained as retirement") { receiver.snapshot().options.single { it.id == option }.retired }
                assertEquals(com.nadim.bikepart.shop.AttributeValue.Choices(setOf(option)), receiver.snapshot().products.single().attributes[definition])
                assertEquals(0L, receiver.snapshot().products.single().quantity)

            }
        }
    }

    @Test fun rejectedCategoryRenameCannotBlockAcceptedCollisionCatchUp() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val original = shop.snapshot().categories.single { it.id == shop.snapshot().products.single().categoryId }
            shop.writeCatalog(session.member.uid) { renameCategory(original.id, "Synthetic contested name") }
            val captured = intents().single()
            val other = UUID.randomUUID().toString()
            seed("$root/liveGenerations/${session.epoch}/publicRecords/categories-$other",
                JSONObject().put("name", "Synthetic contested name").put("position", "1"))
            awaitSchema("competing category accepted before rename submission") {
                base.collection("publicHeads").document("categories-$other").get(Source.SERVER).awaitResult().exists()
            }
            awaitSchema("rejected rename reconciled without blocking accepted collision") {
                remote.run(shop, session) { true }
                intents().singleOrNull()?.get("state") == "rejected"
            }
            val rejected = intents().single()
            assertEquals(captured["operationId"], rejected["operationId"])
            assertEquals(captured["payloadJson"], rejected["payloadJson"])
            assertEquals(captured["payloadDigest"], rejected["payloadDigest"])
            assertEquals(original.name, shop.snapshot().categories.single { it.id == original.id }.name)
            assertEquals("Synthetic contested name", shop.snapshot().categories.single { it.id == other }.name)
            val before = shop.liveSyncAppliedRevision(session)
            val product = shop.snapshot().products.single()
            shop.writeCatalog(session.member.uid) { editProduct(productId, product.title, product.categoryId, "Synthetic subsequent accepted edit") }
            awaitSchema("later revisions after rejected rename") {
                remote.run(shop, session) { true }
                intents().all { it["state"] == "rejected" }
            }
            assertTrue(requireNotNull(shop.liveSyncAppliedRevision(session)) > requireNotNull(before))
            assertEquals("Synthetic subsequent accepted edit", shop.snapshot().products.single().description)
        }
    }

    @Test fun verifiedRenameRejectionSurvivesInterruptionBeforeCatchUp() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val category = shop.snapshot().products.single().categoryId
            val before = shop.snapshot().categories.single { it.id == category }.name
            shop.writeCatalog(session.member.uid) { renameCategory(category, "Synthetic interrupted collision") }
            val captured = intents().single()
            val other = UUID.randomUUID().toString()
            seed("$root/liveGenerations/${session.epoch}/publicRecords/categories-$other",
                JSONObject().put("name", "Synthetic interrupted collision").put("position", "1"))
            awaitSchema("competing category accepted") { base.collection("publicHeads").document("categories-$other").get(Source.SERVER).awaitResult().exists() }
            val interrupted = LiveProductOutboxDrain(remoteShop, auth,
                pageFetched = { throw kotlinx.coroutines.CancellationException("Synthetic process interruption") })
            var stopped = false
            withTimeout(20_000) { while (!stopped) {
                try { interrupted.run(shop, session) { true } }
                catch (_: kotlinx.coroutines.CancellationException) { stopped = true }
                delay(25)
            } }
            assertEquals("rejected-awaiting-apply", intents().single()["state"])
            assertEquals("No stale-head reprojection before catch-up", "Synthetic interrupted collision",
                shop.snapshot().categories.single { it.id == category }.name)
            Shop.open(context, name).use { reopened ->
                awaitSchema("reopened rejection recovery") {
                    remote.run(reopened, session) { true }
                    intents().single()["state"] == "rejected"
                }
                assertEquals(before, reopened.snapshot().categories.single { it.id == category }.name)
                assertEquals("Synthetic interrupted collision", reopened.snapshot().categories.single { it.id == other }.name)
            }
            assertEquals(captured["payloadJson"], intents().single()["payloadJson"])
            assertEquals(captured["operationId"], intents().single()["operationId"])
        }
    }

    @Test fun stillCustomReplacementAfterCategoryMoveReachesSecondRoom() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            withSchemaReceiver(session) { receiver ->
                val product = shop.snapshot().products.single()
                val custom = shop.writeCatalog(session.member.uid) { createCustomAttribute(productId, "Synthetic custom before move", com.nadim.bikepart.shop.AttributeType.Text) }
                drainSchema(remote, session)
                val destination = shop.writeCatalog(session.member.uid) { createCategory("Synthetic still-custom destination") }
                drainSchema(remote, session)
                shop.writeCatalog(session.member.uid) { editProduct(productId, product.title, destination, product.description) }
                drainSchema(remote, session)
                val replacement = shop.writeCatalog(session.member.uid) { replaceAttribute(custom, "Synthetic still-custom decimal", com.nadim.bikepart.shop.AttributeType.Decimal) }
                drainSchema(remote, session)
                awaitSchema("still-custom replacement after move") {
                    receiver.snapshot().attributes.any { it.id == replacement && it.categoryId == destination && it.productId == productId }
                }
                assertTrue(receiver.snapshot().attributes.single { it.id == custom }.retired)
                assertEquals(product.categoryId, receiver.snapshot().attributes.single { it.id == custom }.categoryId)
                shop.writeCatalog(session.member.uid) { editProduct(productId, product.title, destination, "Synthetic revision after replacement") }
                drainSchema(remote, session)
                awaitSchema("next revision after still-custom replacement") { receiver.snapshot().products.single().description == "Synthetic revision after replacement" }
            }
        }
    }

    @Test fun listenerKeepsPendingCollisionStagedUntilRejectionRecovery() = runBlocking {
        withFixture {
            val remote = LiveProductOutboxDrain(remoteShop, auth)
            assertTrue(remote.enrollExistingProductEdits(shop, session) { true })
            val category = shop.snapshot().products.single().categoryId
            shop.writeCatalog(session.member.uid) { renameCategory(category, "Synthetic listener collision") }
            coroutineScope {
                val failures = CompletableDeferred<Throwable>()
                val listener = launch {
                    try { LiveShopSync(remoteShop, auth).listen(shop, session) { true } }
                    catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
                    catch (failure: Throwable) { failures.complete(failure) }
                }
                try {
                    val other = UUID.randomUUID().toString()
                    seed("$root/liveGenerations/${session.epoch}/publicRecords/categories-$other",
                        JSONObject().put("name", "Synthetic listener collision").put("position", "1"))
                    awaitSchema("collision staged or listener failure") {
                        failures.isCompleted || SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                            db.rawQuery("SELECT COUNT(*) FROM live_sync_errors WHERE messageCode='pending-uniqueness-conflict'", null).use { rows -> rows.moveToFirst(); rows.getLong(0) > 0 }
                        }
                    }
                    assertTrue("A valid accepted graph must wait for pending conflict recovery, not terminate its listener", listener.isActive)
                    awaitSchema("listener collision rejection recovery") { remote.run(shop, session) { true }; intents().single()["state"] == "rejected" }
                    assertEquals("Synthetic listener collision", shop.snapshot().categories.single { it.id == other }.name)
                    assertTrue(listener.isActive)
                    SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                        db.rawQuery("SELECT COUNT(*) FROM live_sync_errors WHERE retryState='waiting'", null).use { rows ->
                            assertTrue(rows.moveToFirst())
                            assertEquals("Applied recovery must clear its waiting status", 0L, rows.getLong(0))
                        }
                    }
                } finally { listener.cancelAndJoin() }
            }
        }
    }

    private suspend fun awaitSchema(label: String, condition: suspend () -> Boolean) {
        try { withTimeout(20_000) { while (!condition()) delay(25) } }
        catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("Timed out waiting for $label", failure)
        }
    }

    private suspend fun Fixture.drainSchema(remote: LiveProductOutboxDrain, active: LiveSyncSession) = withTimeout(20_000) {
        while (intents().isNotEmpty()) {
            remote.run(shop, active) { true }
            assertNull("Schema request must not be terminally rejected", intents().firstOrNull { it["state"] == "rejected" }?.get("errorCode"))
            delay(25)
        }
    }

    private suspend fun Fixture.withSchemaReceiver(active: LiveSyncSession, action: suspend (Shop) -> Unit) = coroutineScope {
        val receiverName = "live-schema-receiver-${UUID.randomUUID()}.db"
        try { Shop.open(context, receiverName).use { receiver ->
            seedCatalog(context, receiverName, shop.snapshot())
            val sourceJob = launch { LiveShopSync(remoteShop, auth).listen(shop, active) { true } }
            val receiverJob = launch { LiveShopSync(remoteShop, auth).listen(receiver, active) { true } }
            try { action(receiver) } finally { sourceJob.cancelAndJoin(); receiverJob.cancelAndJoin() }
            SQLiteDatabase.openDatabase(context.getDatabasePath(receiverName).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT COUNT(*) FROM live_sync_outbox", null).use { rows ->
                    assertTrue(rows.moveToFirst())
                    assertEquals("Remote application must not emit an editable intent", 0L, rows.getLong(0))
                }
            }
        } } finally { context.deleteDatabase(receiverName) }
    }

    private suspend fun removeConsole(url: String) = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "DELETE"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.connectTimeout = 5_000; connection.readTimeout = 5_000
            assertEquals("Synthetic console deletion must commit", 200, connection.responseCode)
        } finally { connection.disconnect() }
    }

    private inner class Fixture(val name: String, val auth: FirebaseAuth, val remoteShop: DocumentReference,
        val root: String, val session: LiveSyncSession, val shop: Shop, val productId: String) {
        val base get() = remoteShop.collection("liveGenerations").document(session.epoch)
        fun intents(): List<Map<String, String?>> = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null,
            SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT * FROM live_sync_outbox ORDER BY editedAtMillis,counter,operationId", null).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.columnNames.indices.associate { rows.columnNames[it] to rows.getString(it) }) }
            }
        }
    }

    private suspend fun withFixture(role: ShopRole = ShopRole.Staff, action: suspend Fixture.() -> Unit) {
        val arguments = InstrumentationRegistry.getArguments()
        fun port(name: String) = requireNotNull(arguments.getString(name)?.toIntOrNull()?.takeIf { it in 1..65535 }) {
            "Required local emulator instrumentation argument: $name"
        }
        val authPort = port("liveAuthPort")
        val firestorePort = port("liveFirestorePort")
        val id = UUID.randomUUID().toString()
        val name = "live-outbound-$id.db"
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId("demo-bikepart-permissions").setApplicationId("1:123456789:android:123456789").build(), "live-outbound-$id")
        val store = FirebaseFirestore.getInstance(app).apply { useEmulator("127.0.0.1", firestorePort) }
        try {
            withTimeout(90_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", authPort) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val remoteShop = store.collection("shops").document(id)
                val root = "http://127.0.0.1:$firestorePort/v1/projects/demo-bikepart-permissions/databases/(default)/documents/shops/$id"
                Shop.open(context, name).use { shop ->
                    val categoryId = shop.snapshot().categories.first().id
                    val productId = shop.createProduct("Initial accepted title", categoryId, "Initial description", "0", "80")
                    val snapshot = shop.snapshot()
                    val permissions = if (role == ShopRole.Admin) emptySet() else setOf(ShopPermission.EditProducts)
                    val session = LiveSyncSession(snapshot.datasetId, UUID.randomUUID().toString(),
                        ShopMembership(uid, role, permissions))
                    seed("$root/members/$uid", JSONObject().put("active", true).put("role", role.name.lowercase())
                        .put("permissions", JSONArray(permissions.map { it.wireName })))
                    seed("$root/sync/live", JSONObject().put("schemaVersion", 2).put("minimumClientProtocol", 2)
                        .put("datasetId", session.datasetId).put("epoch", session.epoch).put("state", "active"))
                    val base = remoteShop.collection("liveGenerations").document(session.epoch)
                    seed("$root/liveGenerations/${session.epoch}/publicRecords/categories-$categoryId",
                        JSONObject().put("name", "Synthetic outbound category").put("position", "0"))
                    withTimeout(20_000) {
                        while (!base.collection("publicHeads").document("categories-$categoryId").get(Source.SERVER).awaitResult().exists()) delay(50)
                    }
                    val product = snapshot.products.single()
                    seed("$root/liveGenerations/${session.epoch}/publicRecords/products-$productId", JSONObject()
                        .put("title", product.title).put("description", product.description).put("sku", product.sku)
                        .put("priceRupees", "80").put("threshold", JSONObject.NULL).put("archived", false)
                        .put("categoryAttributes", JSONObject().put("categoryId", categoryId).put("attributes", JSONObject())))
                    withTimeout(20_000) {
                        while (!base.collection("publicHeads").document("products-$productId").get(Source.SERVER).awaitResult().exists()) delay(50)
                    }
                    assertEquals(product.sku, base.collection("publicHeads").document("products-$productId")
                        .get(Source.SERVER).awaitResult().getString("fields.sku"))
                    // Fixture edits that assert "newer local" must actually have a
                    // later recorded time than the host's console seed. Emulator
                    // and host clocks can differ across boot/snapshot recovery.
                    val acceptedAt = requireNotNull(base.collection("publicHeads").document("products-$productId")
                        .get(Source.SERVER).awaitResult().getString("stamps.title.editedAtMillis")).toLong()
                    withTimeout(10_000) { while (System.currentTimeMillis() <= acceptedAt) delay(1) }
                    Fixture(name, auth, remoteShop, root, session, shop, productId).action()
                }
            }
        } finally {
            try { store.terminate().awaitResult() } finally { app.delete(); context.deleteDatabase(name) }
        }
    }

    private fun upload(bytes: ByteArray) = PhotoChange.Import { bytes.inputStream() }

    private fun png(color: Int) = ByteArrayOutputStream().use { bytes ->
        Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            .compress(Bitmap.CompressFormat.PNG, 100, bytes)
        bytes.toByteArray()
    }

    private suspend fun photosOf(shop: Shop, productId: String): List<PhotoReference> {
        val product = shop.snapshot().products.single { it.id == productId }
        return listOfNotNull(product.photo) + product.additionalPhotos
    }

    @Suppress("UNCHECKED_CAST")
    private fun publishedPhotos(snapshot: com.google.firebase.firestore.DocumentSnapshot): List<DrivePhoto> =
        (snapshot.get("photos") as List<Map<String, Any>>).map { fields ->
            DrivePhoto(fields["fileId"] as String,
                PhotoReference(fields["sha256"] as String, (fields["sizeBytes"] as Number).toLong()))
        }

    private fun photoRecord(productId: String, snapshot: com.google.firebase.firestore.DocumentSnapshot,
        photos: List<DrivePhoto>): LiveRecord {
        val fields = JSONObject().put("productId", productId)
            .put("operationId", requireNotNull(snapshot.getString("operationId")))
            .put("version", requireNotNull(snapshot.getLong("version")).toString())
            .put("photos", JSONArray(photos.map { photo ->
                JSONObject().put("fileId", photo.fileId).put("sha256", photo.reference.sha256)
                    .put("sizeBytes", photo.reference.sizeBytes.toString())
            }))
        return LiveRecord("productPhotos-$productId", fields, emptyMap(), false, setOf("products-$productId"))
    }

    private enum class PhotoDownload { Normal, Missing, Corrupt }

    private class MapPhotoDrive(
        val files: MutableMap<String, ByteArray> = ConcurrentHashMap(),
    ) : PrivatePhotoDrive {
        val newIds = AtomicInteger()
        val ensured = AtomicInteger()
        val downloads = AtomicInteger()
        @Volatile var downloadMode = PhotoDownload.Normal
        private var folder: String? = null

        override suspend fun newId(): String {
            newIds.incrementAndGet()
            return UUID.randomUUID().toString()
        }

        override suspend fun ensurePrivatePhotoFolder(id: String) {
            ensured.incrementAndGet()
            folder = id
        }

        override suspend fun verifyPrivatePhotoFolder(id: String) {
            folder = id
        }

        override suspend fun verifyPrivatePhotoFile(id: String, folderId: String) {
            check(folder == folderId && id in files.keys)
        }

        override suspend fun list(folder: String): List<DriveEntry> = error("Not used for photo transfers")
        override suspend fun download(id: String): ByteArray? = files[id]
        override suspend fun downloadPhoto(id: String): ByteArray? {
            downloads.incrementAndGet()
            return when (downloadMode) {
                PhotoDownload.Normal -> files[id]
                PhotoDownload.Missing -> null
                PhotoDownload.Corrupt -> files[id]?.let { ByteArray(it.size) }
            }
        }

        override suspend fun upload(id: String, folder: String, name: String, bytes: ByteArray, session: String?, progress: suspend (String?, Long) -> Unit) {
            check(this.folder == folder)
            progress("fixture-session-$id", 0)
            files[id] = bytes
            progress("fixture-session-$id", bytes.size.toLong())
        }
    }

    private suspend fun exists(url: String): Boolean = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.connectTimeout = 5_000; connection.readTimeout = 5_000
            when (connection.responseCode) {
                200 -> true
                404 -> false
                else -> error("Synthetic server existence check failed: ${connection.responseCode}")
            }
        } finally { connection.disconnect() }
    }

    private suspend fun seed(url: String, body: JSONObject) = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000; connection.readTimeout = 5_000; connection.doOutput = true
            connection.outputStream.use { it.write(JSONObject().put("fields", fields(body)).toString().toByteArray(Charsets.UTF_8)) }
            assertEquals("Synthetic Admin seed must commit", 200, connection.responseCode)
        } finally { connection.disconnect() }
    }
    private fun fields(body: JSONObject): JSONObject = JSONObject().apply {
        body.keys().forEach { put(it, value(body.get(it))) }
    }
    private fun value(value: Any): JSONObject = when (value) {
        JSONObject.NULL -> JSONObject().put("nullValue", JSONObject.NULL)
        is String -> JSONObject().put("stringValue", value)
        is Boolean -> JSONObject().put("booleanValue", value)
        is Int, is Long -> JSONObject().put("integerValue", value.toString())
        is JSONArray -> JSONObject().put("arrayValue", JSONObject().put("values", JSONArray((0 until value.length()).map { value(value.get(it)) })))
        is JSONObject -> JSONObject().put("mapValue", JSONObject().put("fields", fields(value)))
        else -> error("Unsupported synthetic wire value")
    }
}
