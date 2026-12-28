package com.nadim.bikepart

import android.content.Context
import com.nadim.bikepart.PhoneSetupFixture.seed
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.nadim.bikepart.sync.PhoneSetup
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.PhoneSetupSession
import com.nadim.bikepart.sync.VerifiedShop
import com.nadim.bikepart.sync.VerifiedShopReader
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.sync.LiveRecordWire
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.PhoneSetupDownloader
import com.nadim.bikepart.sync.SetupFailure
import com.nadim.bikepart.sync.SetupResult
import com.nadim.bikepart.sync.SetupReadReason
import com.nadim.bikepart.sync.SetupStage
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #156 Task 8: fresh-phone setup against Firestore+Auth emulators.
 *
 * Seeds a migrated-style shop (publicHeads + head revision 0 with activation
 * evidence, stockBalances, one confirmed sale, one confirmed arrival) the way
 * `live-sync-migrate.mjs` writes it, then proves:
 * 1. a reset phone restores the known product/title/stock and the permitted receipt;
 * 2. interruption (session drop mid-apply) leaves the placeholder active and a
 *    retry then succeeds exactly once (idempotent, no duplicates);
 * 3. an epoch change before activation aborts with SessionChanged, nothing flipped;
 * 4. an already-set-up phone starts offline (classifier Ready, no download) — the
 *    offline half is asserted at the classifier level in PhoneSetupTest; here we
 *    prove the downloader refuses to run without a verified (online) session.
 *
 * Requires instrumentation args liveAuthPort + liveFirestorePort. Missing args
 * fail loudly (requireNotNull) — a skip is never reported as a pass.
 */
class PhoneSetupEmulatorTest {

    internal class Fixture(
        val context: Context,
        val app: FirebaseApp,
        val store: FirebaseFirestore,
        val auth: FirebaseAuth,
        val remote: com.google.firebase.firestore.DocumentReference,
        val root: String,
        /** Target placeholder DB (the reset phone). Source DB is separate. */
        val shopName: String,
        val session: LiveSyncSession,
        val product: Product,
        val saleId: String,
        val cartId: String,
    )

    private fun ports(): Pair<Int, Int> {
        val arguments = InstrumentationRegistry.getArguments()
        fun port(name: String): Int = requireNotNull(
            arguments.getString(name)?.toIntOrNull()?.takeIf { it in 1..65535 }
        ) { "Required emulator instrumentation argument: $name" }
        return port("liveAuthPort") to port("liveFirestorePort")
    }

    /**
     * Which movement is the latest stock operation for the seeded product.
     * ARRIVAL/CORRECTION move the balance head to that operation; SALE keeps
     * the default sale-headed balance. [LatestOperation.OWN] receipts belong
     * to the signed-in account (staff-readable by ID under firestore.rules);
     * [LatestOperation.OTHER] receipts belong to a different actor.
     */
    internal enum class LatestOperation { SALE, ARRIVAL_OWN, ARRIVAL_OTHER, CORRECTION_OWN, CORRECTION_OTHER }

    internal suspend fun withFixture(
        role: ShopRole = ShopRole.Admin,
        permissions: Set<ShopPermission> = emptySet(),
        emptyGeneration: Boolean = false,
        deleteBalance: Boolean = false,
        structuredSale: Boolean = false,
        mismatchedSaleOrigin: Boolean = false,
        latest: LatestOperation = LatestOperation.SALE,
        syntheticShopId: String? = null,
        action: suspend Fixture.() -> Unit,
    ) {
        val (authPort, firestorePort) = ports()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val id = UUID.randomUUID().toString()
        val shopName = "phone-setup-target-$id.db"
        val sourceName = "phone-setup-source-$id.db"
        val app = FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
                .setProjectId("demo-bikepart-permissions")
                .setApplicationId("1:123456789:android:123456789").build(),
            "phone-setup-$id",
        )
        val store = FirebaseFirestore.getInstance(app).apply { useEmulator("127.0.0.1", firestorePort) }
        try {
            withTimeout(90_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", authPort) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val remote = store.collection("shops").document(syntheticShopId ?: id)
                val root = "http://127.0.0.1:$firestorePort/v1/projects/demo-bikepart-permissions/databases/(default)/documents/shops/${remote.id}"
                val member = ShopMembership(uid, role, permissions)

                // Source shop in Room (SEPARATE database), used only to harvest
                // stable identities. The target placeholder is a different DB.
                val product: Product
                val categoryId: String
                val categoryName: String
                val datasetId = UUID.randomUUID().toString()
                val epoch = UUID.randomUUID().toString()
                Shop.open(context, sourceName).use { source ->
                    val cat = source.snapshot().categories.first()
                    categoryId = cat.id
                    categoryName = cat.name
                    val pid = source.createProduct("Known setup pad", categoryId, "Seeded description", "10", "150")
                    product = source.snapshot().products.single { it.id == pid }
                }
                context.deleteDatabase(sourceName)
                val session = LiveSyncSession(datasetId, epoch, member)
                val saleId = UUID.randomUUID().toString()
                val cartId = if (structuredSale) saleId else UUID.randomUUID().toString()
                val originDevice = UUID.randomUUID().toString()
                val arrivalOp = UUID.randomUUID().toString()
                //_latest movement under test: its receipt also decides the
                // balance head (see the seed block below).
                val latestOp = UUID.randomUUID().toString()
                val latestActor = when (latest) {
                    LatestOperation.ARRIVAL_OWN, LatestOperation.CORRECTION_OWN -> uid
                    LatestOperation.ARRIVAL_OTHER, LatestOperation.CORRECTION_OTHER ->
                        UUID.randomUUID().toString()
                    LatestOperation.SALE -> uid
                }

                // --- Seed migrated-style server state (REST Admin, bypasses rules) ---
                // Actor for sale/arrival receipts: for Admin fixtures this is the
                // signed-in uid; for Staff fixtures the receipts belong to a
                // DIFFERENT actor so permission-limited visibility is real.
                val actorUid = if (role == ShopRole.Admin) uid else UUID.randomUUID().toString()
                seed("$root/members/$uid", JSONObject().put("active", true)
                    .put("role", role.wireName)
                    .put("permissions", JSONArray(permissions.map { it.wireName })))
                seed("$root/sync/live", JSONObject()
                    .put("schemaVersion", 2).put("minimumClientProtocol", 2)
                    .put("datasetId", datasetId).put("epoch", epoch).put("state", "active")
                    .put("activationId", UUID.randomUUID().toString())
                    .put("seedDigest", "a".repeat(64)).put("parityDigest", "b".repeat(64)))
                if (emptyGeneration) {
                    Fixture(context, app, store, auth, remote, root, shopName, session, product, saleId, cartId).action()
                    return@withTimeout
                }
                // Seeded shop: NO head/public document at all. liveHeadRevision
                // returns 0 for an absent doc and throws for a doc without a
                // valid Long revision in 1..MAX — a seeded {"revision":0} doc
                // would fail closed here. stockBaseline accepts 0 only with the
                // marker's activation evidence (seeded just above).
                seed("$root/liveGenerations/$epoch/publicHeads/categories-$categoryId",
                    head("categories-$categoryId", categoryFields(categoryName)))
                seed("$root/liveGenerations/$epoch/publicHeads/products-${product.id}",
                    head("products-${product.id}", productFields(product), listOf("categories-$categoryId")))
                // Final stock by default: opening 10, arrival +2 => 12, sale -3 => 9.
                // (#156 follow-up fixtures instead end on the staff member's own
                // arrival/correction: arrival +2 => 12 at revision 1, or a
                // PhysicalCount correction to 9 at revision 1 after the sale.
                // The earlier arrival/sale stay in the server history; only the
                // head — hence which receipt must be fetched by ID — moves.)
                val (headQuantity, headRevision, headOperation, headLabel) = when (latest) {
                    LatestOperation.SALE -> listOf(9L, 2L, saleId, "sale")
                    LatestOperation.ARRIVAL_OWN, LatestOperation.ARRIVAL_OTHER ->
                        listOf(12L, 1L, latestOp, "arrival")
                    LatestOperation.CORRECTION_OWN, LatestOperation.CORRECTION_OTHER ->
                        listOf(9L, 3L, latestOp, "correction")
                }
                if (!deleteBalance) {
                    seed("$root/stockBalances/${product.id}", JSONObject()
                        .put("datasetId", datasetId).put("onHand", headQuantity).put("revision", headRevision)
                        .put("operationId", headOperation).put("allocationDesignationId", "")
                        .put("allocatedQuantity", 0))
                }
                seed("$root/stockOperations/$arrivalOp", JSONObject()
                    .put("actorUid", actorUid).put("datasetId", datasetId).put("productId", product.id)
                    .put("kind", "arrival").put("operationId", arrivalOp)
                    .put("payloadJson", JSONObject().put("quantity", 2).put("before", 10).put("after", 12)
                        .put("recordedAt", 1000).toString())
                    .put("quantity", 2).put("expectedBefore", 10).put("beforeBalance", 10)
                    .put("correctionKind", "").put("reason", "").put("saleId", "")
                    .put("designationId", "").put("outcome", "confirmed").put("conflict", "")
                    .put("resultBalance", 12).put("resultRevision", 1))
                val salePayload = JSONObject().put("saleId", saleId).put("cartId", cartId)
                    .put("cartNumber", 1).put("customer", "Setup customer").put("recordedAt", 2000)
                    .put("totalRupees", 450).put("cashRupees", 500).put("changeRupees", 50)
                    .put("originDeviceId", originDevice)
                    .put("lines", JSONArray(listOf(JSONObject()
                        .put("productId", product.id).put("sku", product.sku)
                        .put("title", product.title).put("category", "Seeded").put("description", "")
                        .put("fitment", "").put("quantity", 3).put("quotedPriceRupees", 150)
                        .put("previousBalance", 12).put("resultingBalance", 9).put("movement", -3))))
                if (structuredSale) {
                    // Same field layout as StagedStockCheckout.finish: structured
                    // receipt and hold line are authoritative; opaque JSON carries
                    // the numbering origin and optional display label.
                    salePayload.put("deviceId", originDevice).put("designationId", "")
                        .put("draftDisplay", JSONObject().put("version", 1).put("day", "1970-01-01").put("ordinal", "7"))
                    val receipt = JSONObject().put("cartId", cartId).put("cartNumber", 1)
                        .put("customer", "Setup customer").put("recordedAt", 2000)
                        .put("totalRupees", 450).put("cashRupees", 500).put("changeRupees", 50)
                    val lines = JSONObject().put(product.id, JSONObject()
                        .put("quantity", 3).put("beforeBalance", 12).put("resultBalance", 9)
                        .put("resultRevision", 2).put("allocatedBefore", 0).put("allocatedAfter", 0)
                        .put("allocationDesignationAfter", "")
                        .put("receipt", JSONObject().put("sku", product.sku).put("title", product.title)
                            .put("category", "Seeded").put("description", "").put("fitment", "")
                            .put("quotedPriceRupees", 150)))
                    val payloadJson = salePayload.toString()
                    seed("$root/stockCheckoutAttempts/$saleId", JSONObject()
                        .put("actorUid", actorUid).put("datasetId", datasetId).put("saleId", saleId)
                        .put("attemptId", UUID.randomUUID().toString()).put("state", "committed")
                        .put("fingerprint", LocalBackup.hash(payloadJson.toByteArray(Charsets.UTF_8)))
                        .put("originDeviceId", if (mismatchedSaleOrigin) UUID.randomUUID().toString() else originDevice)
                        .put("deviceId", originDevice).put("designationId", "").put("reconciliationId", "")
                        .put("requested", JSONObject().put(product.id, 3)).put("lines", lines)
                        .put("lastProductId", product.id).put("totalRupees", 450)
                        .put("startedAt", 1000))
                    seed("$root/sales/$saleId", JSONObject()
                        .put("actorUid", actorUid).put("datasetId", datasetId).put("operationId", saleId)
                        .put("saleId", saleId).put("payloadJson", payloadJson).put("stockLines", lines)
                        .put("outcome", "confirmed").put("primaryProductId", product.id).put("receipt", receipt))
                } else {
                    seed("$root/sales/$saleId", JSONObject()
                        .put("saleId", saleId).put("actorUid", actorUid).put("datasetId", datasetId)
                        .put("operationId", saleId).put("outcome", "confirmed")
                        .put("payloadJson", salePayload.toString())
                        .put("stockLines", JSONObject().put(product.id, JSONObject()
                            .put("quantity", 3).put("beforeBalance", 12).put("resultBalance", 9)
                            .put("resultRevision", 2)))
                        .put("cartNumber", 1).put("totalRupees", 450))
                }
                // Latest-movement receipt for the ARRIVAL_*/CORRECTION_*
                // fixtures. The correction payload/correctionKind follow the
                // real wire shapes (Shop.kt correctStock): kind PhysicalCount
                // means `quantity` is the counted on-hand; before/after mirror
                // the sale-ended balance 9 -> 9 (recorded 3000, after the sale).
                if (latest != LatestOperation.SALE) {
                    val isArrival = latest == LatestOperation.ARRIVAL_OWN ||
                        latest == LatestOperation.ARRIVAL_OTHER
                    val latestPayload = if (isArrival) {
                        JSONObject().put("quantity", 2).put("before", 10).put("after", 12)
                            .put("recordedAt", 3000).toString()
                    } else {
                        JSONObject().put("kind", "PhysicalCount").put("quantity", 9)
                            .put("reason", "Physical count during setup test")
                            .put("before", 9).put("after", 9).put("recordedAt", 3000).toString()
                    }
                    seed("$root/stockOperations/$latestOp", JSONObject()
                        .put("actorUid", latestActor).put("datasetId", datasetId)
                        .put("productId", product.id)
                        .put("kind", if (isArrival) "arrival" else "correction")
                        .put("operationId", latestOp)
                        .put("payloadJson", latestPayload)
                        .put("quantity", if (isArrival) 2 else 9)
                        .put("expectedBefore", if (isArrival) 10 else 9)
                        .put("beforeBalance", if (isArrival) 10 else 9)
                        .put("correctionKind", if (isArrival) "" else "PhysicalCount")
                        .put("reason", if (isArrival) "" else "Physical count during setup test")
                        .put("saleId", "").put("designationId", "")
                        .put("outcome", "confirmed").put("conflict", "")
                        .put("resultBalance", headQuantity).put("resultRevision", headRevision))
                }

                Fixture(context, app, store, auth, remote, root, shopName, session, product, saleId, cartId).action()
            }
        } finally {
            try { store.terminate().awaitResult() } finally {
                app.delete()
                context.deleteDatabase(shopName)
                context.deleteDatabase(sourceName)
            }
        }
    }

    private fun categoryFields(categoryName: String): JSONObject =
        // Valid categories wire shape: `name` required, `position` optional;
        // deletions travel as tombstones (deleted=true), never a `deleted` field.
        JSONObject().put("name", categoryName).put("position", "0")

    private fun productFields(p: Product): JSONObject = JSONObject()
        .put("sku", p.sku).put("title", p.title).put("description", p.description)
        .put("priceRupees", p.priceRupees.toString())
        .put("threshold", JSONObject.NULL).put("archived", false)
        .put("categoryAttributes", JSONObject().put("categoryId", p.categoryId).put("attributes", JSONObject()))

    private fun head(recordKey: String, fields: JSONObject, deps: List<String> = emptyList()): JSONObject {
        val stamps = JSONObject()
        fields.keys().forEach { field ->
            stamps.put(field, JSONObject().put("editedAtMillis", "1000").put("counter", "0")
                .put("actorId", "migration").put("operationId", UUID.randomUUID().toString()))
        }
        return JSONObject().put("recordKey", recordKey).put("fields", fields).put("stamps", stamps)
            .put("deleted", false).put("dependencies", JSONArray(deps)).put("recordedAtMillis", 1_000L)
    }

    internal suspend fun Fixture.runSetup(
        sessionCurrent: () -> Boolean = { true },
        expected: VerifiedShop = VerifiedShop(session.datasetId, session.epoch),
        onStage: (SetupStage) -> Unit = {},
        onReadFailure: (SetupReadReason) -> Unit = {},
        onStaged: (suspend (Shop) -> Unit)? = null,
        onBeforeActivate: (suspend () -> Unit)? = null,
        stagingPhotoCache: (suspend (Shop, LiveSyncSession, List<com.nadim.bikepart.sync.LiveRecord>, () -> Boolean) -> SetupFailure?)? = null,
    ): SetupResult {
        val downloader = PhoneSetupDownloader(context, remote, auth, stagingPhotoCache = stagingPhotoCache)
        // The placeholder shop (fresh-install seed) we activate over.
        val target = Shop.open(context, shopName)
        return try {
            downloader.setup(
                target = target, member = session.member, sessionCurrent = sessionCurrent, expected = expected,
                stagedShopFactory = { datasetId -> downloader.productionStagedShop(datasetId) },
                onStage = onStage, onReadFailure = onReadFailure,
                validateAndActivate = { staged, verified ->
                    // Same closure shape as ShopViewModel.runPhoneSetup, including
                    // the activation-boundary recheck immediately before the flip.
                    onStaged?.invoke(staged)
                    val capture = staged.captureLocalBackup()
                    staged.validateLocalRestore(capture.file).use { validated ->
                        onBeforeActivate?.invoke()
                        val reader = com.nadim.bikepart.sync.VerifiedShopReader(remote, auth)
                        val rechecked = reader.verifiedShop(session.member, sessionCurrent)
                        check(rechecked == verified) { "setup-session-changed" }
                        check(sessionCurrent()) { "setup-session-changed" }
                        target.activateStagedRestore(validated, confirmed = true,
                            expectedDatasetId = verified.datasetId)
                    }
                },
            )
        } finally {
            target.close()
        }
    }

    /** Inject changes only after marker verification. Reject before staging and check
     * the same allowlisted code passed to the debug logger by the ViewModel. */
    private suspend fun Fixture.expectReadFailure(
        expected: String,
        beforeRead: suspend (SetupStage) -> Unit = {},
    ) {
        val original = Shop.open(context, shopName).use { it.datasetId() }
        var stage = SetupStage.Unknown
        var reason = SetupReadReason.Unknown
        var staged = false
        val result = try {
            runSetup(
                onStage = {
                    stage = it
                    if (it == SetupStage.Staging) staged = true
                    runBlocking { beforeRead(it) }
                },
                onReadFailure = { reason = it },
            )
        } catch (_: IllegalArgumentException) {
            // liveHeadRevision rejects malformed existing documents by throwing.
            assertTrue(expected == "private_revision_missing" || expected == "private_revision_malformed")
            null
        }
        assertTrue(result == null || result is SetupResult.Failed)
        assertFalse(staged)
        assertEquals(expected, stage.failureCode(reason))
        stage.logFailure(reason)
        Shop.open(context, shopName).use {
            assertTrue(it.isUnsetLocalSeed())
            assertEquals(original, it.datasetId())
        }
    }

    @Test fun freshConnectedStagingAdminRequiresConsentBeforePrivatePhotoAndCostReplay() = runBlocking {
        withFixture {
            val base = "$root/liveGenerations/${session.epoch}"
            val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.BLUE)
            val bytes = java.io.ByteArrayOutputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
            bitmap.recycle()
            val reference = com.nadim.bikepart.shop.PhotoReference(LocalBackup.hash(bytes), bytes.size.toLong())
            val photoKey = "productPhotos-${product.id}"
            val costKey = "productCosts-${product.id}"
            val folder = "stage-photo-folder"
            val file = "stage-photo-file"
            val operation = UUID.randomUUID().toString()
            val dependency = "products-${product.id}"
            val photoFields = JSONObject().put("productId", product.id).put("operationId", operation)
                .put("version", "1").put("photos", JSONArray().put(JSONObject().put("fileId", file)
                    .put("sha256", reference.sha256).put("sizeBytes", reference.sizeBytes.toString())))
            val photoHead = head(photoKey, photoFields, listOf(dependency))
            val costHead = head(costKey, JSONObject().put("buyingPrice", "73"), listOf(dependency))
            for (record in listOf(photoHead, costHead)) {
                val stamps = record.getJSONObject("stamps")
                for (key in stamps.keys().asSequence().toList()) {
                    stamps.put(key, JSONObject().put("editedAtMillis", "1000").put("counter", "0")
                        .put("actorId", session.member.uid).put("operationId", operation))
                }
            }
            seed("$base/privateHeads/$photoKey", photoHead)
            seed("$base/privateHeads/$costKey", costHead)
            val changes = JSONArray(listOf(photoHead, costHead).map {
                JSONObject(it.toString()).apply { remove("recordedAtMillis") }
            })
            val commit = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
                .put("epoch", session.epoch).put("audience", "private").put("revision", 1)
                .put("operationId", operation).put("complete", true).put("dependencies", JSONArray(listOf(dependency)))
                .put("chunks", JSONArray().put(JSONObject().put("id", "0").put("changes", changes)))
            commit.put("digest", LocalBackup.hash(canonicalLiveJson(commit).toByteArray(Charsets.UTF_8)))
            seed("$base/privateCommits/0000000000000001", commit)
            seed("$base/head/private", JSONObject().put("revision", 1).put("operationId", operation))
            seed("$root/photoSync/${session.datasetId}", JSONObject().put("ownerUid", session.member.uid).put("folderId", folder))

            val original = Shop.open(context, shopName).use { it.datasetId() }
            // Previously, setup could never complete even with the correct assignment.
            val oldResult = runSetup()
            assertEquals(SetupFailure.LoadFailed, (oldResult as SetupResult.Failed).failure)
            Shop.open(context, shopName).use { assertEquals(original, it.datasetId()) }

            val consent = AtomicBoolean(false)
            var silentRequests = 0
            var downloads = 0
            val drive = object : com.nadim.bikepart.sync.PrivatePhotoDrive {
                override suspend fun newId(): String = error("Existing folder must be reused")
                override suspend fun ensurePrivatePhotoFolder(id: String) = error("Setup must not create a folder")
                override suspend fun verifyPrivatePhotoFolder(id: String) { assertEquals(folder, id) }
                override suspend fun verifyPrivatePhotoFile(id: String, folderId: String) {
                    assertEquals(folder, folderId); assertEquals(file, id)
                }
                override suspend fun list(folder: String): List<com.nadim.bikepart.shop.DriveEntry> = error("No listing")
                override suspend fun download(id: String): ByteArray? {
                    assertEquals(file, id); downloads++; return bytes
                }
                override suspend fun upload(id: String, folder: String, name: String, bytes: ByteArray,
                    session: String?, progress: suspend (String?, Long) -> Unit): Unit = error("No upload in setup")
            }
            val photos = com.nadim.bikepart.sync.PrivateProductPhotoSync(remote, auth, { uid, dataset, _ ->
                assertEquals(session.member.uid, uid); assertEquals(session.datasetId, dataset)
                silentRequests++; drive.takeIf { consent.get() }
            }, liveMarker = { requested -> com.nadim.bikepart.sync.LiveMarkerReader(remote, auth).read(requested) },
                stagingPhotoSync = true)
            val cache: suspend (Shop, LiveSyncSession, List<com.nadim.bikepart.sync.LiveRecord>, () -> Boolean) -> SetupFailure? =
                { staged, verified, records, current -> photos.cacheSetupHeads(staged, verified, records, current) }
            var activated = false
            repeat(2) {
                val denied = runSetup(stagingPhotoCache = cache, onStaged = { activated = true })
                assertEquals(SetupFailure.PhotoConsentRequired, (denied as SetupResult.Failed).failure)
                assertFalse(activated)
                assertEquals(0, downloads)
                Shop.open(context, shopName).use {
                    assertEquals(original, it.datasetId())
                    assertTrue(it.isUnsetLocalSeed())
                }
            }
            assertTrue(silentRequests >= 2)
            consent.set(true)
            assertEquals(SetupResult.Ready, runSetup(stagingPhotoCache = cache, onStaged = { staged ->
                activated = true
                assertEquals(73L, staged.snapshot().products.single { it.id == product.id }.buyingPriceRupees)
                assertEquals(1L, staged.liveSyncAppliedRevision(session, "private"))
            }))
            assertTrue(activated)
            assertEquals(1, downloads)
            Shop.open(context, shopName).use { restored ->
                val restoredProduct = restored.snapshot().products.single { it.id == product.id }
                assertEquals(session.datasetId, restored.datasetId())
                assertEquals(reference, restoredProduct.photo)
                assertEquals(73L, restoredProduct.buyingPriceRupees)
                org.junit.Assert.assertArrayEquals(bytes, restored.readPhoto(reference))
                assertEquals(9L, restoredProduct.quantity)
                assertNotNull(restored.receipt(cartId))
            }
        }
    }

    @Test fun emptyActivatedGeneration() = runBlocking {
        withFixture(emptyGeneration = true) {
            val marker = JSONObject().put("schemaVersion", 2).put("minimumClientProtocol", 2)
                .put("datasetId", session.datasetId).put("epoch", session.epoch).put("state", "active")
            seed("$root/sync/live", marker)
            assertEquals(SetupFailure.NotReady, (runSetup() as SetupResult.Failed).failure)
            Shop.open(context, shopName).use { assertTrue(it.isUnsetLocalSeed()) }

            seed("$root/sync/live", marker.put("activationId", UUID.randomUUID().toString())
                .put("seedDigest", "a".repeat(64)).put("parityDigest", "b".repeat(64)))
            assertEquals(SetupResult.Ready, runSetup())
            Shop.open(context, shopName).use { reopened ->
                assertEquals(session.datasetId, reopened.datasetId())
                assertTrue(reopened.snapshot().products.isEmpty())
            }
        }
    }

    @Test fun deniedPublicQueryStopsBeforeStaging() = runBlocking {
        withFixture {
            expectReadFailure("public_heads_denied") { stage ->
                if (stage == SetupStage.PublicHeads) {
                    seed("$root/members/${session.member.uid}", JSONObject().put("active", false)
                        .put("role", "admin").put("permissions", JSONArray()))
                }
            }
        }
    }

    @Test fun unavailablePublicQueryStopsBeforeStaging() = runBlocking {
        withFixture {
            expectReadFailure("public_heads_transient") { stage ->
                if (stage == SetupStage.PublicHeads) store.disableNetwork().awaitResult()
            }
        }
    }

    @Test fun signOutBeforePublicQueryHasDistinctReason() = runBlocking {
        withFixture {
            expectReadFailure("public_heads_session_changed") { stage ->
                if (stage == SetupStage.PublicHeads) auth.signOut()
            }
        }
    }

    @Test fun rejectedPublicRecordsNeverProducePartialCatalog() = runBlocking {
        withFixture {
            val base = "$root/liveGenerations/${session.epoch}/publicHeads"
            val key = "products-${product.id}"
            seed("$base/$key", head("products-${UUID.randomUUID()}", productFields(product)))
            expectReadFailure("public_heads_invalid_key")
            seed("$base/$key", head(key, productFields(product).put("priceRupees", "invalid")))
            expectReadFailure("public_heads_invalid_wire")
            seed("$base/$key", head(key, productFields(product), listOf("categories-${product.categoryId}")))
            val cost = "productCosts-${product.id}"
            seed("$base/$cost", head(cost, JSONObject().put("buyingPrice", "5")))
            expectReadFailure("public_heads_wrong_audience")
        }
    }

    @Test fun missingAndMalformedPrivateRevisionFieldsRemainRejected() = runBlocking {
        withFixture {
            val path = "$root/liveGenerations/${session.epoch}/head/private"
            seed(path, JSONObject().put("other", 1))
            expectReadFailure("private_revision_missing")
            seed(path, JSONObject().put("revision", 0))
            expectReadFailure("private_revision_malformed")
        }
    }

    @Test fun privateRevisionTransportFailureIsNotMalformedData() = runBlocking {
        withFixture {
            expectReadFailure("private_revision_transient") { stage ->
                if (stage == SetupStage.PrivateRevision) store.disableNetwork().awaitResult()
            }
        }
    }

    @Test fun restoresUnversionedCatalogWithEncodedProductDetails() = runBlocking {
        withFixture {
            val base = "$root/liveGenerations/${session.epoch}/publicHeads"
            suspend fun migrated(kind: String, id: String, fields: JSONObject) {
                val key = "$kind-$id"
                seed("$base/$key", head(key, fields.put("id", id)).apply {
                    remove("recordedAtMillis")
                    put("legacyUnversioned", true)
                    put("stamps", JSONObject())
                })
            }
            val attribute = UUID.randomUUID().toString()
            val option = UUID.randomUUID().toString()
            migrated("categories", product.categoryId, JSONObject().put("name", "Pads"))
            migrated("attributes", attribute, JSONObject().put("category", product.categoryId)
                .put("product", JSONObject.NULL).put("name", "Material").put("type", "SingleChoice")
                .put("required", false).put("unit", "").put("retired", false))
            migrated("options", option, JSONObject().put("definition", attribute)
                .put("name", "Ceramic").put("retired", false))
            val details = JSONObject().put("version", 1).put("title", product.title)
                .put("description", product.description).put("category", product.categoryId)
                .put("models", JSONArray()).put("history", JSONArray()).put("fields", JSONArray())
                .put("values", JSONObject())
            val fields = JSONObject().put("sku", product.sku).put("price", product.priceRupees)
                .put("priceVersion", 0).put("priceOperationId", "").put("locations", JSONArray())
                .put("threshold", JSONObject.NULL).put("archived", false)
            migrated("products", product.id, fields.put("details", "{}"))
            expectReadFailure("public_heads_invalid_wire")
            fields.put("details", details.toString())
            migrated("products", product.id, fields.put("priceRupees", "999"))
            expectReadFailure("public_heads_invalid_wire")
            fields.remove("priceRupees")
            migrated("products", product.id, fields)
            assertEquals(SetupResult.Ready, runSetup())
            Shop.open(context, shopName).use { reopened ->
                val snapshot = reopened.snapshot()
                assertEquals(attribute, snapshot.options.single { it.id == option }.definitionId)
                assertEquals(product.copy(quantity = 9L), snapshot.products.single())
                assertEquals(450L, reopened.receipt(cartId)!!.totalRupees)
            }
        }
    }

    @Test fun migrationCannotBypassIdentityOrStampChecks() = runBlocking {
        withFixture {
            val key = "categories-${product.categoryId}"
            val path = "$root/liveGenerations/${session.epoch}/publicHeads/$key"
            seed(path, head(key, categoryFields("Pads").put("id", UUID.randomUUID().toString())))
            expectReadFailure("public_heads_invalid_wire")
            seed(path, head(key, categoryFields("Pads")).put("stamps", JSONObject()))
            expectReadFailure("public_heads_invalid_wire")
            seed(path, head(key, categoryFields("Pads")).apply {
                remove("recordedAtMillis")
                put("legacyUnversioned", true)
                getJSONObject("stamps").remove("position")
            })
            expectReadFailure("public_heads_invalid_wire")
        }
    }

    @Test fun restoresMigrationExportMetadataAndUnversionedCategory() = runBlocking {
        withFixture {
            val base = "$root/liveGenerations/${session.epoch}/publicHeads"
            val category = "categories-${product.categoryId}"
            val fields = categoryFields("Pads").put("id", product.categoryId).put("position", 0)
            seed("$base/$category", head(category, fields).apply {
                remove("recordedAtMillis")
                put("legacyUnversioned", true)
                put("stamps", JSONObject())
            })
            val key = "products-${product.id}"
            val exported = productFields(product).put("id", product.id).put("recordedAtMillis", 1000L)
                .put("priceRupees", product.priceRupees)
            seed("$base/$key", head(key, exported))
            assertEquals(SetupResult.Ready, runSetup())
            Shop.open(context, shopName).use { reopened ->
                val restored = reopened.snapshot().products.single()
                assertEquals(product.priceRupees, restored.priceRupees)
                assertEquals(9L, restored.quantity)
            }
        }
    }

    @Test fun resetPhoneRestoresKnownProductStockAndReceipt() = runBlocking {
        withFixture {
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
            val result = runSetup()
            assertEquals(SetupResult.Ready, result)
            Shop.open(context, shopName).use { reopened ->
                assertEquals(session.datasetId, reopened.datasetId())
                val snap = reopened.snapshot()
                assertEquals(1, snap.products.size)
                val restored = snap.products.single()
                assertEquals(product.id, restored.id)
                assertEquals("Known setup pad", restored.title)
                assertEquals(9L, restored.quantity)
                assertTrue(snap.carts.isEmpty())
                val receipt = reopened.receipt(cartId)
                assertNotNull("permitted receipt must be readable after setup", receipt)
                assertEquals(450L, receipt!!.totalRupees)
            }
        }
    }

    @Test fun editedMigratedShopRestoresUntouchedProductForAdmin() = runBlocking {
        withFixture { verifyEditedMigratedCatalog() }
    }

    @Test fun editedMigratedShopRestoresUntouchedProductForApprovedStaff() = runBlocking {
        withFixture(role = ShopRole.Staff, permissions = setOf(ShopPermission.ReadSales, ShopPermission.ReceiveStock)) {
            verifyEditedMigratedCatalog()
        }
    }

    private suspend fun Fixture.verifyEditedMigratedCatalog() {
        val untouchedId = UUID.randomUUID().toString()
        val untouched = product.copy(id = untouchedId, sku = "BP-${untouchedId.uppercase(java.util.Locale.ROOT)}",
            title = "Untouched setup cable")
        val base = "$root/liveGenerations/${session.epoch}"
        val deps = listOf("categories-${product.categoryId}")
        seed("$base/publicHeads/products-$untouchedId",
            head("products-$untouchedId", productFields(untouched), deps))
        val arrival = UUID.randomUUID().toString()
        val actor = session.member.uid
        seed("$root/stockBalances/$untouchedId", JSONObject().put("datasetId", session.datasetId)
            .put("onHand", 4).put("revision", 1).put("operationId", arrival)
            .put("allocationDesignationId", "").put("allocatedQuantity", 0))
        seed("$root/stockOperations/$arrival", JSONObject().put("datasetId", session.datasetId)
            .put("actorUid", actor).put("operationId", arrival).put("productId", untouchedId)
            .put("kind", "arrival").put("quantity", 4).put("expectedBefore", 0).put("beforeBalance", 0)
            .put("payloadJson", JSONObject().put("quantity", 4).put("before", 0).put("after", 4)
                .put("recordedAt", 3_000).toString())
            .put("correctionKind", "").put("reason", "").put("saleId", "").put("designationId", "")
            .put("outcome", "confirmed").put("conflict", "").put("resultBalance", 4).put("resultRevision", 1))

        val key = "products-${product.id}"
        val oldHead = remote.collection("liveGenerations").document(session.epoch)
            .collection("publicHeads").document(key).get(Source.SERVER).awaitResult()
        val changed = JSONObject(requireNotNull(oldHead.data))
        val op = UUID.randomUUID().toString()
        changed.getJSONObject("fields").put("title", "Edited setup pad")
        changed.getJSONObject("stamps").put("title", JSONObject().put("editedAtMillis", "4000")
            .put("counter", "0").put("actorId", actor).put("operationId", op))
        val commitRecord = JSONObject(changed.toString()).apply { remove("recordedAtMillis") }
        val commit = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
            .put("epoch", session.epoch).put("audience", "public").put("revision", 1)
            .put("operationId", op).put("complete", true).put("dependencies", JSONArray(deps))
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0")
                .put("changes", JSONArray(listOf(commitRecord))))))
        commit.put("digest", LocalBackup.hash(canonicalLiveJson(commit).toByteArray(Charsets.UTF_8)))
        seed("$base/publicHeads/$key", changed)
        seed("$base/publicCommits/0000000000000001", commit)
        seed("$base/head/public", JSONObject().put("revision", 1).put("operationId", op))

        val gate = PhoneSetupSession()
        val verified = requireNotNull(VerifiedShopReader(remote, auth).verifiedShop(session.member) { true })
        val setup = Shop.open(context, shopName).use {
            gate.classify(it.datasetId(), it.isUnsetLocalSeed(), it.wasPreviouslySetUp(), verified)
        }
        var downloads = 0
        repeat(3) {
            gate.start(setup, verified, retry = false) {
                downloads++
                assertEquals(SetupResult.Ready, runSetup(expected = verified))
            }
        }
        assertEquals(1, downloads)
        Shop.open(context, shopName).use { restored ->
            val snapshot = restored.snapshot()
            assertEquals(session.datasetId, restored.datasetId())
            assertEquals(mapOf(product.id to ("Edited setup pad" to 9L), untouchedId to ("Untouched setup cable" to 4L)),
                snapshot.products.associate { it.id to (it.title to it.quantity) })
            assertEquals(450L, restored.receipt(cartId)?.totalRupees)
            assertTrue(snapshot.carts.isEmpty())
        }
    }

    @Test fun interruptionLeavesSeedActiveAndRetrySucceedsOnce() = runBlocking {
        withFixture {
            val before = Shop.open(context, shopName).use { it.snapshot() }
            val allowed = AtomicBoolean(true)
            var calls = 0
            val interrupted = runSetup(sessionCurrent = {
                calls++
                if (calls > 6) allowed.set(false)
                allowed.get()
            })
            assertTrue(
                "interrupted setup must fail closed, was $interrupted",
                interrupted is SetupResult.Failed,
            )
            Shop.open(context, shopName).use { after ->
                assertTrue("placeholder must remain the unset seed", after.isUnsetLocalSeed())
                assertEquals(before.datasetId, after.snapshot().datasetId)
            }
            val retried = runSetup()
            assertEquals(SetupResult.Ready, retried)
            Shop.open(context, shopName).use { reopened ->
                assertEquals(session.datasetId, reopened.datasetId())
                assertEquals(1, reopened.snapshot().products.size)
                assertEquals(9L, reopened.snapshot().products.single().quantity)
            }
        }
    }

    @Test fun changedEpochBetweenClassificationAndDownloadLeavesSeedUntouched() = runBlocking {
        withFixture {
            val result = runSetup(expected = VerifiedShop(session.datasetId, UUID.randomUUID().toString()))
            assertEquals(SetupFailure.SessionChanged, (result as SetupResult.Failed).failure)
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
        }
    }

    @Test fun signOutBeforeActivationLeavesSeedUntouched() = runBlocking {
        withFixture {
            val result = runSetup(onBeforeActivate = { auth.signOut() })
            assertTrue(result is SetupResult.Failed)
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
        }
    }

    @Test fun epochChangeBeforeActivationAbortsWithoutFlipping() = runBlocking {
        withFixture {
            val before = Shop.open(context, shopName).use { it.snapshot() }
            // The epoch moves AFTER the downloader's staged recheck but BEFORE the
            // activation-boundary recheck inside validateAndActivate: the flip must
            // be refused and the placeholder must remain the unset seed.
            val result = runSetup(onBeforeActivate = {
                seed("$root/sync/live", JSONObject().put("schemaVersion", 2)
                    .put("minimumClientProtocol", 2).put("datasetId", session.datasetId)
                    .put("epoch", UUID.randomUUID().toString()).put("state", "active")
                    .put("activationId", UUID.randomUUID().toString())
                    .put("seedDigest", "a".repeat(64)).put("parityDigest", "b".repeat(64)))
                Unit
            })
            assertTrue(
                "epoch change at the boundary must abort, was $result",
                result is SetupResult.Failed,
            )
            val failed = result as SetupResult.Failed
            assertEquals(SetupFailure.LoadFailed, failed.failure)
            assertEquals("setup-session-changed", failed.detail)
            Shop.open(context, shopName).use { after ->
                assertTrue(after.isUnsetLocalSeed())
                assertEquals(before.datasetId, after.snapshot().datasetId)
            }
        }
    }

    @Test fun freshPhoneDownloadsContactsOnlyWithCheckoutPermission() = runBlocking {
        for (permissions in listOf(setOf(ShopPermission.ReadSales, ShopPermission.Checkout), setOf(ShopPermission.ReadSales))) {
            withFixture(role = ShopRole.Staff, permissions = permissions) {
                val phone = "12025550100"
                seed("$root/liveGenerations/${session.epoch}/customerContacts/${LocalBackup.hash(phone.toByteArray())}",
                    JSONObject().put("datasetId", session.datasetId).put("phone", phone)
                        .put("name", "Synthetic buyer").put("address", "Synthetic address")
                        .put("nameAt", 2000).put("nameSaleId", saleId)
                        .put("addressAt", 2000).put("addressSaleId", saleId))
                assertEquals(SetupResult.Ready, runSetup())
                Shop.open(context, shopName).use { reopened ->
                    val contacts = reopened.findCustomerContacts("5550100")
                    if (ShopPermission.Checkout in permissions) {
                        assertEquals("Synthetic address", contacts.single().address)
                    } else assertTrue(contacts.isEmpty())
                }
            }
        }
    }

    @Test fun structuredConfirmedSaleRestoresOriginAndDisplayNumberForAdminAndStaff() = runBlocking {
        for (role in listOf(ShopRole.Admin, ShopRole.Staff)) {
            withFixture(role = role, permissions = setOf(ShopPermission.ReadSales), structuredSale = true) {
                assertEquals(SetupResult.Ready, runSetup())
                Shop.open(context, shopName).use { reopened ->
                    val receipt = requireNotNull(reopened.receipt(cartId))
                    assertEquals(450L, receipt.totalRupees)
                    assertEquals(500L, receipt.cashRupees)
                    assertEquals(50L, receipt.changeRupees)
                    assertEquals(7L, receipt.displayNumber)
                    assertEquals(listOf(receipt.id), reopened.salesForTest().map { it.id })
                    assertEquals(9L, reopened.snapshot().products.single().quantity)
                    assertTrue(reopened.snapshot().carts.isEmpty())
                    val capture = reopened.captureLocalBackup()
                    val origin = remote.collection("stockCheckoutAttempts").document(saleId)
                        .get(Source.SERVER).awaitResult().getString("originDeviceId")
                    val tables = LocalBackup.read(context, capture.file).tables
                    assertEquals(origin, tables.getValue("sales").records.single()["originDeviceId"])
                    assertEquals(origin, tables.getValue("draft_numbers").records.single()["origin"])
                    reopened.validateLocalRestore(capture.file).close()
                }
            }
        }
    }

    @Test fun structuredConfirmedSaleWithMismatchedOriginLeavesSetupLocked() = runBlocking {
        withFixture(structuredSale = true, mismatchedSaleOrigin = true) {
            assertTrue(runSetup() is SetupResult.Failed)
            Shop.open(context, shopName).use { assertTrue(it.isUnsetLocalSeed()) }
        }
    }

    @Test fun approvedStaffWithReadSalesCompletesSetup() = runBlocking {
        withFixture(role = ShopRole.Staff, permissions = setOf(ShopPermission.ReadSales)) {
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
            val result = runSetup()
            assertEquals(SetupResult.Ready, result)
            Shop.open(context, shopName).use { reopened ->
                assertEquals(session.datasetId, reopened.datasetId())
                val snap = reopened.snapshot()
                assertEquals(1, snap.products.size)
                assertEquals("Known setup pad", snap.products.single().title)
                assertEquals(9L, snap.products.single().quantity)
                assertTrue("no unfinished carts restored", snap.carts.isEmpty())
                val receipt = reopened.receipt(cartId)
                assertNotNull("readSales receipt must be visible", receipt)
                assertEquals(450L, receipt!!.totalRupees)
            }
        }
    }

    @Test fun staffWithoutReadableHistoryStopsAtAdminRequired() = runBlocking {
        withFixture(role = ShopRole.Staff, permissions = emptySet()) {
            // Sale was recorded by the Admin actor and this Staff account has
            // neither readSales nor its own checkout receipt to account for the
            // balance head: setup must stop honestly, not guess, not open.
            val result = runSetup()
            assertTrue(result is SetupResult.Failed)
            val failed = result as SetupResult.Failed
            assertEquals(SetupFailure.AdminRequired, failed.failure)
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
        }
    }

    // #156 follow-up: the default fixture ends on a sale, which a readSales
    // staff member can account for from the sales feed. These fixtures end on
    // the staff member's OWN arrival/correction instead, so the head can only
    // be proven by fetching that exact receipt by ID (rules 626-629 already
    // allow the actor's own get; listing stays Admin-only).

    @Test fun staffOwnLatestArrivalActivatesSetup() = runBlocking {
        withFixture(
            role = ShopRole.Staff,
            permissions = setOf(ShopPermission.ReceiveStock, ShopPermission.ReadSales),
            latest = LatestOperation.ARRIVAL_OWN,
        ) {
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
            val result = runSetup()
            assertEquals(SetupResult.Ready, result)
            Shop.open(context, shopName).use { reopened ->
                assertEquals(session.datasetId, reopened.datasetId())
                val snap = reopened.snapshot()
                assertEquals(1, snap.products.size)
                assertEquals("Known setup pad", snap.products.single().title)
                // Verified against the balance head: opening 10 + arrival 2.
                assertEquals(12L, snap.products.single().quantity)
                assertTrue("no unfinished carts restored", snap.carts.isEmpty())
                val receipt = reopened.receipt(cartId)
                assertNotNull("readSales receipt must be visible", receipt)
                assertEquals(450L, receipt!!.totalRupees)
                // The verified own arrival was staged through the normal path.
                assertEquals(
                    1,
                    reopened.observeArrivalHistory(product.id)
                        .first().rows.size)
            }
        }
    }

    @Test fun staffOwnLatestCorrectionActivatesSetup() = runBlocking {
        withFixture(
            role = ShopRole.Staff,
            permissions = setOf(ShopPermission.CorrectStock, ShopPermission.ReadSales),
            latest = LatestOperation.CORRECTION_OWN,
        ) {
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
            val result = runSetup()
            assertEquals(SetupResult.Ready, result)
            Shop.open(context, shopName).use { reopened ->
                assertEquals(session.datasetId, reopened.datasetId())
                val snap = reopened.snapshot()
                assertEquals(1, snap.products.size)
                assertEquals("Known setup pad", snap.products.single().title)
                // Verified against the balance head: PhysicalCount correction => 9.
                assertEquals(9L, snap.products.single().quantity)
                assertTrue("no unfinished carts restored", snap.carts.isEmpty())
                val receipt = reopened.receipt(cartId)
                assertNotNull("readSales receipt must be visible", receipt)
                assertEquals(450L, receipt!!.totalRupees)
                // The verified own correction was staged through the normal path.
                assertEquals(1, reopened.correctionHistory(product.id).size)
            }
        }
    }

    @Test fun staffOthersLatestMovementDoesNotActivatePartialShop() = runBlocking {
        withFixture(
            role = ShopRole.Staff,
            permissions = setOf(
                ShopPermission.ReceiveStock, ShopPermission.CorrectStock,
                ShopPermission.ReadSales),
            latest = LatestOperation.ARRIVAL_OTHER,
        ) {
            // The latest arrival belongs to another actor: the by-ID get is
            // denied under the existing rules, so the head is unprovable and
            // setup must stop at AdminRequired — never a partial shop.
            val result = runSetup()
            assertTrue(result is SetupResult.Failed)
            val failed = result as SetupResult.Failed
            assertEquals(SetupFailure.AdminRequired, failed.failure)
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
        }
    }

    @Test fun revokedAccessBeforeActivationAbortsWithoutFlipping() = runBlocking {
        withFixture {
            val before = Shop.open(context, shopName).use { it.snapshot() }
            val result = runSetup(onBeforeActivate = {
                // Revoke the member (active=false) after staging, before the flip.
                seed("$root/members/${session.member.uid}", JSONObject()
                    .put("active", false).put("role", "admin").put("permissions", JSONArray()))
                Unit
            })
            assertTrue(result is SetupResult.Failed)
            assertEquals(SetupFailure.LoadFailed, (result as SetupResult.Failed).failure)
            assertEquals("setup-session-changed", result.detail)
            Shop.open(context, shopName).use { after ->
                assertTrue(after.isUnsetLocalSeed())
                assertEquals(before.datasetId, after.snapshot().datasetId)
            }
        }
    }

    @Test fun missingBalanceHeadFailsClosedWithoutActivation() = runBlocking {
        withFixture(deleteBalance = true) {
            val result = runSetup()
            assertTrue(
                "missing balance must fail closed, was $result",
                result is SetupResult.Failed,
            )
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
        }
    }

    private fun Fixture.verifiedAccess() =
        ShopAccess(session.member.uid, session.member, ShopAccess.Status.Verified)

    @Test fun markerTransportLossAfterVerifiedMembershipReopensOnlyProvenCopy() = runBlocking {
        withFixture {
            assertEquals(SetupResult.Ready, runSetup())
            Shop.open(context, shopName).use { shop ->
                val before = shop.snapshot()
                val account = verifiedAccess()
                val gate = PhoneSetupSession()
                for (code in listOf(Code.UNAVAILABLE, Code.DEADLINE_EXCEEDED)) {
                    var reads = 0
                    val check = requireNotNull(gate.checkPhoneSetup(account, shop, false, { true }) {
                        reads++
                        throw FirebaseFirestoreException("synthetic", code)
                    })
                    assertEquals(1, reads)
                    assertEquals(PhoneSetup.Ready, check.setup)
                    assertEquals(null, check.failure)
                    assertEquals(null, check.verified)
                    assertFalse(gate.start(check.setup, check.verified, false) { error("unexpected download") })
                }
                val cached = gate.checkPhoneSetup(account.copy(status = ShopAccess.Status.Offline),
                    shop, false, { true }) { error("cached reopening must not read the marker") }
                assertEquals(PhoneSetup.Ready, cached?.setup)
                assertEquals(before, shop.snapshot())
            }
        }
    }

    @Test fun markerLossOnUntouchedSeedDoesNotConsumeAutomaticAttempt() = runBlocking {
        withFixture {
            Shop.open(context, shopName).use { shop ->
                val gate = PhoneSetupSession()
                val account = verifiedAccess()
                val check = requireNotNull(gate.checkPhoneSetup(account, shop, false, { true }) {
                    throw FirebaseFirestoreException("synthetic", Code.UNAVAILABLE)
                })
                assertEquals(PhoneSetup.NeedsSetup, check.setup)
                assertEquals(SetupFailure.Offline, check.failure)
                assertFalse(gate.start(check.setup, check.verified, false) { error("unexpected download") })
                assertTrue(shop.isUnsetLocalSeed())
                val online = requireNotNull(gate.checkPhoneSetup(account, shop, false, { true }) {
                    VerifiedShopReader(remote, auth).verifiedShop(session.member) { true }
                })
                assertTrue(gate.start(online.setup, online.verified, false) {})
            }
        }
    }

    @Test fun deniedOrMissingMarkerCannotUsePriorProof() = runBlocking {
        withFixture {
            assertEquals(SetupResult.Ready, runSetup())
            Shop.open(context, shopName).use { shop ->
                val gate = PhoneSetupSession()
                val account = verifiedAccess()
                val denied = requireNotNull(gate.checkPhoneSetup(account, shop, false, { true }) {
                    throw FirebaseFirestoreException("synthetic", Code.PERMISSION_DENIED)
                })
                assertEquals(SetupFailure.NoShopAccess, denied.failure)
                assertEquals(PhoneSetup.NeedsSetup, denied.setup)
                val retry = gate.checkPhoneSetup(account, shop, true, { true }) {
                    throw FirebaseFirestoreException("synthetic", Code.UNAVAILABLE)
                }
                assertEquals(PhoneSetup.NeedsSetup, retry?.setup)
                // VerifiedShopReader also returns null for denied or invalid evidence.
                val absent = requireNotNull(gate.checkPhoneSetup(account, shop, false, { true }) { null })
                assertEquals(PhoneSetup.NeedsSetup, absent.setup)
                assertEquals(SetupFailure.NotReady, absent.failure)
            }
        }
    }

    @Test fun markerLossCannotOverrideMismatchOrPublishAfterSignOut() = runBlocking {
        withFixture {
            assertEquals(SetupResult.Ready, runSetup())
            Shop.open(context, shopName).use { shop ->
                val account = verifiedAccess()
                val gate = PhoneSetupSession()
                val other = VerifiedShop(UUID.randomUUID().toString(), session.epoch)
                val mismatch = gate.checkPhoneSetup(account, shop, false, { true }) { other }
                assertEquals(PhoneSetup.BlockedDifferentDataset, mismatch?.setup)
                val offline = gate.checkPhoneSetup(account, shop, false, { true }) {
                    throw FirebaseFirestoreException("synthetic", Code.UNAVAILABLE)
                }
                assertEquals(PhoneSetup.BlockedDifferentDataset, offline?.setup)
                val stale = PhoneSetupSession().checkPhoneSetup(account, shop, false,
                    { auth.currentUser?.uid == account.uid }) {
                    auth.signOut()
                    throw FirebaseFirestoreException("synthetic", Code.UNAVAILABLE)
                }
                assertEquals(null, stale)
            }
        }
    }

    @Test fun alreadySetUpPhoneOpensOfflineWithoutDownload() = runBlocking {
        withFixture {
            assertEquals(SetupResult.Ready, runSetup())
            // Classifier-level offline proof: matching dataset + prior setup =>
            // Ready with no verified (online) shop and no download.
            Shop.open(context, shopName).use { reopened ->
                val setup = com.nadim.bikepart.sync.classifyPhoneSetup(
                    localDatasetId = reopened.datasetId(),
                    hasLocalWork = !reopened.isUnsetLocalSeed(),
                    previouslySetUp = reopened.wasPreviouslySetUp(),
                    verified = null,
                )
                assertEquals(com.nadim.bikepart.sync.PhoneSetup.Ready, setup)
                // And the downloader must refuse to run a second setup over it.
                val second = runSetup()
                assertTrue(second is SetupResult.Failed)
                assertEquals(session.datasetId, reopened.datasetId())
            }
        }
    }

    @Test fun downloaderRefusesWithoutVerifiedOnlineSession() = runBlocking {
        withFixture {
            // Offline digit: sessionCurrent false from the start must fail closed
            // before any fetch/activation (the already-set-up offline Ready path
            // is the classifier's, covered by PhoneSetupTest).
            val result = runSetup(sessionCurrent = { false })
            assertTrue(result is SetupResult.Failed)
            // No verified grant is establishable without a live session:
            // VerifiedShopReader returns null -> NoShopAccess, before any fetch.
            assertEquals(SetupFailure.NoShopAccess, (result as SetupResult.Failed).failure)
            assertTrue(Shop.open(context, shopName).use { it.isUnsetLocalSeed() })
        }
    }
}
