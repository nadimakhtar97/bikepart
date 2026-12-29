package com.nadim.bikepart.shop

import timber.log.Timber
import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import com.nadim.bikepart.sync.PrimaryAuthorityStatus
import com.nadim.bikepart.sync.PrimaryRequestDashboard
import com.nadim.bikepart.sync.PrimaryCheckoutDeviceSigner
import com.nadim.bikepart.sync.PrimaryCheckoutClient
import com.nadim.bikepart.sync.primaryStockPayloadLimit
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import com.nadim.bikepart.sync.PrimaryStockProof
import com.nadim.bikepart.sync.SecondaryCheckoutCart
import com.nadim.bikepart.sync.SecondaryCheckoutLine
import com.nadim.bikepart.sync.SecondaryDraftDisplay
import com.nadim.bikepart.sync.SecondaryCheckoutClient
import com.nadim.bikepart.sync.SecondaryCheckoutSummary
import com.nadim.bikepart.sync.SecondaryCheckoutReply
import com.nadim.bikepart.sync.SecondaryStockIntent
import com.nadim.bikepart.sync.SecondaryStockRequestClient
import com.nadim.bikepart.sync.SecondaryStockReply
import com.nadim.bikepart.sync.SecondaryStockSummary
import com.nadim.bikepart.sync.SecondaryReceiptProjection
import com.nadim.bikepart.sync.SecondarySoldTerminal
import com.nadim.bikepart.sync.PrimaryStockProjection
import com.nadim.bikepart.sync.PrimaryProjectionPage
import com.nadim.bikepart.sync.PrimaryStockSnapshotPage
import com.nadim.bikepart.sync.PrimaryHistoryPage
import com.nadim.bikepart.sync.primaryHistoryAudience
import com.nadim.bikepart.sync.secondaryPayloadHash
import com.nadim.bikepart.sync.DrivePhoto
import com.nadim.bikepart.sync.LiveClockState
import com.nadim.bikepart.sync.VerifiedShop
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.issueLiveEditStamp
import com.nadim.bikepart.sync.allowsStockRequest
import java.io.IOException
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class Category(val id: String, val name: String, val deleted: Boolean = false)
data class Product(val id: String, val sku: String, val title: String, val categoryId: String, val description: String, val priceRupees: Long, val quantity: Long, val attributes: Map<String, AttributeValue> = emptyMap(), val historicalAttributes: List<HistoricalAttribute> = emptyList(), val modelIds: Set<String> = emptySet(), val locationIds: Set<String> = emptySet(), val photo: PhotoReference? = null, val lowStockThreshold: Long? = null, val archived: Boolean = false, val additionalPhotos: List<PhotoReference> = emptyList(), val buyingPriceRupees: Long = 0, val deleted: Boolean = false)
data class HistoricalAttribute(val id: String, val definitionId: String, val value: AttributeValue)

data class OpeningStock(val quantity: Long, val recordedAt: Long, val buyingPriceRupees: Long = 0)
data class OfflineStockAllocation(val designationId: String, val remaining: Long)
enum class Appearance(@param:androidx.annotation.StringRes val label: Int) {
    System(R.string.system), Light(R.string.light), Dark(R.string.dark)
}
data class ShopSnapshot(val categories: List<Category>, val products: List<Product>, val revision: Long, val appearance: Appearance, val attributes: List<CategoryAttribute> = emptyList(), val options: List<AttributeOption> = emptyList(), val datasetId: String = "", val makes: List<MotorcycleMake> = emptyList(), val models: List<MotorcycleModel> = emptyList(), val locations: List<StorageLocation> = emptyList(), val templates: List<ProductTemplate> = emptyList(), val openings: Map<String, OpeningStock> = emptyMap(), val carts: List<Cart> = emptyList(), val barcodeAliases: List<BarcodeAlias> = emptyList(), val labelPreferences: LabelPreferences = LabelPreferences(), val offlineStockAllocations: Map<String, OfflineStockAllocation> = emptyMap(), val localOriginDeviceId: String = "", val managedPhotoMode: Boolean = false, val managedPhotoEditorUid: String? = null, val managedPhotoAccepted: Map<String, List<PhotoReference>> = emptyMap(), val managedPhotoCacheRevision: Long = 0, val managedPhotoMetadataReady: Boolean = true, val managedPhotoPendingCount: Int = 0)
enum class ProductField(@param:androidx.annotation.StringRes val label: Int) { Title(R.string.title), Category(R.string.category_2), OpeningStock(R.string.opening_stock), SellingPrice(R.string.selling_price_2), Attribute(R.string.category_field), DefinitionName(R.string.field_name_label), DefinitionType(R.string.field_type), Fitment(R.string.finding_fitment_only), Location(R.string.location_2), Photo(R.string.photo), CorrectionQuantity(R.string.correction_quantity), CorrectionReason(R.string.correction_reason), LowStockThreshold(R.string.threshold_field_label), CartQuantity(R.string.cart_quantity), CashReceived(R.string.cash_received_3), ArrivalQuantity(R.string.arrival_quantity), PurchaseCost(R.string.buying_price), LabelCopies(R.string.label_copies_label) }
class ShopValidation(val field: ProductField, message: String, val definitionId: String? = null) : IllegalArgumentException(message)
private class ManagedPhotoProjectionDeferred : Exception()

internal suspend fun ShopDao.projectProductPhotos(datasetId: String, id: String, version: Long,
    references: List<PhotoReference>, verified: suspend (PhotoReference) -> Boolean,
): Boolean {
    if (datasetId() != datasetId || product(id) == null) return false
    val row = photoSyncRow(id)
    if (row?.pendingId != null || version <= (row?.version ?: 0)) return false
    val before = photosForProduct(id).map { PhotoReference(it.sha256, it.sizeBytes) }
    if (before == references) {
        putPhotoSyncRow(ProductPhotoSyncRow(id, version))
        return false
    }
    references.forEach { reference ->
        if (!verified(reference)) throw IOException("The product photo is not verified locally.")
    }
    deleteAllProductPhotos(id)
    references.forEachIndexed { position, photo -> putPhoto(ProductPhotoRow(id, photo.sha256, photo.sizeBytes, position)) }
    putPhotoSyncRow(ProductPhotoSyncRow(id, version))
    return true
}

class Shop private constructor(private val database: ShopDatabase, private val photos: ProductPhotos, private val backupDirectory: java.io.File, private val driveDirectory: java.io.File, private val context: Context, private val storage: ShopStorage? = null, private val generation: String? = null, internal val primarySharedRuntime: Boolean = false) : AutoCloseable {
    val driveBackup = DriveBackup(this, driveDirectory, context)
    private val dao = database.dao()
    private var cartActorUid: String? = null
    internal val storageChanges = storage?.changes ?: kotlinx.coroutines.flow.emptyFlow()
    val snapshots = kotlinx.coroutines.flow.merge(dao.revisions().map { Unit },
        storageChanges.map { Unit }).map { snapshot() }

    internal fun checkActive() { storage?.checkActive(generation) }
    internal fun restoreOrigin(): RestoreOrigin? = storage?.origin()
    internal suspend fun <T> withCartActor(actorUid: String?, action: suspend Shop.() -> T): T {
        val previous = cartActorUid
        cartActorUid = actorUid
        return try { action() } finally { cartActorUid = previous }
    }
    private suspend fun <T> activeTransaction(block: suspend () -> T): T {
        suspend fun run(): T { checkActive(); return database.withTransaction { block() } }
        return storage?.exclusive { run() } ?: run()
    }

    /**
     * Restore replaces the shop, including unfinished carts, instead of merging live changes.
     * Require confirmation and defer while submitted writes are outstanding. Reopen after
     * success or a lost reply because the journal may already select the restored shop.
     */
    suspend fun activateRestore(staged: ValidatedRestore, confirmed: Boolean,
        boundary: suspend (RestoreBoundary) -> Unit = {}): LocalCapture {
        require(confirmed) { context.getString(R.string.confirm_replacement_local_changes_absent_from) }
        checkLegacyPortableBackupAllowed()
        val activeStorage = requireNotNull(storage) { context.getString(R.string.cannot_activate_an_isolated_preview) }
        return activeStorage.pauseRemoteSubmissions {
            driveBackup.exclusiveActivation { activeStorage.activate(this, staged, generation, boundary) }
        }
    }

    /**
     * Setup activation (#156): same journal flip as restore, but no safety copy —
     * the target must still be the untouched placeholder (`setup-target-changed`
     * otherwise) and the staged dataset must equal [expectedDatasetId]
     * (`setup-dataset-mismatch` otherwise). Callers reopen after success.
     */
    suspend fun activateStagedRestore(staged: ValidatedRestore, confirmed: Boolean,
        expectedDatasetId: String,
        boundary: suspend (RestoreBoundary) -> Unit = {}): LocalCapture? {
        require(confirmed) { context.getString(R.string.confirm_replacement_local_changes_absent_from) }
        val activeStorage = requireNotNull(storage) { context.getString(R.string.cannot_activate_an_isolated_preview) }
        return activeStorage.pauseRemoteSubmissions {
            driveBackup.exclusiveActivation {
                activeStorage.activateStaged(this, staged, generation,
                    captureSafetyCopy = false, boundary = boundary,
                    expectedDatasetId = expectedDatasetId, requireUnsetSeed = true)
            }
        }
    }

    /** Only a server-verified isolated setup can preserve projection cursors.
     * This is deliberately not an import/backup activation API. */
    internal suspend fun activateTrustedPrimarySetup(staged: Shop,
        proof: com.nadim.bikepart.sync.PrimarySetupProof, member: ShopMembership,
        publicRevision: Long, privateRevision: Long, verifyImmediatelyBeforeFlip: suspend () -> Unit,
        boundary: suspend (RestoreBoundary) -> Unit = {}) {
        val target = requireNotNull(storage)
        val source = requireNotNull(staged.storage)
        check(target.name != source.name && staged !== this)
        target.pauseRemoteSubmissions {
            driveBackup.exclusiveActivation {
                target.activatePrimarySetup(this, staged, generation, proof, member, publicRevision, privateRevision,
                    verifyImmediatelyBeforeFlip, boundary)
            }
        }
    }

    internal suspend fun requirePrimarySetupAudience(scope: PrimaryCheckoutScope, epoch: Long,
        member: ShopMembership) = activeTransaction {
        check(dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null)
        dao.primaryHistoryCursor()?.let {
            check(it.scope() == scope && it.authorityEpoch == epoch &&
                it.audienceKey == com.nadim.bikepart.sync.primaryHistoryAudience(member)) { "setup-history-audience-changed" }
        }
    }

    internal suspend fun validatePrimarySetupLocal(proof: com.nadim.bikepart.sync.PrimarySetupProof,
        member: ShopMembership, publicRevision: Long, privateRevision: Long) = activeTransaction {
        val scope = proof.scope
        check(scope.datasetId == dao.datasetId() && proof.audience == com.nadim.bikepart.sync.primaryHistoryAudience(member))
        check(publicRevision >= 0L && privateRevision >= 0L && !dao.hasPrimarySetupLocalWrites())
        check(dao.liveSyncCheckpoint(scope.liveEpoch, "public")?.appliedRevision == publicRevision)
        if (member.role == ShopRole.Admin) {
            check(dao.liveSyncCheckpoint(scope.liveEpoch, "private")?.appliedRevision == privateRevision)
            for (reference in dao.productPhotos().map { PhotoReference(it.sha256, it.sizeBytes) }.distinct()) {
                check(photos.read(reference) != null) { "setup-private-photo-unverified" }
            }
        } else {
            check(privateRevision == 0L && dao.liveSyncCheckpoint(scope.liveEpoch, "private") == null &&
                !dao.hasPrivateSetupRecords() && dao.productPhotos().isEmpty())
        }
        when {
            proof.status.state == "unconfigured" || proof.status.state == "preparing" && proof.status.authorityEpoch == 1L -> requireEmptyPrimarySetup(scope)
            proof.status.state == "active" || proof.status.state == "preparing" && requireNotNull(proof.status.authorityEpoch) > 1L -> {
                val epoch = requireNotNull(proof.status.authorityEpoch)
                val sequence = requireNotNull(proof.status.lastConfirmedSequence)
                requirePrimarySetupAudience(scope, epoch, member)
                requirePrimarySetupStock(scope, epoch, sequence)
                check(primaryHistorySequence(scope, epoch, member) == sequence)
            }
            else -> error("setup-authority-not-ready")
        }
    }

    /** Keep the isolated source locked from validation through copy. No
     * concurrent Room writer can race the WAL checkpoint or change the proof. */
    internal suspend fun <T> withPrimarySetupSource(proof: com.nadim.bikepart.sync.PrimarySetupProof,
        member: ShopMembership, publicRevision: Long, privateRevision: Long,
        action: suspend (java.io.File, List<java.io.File>, Long) -> T): T {
        val source = requireNotNull(storage)
        return source.exclusive {
            checkActive()
            validatePrimarySetupLocal(proof, member, publicRevision, privateRevision)
            val revision = activeTransaction { requireNotNull(dao.state()).revision }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val sql = database.openHelper.writableDatabase
                sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                    check(cursor.moveToFirst() && cursor.getInt(0) == 0)
                }
                val file = java.io.File(requireNotNull(sql.path))
                check(file.isFile)
                val blobs = source.photos(generation).listFiles().orEmpty().filter { it.isFile && it.name.matches(Regex("[a-f0-9]{64}")) }
                action(file, blobs, revision)
            }
        }
    }

    internal suspend fun <T> withRemoteSubmissions(
        checkCurrent: () -> Unit = {},
        block: suspend () -> T,
    ): T = if (storage != null) storage.withRemoteSubmissions(generation, checkCurrent, block) else block()

    suspend fun validateLocalRestore(file: java.io.File): ValidatedRestore =
        RestoreValidation.prepare(context, file, java.io.File(driveDirectory, "restore"))

    internal suspend fun restoreHistory(): RestoreHistory =
        activeTransaction { RestoreValidation.readHistory(dao) }

    suspend fun restoreRecoveryCopy(): LocalCapture? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { storage?.recoveryCopy() }

    /** The callback reports a pinned committed revision; ordinary writes may continue during staging. */
    suspend fun captureLocalBackup(directory: java.io.File = backupDirectory, onCaptured: suspend (Long) -> Unit = {}): LocalCapture {
        checkActive()
        if (storage != null) checkLegacyPortableBackupAllowed()
        return captureBackup(context, database, photos, directory, onCaptured)
    }

    /** Until the dedicated managed portable manifest is integrated, do not
     * promise a complete legacy restore point containing only a local cache. */
    private suspend fun checkLegacyPortableBackupAllowed() {
        check(currentManagedMode() == null && (!com.nadim.bikepart.BuildConfig.MANAGED_PHOTO_SYNC || verifiedLegacyPhotoMode)) {
            context.getString(R.string.managed_photo_backup_unavailable)
        }
    }

    internal suspend fun captureManagedBusinessSnapshot(scope: com.nadim.bikepart.sync.ManagedPhotoScope,
        member: ShopMembership, current: () -> Boolean): ManagedBusinessSnapshot {
        checkActive()
        return captureManagedBusinessSnapshot(context, database, java.io.File(driveDirectory, "managed-subsets"), scope, member) { current() && runCatching { checkActive() }.isSuccess }
    }

    internal suspend fun startManagedBackupDraft(scope: com.nadim.bikepart.sync.ManagedPhotoScope, member: ShopMembership,
        accountKey: String, current: () -> Boolean): ManagedBackupDraft {
        val store = ManagedBackupDrafts(context, java.io.File(driveDirectory, "managed-subsets"))
        check(store.list(scope, member.uid, current).size < 2) { context.getString(R.string.managed_backup_pending_limit) }
        val capture = captureManagedBusinessSnapshot(scope, member, current)
        val draft = ManagedBackupDraft(capture, member.uid, accountKey)
        store.save(draft, current)
        return draft
    }

    internal suspend fun managedBackupDrafts(scope: com.nadim.bikepart.sync.ManagedPhotoScope, member: ShopMembership,
        current: () -> Boolean): List<ManagedBackupDraft> {
        checkActive(); if (member.role != com.nadim.bikepart.sync.ShopRole.Admin || !current()) return emptyList()
        return ManagedBackupDrafts(context, java.io.File(driveDirectory, "managed-subsets")).list(scope, member.uid, current)
    }

    internal suspend fun markManagedBackupStarted(draft: ManagedBackupDraft, member: ShopMembership, current: () -> Boolean): ManagedBackupDraft {
        checkActive(); check(current() && member.role == com.nadim.bikepart.sync.ShopRole.Admin && member.uid == draft.actorUid)
        val next = draft.copy(serverStarted = true)
        ManagedBackupDrafts(context, java.io.File(driveDirectory, "managed-subsets")).save(next, current)
        return next
    }

    internal suspend fun retireManagedBackupDraft(draft: ManagedBackupDraft, proof: ManagedBackupRetirement, member: ShopMembership, current: () -> Boolean) {
        checkActive(); check(current() && member.role == com.nadim.bikepart.sync.ShopRole.Admin && member.uid == draft.actorUid)
        ManagedBackupDrafts(context, java.io.File(driveDirectory, "managed-subsets")).retire(draft, proof, current)
    }

    /** Do not retire a possibly submitted draft on an absent-list observation.
     * The exact server cancellation must first return terminal proof. */
    internal suspend fun cancelManagedBackupDraft(draft: ManagedBackupDraft, client: com.nadim.bikepart.sync.PortableBackupClient,
        member: ShopMembership, current: () -> Boolean) {
        checkActive(); check(current() && member.role == ShopRole.Admin && member.uid == draft.actorUid)
        val proof = if (draft.serverStarted) {
            client.cancelCapture(draft.snapshot, draft.accountKey)
            ManagedBackupRetirement.Cancelled(draft.snapshot.captureId)
        } else ManagedBackupRetirement.NeverSubmitted(draft.snapshot.captureId)
        check(current()); retireManagedBackupDraft(draft, proof, member, current)
    }

    internal fun managedRestoreStagingDirectory(): java.io.File = java.io.File(driveDirectory, "managed-restore-staging")

    /** Only the validated summary escapes the private restore scratch scope.
     * The validation copy is inside that same scope, including its Room files. */
    internal suspend fun previewManagedRestore(client: com.nadim.bikepart.sync.PortableBackupClient, accountKey: String,
        capture: com.nadim.bikepart.sync.PortableCompletedCapture, current: () -> Boolean,
        status: (com.nadim.bikepart.sync.PortableBackupProgress) -> Unit): ManagedRestorePreview =
        com.nadim.bikepart.sync.PortableBackupTransfer(client).withRestoredMaterial(context, accountKey, capture.capture.captureId,
            managedRestoreStagingDirectory(), current, status) { material ->
            check(current() && material.source == capture)
            RestoreValidation.prepare(context, material.archive, java.io.File(material.archive.parentFile, "validation")).use { staged ->
                check(current() && staged.snapshot.datasetId == capture.source.datasetId && staged.snapshot.revision == capture.capture.revision)
                ManagedRestorePreview(staged.snapshot.products.size, staged.snapshot.revision)
            }
        }

    internal suspend fun openManagedBackupPhoto(capture: ManagedBusinessSnapshot, reference: PhotoReference,
        member: ShopMembership, current: () -> Boolean): java.io.InputStream? {
        val allowed = activeTransaction {
            val mode = dao.managedPhotoState()
            current() && member.role == com.nadim.bikepart.sync.ShopRole.Admin && mode?.matches(capture.scope) == true &&
                mode.editorUid == member.uid && capture.photoSets.any { reference in it.references }
        }
        if (!allowed) return null
        val stream = photos.openVerifiedStream(reference) ?: return null
        if (!current() || runCatching { checkActive() }.isFailure) { stream.close(); return null }
        return stream
    }

    /** Incomplete attempts are never candidates. They are retried under a new identity. */
    suspend fun latestLocalBackup(): LocalCapture? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        backupDirectory.listFiles().orEmpty().filter { it.extension == "zip" }.mapNotNull { file ->
            try { LocalBackup.inspect(context, file) } catch (_: Exception) { null }
        }.maxWithOrNull(compareBy<LocalCapture> { it.revision }.thenBy { it.capturedAt })
    }

    /** Compare the confirmed assignment revision inside the same transaction as audit and ownership. */
    suspend fun linkBarcode(code: String, target: BarcodeTarget, namespace: String = "external",
        expectedAssignmentRevision: Long? = null) = activeTransaction {
        requireExternalBarcode(context, namespace, code)
        when (target.kind) {
            BarcodeTargetKind.Product -> requireActiveProduct(target.id)
            BarcodeTargetKind.Template -> require(dao.templates().any { it.id == target.id && !it.retired }) { context.getString(R.string.choose_an_active_template) }
        }
        val previous = dao.barcodeAliases().find { it.namespace == namespace && it.code == code }
        if (previous?.toAlias()?.target == target) return@activeTransaction
        if (previous != null && expectedAssignmentRevision != previous.revision) throw BarcodeConflict(previous.toAlias(), context.getString(R.string.this_barcode_already_belongs_to_another))
        require(previous != null || expectedAssignmentRevision == null) { context.getString(R.string.barcode_ownership_changed_scan_again) }
        val revision = Math.addExact(requireNotNull(dao.state()).revision, 1)
        dao.putBarcodeAlias(BarcodeAliasRow(namespace, code, target.kind.name, target.id, revision))
        dao.insertBarcodeAssignment(BarcodeAssignmentRow(revision, namespace, code, previous?.kind, previous?.targetId,
            target.kind.name, target.id, System.currentTimeMillis()))
        advanceRevision()
    }

    internal fun observeBarcodeHistory(code: String, after: Long = Long.MIN_VALUE, namespace: String = "external") =
        dao.observeBarcodeAssignments(namespace, code, after, BARCODE_HISTORY_PAGE_SIZE + 1)
            .map { rows ->
                checkActive()
                val page = rows.take(BARCODE_HISTORY_PAGE_SIZE)
                val next = if (rows.size > BARCODE_HISTORY_PAGE_SIZE) page.last().revision else null
                BarcodeHistoryPage(page.map(BarcodeAssignmentRow::toAssignment), next)
            }

    // NOTE (#156): the dataset minted here is an UNVERIFIED local placeholder.
    // It is never the configured shop's identity until phone setup (PhoneSetup)
    // has verified and activated the server dataset. Do not sync, enroll, or
    // present this shop as ready while `isUnsetLocalSeed()` is true.
    private suspend fun initialize() = activeTransaction {
        require(dao.state()?.normalizerVersion?.let { it == LookupNames.VERSION } != false) { context.getString(R.string.unsupported_lookup_normalizer_version) }
        if (dao.state() == null) {
            listOf(context.getString(R.string.brake_pads), context.getString(R.string.nuts), context.getString(R.string.bolts), context.getString(R.string.sealed_oil_bottles)).forEachIndexed { index, name ->
                dao.insertCategory(CategoryRow(UUID.randomUUID().toString(), name, LookupNames.key(name), index))
            }
            seedAttributes()
            dao.putState(StateRow(datasetId = UUID.randomUUID().toString()))
        }
        if (reduceOverstockedCarts(dao.balances().associate { it.productId to it.quantity })) advanceRevision()
    }

    suspend fun snapshot(): ShopSnapshot = activeTransaction {
        val state = requireNotNull(dao.state())
        val photoRows = dao.productPhotos().groupBy { it.productId }
        val managed = dao.managedPhotoState()
        val productRows = dao.products()
        val activeProductIds = productRows.filterNot { it.deleted }.map { it.id }.toSet()
        val balances = dao.balances().associateBy { it.productId }
        val values = dao.values().groupBy { it.productId }
        val fitments = dao.fitments().groupBy { it.productId }
        val locations = dao.productLocations().groupBy { it.productId }
        val cartLines = dao.cartLines().groupBy { it.cartId }
        val display = dao.activeDraftNumbers().associateBy { it.cartId }
        ShopSnapshot(dao.categories().map { Category(it.id, it.name, it.deleted) }, productRows.map {
            val productPhotos = photoRows[it.id].orEmpty().map { row -> PhotoReference(row.sha256, row.sizeBytes) }
            Product(it.id, it.sku, it.title, it.categoryId, it.description, it.priceRupees, requireNotNull(balances[it.id]).quantity, values[it.id].orEmpty().filter { it.historyId.isEmpty() }.associate { value -> value.definitionId to decodeValue(value) }, values[it.id].orEmpty().filter { it.historyId.isNotEmpty() }.map { value -> HistoricalAttribute(value.historyId, value.definitionId, decodeValue(value)) }, fitments[it.id].orEmpty().map { row -> row.modelId }.toSet(), locations[it.id].orEmpty().map { row -> row.locationId }.toSet(), productPhotos.firstOrNull(), it.lowStockThreshold, it.archived, productPhotos.drop(1), it.buyingPriceRupees, it.deleted)
        }, state.revision, Appearance.valueOf(state.appearance),
            dao.attributes().map { CategoryAttribute(it.id, it.categoryId, it.name, AttributeType.valueOf(it.type), it.required, it.unit, it.productId, it.retired) },
            dao.options().map { AttributeOption(it.id, it.definitionId, it.name, it.retired) }, state.datasetId,
            dao.makes().map { MotorcycleMake(it.id, it.name, it.retired) },
            dao.models().map { MotorcycleModel(it.id, it.makeId, it.name, it.retired) },
            dao.locations().map { StorageLocation(it.id, it.name, it.retired) },
            dao.templates().map { ProductTemplate(it.id, decodeCatalog(it.catalog), it.retired) }, dao.allOpenings().associate { it.productId to OpeningStock(it.quantity, it.recordedAt, it.buyingPriceRupees) },
            dao.carts().map { cart -> Cart(cart.id, cart.number, cart.customer, cart.editVersion, cartLines[cart.id].orEmpty().map { CartLine(it.productId, it.quantity, it.quotedPriceRupees) },
                cart.readStockReductions(), cart.originDeviceId, cart.originLabel, cart.customerPhone, display[cart.id]?.ordinal ?: cart.number, display[cart.id]?.day, cart.customerAddress) },
            dao.barcodeAliases().map { it.toAlias() }, LabelPreferences(LabelMedia.valueOf(state.labelMedia), state.labelCopies),
            dao.offlineAllocations().associate { it.productId to OfflineStockAllocation(it.designationId, it.remaining) },
            dao.liveSyncClock()?.deviceId.orEmpty(), managed != null, managed?.editorUid,
            if (managed == null) emptyMap() else dao.managedPhotoAcceptedRows().associate { it.productId to it.head().photos },
            managed?.cacheRevision ?: 0, managed?.metadataReady ?: true,
            if (managed?.editorUid == null) 0 else dao.managedPhotoPendingRows().count { it.actorUid == managed.editorUid && it.productId in activeProductIds })
    }

    /** Catalog and any associated private cost evidence commit with the local data. */
    internal suspend fun <T> writeCatalog(member: ShopMembership, action: suspend Shop.() -> T): T =
        writeCatalog(member.uid, member.role == ShopRole.Admin, action)

    // A bare actor identity is not proof of Admin authority.
    internal suspend fun <T> writeCatalog(actorUid: String, action: suspend Shop.() -> T): T =
        writeCatalog(actorUid, false, action)

    private suspend fun <T> writeCatalog(actorUid: String, includePrivateCost: Boolean, action: suspend Shop.() -> T): T = activeTransaction {
        val before = snapshot()
        val result = action()
        val after = snapshot()
        dao.queueLiveProductEdit(before, after, actorUid, UUID.randomUUID().toString(), includePrivateCost)
        result
    }

    internal suspend fun liveSyncAppliedRevision(session: com.nadim.bikepart.sync.LiveSyncSession, audience: String = "public"): Long? = activeTransaction {
        if (dao.datasetId() != session.datasetId) null
        else dao.liveSyncCheckpoint(session.epoch, audience)?.appliedRevision ?: 0L
    }

    internal suspend fun publishProductPhotosHead(datasetId: String, productId: String, operationId: String,
        version: Long, photos: List<DrivePhoto>, member: ShopMembership, sessionCurrent: () -> Boolean,
    ): Boolean = activeTransaction {
        require(member.role == com.nadim.bikepart.sync.ShopRole.Admin) { "private-photo-requires-admin" }
        require(member.uid.isNotBlank()) { "invalid-actor" }
        require(sessionCurrent()) { "live-session-ended" }
        require(version > 0) { "invalid-version" }
        require(dao.datasetId() == datasetId) { "dataset-mismatch" }
        requireStableId(datasetId)
        requireStableId(productId)
        requireStableId(operationId)
        val product = dao.product(productId) ?: throw IllegalArgumentException("unknown-product")
        require(!product.deleted) { "product-deleted" }
        require(photos.size in 0..MAX_PRODUCT_PHOTOS) { "invalid-photos" }
        val fileIds = hashSetOf<String>()
        val hashes = hashSetOf<String>()
        photos.forEach { photo ->
            require(photo.fileId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "invalid-photo-file-id" }
            require(photo.reference.sha256.matches(Regex("[0-9a-f]{64}"))) { "invalid-photo-sha256" }
            require(photo.reference.sizeBytes in 1..20_971_520L) { "invalid-photo-size" }
            require(fileIds.add(photo.fileId)) { "duplicate-photo-file-id" }
            require(hashes.add(photo.reference.sha256)) { "duplicate-photo-sha256" }
        }
        val recordKey = "productPhotos-$productId"
        if (dao.liveSyncOperation(operationId) != null) return@activeTransaction true
        val accepted = dao.liveRecordVersion("private", recordKey)?.let { row ->
            runCatching { JSONObject(row.payloadJson) }.getOrNull()
        }
        if (accepted?.optString("operationId") == operationId && accepted.optString("version") == version.toString()) {
            return@activeTransaction true
        }

        val fields = JSONObject().put("productId", productId).put("operationId", operationId)
            .put("version", version.toString()).put("photos", org.json.JSONArray().apply {
                photos.forEach { photo -> put(JSONObject().put("fileId", photo.fileId)
                    .put("sha256", photo.reference.sha256).put("sizeBytes", photo.reference.sizeBytes.toString())) }
            })
        val change = JSONObject().put("audience", "private").put("recordKey", recordKey).put("fields", fields)
            .put("dependencies", org.json.JSONArray(listOf("products-$productId")))
        com.nadim.bikepart.sync.validateLiveFields(recordKey, fields, complete = true)

        dao.initializeLiveSyncClock(LiveSyncClockRow(deviceId = UUID.randomUUID().toString()))
        val clock = requireNotNull(dao.liveSyncClock())
        val (stamp, nextClock) = issueLiveEditStamp(
            LiveClockState(clock.lastIssuedMillis, clock.counter, clock.serverTimeOffsetMillis),
            System.currentTimeMillis(), member.uid, operationId,
        )
        val payload = canonicalLiveJson(JSONObject()
            .put("schemaVersion", 2).put("datasetId", datasetId).put("epoch", JSONObject.NULL)
            .put("operationId", operationId).put("actorUid", member.uid).put("deviceId", clock.deviceId)
            .put("kind", "edit").put("editedAtMillis", stamp.editedAtMillis.toString())
            .put("counter", stamp.counter.toString()).put("changes", org.json.JSONArray().put(change)))
        dao.putLiveSyncClock(clock.copy(lastIssuedMillis = nextClock.lastIssuedMillis, counter = nextClock.counter))
        val captured = LiveSyncOutboxRow(operationId, datasetId, null, member.uid, clock.deviceId, "edit",
            stamp.editedAtMillis, stamp.counter, payload, LocalBackup.hash(payload.toByteArray(Charsets.UTF_8)),
            state = "awaiting-enrollment")
        val enrollment = dao.liveSyncEnrollment(datasetId, member.uid)
        val eligible = enrollment != null && runCatching { readLiveProductCapture(captured) }.getOrNull()?.let {
            dao.hasLiveProductBaseline(captured, it, enrollment)
        } == true
        val queued = if (eligible) {
            val bound = canonicalLiveJson(JSONObject(payload).put("epoch", requireNotNull(enrollment).epoch))
            captured.copy(epoch = enrollment.epoch, payloadJson = bound,
                payloadDigest = LocalBackup.hash(bound.toByteArray(Charsets.UTF_8)), state = "pending")
        } else captured
        dao.enqueueLiveSync(queued)
        true
    }

    internal suspend fun enrollLiveProductEdits(shopPath: String, session: com.nadim.bikepart.sync.LiveSyncSession,
        sessionCurrent: () -> Boolean): Boolean = activeTransaction {
        if (!sessionCurrent()) return@activeTransaction false
        dao.enrollLiveProductEdits(shopPath, session)
        if (!sessionCurrent()) throw CancellationException("Live enrollment session changed")
        true
    }

    internal suspend fun liveProductEnrollment(session: com.nadim.bikepart.sync.LiveSyncSession): LiveSyncEnrollmentRow? = activeTransaction {
        if (dao.datasetId() != session.datasetId) null else dao.liveSyncEnrollment(session.datasetId, session.member.uid)
    }

    internal suspend fun liveProductEnrollment(actorUid: String): LiveSyncEnrollmentRow? = activeTransaction {
        dao.liveSyncEnrollment(requireNotNull(dao.datasetId()), actorUid)
    }

    internal suspend fun hasLiveProductEnrollment(): Boolean = activeTransaction {
        dao.hasLiveSyncEnrollment(requireNotNull(dao.datasetId()))
    }

    internal fun observeLiveProductOutbox() = dao.observeLiveSyncOutbox().map { rows ->
        checkActive()
        rows.filter { it.epoch != null && it.state in setOf("pending", "awaiting-result", "rejected-awaiting-apply") }.map { it.operationId }
    }.distinctUntilChanged()

    internal fun observeLiveEditCounts(datasetId: String, actorUid: String) = dao.observeLiveSyncOutbox().map { rows ->
        checkActive()
        liveEditCounts(rows, datasetId, actorUid, dao.liveSyncEnrollment(datasetId, actorUid)?.epoch)
    }.distinctUntilChanged()

    internal fun observeHeldLiveProductIntents() = dao.observeLiveSyncOutbox().map { rows ->
        checkActive()
        rows.count { it.epoch == null && it.state == "awaiting-enrollment" }
    }.distinctUntilChanged()

    internal fun observePendingPhotoManifests() = dao.observePhotoSyncRows().map { rows ->
        checkActive()
        rows.filter { it.pendingId != null && it.conflictVersion == null }
            .map { "${it.productId}:${it.pendingId}" }
    }.distinctUntilChanged()

    internal suspend fun liveProductOutbox(session: com.nadim.bikepart.sync.LiveSyncSession): List<LiveSyncOutboxRow> = activeTransaction {
        if (dao.datasetId() != session.datasetId) emptyList() else dao.liveSyncOutbox().filter {
            it.datasetId == session.datasetId && it.actorUid == session.member.uid && it.epoch == session.epoch &&
                (session.member.role == ShopRole.Admin || runCatching {
                    readLiveProductCapture(it).body.getJSONArray("changes").let { changes ->
                        (0 until changes.length()).all { index -> changes.getJSONObject(index).getString("audience") == "public" }
                    }
                }.getOrDefault(false))
        }
    }

    internal suspend fun markLiveProductState(row: LiveSyncOutboxRow, state: String, code: String?,
        sessionCurrent: () -> Boolean) = activeTransaction {
        if (!sessionCurrent()) return@activeTransaction
        dao.markLiveSyncState(row.operationId, row.payloadDigest, state, code)
        if (!sessionCurrent()) throw CancellationException("Live outbox session changed")
    }

    internal suspend fun rejectLiveProduct(row: LiveSyncOutboxRow, code: String,
        session: com.nadim.bikepart.sync.LiveSyncSession, sessionCurrent: () -> Boolean) = activeTransaction {
        if (!sessionCurrent() || dao.datasetId() != session.datasetId || row.datasetId != session.datasetId ||
            row.epoch != session.epoch || row.actorUid != session.member.uid) return@activeTransaction
        val stored = dao.liveSyncOperation(row.operationId) ?: return@activeTransaction
        if (stored.copy(state = row.state, errorCode = row.errorCode) != row) return@activeTransaction
        if (dao.markLiveSyncState(row.operationId, row.payloadDigest, "rejected", code) == 1) {
            refreshLiveProductProjection(row, session, acceptedOnly = true)
        }
        if (!sessionCurrent()) throw CancellationException("Live rejection session changed")
    }

    private suspend fun refreshLiveProductProjection(row: LiveSyncOutboxRow, session: com.nadim.bikepart.sync.LiveSyncSession,
        acceptedOnly: Boolean = false) {
        val keys = readLiveProductCapture(row).recordKeys.filterTo(linkedSetOf()) { key ->
            !key.startsWith("productCosts-") && !key.startsWith("openingCosts-") && !key.startsWith("productPhotos-") &&
                (!acceptedOnly || dao.liveRecordVersion("public", key) != null)
        }
        // Rejected new identities remain local recovery work; no accepted value exists to restore.
        if (keys.isEmpty()) return
        val previousPrices = dao.products().associate { it.id to it.priceRupees }
        val changed = dao.reprojectLiveProducts(keys, session)
        val prices = dao.products().filter { previousPrices[it.id] != it.priceRupees }.associate { it.id to it.priceRupees }
        val cartsChanged = repriceUnfinishedCarts(prices)
        if (changed || cartsChanged) advanceRevision()
    }

    internal suspend fun acknowledgeLiveProduct(row: LiveSyncOutboxRow, shopPath: String,
        session: com.nadim.bikepart.sync.LiveSyncSession, minimumRevision: Long,
        sessionCurrent: () -> Boolean): Boolean = activeTransaction {
        if (!sessionCurrent() || dao.datasetId() != session.datasetId) return@activeTransaction false
        val enrollment = dao.liveSyncEnrollment(session.datasetId, session.member.uid) ?: return@activeTransaction false
        if (enrollment.shopPath != shopPath || enrollment.epoch != session.epoch || enrollment.deviceId != row.deviceId ||
            row.actorUid != session.member.uid || row.epoch != session.epoch) return@activeTransaction false
        val stored = dao.liveSyncOperation(row.operationId) ?: return@activeTransaction true
        if (stored.copy(state = row.state, errorCode = row.errorCode) != row ||
            (dao.liveSyncCheckpoint(session.epoch, "public")?.appliedRevision ?: 0L) < minimumRevision) return@activeTransaction false
        val removed = dao.acknowledgeLiveSync(row.operationId, row.payloadDigest) == 1
        if (removed) refreshLiveProductProjection(row, session)
        if (removed && row.kind in setOf("create-product", "create")) {
            // Existing durable approval now has the accepted parent identity. Bind dependent
            // same-actor edits by CAS without replacing their captured bodies or edit times.
            dao.enrollLiveProductEdits(shopPath, session)
        }
        if (!sessionCurrent()) throw CancellationException("Live acknowledgment session changed")
        removed
    }

    private suspend fun verifyLiveStockInitializations(commit: com.nadim.bikepart.sync.LiveCommit) {
        for (opening in commit.stockInitializations) {
            val evidence = dao.liveRecordVersion("public", "openingStock-${opening.productId}")
            require(evidence == null || evidence.payloadJson == canonicalLiveJson(opening.json())) { "opening-identity-reuse" }
            val history = dao.openings(opening.productId).singleOrNull()
            if (history != null && (history.quantity != opening.quantity || history.recordedAt != opening.recordedAtMillis)) {
                throw LiveApplyDeferred("opening-history-mismatch")
            }
            val authority = dao.primaryAuthority()
            if (authority != null) {
                val journal = dao.primaryLedgerOperation(opening.operationId)
                    ?: throw LiveApplyDeferred("waiting-primary-opening-evidence")
                val catalog = journal.checkedCatalog(authority)
                val signedOpening = catalog.getJSONArray("changes").getJSONObject(0).getJSONObject("fields").getJSONObject("openingStock")
                check(authority.datasetId == commit.datasetId && authority.liveEpoch == commit.epoch &&
                    journal.productId == opening.productId && catalog.getString("kind") == "create-product" &&
                    signedOpening.getString("quantity") == opening.quantity.toString() &&
                    signedOpening.getString("recordedAtMillis") == opening.recordedAtMillis.toString() &&
                    dao.product(opening.productId) != null && (opening.quantity == 0L || history != null)) { "primary-opening-evidence-mismatch" }
                continue
            }
            if (primarySharedRuntime) continue // Current follower stock comes only from the verified primary feed.
            if (dao.product(opening.productId) != null && dao.stockSyncHead(opening.productId) == null) {
                val projected = projectPendingStock(commit.datasetId, opening.productId, opening.quantity, opening.operationId)
                if (projected == null || dao.balances().single { it.productId == opening.productId }.quantity != projected) {
                    throw LiveApplyDeferred("waiting-stock-reconciliation")
                }
            }
        }
    }

    private suspend fun applyLiveStockInitializations(commit: com.nadim.bikepart.sync.LiveCommit,
        sessionCurrent: () -> Boolean): Boolean {
        var changed = false
        for (opening in commit.stockInitializations) {
            if (dao.primaryAuthority() != null) {
                // The signed opening was checked before catalog application. The
                // local balance may already include later sales and corrections.
                dao.putLiveRecordVersion(LiveRecordVersionRow("public", "openingStock-${opening.productId}",
                    canonicalLiveJson(opening.json()), "{}", false, commit.revision))
                continue
            }
            if (primarySharedRuntime) {
                // Opening evidence is immutable history, not today's stock. A
                // metadata-only new product has a zero placeholder until the
                // current authoritative snapshot/feed arrives.
                if (opening.quantity > 0 && dao.openings(opening.productId).isEmpty()) {
                    dao.insertOpening(OpeningRow(opening.productId, opening.quantity, opening.recordedAtMillis))
                    changed = true
                }
                dao.putLiveRecordVersion(LiveRecordVersionRow("public", "openingStock-${opening.productId}",
                    canonicalLiveJson(opening.json()), "{}", false, commit.revision))
                continue
            }
            val before = dao.balances().single { it.productId == opening.productId }.quantity
            if (opening.quantity > 0 && dao.openings(opening.productId).isEmpty()) {
                dao.insertOpening(OpeningRow(opening.productId, opening.quantity, opening.recordedAtMillis))
                changed = true
            }
            check(applyConfirmedStockProjection(commit.datasetId, opening.productId, opening.quantity, 0,
                opening.operationId, null, null, sessionCurrent, advanceVisibleRevision = false)) { "opening-stock-not-ready" }
            changed = changed || before != dao.balances().single { it.productId == opening.productId }.quantity
            dao.putLiveRecordVersion(LiveRecordVersionRow("public", "openingStock-${opening.productId}",
                canonicalLiveJson(opening.json()), "{}", false, commit.revision))
        }
        return changed
    }

    internal suspend fun stageLiveCommit(
        payloadJson: String,
        session: com.nadim.bikepart.sync.LiveSyncSession,
        sessionCurrent: () -> Boolean,
    ): Boolean = activeTransaction {
        if (!sessionCurrent()) return@activeTransaction false
        val commit = com.nadim.bikepart.sync.LiveRecordWire.read(payloadJson)
        requireStableId(session.datasetId)
        requireStableId(session.epoch)
        require(session.member.uid.isNotBlank())
        if (commit.datasetId != session.datasetId || commit.epoch != session.epoch ||
            dao.datasetId() != session.datasetId || !sessionCurrent() ||
            (commit.audience == "private" && session.member.role != com.nadim.bikepart.sync.ShopRole.Admin)) return@activeTransaction false
        val existing = dao.liveSyncInbox().find {
            it.epoch == commit.epoch && it.audience == commit.audience && it.revision == commit.revision
        }
        require(existing == null || existing.manifestJson == commit.digest) { "commit-identity-reuse" }
        if (existing == null) dao.insertLiveSyncInbox(LiveSyncInboxRow(commit.epoch, commit.audience,
            commit.revision, "0", commit.payloadJson, commit.digest))
        var checkpoint = dao.liveSyncCheckpoint(commit.epoch, commit.audience)?.appliedRevision ?: 0L
        var visibleChanged = false
        val pending = dao.liveSyncInbox().filter { it.epoch == commit.epoch && it.audience == commit.audience }
            .associateBy { it.revision }
        while (true) {
            val next = pending[checkpoint + 1] ?: break
            val complete = com.nadim.bikepart.sync.LiveRecordWire.read(next.payloadJson)
            val previousCartVersions = dao.carts().associate { it.id to it.editVersion }
            val changed = try {
                // All deferred checks precede business writes; no half-created product can escape.
                verifyLiveStockInitializations(complete)
                dao.applyLiveRecords(complete, session) { reference -> photos.read(reference) != null }
            } catch (waiting: LiveApplyDeferred) {
                dao.putLiveSyncError(LiveSyncErrorRow("${commit.epoch}:${commit.audience}:${complete.revision}",
                    "inbound", null, null, waiting.code, "waiting", System.currentTimeMillis()))
                break
            }
            val stockChanged = applyLiveStockInitializations(complete, sessionCurrent)
            val cartsChanged = projectUnfinishedCarts(previousCartVersions)
            if (!sessionCurrent()) throw CancellationException("Live sync session changed")
            if (changed || stockChanged || cartsChanged) advanceRevision()
            checkpoint = complete.revision
            dao.putLiveSyncCheckpoint(LiveSyncCheckpointRow(commit.epoch, commit.audience, checkpoint))
            dao.resolveLiveSyncError("${commit.epoch}:${commit.audience}:$checkpoint")
            visibleChanged = visibleChanged || changed || stockChanged || cartsChanged
        }
        if (!sessionCurrent()) throw CancellationException("Live sync session changed")
        visibleChanged
    }

    /** Retry only the next cost commit that was already deferred for a public dependency. */
    internal suspend fun retryDeferredPrivateCost(session: com.nadim.bikepart.sync.LiveSyncSession,
        sessionCurrent: () -> Boolean): Boolean {
        if (!sessionCurrent() || session.member.role != ShopRole.Admin) return false
        val payload = activeTransaction {
            if (!sessionCurrent() || dao.datasetId() != session.datasetId) return@activeTransaction null
            val next = (dao.liveSyncCheckpoint(session.epoch, "private")?.appliedRevision ?: 0L) + 1
            val error = dao.liveSyncError("${session.epoch}:private:$next") ?: return@activeTransaction null
            if (error.retryState != "waiting" || error.messageCode !in setOf(
                "waiting-dependency", "waiting-opening-evidence", "waiting-opening-history"
            )) return@activeTransaction null
            val inbox = dao.liveSyncInbox().singleOrNull { it.epoch == session.epoch &&
                it.audience == "private" && it.revision == next } ?: return@activeTransaction null
            val commit = com.nadim.bikepart.sync.LiveRecordWire.read(inbox.payloadJson)
            if (commit.records.isEmpty() || commit.records.any {
                !it.recordKey.startsWith("productCosts-") && !it.recordKey.startsWith("openingCosts-")
            }) return@activeTransaction null
            inbox.payloadJson
        } ?: return false
        return stageLiveCommit(payload, session, sessionCurrent)
    }

    internal fun observePublicCatalogProgress() = dao.observePublicCatalogProgress()

    internal suspend fun memberProfile(uid: String) = dao.memberProfile(uid)
    internal fun observeMemberProfile(uid: String) = dao.observeMemberProfile(uid)
    internal suspend fun putMemberProfile(row: MemberProfileRow) = dao.putMemberProfile(row)

    internal suspend fun hasAppliedPublicStockBaseline(session: com.nadim.bikepart.sync.LiveSyncSession,
        serverRevision: Long?): Boolean {
        if (serverRevision == null || serverRevision < 0L) return false
        val localRevision = liveSyncAppliedRevision(session, "public") ?: return false
        return if (serverRevision == 0L) localRevision == 0L else localRevision >= serverRevision
    }

    /** Add a visibly labeled demo batch through the normal stock and checkout paths. */
    internal suspend fun addDummyData(): Unit = activeTransaction {
        requireLegacyStockWriter()
        val batch = context.getString(R.string.demo, UUID.randomUUID().toString().take(8))
        val category = createCategory(context.getString(R.string.parts, batch))
        val make = createMake(context.getString(R.string.motorcycles, batch))
        val models = setOf(createModel(make, context.getString(R.string.road_125)))
        val locations = setOf(createLocation(context.getString(R.string.shelf, batch)))
        val description = context.getString(R.string.dummy_data_for_development)

        val pads = createProduct(
            context.getString(R.string.brake_pads_2, batch), category, description, "18", "650",
            modelIds = models, locationIds = locations,
        )
        val cable = createProduct(
            context.getString(R.string.clutch_cable, batch), category, description, "3", "180",
            modelIds = models, locationIds = locations,
        )
        createProduct(context.getString(R.string.spark_plug, batch), category, description, "0", "120")
        val archived = createProduct(context.getString(R.string.discontinued_lever, batch), category, description, "0", "90")
        archiveProduct(archived)
        setLowStockThreshold(cable, "5")

        saveTemplate(CatalogDraft(context.getString(R.string.brake_pad_template, batch), category, description, modelIds = models))

        val cart = createCart()
        saveCart(cart, 0, context.getString(R.string.pending_customer, batch), mapOf(cable to "1"))

        val completedCart = createCart()
        val version = saveCart(completedCart, 0, context.getString(R.string.cash_customer, batch), mapOf(pads to "2"))
        checkout(completedCart, version, "1500")
    }

    private suspend fun currentManagedMode() = activeTransaction { dao.managedPhotoState() }
    @Volatile private var verifiedLegacyPhotoMode = false

    internal fun confirmLegacyPhotoMode(confirmed: Boolean) { verifiedLegacyPhotoMode = confirmed }

    private fun requirePhotoModeKnown(mode: ManagedPhotoStateRow?) {
        if (com.nadim.bikepart.BuildConfig.MANAGED_PHOTO_SYNC && mode == null && !verifiedLegacyPhotoMode) {
            throw ShopValidation(ProductField.Photo, context.getString(R.string.managed_photos_loading))
        }
    }

    private suspend fun importProductPhoto(source: PhotoChange.Import, mode: ManagedPhotoStateRow?): PhotoReference {
        requirePhotoModeKnown(mode)
        if (mode == null) return photos.import(source)
        val canonical = ManagedPhotoEncoder(context).encode(source)
        return photos.import(PhotoChange.Import { canonical.inputStream() })
    }

    private suspend fun verifyPhotoMode(mode: ManagedPhotoStateRow?) {
        val actual = dao.managedPhotoState()
        if (mode?.copy(appliedRevision = 0, cacheRevision = 0, metadataReady = false) != actual?.copy(appliedRevision = 0, cacheRevision = 0, metadataReady = false)) {
            throw ShopValidation(ProductField.Photo, context.getString(R.string.photos_changed))
        }
    }

    private suspend fun queuePhotoChange(id: String, actorUid: String?, mode: ManagedPhotoStateRow?) {
        requirePhotoModeKnown(mode)
        if (mode != null) {
            if (actorUid == null || actorUid != mode.editorUid ||
                dao.managedPhotoPending(id)?.let { it.actorUid != actorUid } == true) {
                throw ShopValidation(ProductField.Photo, context.getString(R.string.managed_photo_admin_required))
            }
            dao.queueManagedPhotoChange(id, actorUid, mode)
        } else if (actorUid != null) dao.queueProductPhotos(id, actorUid)
    }

    suspend fun createProduct(title: String, categoryId: String, description: String, openingPieces: String, priceRupees: String, allowSimilar: Boolean = false, attributes: Map<String, AttributeValue> = emptyMap(), modelIds: Set<String> = emptySet(), locationIds: Set<String> = emptySet(), photo: PhotoChange = PhotoChange.Keep, buyingPriceRupees: String = "0", photoActorUid: String? = null): String =
        createProductInternal(title, categoryId, description, openingPieces, priceRupees, allowSimilar, attributes,
            modelIds, locationIds, photo, buyingPriceRupees, photoActorUid, null, null)

    internal suspend fun createProductAsPrimary(scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, operationId: String, title: String, categoryId: String, description: String,
        openingPieces: String, priceRupees: String, allowSimilar: Boolean = false,
        attributes: Map<String, AttributeValue> = emptyMap(), modelIds: Set<String> = emptySet(),
        locationIds: Set<String> = emptySet(), photo: PhotoChange = PhotoChange.Keep,
        buyingPriceRupees: String = "0", sessionCurrent: () -> Boolean): String =
        createProductInternal(title, categoryId, description, openingPieces, priceRupees, allowSimilar, attributes,
            modelIds, locationIds, photo, buyingPriceRupees, member.uid, operationId,
            PrimaryCheckoutContext(scope, device, member, sessionCurrent))

    private suspend fun createProductInternal(title: String, categoryId: String, description: String,
        openingPieces: String, priceRupees: String, allowSimilar: Boolean, attributes: Map<String, AttributeValue>,
        modelIds: Set<String>, locationIds: Set<String>, photo: PhotoChange, buyingPriceRupees: String,
        photoActorUid: String?, operationId: String?, primary: PrimaryCheckoutContext?, deferPrimaryCatalog: Boolean = false): String {
        val mode = currentManagedMode()
        val imported = (photo as? PhotoChange.Import)?.let { importProductPhoto(it, mode) }
        return activeTransaction {
            val authority = if (primary == null) { requireLegacyStockWriter(); null }
                else requirePrimaryStockAuthority(primary, ShopPermission.EditProducts)
            verifyPhotoMode(mode)
            val quantity = parseWhole(context, openingPieces, ProductField.OpeningStock)
            val price = parseWhole(context, priceRupees, ProductField.SellingPrice)
            val buyingPrice = parseWhole(context, buyingPriceRupees, ProductField.PurchaseCost)
            if (primary != null) {
                if (primary.member.role != ShopRole.Admin) require(buyingPrice == 0L)
                require(title.trim().length <= 4096 && description.trim().length <= 4096) { "catalog-text-budget" }
                require(attributes.size <= 100 && modelIds.size <= 100 && locationIds.size <= 100)
                require(attributes.values.filterIsInstance<AttributeValue.Text>().all { it.text.length <= 4096 })
            }
            val id = operationId ?: UUID.randomUUID().toString()
            if (primary != null) require(UUID.fromString(id).toString() == id)
            val sku = "BP-${id.uppercase(Locale.ROOT)}"
            val intended = Product(id, sku, title.trim(), categoryId, description.trim(), price, quantity,
                attributes = attributes, modelIds = modelIds, locationIds = locationIds)
            val inputDigest = if (primary != null) LocalBackup.hash(canonicalLiveJson(intended.liveProductFields()
                .put("openingQuantity", quantity.toString()).put("buyingPrice", buyingPrice.toString())
                .put("photo", imported?.sha256 ?: JSONObject.NULL)).encodeToByteArray()) else null
            if (primary != null) dao.primaryLedgerOperation(id)?.let { previous ->
                requirePrimaryReplay(primary, requireNotNull(authority), id, "catalog-stock")
                check(previous.productId == id && previous.localInputSha256 == inputDigest &&
                    JSONObject(previous.payload).getJSONObject("catalog").getString("kind") == "create-product")
                return@activeTransaction id
            }
            validateProduct(title, categoryId)
            val values = validateAttributes(categoryId, attributes)
            if (!allowSimilar && dao.productsInCategory(categoryId).any { LookupNames.key(it.title) == LookupNames.key(title) }) throw SimilarProduct(context.getString(R.string.a_similar_product_already_exists_open))
            dao.insertProduct(ProductRow(id, sku, title.trim(), categoryId, description.trim(), price, buyingPriceRupees = buyingPrice))
            dao.insertValues(values.map { it.copy(productId = id) })
            saveFindingDetails(id, modelIds, locationIds)
            if (imported != null) {
                dao.putPhoto(ProductPhotoRow(id, imported.sha256, imported.sizeBytes))
                queuePhotoChange(id, photoActorUid, mode)
            }
            val recordedAt = System.currentTimeMillis()
            dao.insertBalance(BalanceRow(id, quantity))
            if (quantity > 0) dao.insertOpening(OpeningRow(id, quantity, recordedAt, buyingPrice))
            if (primary != null && !deferPrimaryCatalog) {
                val fields = intended.copy(attributes = values.associate { it.definitionId to decodeValue(it) }).liveProductFields()
                    .put("openingStock", JSONObject().put("quantity", quantity.toString()).put("recordedAtMillis", recordedAt.toString()))
                appendPrimaryCatalog(primary, requireNotNull(authority), id, id, "create-product", fields, inputDigest)
                if (primary.member.role == ShopRole.Admin)
                    dao.queuePrimaryOpeningCosts(id, primary.member.uid, id, quantity, buyingPrice)
                if (!primary.sessionCurrent()) throw CancellationException("Primary opening session changed")
            }
            advanceRevision()
            id
        }
    }

    /**
     * Keep values that no longer apply after a category change as history. Copy a value
     * to another category field only through an explicit compatible mapping, since similar
     * labels alone cannot establish that the fields have the same meaning.
     */
    suspend fun editProduct(id: String, title: String, categoryId: String, description: String, attributes: Map<String, AttributeValue>? = null, categoryMappings: Map<String, String> = emptyMap(), modelIds: Set<String>? = null, locationIds: Set<String>? = null, photo: PhotoChange = PhotoChange.Keep, buyingPriceRupees: String? = null, sellingPriceRupees: String? = null, photoActorUid: String? = null,
        photoEdit: ProductPhotoEdit? = null) {
        val mode = currentManagedMode()
        val edit = photoEdit?.takeIf { it.draft.changed }
        val resolved = edit?.let {
            require(photoActorUid != null && photo == PhotoChange.Keep)
            if (it.draft.items.size > MAX_PRODUCT_PHOTOS) {
                throw ShopValidation(ProductField.Photo, context.getString(R.string.photos_limit, MAX_PRODUCT_PHOTOS))
            }
            it.draft.resolve { uri -> importProductPhoto(it.source(uri), mode) }
        }
        val imported = (photo as? PhotoChange.Import)?.let { importProductPhoto(it, mode) }
        activeTransaction {
            verifyPhotoMode(mode)
            validateProduct(title, categoryId, id)
            val product = requireActiveProduct(id)
            val buyingPrice = buyingPriceRupees?.let { parseWhole(context, it, ProductField.PurchaseCost) } ?: product.buyingPriceRupees
            val proposedPrice = sellingPriceRupees?.let { parseWhole(context, it, ProductField.SellingPrice) }
            val sellingPrice = proposedPrice ?: product.priceRupees
            val previous = dao.values().filter { it.productId == id }
            val existing = previous.filter { it.historyId.isEmpty() }.associate { it.definitionId to decodeValue(it) }
            val definitions = dao.attributes()
            val applicable = definitions.filter { it.productId == id || it.productId == null && it.categoryId == categoryId }.map { it.id }.toSet()
            val historical = previous.filter { it.historyId.isNotEmpty() || it.definitionId !in applicable }.map { if (it.historyId.isNotEmpty()) it else it.copy(historyId = UUID.randomUUID().toString()) }
            val input = (attributes ?: existing.filterKeys { it in applicable }).toMutableMap()
            require(categoryMappings.isEmpty() || product.categoryId != categoryId) { context.getString(R.string.mapping_requires_a_category_change) }
            require(categoryMappings.values.toSet().size == categoryMappings.size) { context.getString(R.string.map_each_target_only_once) }
            for ((sourceId, targetId) in categoryMappings) {
                val source = definitions.single { it.id == sourceId }
                val target = definitions.single { it.id == targetId }
                require(source.productId == null && source.categoryId == product.categoryId && sourceId in existing) { context.getString(R.string.choose_a_previous_category_value) }
                require(target.productId == null && target.categoryId == categoryId && !target.retired && source.type == target.type && source.unit == target.unit && !AttributeType.valueOf(source.type).isChoice) { context.getString(R.string.map_fields_with_the_same_text) }
                val mapped = existing.getValue(sourceId)
                require(targetId !in input || input[targetId] == mapped) { context.getString(R.string.mapping_conflicts_with_the_entered_target) }
                input[targetId] = mapped
            }
            val values = validateAttributes(categoryId, input, id, existing)
            saveFindingDetails(id, modelIds ?: dao.fitments().filter { it.productId == id }.map { it.modelId }.toSet(), locationIds ?: dao.productLocations().filter { it.productId == id }.map { it.locationId }.toSet())
            dao.deleteValues(id)
            dao.insertValues(historical + values.map { it.copy(productId = id) })
            if (edit != null && resolved != null) {
                val current = dao.photosForProduct(id).map { PhotoReference(it.sha256, it.sizeBytes) }
                if (current != edit.draft.original) {
                    throw ShopValidation(ProductField.Photo, context.getString(R.string.photos_changed))
                }
                if (resolved != current) {
                    // Reject a duplicate replacement instead of silently dropping a retained photo.
                    if (resolved.distinct().size != resolved.size) {
                        throw ShopValidation(ProductField.Photo, context.getString(R.string.photos_duplicate))
                    }
                    dao.deleteAllProductPhotos(id)
                    resolved.forEachIndexed { position, ref ->
                        dao.putPhoto(ProductPhotoRow(id, ref.sha256, ref.sizeBytes, position))
                    }
                    queuePhotoChange(id, photoActorUid, mode)
                }
            } else when (photo) {
                PhotoChange.Keep -> Unit
                PhotoChange.Remove -> dao.deletePhoto(id)
                is PhotoChange.Import -> {
                    dao.deletePhoto(id)
                    dao.putPhoto(ProductPhotoRow(id, requireNotNull(imported).sha256, imported.sizeBytes))
                }
            }
            if (photo != PhotoChange.Keep) queuePhotoChange(id, photoActorUid, mode)
            repriceUnfinishedCarts(product, sellingPrice)
            dao.updateProduct(product.copy(title = title.trim(), categoryId = categoryId, description = description.trim(),
                priceRupees = sellingPrice, buyingPriceRupees = buyingPrice))
            advanceRevision()
        }
    }

    suspend fun readPhoto(reference: PhotoReference): ByteArray? = photos.read(reference)

    internal suspend fun cacheSyncedPhoto(reference: PhotoReference, bytes: ByteArray) {
        require(bytes.size.toLong() == reference.sizeBytes && LocalBackup.hash(bytes) == reference.sha256)
        check(photos.import(PhotoChange.Import { bytes.inputStream() }, repairCorrupt = true) == reference)
    }

    internal suspend fun cacheManagedPhoto(scope: com.nadim.bikepart.sync.ManagedPhotoScope,
        reference: PhotoReference, bytes: ByteArray, current: () -> Boolean): Boolean {
        if (!current() || currentManagedMode()?.matches(scope) != true) return false
        if (photos.read(reference) != null) return true
        cacheSyncedPhoto(reference, bytes)
        return activeTransaction {
            val state = dao.managedPhotoState()?.takeIf { it.matches(scope) } ?: return@activeTransaction false
            if (!current()) return@activeTransaction false
            dao.putManagedPhotoState(state.copy(cacheRevision = Math.addExact(state.cacheRevision, 1)))
            advanceRevision()
            true
        }
    }

    /** Mode is persisted only after caller's verified server decision. Existing
     * legacy photo data is not migrated, discarded or relabelled.
     */
    internal suspend fun enableManagedPhotoMode(scope: com.nadim.bikepart.sync.ManagedPhotoScope,
        member: com.nadim.bikepart.sync.ShopMembership, current: () -> Boolean): Boolean = activeTransaction {
        if (!current() || dao.datasetId() != scope.datasetId ||
            member.role == com.nadim.bikepart.sync.ShopRole.PendingApproval) return@activeTransaction false
        dao.managedPhotoState()?.let {
            if (!it.matches(scope)) return@activeTransaction false
            projectManagedPhotoMembership(it, member.takeIf { it.role == com.nadim.bikepart.sync.ShopRole.Admin }?.uid)
            return@activeTransaction true
        }
        if (dao.productPhotos().isNotEmpty() || dao.photoSyncRows().isNotEmpty() ||
            dao.liveRecordVersions().any { it.audience == "private" && it.recordKey.startsWith("productPhotos-") } ||
            dao.templates().any { decodeCatalog(it.catalog).photo != null }) return@activeTransaction false
        dao.putManagedPhotoState(ManagedPhotoStateRow(projectId = scope.projectId, shopId = scope.shopId,
            datasetId = scope.datasetId, epoch = scope.epoch,
            editorUid = member.takeIf { it.role == com.nadim.bikepart.sync.ShopRole.Admin }?.uid))
        advanceRevision()
        true
    }

    internal suspend fun managedPhotoState() = currentManagedMode()

    internal suspend fun managedPendingPhotos(scope: com.nadim.bikepart.sync.ManagedPhotoScope,
        member: com.nadim.bikepart.sync.ShopMembership) = activeTransaction {
        if (dao.managedPhotoState()?.let { it.matches(scope) && it.editorUid == member.uid } != true || member.role != com.nadim.bikepart.sync.ShopRole.Admin) {
            return@activeTransaction emptyList()
        }
        dao.managedPhotoPendingRows().filter { it.actorUid == member.uid && it.datasetId == scope.datasetId &&
            it.epoch == scope.epoch && dao.product(it.productId)?.deleted == false }
    }

    internal fun observeManagedPhotoPending() = dao.observeManagedPhotoPending()
    internal suspend fun hasManagedPhotoPending(uid: String, datasetId: String): Boolean = activeTransaction {
        dao.managedPhotoPendingRows().any { it.actorUid == uid && it.datasetId == datasetId && dao.product(it.productId)?.deleted == false }
    }
    internal fun legacyPhotoModeConfirmed(): Boolean = verifiedLegacyPhotoMode

    /** Pending optimistic photos belong to their captured Admin. Keep the
     * durable intent on actor/role change but present only accepted refs to
     * other authorized catalog viewers.
     */
    private suspend fun projectManagedPhotoMembership(state: ManagedPhotoStateRow, editorUid: String?) {
        if (state.editorUid == editorUid) return
        for (pending in dao.managedPhotoPendingRows()) {
            if (dao.product(pending.productId)?.deleted != false) continue
            val refs = if (pending.actorUid == editorUid) pending.references
                else dao.managedPhotoAccepted(pending.productId)?.head()?.photos.orEmpty()
            replaceManagedPhotoProjection(pending.productId, refs)
        }
        dao.putManagedPhotoState(state.copy(editorUid = editorUid))
        advanceRevision()
    }

    internal suspend fun managedPhotoMembership(member: com.nadim.bikepart.sync.ShopMembership?, current: () -> Boolean) = activeTransaction {
        val state = dao.managedPhotoState() ?: return@activeTransaction
        if (current()) projectManagedPhotoMembership(state,
            member?.takeIf { it.role == com.nadim.bikepart.sync.ShopRole.Admin }?.uid)
    }

    private suspend fun replaceManagedPhotoProjection(productId: String, references: List<PhotoReference>) {
        val local = dao.photosForProduct(productId).map { PhotoReference(it.sha256, it.sizeBytes) }
        if (local != references) {
            dao.deleteAllProductPhotos(productId)
            references.forEachIndexed { position, reference ->
                dao.putPhoto(ProductPhotoRow(productId, reference.sha256, reference.sizeBytes, position))
            }
        }
    }

    internal suspend fun managedAcceptedPhotos(scope: com.nadim.bikepart.sync.ManagedPhotoScope) = activeTransaction {
        if (dao.managedPhotoState()?.matches(scope) != true) return@activeTransaction emptyList()
        dao.managedPhotoAcceptedRows().filter { dao.product(it.productId)?.deleted == false }.map { it.head() }
    }

    /** A received manifest is valid without its blob. Only this distinct managed
     * audience applies missing refs; legacy private-cost/photo proof stays intact.
     * Do not overwrite a newer local pending edit with another operation's head.
     */
    private suspend fun acceptManagedPhotoHead(head: com.nadim.bikepart.sync.ManagedPhotoHead) {
        val product = dao.product(head.productId) ?: throw ManagedPhotoProjectionDeferred()
        if (product.deleted) throw ManagedPhotoProjectionDeferred()
        val previous = dao.managedPhotoAccepted(head.productId)
        if (previous != null && previous.revision == head.revision && previous.head() != head) throw ManagedPhotoProjectionDeferred()
        if (previous == null || head.revision > previous.revision) {
            dao.putManagedPhotoAccepted(ManagedPhotoAcceptedRow(head.productId, head.operationId, head.revision,
                managedReferencesJson(head.photos)))
        }
        val pending = dao.managedPhotoPending(head.productId)
        if (pending?.operationId == head.operationId) dao.deleteManagedPhotoPending(head.productId)
        val remaining = dao.managedPhotoPending(head.productId)
        if (remaining == null || remaining.actorUid != dao.managedPhotoState()?.editorUid) {
            val accepted = requireNotNull(dao.managedPhotoAccepted(head.productId)).head()
            replaceManagedPhotoProjection(head.productId, accepted.photos)
        }
    }

    internal suspend fun applyManagedPhotoPage(scope: com.nadim.bikepart.sync.ManagedPhotoScope,
        member: com.nadim.bikepart.sync.ShopMembership, page: com.nadim.bikepart.sync.ManagedPhotoPage,
        current: () -> Boolean): Boolean = try {
        activeTransaction {
            val state = dao.managedPhotoState()?.takeIf { it.matches(scope) } ?: return@activeTransaction false
            if (!current() || member.role == com.nadim.bikepart.sync.ShopRole.PendingApproval ||
                page.throughRevision !in state.appliedRevision..page.targetRevision ||
                page.throughRevision - state.appliedRevision != page.changes.size.toLong()) return@activeTransaction false
            page.changes.forEachIndexed { index, entry ->
                if (entry.revision != state.appliedRevision + index + 1) throw ManagedPhotoProjectionDeferred()
                val head = entry.head
                if (head == null) {
                    if (dao.product(entry.productId)?.deleted != true) throw ManagedPhotoProjectionDeferred()
                    dao.deleteManagedPhotoPending(entry.productId)
                } else {
                    if (head.productId != entry.productId || head.revision !in entry.revision..page.targetRevision) throw ManagedPhotoProjectionDeferred()
                    acceptManagedPhotoHead(head)
                }
            }
            if (!current()) throw ManagedPhotoProjectionDeferred()
            val ready = page.throughRevision == page.targetRevision
            if (state.appliedRevision != page.throughRevision || state.metadataReady != ready) {
                dao.putManagedPhotoState(state.copy(appliedRevision = page.throughRevision, metadataReady = ready))
                advanceRevision()
            }
            true
        }
    } catch (_: ManagedPhotoProjectionDeferred) { false }

    internal suspend fun settleManagedPhoto(scope: com.nadim.bikepart.sync.ManagedPhotoScope,
        member: com.nadim.bikepart.sync.ShopMembership, productId: String, operationId: String,
        accepted: com.nadim.bikepart.sync.ManagedPhotoHead, current: () -> Boolean) = activeTransaction {
        if (!current() || dao.managedPhotoState()?.matches(scope) != true ||
            member.role != com.nadim.bikepart.sync.ShopRole.Admin || accepted.productId != productId ||
            dao.product(productId)?.deleted != false) return@activeTransaction
        val pending = dao.managedPhotoPending(productId)
        if (pending?.operationId == operationId && pending.actorUid == member.uid) dao.deleteManagedPhotoPending(productId)
        acceptManagedPhotoHead(accepted)
        if (!current()) throw ManagedPhotoProjectionDeferred()
        advanceRevision()
    }

    internal suspend fun photoSyncRows(datasetId: String) = activeTransaction {
        if (dao.state()?.datasetId == datasetId) dao.photoSyncRows().associateBy { it.productId } else emptyMap()
    }

    internal suspend fun pendingProductPhotos(datasetId: String, id: String, actorUid: String) = activeTransaction {
        if (dao.state()?.datasetId != datasetId) return@activeTransaction null
        val row = dao.photoSyncRow(id)?.takeIf { it.pendingId != null && it.actorUid == actorUid && it.conflictVersion == null }
        row?.let { PendingProductPhotos(it, dao.photosForProduct(id).map { photo -> PhotoReference(photo.sha256, photo.sizeBytes) }) }
    }

    internal suspend fun recordPhotoUpload(id: String, operationId: String, reference: PhotoReference, upload: PhotoUpload,
        sessionCurrent: () -> Boolean,
    ) = activeTransaction {
        val row = dao.photoSyncRow(id)
        if (!sessionCurrent() || row?.pendingId != operationId) return@activeTransaction false
        dao.putPhotoSyncRow(row.withUpload(reference, upload))
        true
    }

    internal suspend fun settleProductPhotos(id: String, operationId: String, version: Long, conflict: Boolean,
        sessionCurrent: () -> Boolean,
    ) = activeTransaction {
        val row = dao.photoSyncRow(id) ?: return@activeTransaction
        if (!sessionCurrent() || version <= row.version) return@activeTransaction
        if (row.pendingId == operationId) {
            dao.putPhotoSyncRow(if (conflict) row.copy(conflictVersion = version) else
                row.copy(version = version, pendingId = null, actorUid = null, conflictVersion = null))
        } else if (!conflict) {
            // A newer local edit may have committed while this edit was being published.
            dao.putPhotoSyncRow(row.copy(version = version))
        }
        advanceRevision()
    }

    internal suspend fun applyProductPhotos(datasetId: String, id: String, version: Long,
        references: List<PhotoReference>, sessionCurrent: () -> Boolean,
    ) = activeTransaction {
        if (!sessionCurrent()) return@activeTransaction
        val changed = dao.projectProductPhotos(requireNotNull(dao.datasetId()), id, version, references) {
            photos.read(it) != null
        }
        if (changed) advanceRevision()
    }

    internal suspend fun deleteProduct(id: String, member: ShopMembership) = writeCatalog(member.uid) {
        requireLegacyStockWriter()
        require(member.allows(ShopPermission.EditProducts)) { "permission-denied" }
        val product = requireNotNull(dao.product(id)) { "unknown-product" }
        if (!product.deleted) {
            dao.updateProduct(product.copy(deleted = true))
            advanceRevision()
        }
    }

    internal suspend fun restoreProduct(id: String, member: ShopMembership) = writeCatalog(member.uid) {
        requireLegacyStockWriter()
        require(member.role == com.nadim.bikepart.sync.ShopRole.Admin) { "restore-requires-admin" }
        val product = requireNotNull(dao.product(id)) { "unknown-product" }
        if (product.deleted) {
            dao.updateProduct(product.copy(deleted = false))
            advanceRevision()
        }
    }

    /** Recheck live stock and cart references in the same transaction as the archive write. */
    suspend fun archiveProduct(id: String) = activeTransaction {
        requireLegacyStockWriter()
        val product = dao.products().single { it.id == id }
        if (product.archived) return@activeTransaction
        require(dao.balances().single { it.productId == id }.quantity == 0L) {
            context.getString(R.string.cannot_archive_while_stock_remains_stock)
        }
        require(dao.cartLines().none { it.productId == id }) {
            context.getString(R.string.cannot_archive_while_an_unfinished_cart)
        }
        dao.updateProduct(product.copy(archived = true))
        advanceRevision()
    }

    internal suspend fun archiveProductAsPrimary(scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, operationId: String, productId: String, sessionCurrent: () -> Boolean) =
        changePrimaryProductLifecycle(PrimaryCheckoutContext(scope, device, member, sessionCurrent), operationId, productId, "edit")

    internal suspend fun deleteProductAsPrimary(scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, operationId: String, productId: String, sessionCurrent: () -> Boolean) =
        changePrimaryProductLifecycle(PrimaryCheckoutContext(scope, device, member, sessionCurrent), operationId, productId, "delete")

    internal suspend fun restoreProductAsPrimary(scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, operationId: String, productId: String, sessionCurrent: () -> Boolean) =
        changePrimaryProductLifecycle(PrimaryCheckoutContext(scope, device, member, sessionCurrent), operationId, productId, "restore")

    private suspend fun changePrimaryProductLifecycle(primary: PrimaryCheckoutContext, operationId: String,
        productId: String, kind: String) = activeTransaction {
        val authority = requirePrimaryStockAuthority(primary, ShopPermission.EditProducts)
        require(kind != "restore" || primary.member.role == ShopRole.Admin)
        dao.primaryLedgerOperation(operationId)?.let { previous ->
            requirePrimaryReplay(primary, authority, operationId, "catalog-stock")
            check(previous.productId == productId && JSONObject(previous.payload).getJSONObject("catalog").getString("kind") == kind)
            return@activeTransaction
        }
        val product = requireNotNull(dao.product(productId))
        val changed = when (kind) {
            "edit" -> {
                check(!product.deleted && !product.archived)
                check(dao.checkoutBalances(listOf(productId)).single().quantity == 0L)
                check(dao.checkoutAffectedCartLines(listOf(productId)).isEmpty())
                product.copy(archived = true)
            }
            "delete" -> { check(!product.deleted); product.copy(deleted = true) }
            "restore" -> { check(product.deleted); product.copy(deleted = false) }
            else -> error("Unknown primary lifecycle")
        }
        dao.updateProduct(changed)
        val fields = if (kind == "edit") JSONObject().put("archived", true) else JSONObject()
        appendPrimaryCatalog(primary, authority, operationId, productId, kind, fields)
        if (!primary.sessionCurrent()) throw CancellationException("Primary lifecycle session changed")
        advanceRevision()
    }

    suspend fun setLowStockThreshold(id: String, pieces: String) = activeTransaction {
        val threshold = pieces.takeIf { it.isNotBlank() }?.let { parseWhole(context, it, ProductField.LowStockThreshold) }
        val product = requireActiveProduct(id)
        if (product.lowStockThreshold != threshold) {
            dao.updateProduct(product.copy(lowStockThreshold = threshold))
            advanceRevision()
        }
    }

    suspend fun saveTemplate(catalog: CatalogDraft, id: String? = null, photo: PhotoChange = PhotoChange.Keep): String {
        val mode = currentManagedMode()
        val imported = (photo as? PhotoChange.Import)?.let { importProductPhoto(it, mode) }
        return activeTransaction {
            verifyPhotoMode(mode)
            val previous = id?.let { key -> dao.templates().single { it.id == key }.also { require(!it.retired) { context.getString(R.string.that_template_is_retired) } } }
            val old = previous?.let { decodeCatalog(it.catalog) }
            val definitions = dao.attributes()
            val moved = if (old != null && old.categoryId != catalog.categoryId) old.attributes.filterKeys { key ->
                definitions.any { it.id == key && it.productId == null && it.categoryId == old.categoryId }
            }.map { (definition, value) -> HistoricalAttribute(UUID.randomUUID().toString(), definition, value) } else emptyList()
            val draft = catalog.copy(title = catalog.title.trim(), description = catalog.description.trim(), historicalAttributes = old?.historicalAttributes.orEmpty() + moved, photo = when (photo) {
                PhotoChange.Keep -> catalog.photo
                PhotoChange.Remove -> null
                is PhotoChange.Import -> imported
            })
            validateCatalog(draft, old, allowIncomplete = true)
            val key = id ?: UUID.randomUUID().toString()
            val row = TemplateRow(key, draft.categoryId, draft.encode())
            if (previous == null) dao.insertTemplate(row) else dao.updateTemplate(row)
            advanceRevision()
            key
        }
    }

    suspend fun retireTemplate(id: String) = activeTransaction {
        val row = dao.templates().single { it.id == id }
        if (!row.retired) { dao.updateTemplate(row.copy(retired = true)); advanceRevision() }
    }

    suspend fun createFromCatalog(catalog: CatalogDraft, openingPieces: String, priceRupees: String,
        allowSimilar: Boolean = false, locationIds: Set<String> = emptySet(), photo: PhotoChange = PhotoChange.Keep,
        additionalPhotos: List<PhotoChange.Import> = emptyList(), buyingPriceRupees: String = "0", photoActorUid: String? = null): String =
        createFromCatalogInternal(catalog, openingPieces, priceRupees, allowSimilar, locationIds, photo, additionalPhotos,
            buyingPriceRupees, photoActorUid, null, null)

    internal suspend fun createFromCatalogAsPrimary(scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, operationId: String, catalog: CatalogDraft, openingPieces: String, priceRupees: String,
        allowSimilar: Boolean = false, locationIds: Set<String> = emptySet(), photo: PhotoChange = PhotoChange.Keep,
        additionalPhotos: List<PhotoChange.Import> = emptyList(), buyingPriceRupees: String = "0",
        sessionCurrent: () -> Boolean): String = createFromCatalogInternal(catalog, openingPieces, priceRupees, allowSimilar,
            locationIds, photo, additionalPhotos, buyingPriceRupees, member.uid.takeIf { member.role == ShopRole.Admin },
            operationId, PrimaryCheckoutContext(scope, device, member, sessionCurrent))

    private suspend fun createFromCatalogInternal(catalog: CatalogDraft, openingPieces: String, priceRupees: String,
        allowSimilar: Boolean, locationIds: Set<String>, photo: PhotoChange, additionalPhotos: List<PhotoChange.Import>,
        buyingPriceRupees: String, photoActorUid: String?, operationId: String?, primary: PrimaryCheckoutContext?): String {
        val mode = currentManagedMode()
        val imported = (photo as? PhotoChange.Import)?.let { importProductPhoto(it, mode) }
        val importedAdditional = additionalPhotos.map { importProductPhoto(it, mode) }
        return activeTransaction {
            verifyPhotoMode(mode)
            val entered = catalog.copy(photo = when (photo) {
                PhotoChange.Keep -> catalog.photo
                PhotoChange.Remove -> null
                is PhotoChange.Import -> imported
            })
            val authority = primary?.let { requirePrimaryStockAuthority(it, ShopPermission.EditProducts) }
            val inputDigest = if (primary != null) LocalBackup.hash(canonicalLiveJson(JSONObject()
                .put("catalog", JSONObject(entered.encode())).put("opening", parseWhole(context, openingPieces, ProductField.OpeningStock).toString())
                .put("price", parseWhole(context, priceRupees, ProductField.SellingPrice).toString())
                .put("cost", parseWhole(context, buyingPriceRupees, ProductField.PurchaseCost).toString())
                .put("locations", org.json.JSONArray(locationIds.sorted())).put("allowSimilar", allowSimilar)
                .put("additionalPhotos", org.json.JSONArray(importedAdditional.map { reference ->
                    JSONObject().put("hash", reference.sha256).put("size", reference.sizeBytes.toString())
                }))).encodeToByteArray()) else null
            if (primary != null) {
                val stableId = requireNotNull(operationId)
                dao.primaryLedgerOperation(stableId)?.let { row ->
                    requirePrimaryReplay(primary, requireNotNull(authority), stableId, "catalog-stock")
                    check(row.localInputSha256 == inputDigest && row.productId == stableId &&
                        JSONObject(row.payload).getJSONObject("catalog").getString("kind") == "create-product")
                    return@activeTransaction stableId
                }
            }
            validateCatalog(entered)
            val draft = entered.independent()
            val customIds = draft.customFields.map { it.id }.toSet()
            val id = if (primary == null) createProduct(draft.title, draft.categoryId, draft.description, openingPieces, priceRupees,
                allowSimilar, draft.attributes.filterKeys { it !in customIds }, draft.modelIds, locationIds, buyingPriceRupees = buyingPriceRupees)
            else createProductInternal(draft.title, draft.categoryId, draft.description, openingPieces, priceRupees,
                allowSimilar, draft.attributes.filterKeys { it !in customIds }, draft.modelIds, locationIds, PhotoChange.Keep,
                buyingPriceRupees, photoActorUid, requireNotNull(operationId), primary, deferPrimaryCatalog = true)
            for (field in draft.customFields) {
                dao.insertAttribute(field.row(draft.categoryId, id))
                field.options.forEach { dao.insertOption(OptionRow(it.id, field.id, it.name, LookupNames.key(it.name))) }
            }
            val values = validateAttributes(draft.categoryId, draft.attributes, id)
            dao.deleteValues(id)
            dao.insertValues(values.map { it.copy(productId = id) })
            val references = (listOfNotNull(draft.photo) + importedAdditional).distinct()
            references.forEachIndexed { position, reference ->
                dao.putPhoto(ProductPhotoRow(id, reference.sha256, reference.sizeBytes, position))
            }
            if (references.isNotEmpty()) queuePhotoChange(id, photoActorUid, mode)
            if (primary != null) {
                val row = requireNotNull(dao.product(id))
                val quantity = dao.checkoutBalances(listOf(id)).single().quantity
                val opening = dao.openings(id).singleOrNull()
                check((quantity > 0L) == (opening != null))
                val fields = Product(id, row.sku, row.title, row.categoryId, row.description, row.priceRupees, quantity,
                    attributes = values.associate { it.definitionId to decodeValue(it) }, modelIds = draft.modelIds,
                    locationIds = locationIds).liveProductFields().put("openingStock", JSONObject()
                    .put("quantity", quantity.toString()).put("recordedAtMillis", (opening?.recordedAt ?: System.currentTimeMillis()).toString()))
                appendPrimaryCatalog(primary, requireNotNull(authority), id, id, "create-product", fields, inputDigest,
                    primaryCatalogCustomChanges(draft, id))
                if (primary.member.role == ShopRole.Admin)
                    dao.queuePrimaryOpeningCosts(id, primary.member.uid, id, quantity, row.buyingPriceRupees)
                if (!primary.sessionCurrent()) throw CancellationException("Primary catalog form session changed")
            }
            id
        }
    }

    private suspend fun validateCatalog(draft: CatalogDraft, previous: CatalogDraft? = null, allowIncomplete: Boolean = false) {
        validateProduct(draft.title, draft.categoryId)
        draft.requireDistinctCustomIdentities()
        val repeated = draft.customFields.groupBy { LookupNames.key(it.name) }.values.firstOrNull { it.size > 1 }?.last()
        if (repeated != null) throw ShopValidation(ProductField.DefinitionName, context.getString(R.string.custom_field_names_must_be_distinct), repeated.id)
        val definitions = draft.customFields.map { field ->
            if (LookupNames.display(field.name).isEmpty()) throw ShopValidation(ProductField.DefinitionName, context.getString(R.string.enter_a_custom_field_name), field.id)
            require(field.options.all { it.definitionId == field.id && !it.retired && LookupNames.key(it.name).isNotEmpty() }) { context.getString(R.string.choose_valid_custom_options) }
            require(field.options.map { LookupNames.key(it.name) }.distinct().size == field.options.size) { context.getString(R.string.custom_option_names_must_be_distinct) }
            require(field.type.isChoice || field.options.isEmpty()) { context.getString(R.string.only_choice_fields_have_options) }
            field.row(draft.categoryId, "catalog-draft")
        }
        val options = draft.customFields.flatMap { it.options }.map { OptionRow(it.id, it.definitionId, it.name, LookupNames.key(it.name)) }
        require(dao.attributes().none { existing -> definitions.any { it.id == existing.id } }) { context.getString(R.string.custom_fields_must_be_independently_owned) }
        validateAttributes(draft.categoryId, draft.attributes, "catalog-draft", previous?.attributes.orEmpty(), allowIncomplete, definitions, options)
        val snapshot = snapshot()
        if (draft.modelIds.any { id -> snapshot.models.none { it.id == id && ((!it.retired && snapshot.makes.any { make -> make.id == it.makeId && !make.retired }) || id in previous?.modelIds.orEmpty()) } })
            throw ShopValidation(ProductField.Fitment, context.getString(R.string.choose_active_motorcycle_models))
        draft.photo?.let { reference ->
            require(reference == previous?.photo || dao.productPhotos().any { it.sha256 == reference.sha256 && it.sizeBytes == reference.sizeBytes } || dao.templates().any { decodeCatalog(it.catalog).photo == reference } || photos.read(reference) != null) { context.getString(R.string.photo_unavailable_choose_it_again_or) }
        }
    }

    suspend fun createMake(name: String): String = activeTransaction {
        val display = lookupDisplay(context, name)
        dao.makes().find { it.normalizedName == LookupNames.key(display) }?.also {
            require(!it.retired) { context.getString(R.string.that_make_is_retired_choose_another) }
        }?.id ?: UUID.randomUUID().toString().also {
            dao.insertMake(MakeRow(it, display, LookupNames.key(display))); advanceRevision()
        }
    }

    suspend fun createModel(makeId: String, name: String): String = activeTransaction {
        require(dao.makes().any { it.id == makeId && !it.retired }) { context.getString(R.string.choose_an_active_make) }
        val display = lookupDisplay(context, name)
        dao.models().find { it.makeId == makeId && it.normalizedName == LookupNames.key(display) }?.also {
            require(!it.retired) { context.getString(R.string.that_model_is_retired_choose_another) }
        }?.id ?: UUID.randomUUID().toString().also {
            dao.insertModel(ModelRow(it, makeId, display, LookupNames.key(display))); advanceRevision()
        }
    }

    suspend fun createLocation(name: String): String = activeTransaction {
        val display = lookupDisplay(context, name)
        dao.locations().find { it.normalizedName == LookupNames.key(display) }?.also {
            require(!it.retired) { context.getString(R.string.that_location_is_retired_choose_another) }
        }?.id ?: UUID.randomUUID().toString().also {
            dao.insertLocation(LocationRow(it, display, LookupNames.key(display))); advanceRevision()
        }
    }

    suspend fun retireMake(id: String) = activeTransaction {
        val row = dao.makes().single { it.id == id }
        if (!row.retired) { dao.updateMake(row.copy(retired = true)); advanceRevision() }
    }

    suspend fun retireModel(id: String) = activeTransaction {
        val row = dao.models().single { it.id == id }
        if (!row.retired) { dao.updateModel(row.copy(retired = true)); advanceRevision() }
    }

    suspend fun retireLocation(id: String) = activeTransaction {
        val row = dao.locations().single { it.id == id }
        if (!row.retired) { dao.updateLocation(row.copy(retired = true)); advanceRevision() }
    }

    /**
     * Compare the draft with saved links so an unrelated edit can keep a retired model or
     * location. Once removed and saved, that link counts as new and needs an active choice.
     * A new model assignment also requires an active make.
     */
    private suspend fun saveFindingDetails(id: String, modelIds: Set<String>, locationIds: Set<String>) {
        val previousModels = dao.fitments().filter { it.productId == id }.map { it.modelId }.toSet()
        val previousLocations = dao.productLocations().filter { it.productId == id }.map { it.locationId }.toSet()
        val makes = dao.makes().associateBy { it.id }
        val models = dao.models().associateBy { it.id }
        val locations = dao.locations().associateBy { it.id }
        if (modelIds.any { modelId -> models[modelId]?.let { (!it.retired && makes[it.makeId]?.retired == false) || modelId in previousModels } != true })
            throw ShopValidation(ProductField.Fitment, context.getString(R.string.choose_active_motorcycle_models_retired_fitment))
        if (locationIds.any { locationId -> locations[locationId]?.let { !it.retired || locationId in previousLocations } != true })
            throw ShopValidation(ProductField.Location, context.getString(R.string.choose_active_locations_retired_locations_may))
        dao.deleteFitments(id)
        dao.deleteLocations(id)
        dao.insertFitments(modelIds.map { FitmentRow(id, it) })
        dao.insertLocations(locationIds.map { ProductLocationRow(id, it) })
    }

    internal suspend fun deleteCategory(id: String, member: ShopMembership) = writeCatalog(member.uid) {
        require(member.allows(ShopPermission.EditProducts)) { "permission-denied" }
        val category = dao.categories().single { it.id == id }
        if (!category.deleted) { dao.updateCategory(category.copy(deleted = true)); advanceRevision() }
    }

    internal suspend fun restoreCategory(id: String, member: ShopMembership) = writeCatalog(member.uid) {
        require(member.role == com.nadim.bikepart.sync.ShopRole.Admin) { "restore-requires-admin" }
        val category = dao.categories().single { it.id == id }
        if (category.deleted) { dao.updateCategory(category.copy(deleted = false)); advanceRevision() }
    }

    suspend fun renameCategory(id: String, name: String) = activeTransaction {
        require(!dao.categories().single { it.id == id }.deleted) { context.getString(R.string.category_lifecycle_read_only) }
        require(LookupNames.display(name).isNotEmpty()) { context.getString(R.string.enter_a_category_name) }
        val key = LookupNames.key(name)
        require(dao.categories().none { it.id != id && LookupNames.key(it.name) == key }) { context.getString(R.string.that_category_already_exists) }
        dao.updateCategory(dao.categories().single { it.id == id }.copy(name = LookupNames.display(name), normalizedName = key))
        advanceRevision()
    }

    suspend fun createCategory(name: String): String = activeTransaction {
        val display = LookupNames.display(name)
        require(display.isNotEmpty()) { context.getString(R.string.enter_a_category_name) }
        dao.categories().find { LookupNames.key(it.name) == LookupNames.key(display) }?.also {
            require(!it.deleted) { context.getString(R.string.category_lifecycle_read_only) }
        }?.id ?: run {
            val id = UUID.randomUUID().toString()
            dao.insertCategory(CategoryRow(id, display, LookupNames.key(display), dao.categories().size))
            advanceRevision()
            id
        }
    }

    suspend fun createAttribute(categoryId: String, name: String, type: AttributeType, required: Boolean = false, unit: String = ""): String = activeTransaction {
        require(dao.categories().any { it.id == categoryId }) { context.getString(R.string.choose_a_category) }
        createDefinition(categoryId, null, name, type, required, unit)
    }

    private suspend fun createDefinition(categoryId: String, productId: String?, name: String, type: AttributeType, required: Boolean, unit: String): String {
        require(dao.categories().any { it.id == categoryId && !it.deleted }) { context.getString(R.string.category_lifecycle_read_only) }
        val display = LookupNames.display(name)
        if (display.isEmpty()) throw ShopValidation(ProductField.DefinitionName, context.getString(R.string.enter_a_field_name))
        val ownerKey = if (productId == null) "category:$categoryId" else "product:$productId"
        val existing = dao.attributes().find { it.ownerKey == ownerKey && it.normalizedName == LookupNames.key(display) }
        if (existing != null) {
            if (existing.retired || existing.type != type.name || existing.required != required || existing.unit != unit.trim())
                throw ShopValidation(ProductField.DefinitionName, context.getString(R.string.a_field_with_that_name_has))
            return existing.id
        } else {
            val id = UUID.randomUUID().toString()
            dao.insertAttribute(AttributeRow(id, categoryId, display, LookupNames.key(display), type.name, required, unit.trim(), productId, ownerKey))
            advanceRevision()
            return id
        }
    }

    suspend fun retireAttribute(id: String) = activeTransaction {
        val field = requireMutableDefinition(id)
        if (!field.retired) { dao.updateAttribute(field.copy(retired = true)); advanceRevision() }
    }

    suspend fun retireOption(id: String) = activeTransaction {
        val option = dao.options().single { it.id == id }
        requireMutableDefinition(option.definitionId)
        if (!option.retired) { dao.updateOption(option.copy(retired = true)); advanceRevision() }
    }

    suspend fun setAttributeRequired(id: String, required: Boolean) = activeTransaction {
        val field = requireMutableDefinition(id)
        require(!field.retired) { context.getString(R.string.that_field_is_retired) }
        if (field.required != required) { dao.updateAttribute(field.copy(required = required)); advanceRevision() }
    }

    suspend fun replaceAttribute(id: String, name: String, type: AttributeType, required: Boolean = false, unit: String = ""): String = activeTransaction {
        val field = requireMutableDefinition(id)
        if (field.retired || field.type == type.name) throw ShopValidation(ProductField.DefinitionType, context.getString(R.string.choose_a_new_field_type_for), id)
        val display = LookupNames.display(name)
        if (display.isEmpty()) throw ShopValidation(ProductField.DefinitionName, context.getString(R.string.enter_a_replacement_name), id)
        if (dao.attributes().any { it.ownerKey == field.ownerKey && it.normalizedName == LookupNames.key(display) })
            throw ShopValidation(ProductField.DefinitionName, context.getString(R.string.choose_a_distinct_replacement_name_the), id)
        val replacement = UUID.randomUUID().toString()
        // Retained custom definitions keep their old category metadata, but this
        // new identity establishes its scope in the owning product's current category.
        val categoryId = field.productId?.let { requireActiveProduct(it).categoryId } ?: field.categoryId
        dao.insertAttribute(field.copy(id = replacement, categoryId = categoryId, name = display, normalizedName = LookupNames.key(display), type = type.name, required = required, unit = unit.trim()))
        dao.updateAttribute(field.copy(retired = true))
        advanceRevision()
        replacement
    }

    suspend fun createCustomAttribute(productId: String, name: String, type: AttributeType, required: Boolean = false, unit: String = ""): String = activeTransaction {
        val product = requireActiveProduct(productId)
        createDefinition(product.categoryId, productId, name, type, required, unit)
    }

    suspend fun promoteCustomAttribute(definitionId: String, name: String) = activeTransaction {
        val field = requireMutableDefinition(definitionId)
        require(field.productId != null && !field.retired) { context.getString(R.string.choose_an_active_product_custom_field) }
        val categoryId = dao.products().single { it.id == field.productId }.categoryId
        val display = LookupNames.display(name)
        if (display.isEmpty()) throw ShopValidation(ProductField.DefinitionName, context.getString(R.string.enter_a_category_field_name), definitionId)
        if (dao.attributes().any { it.productId == null && it.categoryId == categoryId && it.normalizedName == LookupNames.key(display) })
            throw ShopValidation(ProductField.DefinitionName, context.getString(R.string.that_category_field_already_exists_choose), definitionId)
        dao.updateAttribute(field.copy(categoryId = categoryId, productId = null, ownerKey = "category:$categoryId", name = display, normalizedName = LookupNames.key(display)))
        advanceRevision()
    }

    suspend fun createOption(definitionId: String, name: String): String = activeTransaction {
        require(requireMutableDefinition(definitionId).let { !it.retired && AttributeType.valueOf(it.type).isChoice }) { context.getString(R.string.choose_a_choice_field) }
        val display = LookupNames.display(name)
        require(display.isNotEmpty()) { context.getString(R.string.enter_an_option_name) }
        dao.options().find { it.definitionId == definitionId && it.normalizedName == LookupNames.key(display) }?.also { require(!it.retired) { context.getString(R.string.that_option_is_retired_choose_another) } }?.id ?: run {
            val id = UUID.randomUUID().toString()
            dao.insertOption(OptionRow(id, definitionId, display, LookupNames.key(display)))
            advanceRevision()
            id
        }
    }

    private suspend fun requireMutableDefinition(id: String): AttributeRow {
        val field = dao.attributes().single { it.id == id }
        val categoryId = field.productId?.let { requireActiveProduct(it).categoryId } ?: field.categoryId
        require(dao.categories().any { it.id == categoryId && !it.deleted }) { context.getString(R.string.category_lifecycle_read_only) }
        return field
    }

    private suspend fun seedAttributes() {
        dao.categories().forEach { category ->
            suspend fun field(name: String, type: AttributeType, unit: String = ""): String {
                val id = UUID.randomUUID().toString()
                dao.insertAttribute(AttributeRow(id, category.id, name, LookupNames.key(name), type.name, false, unit))
                return id
            }
            when (category.position) {
                0 -> {
                    val id = field(context.getString(R.string.position), AttributeType.SingleChoice)
                    listOf(context.getString(R.string.front), context.getString(R.string.rear)).forEach { dao.insertOption(OptionRow(UUID.randomUUID().toString(), id, it, LookupNames.key(it))) }
                }
                1, 2 -> {
                    field(context.getString(R.string.thread_diameter), AttributeType.Decimal, "mm")
                    field(context.getString(R.string.thread_pitch), AttributeType.Decimal, "mm")
                    if (category.position == 2) field(context.getString(R.string.length), AttributeType.Decimal, "mm")
                }
                3 -> {
                    field(context.getString(R.string.bottle_volume), AttributeType.Decimal, "ml")
                    field(context.getString(R.string.viscosity_grade), AttributeType.Text)
                }
            }
        }
    }

    private suspend fun validateAttributes(categoryId: String, values: Map<String, AttributeValue>, productId: String? = null, existing: Map<String, AttributeValue> = emptyMap(), allowIncomplete: Boolean = false, customDefinitions: List<AttributeRow> = emptyList(), customOptions: List<OptionRow> = emptyList()): List<AttributeValueRow> {
        val definitions = dao.attributes().filter { it.productId != null && it.productId == productId || it.productId == null && it.categoryId == categoryId } + customDefinitions
        require(values.keys.all { key -> definitions.any { it.id == key } }) { context.getString(R.string.choose_fields_from_the_selected_category) }
        val options = dao.options() + customOptions
        return definitions.mapNotNull { definition ->
            val value = values[definition.id]
            fun invalid(message: String): Nothing = throw ShopValidation(ProductField.Attribute, context.getString(R.string.formatted_text, definition.name, message), definition.id)
            if (definition.retired && value != null && value != existing[definition.id]) invalid(context.getString(R.string.retired_field_cannot_be_newly_selected))
            if (!allowIncomplete && !definition.retired && definition.required && (value == null || value is AttributeValue.Text && value.text.isBlank() || value is AttributeValue.Choices && value.optionIds.isEmpty())) invalid(context.getString(R.string.required))
            if (value == null) return@mapNotNull null
            when (value) {
                is AttributeValue.Text -> {
                    if (definition.type != AttributeType.Text.name) invalid(context.getString(R.string.enter_the_correct_field_type))
                    AttributeValueRow("", definition.id, value.text, null, null)
                }
                is AttributeValue.Decimal -> {
                    if (definition.type != AttributeType.Decimal.name) invalid(context.getString(R.string.enter_the_correct_field_type))
                    try { exactDecimal(value.exact) } catch (_: InvalidDecimal) { invalid(context.getString(R.string.enter_a_plain_decimal_with_up)) }
                    AttributeValueRow("", definition.id, null, value.exact.trim(), null)
                }
                is AttributeValue.Choices -> {
                    if (!AttributeType.valueOf(definition.type).isChoice) invalid(context.getString(R.string.enter_the_correct_field_type))
                    if (definition.type == AttributeType.SingleChoice.name && value.optionIds.size > 1) invalid(context.getString(R.string.choose_one_option))
                    if (!value.optionIds.all { id -> options.any { it.id == id && it.definitionId == definition.id && (!it.retired || id in (existing[definition.id] as? AttributeValue.Choices)?.optionIds.orEmpty()) } }) invalid(context.getString(R.string.choose_options_from_this_field))
                    AttributeValueRow("", definition.id, null, null, org.json.JSONArray(value.optionIds.sorted()).toString())
                }
            }
        }
    }

    suspend fun setLabelPreferences(media: LabelMedia, copies: String) = activeTransaction {
        val count = parseLabelCopies(context, copies)
        val state = requireNotNull(dao.state())
        if (state.labelMedia != media.name || state.labelCopies != count) {
            dao.putState(state.copy(labelMedia = media.name, labelCopies = count, revision = Math.addExact(state.revision, 1)))
        }
    }

    suspend fun setAppearance(appearance: Appearance) = activeTransaction {
        val state = requireNotNull(dao.state())
        if (state.appearance != appearance.name) dao.putState(state.copy(appearance = appearance.name, revision = Math.addExact(state.revision, 1)))
    }

    /**
     * A physical count replaces the total, even when the check records no movement. Damage
     * and loss subtract pieces from the balance read in this transaction. Retry the same
     * correction with its original ID and inputs. Changed inputs under that ID are rejected.
     */
    suspend fun correctStock(operationId: String, productId: String, kind: CorrectionKind, quantity: String, reason: String, actorUid: String? = null) =
        correctStockInternal(operationId, productId, kind, quantity, reason, actorUid, null)

    internal suspend fun correctStockAsPrimary(scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, operationId: String, productId: String, kind: CorrectionKind, quantity: String,
        reason: String, expectedBalance: Long? = null, sessionCurrent: () -> Boolean) = correctStockInternal(operationId, productId, kind, quantity, reason,
        member.uid, PrimaryCheckoutContext(scope, device, member, sessionCurrent), expectedBalance)

    private suspend fun correctStockInternal(operationId: String, productId: String, kind: CorrectionKind,
        quantity: String, reason: String, actorUid: String?, primary: PrimaryCheckoutContext?, expectedBalance: Long? = null) = activeTransaction {
        val authority = if (primary == null) { requireLegacyStockWriter(); null }
            else requirePrimaryStockAuthority(primary, ShopPermission.CorrectStock)
        if (primary != null) check(dao.secondaryStockRequest(operationId) == null) { "Stock request owns this operation identity" }
        require(operationId.isNotBlank()) { context.getString(R.string.a_correction_operation_identity_is_required) }
        val amount = parseWhole(context, quantity, ProductField.CorrectionQuantity)
        if (kind != CorrectionKind.PhysicalCount && amount == 0L) throw ShopValidation(ProductField.CorrectionQuantity, context.getString(R.string.enter_a_positive_whole_quantity_to))
        val explanation = reason.trim()
        if (explanation.isEmpty()) throw ShopValidation(ProductField.CorrectionReason, context.getString(R.string.explain_why_this_stock_correction_is))
        val previous = dao.correction(operationId)
        if (previous != null) {
            require(previous.productId == productId && previous.kind == kind.name && previous.quantity == amount && previous.reason == explanation) { context.getString(R.string.this_operation_identity_already_belongs_to) }
            if (expectedBalance != null) check(previous.previousBalance == expectedBalance)
            if (primary != null) requirePrimaryReplay(primary, requireNotNull(authority), operationId, "correction")
            return@activeTransaction false
        }
        requireActiveProduct(productId)
        val balance = dao.checkoutBalances(listOf(productId)).singleOrNull()
            ?: throw IllegalArgumentException(context.getString(R.string.choose_an_existing_stocked_product))
        if (expectedBalance != null && balance.quantity != expectedBalance)
            throw com.nadim.bikepart.sync.PrimaryCheckoutFailure("stock-changed")
        val result = if (kind == CorrectionKind.PhysicalCount) amount else {
            if (amount > balance.quantity) throw ShopValidation(ProductField.CorrectionQuantity, context.getString(R.string.cannot_remove_more_than_the_current))
            Math.subtractExact(balance.quantity, amount)
        }
        val difference = Math.subtractExact(result, balance.quantity)
        val recordedAt = System.currentTimeMillis()
        val revision = Math.addExact(requireNotNull(dao.state()).revision, 1)
        dao.insertCorrection(CorrectionRow(operationId, productId, kind.name, amount, explanation, balance.quantity, result, difference.takeIf { it != 0L }, recordedAt, revision, authority?.authorityEpoch ?: 0L,
            authority?.let { Math.addExact(it.lastLocalSequence, 1L) } ?: 0L))
        dao.updateBalance(balance.copy(quantity = result))
        if (primary != null) {
            check(explanation.encodeToByteArray().size <= 4096 && '\u0000' !in explanation)
            val payload = primaryMovementPayload("correction", primary.member.uid, operationId, productId, amount,
                balance.quantity, result, recordedAt).put("correctionKind", kind.name).put("reason", explanation)
            appendPrimaryJournal(primary, requireNotNull(authority), operationId, "correction", payload.toString())
        } else actorUid?.let { enqueueStockSync(operationId, productId, it, "correction", revision,
            org.json.JSONObject().put("kind", kind.name).put("quantity", amount).put("reason", explanation)
                .put("before", balance.quantity).put("after", result).put("recordedAt", recordedAt)) }
        if (result < balance.quantity) reduceOverstockedCarts(mapOf(productId to result), primary != null)
        advanceRevision()
        if (primary != null && !primary.sessionCurrent()) throw CancellationException("Primary correction session changed")
        true
    }.let { changed ->
        StockWrite.Correction.report(changed)
    }

    /**
     * Record the delivery, balance, revision and any queued upload together in Room.
     * The pieces are visible before Firestore confirms them. Reuse the operation ID for
     * a retry and give a second delivery its own ID even if the quantities match.
     */
    suspend fun receiveStock(operationId: String, productId: String, pieces: String, unitCostRupees: String,
        sellingPriceRupees: String? = null, actorUid: String? = null, sharePrivateCost: Boolean = false) =
        receiveStockInternal(operationId, productId, pieces, unitCostRupees, sellingPriceRupees, actorUid, sharePrivateCost, null)

    internal suspend fun receiveStockAsPrimary(scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, operationId: String, productId: String, pieces: String, unitCostRupees: String,
        sellingPriceRupees: String? = null, sessionCurrent: () -> Boolean) =
        receiveStockInternal(operationId, productId, pieces, unitCostRupees, sellingPriceRupees, member.uid,
            member.role == ShopRole.Admin, PrimaryCheckoutContext(scope, device, member, sessionCurrent))

    private suspend fun receiveStockInternal(operationId: String, productId: String, pieces: String, unitCostRupees: String,
        sellingPriceRupees: String?, actorUid: String?, sharePrivateCost: Boolean,
        primary: PrimaryCheckoutContext?) = activeTransaction {
        val authority = if (primary == null) { requireLegacyStockWriter(); null }
            else requirePrimaryStockAuthority(primary, ShopPermission.ReceiveStock)
        if (primary != null) check(dao.secondaryStockRequest(operationId) == null) { "Stock request owns this operation identity" }
        require(operationId.isNotBlank()) { context.getString(R.string.an_arrival_operation_identity_is_required) }
        val quantity = parseWhole(context, pieces, ProductField.ArrivalQuantity)
        if (quantity == 0L) throw ShopValidation(ProductField.ArrivalQuantity, context.getString(R.string.enter_a_positive_whole_piece_quantity))
        val cost = parseWhole(context, unitCostRupees, ProductField.PurchaseCost)
        val requestedSellingPrice = sellingPriceRupees?.let { parseWhole(context, it, ProductField.SellingPrice) }
        val previous = dao.arrival(operationId)
        if (previous != null) {
            require(previous.productId == productId && previous.quantity == quantity && previous.unitCostRupees == cost &&
                previous.requestedSellingPriceRupees == requestedSellingPrice) { context.getString(R.string.this_operation_identity_already_belongs_to_2) }
            if (primary != null) requirePrimaryReplay(primary, requireNotNull(authority), operationId, "arrival")
            return@activeTransaction false
        }
        val product = requireActiveProduct(productId)
        val balance = dao.checkoutBalances(listOf(productId)).single()
        val result = try {
            Math.multiplyExact(quantity, cost)
            Math.addExact(balance.quantity, quantity)
        } catch (_: ArithmeticException) { throw ShopValidation(ProductField.ArrivalQuantity, context.getString(R.string.arrival_exceeds_the_supported_quantity_or)) }
        val sellingPrice = requestedSellingPrice ?: product.priceRupees
        if (primary != null && sellingPrice != product.priceRupees) check(primary.member.allows(ShopPermission.EditProducts))
        val liveBefore = if (primary == null && actorUid != null && (sellingPrice != product.priceRupees ||
            sharePrivateCost && cost != product.buyingPriceRupees)) snapshot() else null
        repriceUnfinishedCarts(product, sellingPrice)
        dao.updateProduct(product.copy(priceRupees = sellingPrice, buyingPriceRupees = cost))
        val recordedAt = System.currentTimeMillis()
        val revision = Math.addExact(requireNotNull(dao.state()).revision, 1)
        dao.insertArrival(ArrivalRow(operationId, productId, quantity, cost, balance.quantity, result,
            recordedAt, revision, requestedSellingPrice, authority?.authorityEpoch ?: 0L,
            authority?.let { Math.addExact(it.lastLocalSequence, 1L) } ?: 0L))
        dao.updateBalance(balance.copy(quantity = result))
        if (primary != null) {
            val payload = primaryMovementPayload("arrival", primary.member.uid, operationId, productId, quantity,
                balance.quantity, result, recordedAt)
            if (sharePrivateCost) payload.put("unitCostRupees", cost.toString())
            appendPrimaryJournal(primary, requireNotNull(authority), operationId, "arrival", payload.toString())
            dao.queuePrimaryArrivalMetadata(productId, primary.member.uid, operationId,
                sellingPrice.takeIf { it != product.priceRupees },
                cost.takeIf { sharePrivateCost && it != product.buyingPriceRupees })
        } else actorUid?.let {
            val payload = org.json.JSONObject().put("quantity", quantity).put("before", balance.quantity)
                .put("after", result).put("recordedAt", recordedAt)
            if (sharePrivateCost) payload.put("unitCostRupees", cost)
            enqueueStockSync(operationId, productId, it, "arrival", revision, payload)
        }
        liveBefore?.let { dao.queueLiveProductEdit(it, snapshot(), requireNotNull(actorUid), operationId, includePrivateCost = sharePrivateCost) }
        advanceRevision()
        if (primary != null && !primary.sessionCurrent()) throw CancellationException("Primary arrival session changed")
        true
    }.let { changed ->
        StockWrite.Arrival.report(changed)
    }

    internal suspend fun receipt(cartId: String): Sale? = activeTransaction {
        dao.saleForCart(cartId)?.let { sale -> sale.displaySale(dao.receiptLines(sale.id)) }
    }

    /** Cashier checkout recovery is not general history permission. */
    internal suspend fun primaryCheckoutReceiptForActor(cartId: String, actorUid: String): Sale? =
        activeTransaction {
            dao.saleForCart(cartId)?.takeIf { it.cashierUid == actorUid && it.authorityEpoch > 0L && it.authoritySequence > 0L }
                ?.let { it.displaySale(dao.receiptLines(it.id)) }
        }

    internal fun observePrimaryCheckoutReceipt(cartId: String, actorUid: String) =
        dao.revisions().map { primaryCheckoutReceiptForActor(cartId, actorUid) }

    internal suspend fun pendingPrimaryCheckoutForCart(cartId: String, actorUid: String): SecondaryCheckoutRequestRow? =
        activeTransaction { dao.pendingPrimaryCheckoutForCart(cartId, actorUid) }

    internal fun observePrimaryCheckoutNotice(cartId: String, actorUid: String) =
        dao.observePrimaryCheckoutNotice(cartId, actorUid)

    /** One consistent Room read: exact aggregate counts and at most 20 newest
     * rows per kind/direction. Only the current installation and grant can see
     * outgoing rows; incoming status belongs to the selected unblocked primary. */
    internal fun observePrimaryRequestDashboard(member: ShopMembership, installationId: String) =
        database.invalidationTracker.createFlow("secondary_checkout_requests", "secondary_stock_requests",
            "workspace_access_proof", "primary_local_authority", "shop_state", "carts", "sales", "products").map {
            activeTransaction {
                val dataset = requireNotNull(dao.datasetId())
                val empty = PrimaryRequestDashboard(member, dataset)
                val proof = dao.workspaceAccessProof()?.takeIf { primarySharedRuntime && it.datasetId == dataset &&
                    it.usable && !it.identityChanged && it.matches(member) } ?: return@activeTransaction empty
                val checkout = member.allows(ShopPermission.Checkout)
                val receive = member.allows(ShopPermission.ReceiveStock)
                val correct = member.allows(ShopPermission.CorrectStock)
                val edit = member.allows(ShopPermission.EditProducts)
                val restore = member.role == ShopRole.Admin
                val primary = dao.primaryAuthority()?.takeIf { checkout && !it.blocked && it.datasetId == dataset &&
                    it.liveEpoch == proof.liveEpoch && it.installationId == installationId }
                val counts = (if (checkout) dao.checkoutDashboardCounts(member.uid, installationId, dataset, proof.liveEpoch,
                    primary?.authorityEpoch, primary?.checkoutFence, primary?.projectId, primary?.shopId) else emptyList()) +
                    dao.stockDashboardCounts(member.uid, installationId, dataset, proof.liveEpoch, primary?.authorityEpoch,
                        primary?.checkoutFence, primary?.projectId, primary?.shopId, receive, correct, edit, restore)
                val recent = buildList {
                    for (direction in listOf("outgoing", "incoming")) {
                        if (direction == "incoming" && primary == null) continue
                        if (checkout) addAll(dao.checkoutDashboardRecent(member.uid, installationId, dataset, proof.liveEpoch,
                            primary?.authorityEpoch, primary?.checkoutFence, primary?.projectId, primary?.shopId, direction))
                        addAll(dao.stockDashboardRecent(member.uid, installationId, dataset, proof.liveEpoch,
                            primary?.authorityEpoch, primary?.checkoutFence, primary?.projectId, primary?.shopId, receive, correct, edit, restore, direction))
                    }
                }
                PrimaryRequestDashboard(member, dataset, primary != null, counts, recent)
            }
        }.distinctUntilChanged()


    internal suspend fun salesForTest(): List<Sale> = activeTransaction {
        val lines = dao.saleLines().groupBy { it.saleId }
        dao.sales().map { sale -> sale.displaySale(lines[sale.id].orEmpty()) }
    }

    /** Read-only pre-check so the repository can reject a foreign cart before dispatching checkout. */
    internal suspend fun assertCartCheckoutOrigin(cartId: String) {
        activeTransaction {
            val cart = dao.cart(cartId)
            if (cart != null && cart.originDeviceId.isNotBlank() && cart.originDeviceId != dao.localOriginDeviceId()) {
                throw ForeignCartCheckout(context.getString(R.string.cart_origin_checkout_only))
            }
        }
    }

    internal fun observeHistoricalReceipt(member: ShopMembership, cartId: String) = flow {
        if (member.allows(ShopPermission.ReadSales)) emitAll(salesChanges().map { receipt(cartId) }.distinctUntilChanged())
        else emit(null)
    }

    internal suspend fun onlineCheckoutReceipt(cartId: String, actorUid: String): Sale? = activeTransaction {
        dao.onlineReceiptForActor(cartId, actorUid)?.let { it.displaySale(dao.receiptLines(it.id)) }
    }

    internal fun observeCheckoutReceipt(cartId: String, actorUid: String, designationId: String) =
        database.invalidationTracker.createFlow("sales", "sale_lines", "offline_sale_queue", "online_checkout_receipts").map {
            activeTransaction {
                val sale = dao.onlineReceiptForActor(cartId, actorUid) ?: dao.offlineReceiptForActor(cartId, actorUid, designationId)
                sale?.let { it.displaySale(dao.receiptLines(it.id)) }
            }
        }.distinctUntilChanged()

    internal fun observeRecentSales(member: ShopMembership) = flow {
        if (member.allows(ShopPermission.ReadSales)) emitAll(dao.recentSales().map { checkActive(); it })
        else emit(emptyList())
    }

    internal fun observeSalesHistory(member: ShopMembership, filter: SalesFilter, after: SaleCursor? = null) = flow {
        if (!member.allows(ShopPermission.ReadSales)) {
            emit(SalesHistoryWindow(emptyList(), 0, false))
            return@flow
        }
        val query = SalesHistoryQuery(dao, filter)
        var keepThrough: SaleCursor? = null
        salesChanges().collect {
            val updated = activeTransaction { query.read(after, keepThrough) }
            keepThrough = updated.lastReceipt
            emit(updated)
        }
    }.flowOn(Dispatchers.Default).distinctUntilChanged()

    internal fun observeProductSales(member: ShopMembership, productId: String, pages: Int) = flow {
        require(pages > 0)
        if (!member.allows(ShopPermission.ReadSales)) {
            emit(ProductSaleHistory(emptyList(), false))
            return@flow
        }
        emitAll(salesChanges().map {
            activeTransaction {
                val entries = buildList<ProductSaleEntry> {
                    repeat(pages) { page ->
                        val window = dao.productSaleWindow(productId, SALES_WINDOW_SIZE, page * SALES_WINDOW_SIZE.toLong())
                        addAll(window)
                        if (window.size < SALES_WINDOW_SIZE) return@buildList
                    }
                }
                val hasOlder = dao.productSaleWindow(productId, 1, entries.size.toLong()).isNotEmpty()
                ProductSaleHistory(entries, hasOlder)
            }
        })
    }.distinctUntilChanged()

    private fun salesChanges() = database.invalidationTracker.createFlow("sales", "sale_lines")

    /**
     * Reports read. Permission is re-checked here (not only at the UI gate):
     * a member without ReadSales gets an empty report, mirroring observeSalesHistory.
     * Inventory "Now" still reads the current projection; the range moves only history.
     */
    internal fun observeReports(member: ShopMembership, zone: ZoneId, range: ReportRange) = flow {
        val query = ReportsQuery(dao, zone, range)
        val allowed = member.allows(ShopPermission.ReadSales)
        database.invalidationTracker.createFlow(
            "sales", "sale_lines", "stock_arrivals", "stock_corrections",
            "balances", "products", "categories", "product_fitments", "product_locations",
        ).collect {
            val data = try {
                checkActive()
                if (!allowed) ReportData(range)
                else ReportData(range, query.readSales(), query.readInventory())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ReportData(range, failed = true)
            }
            emit(data)
        }
    }.flowOn(Dispatchers.Default).distinctUntilChanged()

    /** The cart is the retry identity. A committed sale wins even over stale/invalid retry inputs. */
    suspend fun checkout(cartId: String, expectedVersion: Long, cashReceived: String): Sale =
        checkout(cartId, expectedVersion, cashReceived, null)

    /** A cashier checking out an open cart must not retrieve an earlier cashier's receipt. */
    internal suspend fun checkoutNew(cartId: String, expectedVersion: Long, cashReceived: String, actorUid: String? = null): Sale =
        checkout(cartId, expectedVersion, cashReceived, null, includeExistingReceipt = false, actorUid = actorUid)

    internal suspend fun checkoutOffline(cartId: String, expectedVersion: Long, cashReceived: String,
        offlineDevice: OfflineCheckoutDevice, actorUid: String): Sale {
        require(actorUid.isNotBlank())
        return checkout(cartId, expectedVersion, cashReceived, offlineDevice.designationId to actorUid)
    }

    /**
     * Accept only status read through the verified activation boundary (not a
     * preparing result or cached presence). Phase 3A is not wired to production.
     * Recovery/nonempty baseline verification is the caller's explicit prerequisite.
     * Never reset a sequence or replace a different epoch here.
     */
    internal suspend fun acceptVerifiedPrimaryAuthority(
        scope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership? = null, sessionCurrent: () -> Boolean = { true },
    ) = activeTransaction {
        if (!sessionCurrent()) throw CancellationException("Primary activation session changed")
        scope.validate()
        require(status.state == "active" && status.primaryInstallationId == device.publicIdentity.installationId)
        val epoch = requireNotNull(status.authorityEpoch)
        val confirmed = requireNotNull(status.lastConfirmedSequence)
        require(dao.datasetId() == scope.datasetId && epoch in 1..9_007_199_254_740_991L)
        val previous = dao.primaryAuthority()
        if (previous != null) {
            check(!previous.blocked && previous.drainState == "active" && previous.scope() == scope && previous.authorityEpoch == epoch &&
                previous.installationId == device.publicIdentity.installationId &&
                confirmed in previous.lastConfirmedSequence..previous.lastLocalSequence)
            return@activeTransaction
        }
        requirePrimaryActivationBaseline(scope, status, member)
        // Synthetic local-only ledger fixtures may bind deliberately; a real
        // shared installation must have its own durable activation intent.
        if (primarySharedRuntime || member != null) requirePendingPrimaryActivation(scope, status, requireNotNull(member))
        dao.putPrimaryAuthority(PrimaryLocalAuthorityRow(projectId = scope.projectId, shopId = scope.shopId,
            datasetId = scope.datasetId, liveEpoch = scope.liveEpoch, checkoutFence = scope.checkoutFence,
            authorityEpoch = epoch, installationId = device.publicIdentity.installationId,
            lastLocalSequence = confirmed, lastConfirmedSequence = confirmed))
        dao.clearPrimaryActivationPending()
        if (!sessionCurrent()) throw CancellationException("Primary activation session changed")
        advanceRevision()
    }

    private suspend fun requirePrimaryActivationBaseline(scope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus,
        member: ShopMembership?) {
        check(dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null && status.state in setOf("preparing", "active"))
        val epoch = requireNotNull(status.authorityEpoch)
        val confirmed = requireNotNull(status.lastConfirmedSequence)
        if (epoch == 1L) {
            check(confirmed == 0L && !dao.hasNonemptyPrimaryBaseline())
        } else {
            check(primarySharedRuntime && epoch > 1L && member != null && member.allows(ShopPermission.Checkout) &&
                !dao.hasUnresolvedPrimaryReplacementWork())
            requirePrimarySetupStock(scope, epoch, confirmed)
            check(primaryHistorySequence(scope, epoch, requireNotNull(member)) == confirmed)
        }
    }

    private suspend fun primaryActivationCatalog(scope: PrimaryCheckoutScope, member: ShopMembership): Pair<Long, Long> =
        (dao.liveSyncCheckpoint(scope.liveEpoch, "public")?.appliedRevision ?: 0L) to
            (if (member.role == ShopRole.Admin) dao.liveSyncCheckpoint(scope.liveEpoch, "private")?.appliedRevision ?: 0L else 0L)

    private suspend fun requirePendingPrimaryActivation(scope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus, member: ShopMembership) {
        val pending = requireNotNull(dao.primaryActivationPending()) { "activation-proof-missing" }
        check(pending.scope() == scope && pending.actorUid == member.uid && pending.installationId == status.primaryInstallationId &&
            pending.authorityEpoch == status.authorityEpoch && pending.baselineSequence == status.lastConfirmedSequence &&
            pending.audienceKey == primaryHistoryAudience(member) && member.allows(ShopPermission.Checkout))
        val catalog = primaryActivationCatalog(scope, member)
        check(catalog.first >= pending.publicRevision && catalog.second >= pending.privateRevision)
    }

    internal suspend fun canActivatePrimaryBaseline(scope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus,
        member: ShopMembership): Boolean = try {
        activeTransaction {
            requirePrimaryActivationBaseline(scope, status, member)
            if (status.state == "active") requirePendingPrimaryActivation(scope, status, member)
        }
        true
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { false }

    /** Bind only the exact verified empty first baseline or complete replacement
     * projection, both before and after the signed activation round trip. */
    internal suspend fun activatePrimaryCheckout(scope: PrimaryCheckoutScope, client: PrimaryCheckoutClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean) {
        require(client.scope == scope && client.actorUid == member.uid && member.allows(ShopPermission.Checkout))
        val prepared = client.status()
        activeTransaction {
            check(prepared.primaryInstallationId == device.publicIdentity.installationId)
            requirePrimaryActivationBaseline(scope, prepared, member)
            if (prepared.state == "active") requirePendingPrimaryActivation(scope, prepared, member)
            if (!sessionCurrent()) throw CancellationException("Primary activation session changed")
        }
        if (prepared.state == "active") {
            // Lost response recovery is permitted only in the same verified
            // Room database that durably captured its pending challenge.
            acceptVerifiedPrimaryAuthority(scope, prepared, device, member, sessionCurrent)
            return
        }
        val challenge = client.beginActivation(device, prepared)
        activeTransaction {
            if (!sessionCurrent()) throw CancellationException("Primary activation session changed")
            requirePrimaryActivationBaseline(scope, prepared, member)
            val catalog = primaryActivationCatalog(scope, member)
            if (catalog.first != challenge.publicRevision || catalog.second != challenge.privateRevision ||
                challenge.audienceKey != primaryHistoryAudience(member))
                throw com.nadim.bikepart.sync.PrimaryCheckoutFailure("authority-catalog-waiting")
            val pending = PrimaryActivationPendingRow(projectId = scope.projectId, shopId = scope.shopId, datasetId = scope.datasetId,
                liveEpoch = scope.liveEpoch, checkoutFence = scope.checkoutFence, authorityEpoch = challenge.authorityEpoch,
                installationId = challenge.installationId, actorUid = challenge.actorUid, baselineSequence = challenge.baselineSequence,
                publicRevision = challenge.publicRevision, privateRevision = challenge.privateRevision, audienceKey = challenge.audienceKey,
                challengeId = challenge.challengeId)
            dao.primaryActivationPending()?.let { prior ->
                check(prior.scope() == scope && prior.actorUid == member.uid && prior.installationId == pending.installationId &&
                    prior.authorityEpoch == pending.authorityEpoch && prior.baselineSequence == pending.baselineSequence &&
                    prior.audienceKey == pending.audienceKey)
            }
            dao.putPrimaryActivationPending(pending)
            if (!sessionCurrent()) throw CancellationException("Primary activation session changed")
            advanceRevision()
        }
        val status = client.finishActivation(device, challenge)
        acceptVerifiedPrimaryAuthority(scope, status, device, member, sessionCurrent)
    }

    /** One ordered journal element; no automatic fallback and no acknowledgement
     * if transport is uncertain or the current local authority/session changed. */
    internal suspend fun publishNextPrimaryStock(scope: PrimaryCheckoutScope, client: PrimaryCheckoutClient,
        sessionCurrent: () -> Boolean): Boolean {
        require(client.scope == scope)
        val next = activeTransaction {
            val authority = requireNotNull(dao.primaryAuthority())
            check(!authority.blocked && authority.drainState != "sealed" && authority.scope() == scope)
            if (!sessionCurrent()) throw CancellationException("Primary publication session changed")
            dao.pendingPrimaryLedger(1).singleOrNull()?.also {
                check(it.kind in setOf("sale", "arrival", "correction", "catalog-stock") && it.sequence == authority.lastConfirmedSequence + 1 &&
                    it.authorityEpoch == authority.authorityEpoch && it.installationId == authority.installationId &&
                    it.datasetId == scope.datasetId && it.liveEpoch == scope.liveEpoch && it.checkoutFence == scope.checkoutFence)
            }
        } ?: return false
        val proof = PrimaryStockProof(scope, next.authorityEpoch, next.installationId, next.actorUid,
            next.operationId, next.sequence, next.payloadSha256)
        val confirmation = client.publishStockOperation(next.kind, proof, next.payload, next.signature)
        check(acknowledgePrimaryLedger(scope, next.authorityEpoch, confirmation.sequence,
            confirmation.operationId, confirmation.payloadSha256, sessionCurrent))
        return true
    }

    private fun canCaptureStockIntent(member: ShopMembership, intent: SecondaryStockIntent): Boolean = when (intent) {
        is SecondaryStockIntent.Arrival -> member.allows(ShopPermission.ReceiveStock) &&
            (intent.unitCostRupees == null || member.role == ShopRole.Admin)
        is SecondaryStockIntent.Correction -> member.allows(ShopPermission.CorrectStock)
        is SecondaryStockIntent.Lifecycle -> member.allowsStockRequest(intent.kind)
        is SecondaryStockIntent.Opening -> member.allowsStockRequest(intent.kind) &&
            (intent.unitCostRupees == null || member.role == ShopRole.Admin)
    }

    /** Freeze a secondary inventory command before touching the network.
     * Capture never changes a local product balance, price or history. */
    internal suspend fun captureSecondaryStockRequest(scope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, intent: SecondaryStockIntent,
        sessionCurrent: () -> Boolean): SecondaryStockRequestRow {
        check(intent !is SecondaryStockIntent.Opening)
        return captureSecondaryStockRequestInternal(scope, status, device, member, intent, null, sessionCurrent)
    }

    private suspend fun captureSecondaryStockRequestInternal(scope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, intent: SecondaryStockIntent, localInputSha256: String?,
        sessionCurrent: () -> Boolean): SecondaryStockRequestRow = activeTransaction {
        scope.validate()
        check(sessionCurrent() && canCaptureStockIntent(member, intent) && dao.datasetId() == scope.datasetId)
        check(dao.primaryAuthority() == null && status.state == "active" &&
            status.primaryInstallationId != null && status.primaryInstallationId != device.publicIdentity.installationId)
        val epoch = requireNotNull(status.authorityEpoch).also { require(it > 0) }
        check(intent == intent.withoutCostStamp()) // only this durable origin may issue the stamp
        dao.secondaryStockRequest(intent.operationId)?.let {
            val previous = requireOutgoingStockRequest(intent.operationId, scope, device, member, sessionCurrent)
            check(previous.authorityEpoch == epoch && previous.localInputSha256 == localInputSha256 &&
                SecondaryStockIntent.read(previous.payload).withoutCostStamp() == intent)
            return@activeTransaction previous
        }
        val captured = if (intent is SecondaryStockIntent.Arrival && intent.unitCostRupees != null) {
            // This is the same monotonic edit clock as ordinary catalog price
            // edits. No primary or retry may assign a new stamp to this input.
            dao.initializeLiveSyncClock(LiveSyncClockRow(deviceId = UUID.randomUUID().toString()))
            val clock = requireNotNull(dao.liveSyncClock())
            val (stamp, nextClock) = issueLiveEditStamp(
                LiveClockState(clock.lastIssuedMillis, clock.counter, clock.serverTimeOffsetMillis),
                System.currentTimeMillis(), member.uid, intent.operationId,
            )
            dao.putLiveSyncClock(clock.copy(lastIssuedMillis = nextClock.lastIssuedMillis, counter = nextClock.counter))
            intent.copy(costStamp = SecondaryStockIntent.CostStamp(stamp.editedAtMillis, stamp.counter))
        } else intent
        val payload = captured.payload()
        val next = SecondaryStockRequestRow(intent.operationId, intent.kind, intent.productId, "outgoing", scope.projectId,
            scope.shopId, scope.datasetId, scope.liveEpoch, scope.checkoutFence, epoch, device.publicIdentity.installationId,
            member.uid, member.uid, device.publicIdentity.installationId, payload, secondaryPayloadHash(payload), "unsent",
            localInputSha256 = localInputSha256)
        check(dao.primaryLedgerOperation(next.requestId) == null && dao.arrival(next.requestId) == null &&
            dao.correction(next.requestId) == null && dao.cart(next.requestId) == null && dao.saleForCart(next.requestId) == null &&
            dao.secondaryCheckoutRequest(next.requestId) == null)
        if (intent is SecondaryStockIntent.Opening) {
            check(localInputSha256 != null && dao.product(intent.productId) == null &&
                intent.catalog.datasetId == scope.datasetId && intent.catalog.epoch == scope.liveEpoch && intent.catalog.actorUid == member.uid)
        } else if (intent is SecondaryStockIntent.Lifecycle) {
            val product = requireNotNull(dao.product(intent.productId))
            when (intent.kind) {
                "restore" -> check(product.deleted)
                "delete" -> check(!product.deleted)
                "archive" -> check(!product.deleted && !product.archived && dao.checkoutBalances(listOf(intent.productId)).single().quantity == 0L)
            }
        } else requireActiveProduct(intent.productId)
        if (intent is SecondaryStockIntent.Correction) check(dao.checkoutBalances(listOf(intent.productId)).single().quantity == intent.expectedBalance)
        if (!sessionCurrent()) throw CancellationException("Secondary stock request session changed")
        dao.insertSecondaryStockRequest(next)
        advanceRevision()
        next
    }

    private fun secondaryOpeningInputDigest(catalog: CatalogDraft, openingPieces: String, priceRupees: String,
        buyingPriceRupees: String, allowSimilar: Boolean, locations: Set<String>): String =
        LocalBackup.hash(canonicalLiveJson(JSONObject().put("catalog", JSONObject(catalog.encode()))
            .put("opening", parseWhole(context, openingPieces, ProductField.OpeningStock).toString())
            .put("price", parseWhole(context, priceRupees, ProductField.SellingPrice).toString())
            .put("cost", parseWhole(context, buyingPriceRupees, ProductField.PurchaseCost).toString())
            .put("locations", org.json.JSONArray(locations.sorted())).put("allowSimilar", allowSimilar)).encodeToByteArray())

    /** Capture the complete origin form and edit clock once. Do not create a
     * product, stock, historical opening or private metadata on this phone. */
    internal suspend fun captureSecondaryCatalogOpening(scope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, operationId: String, catalog: CatalogDraft,
        openingPieces: String, priceRupees: String, allowSimilar: Boolean = false, locationIds: Set<String> = emptySet(),
        buyingPriceRupees: String = "0", sessionCurrent: () -> Boolean): SecondaryStockRequestRow = activeTransaction {
        check(member.allows(ShopPermission.EditProducts) && sessionCurrent() && dao.datasetId() == scope.datasetId)
        check(catalog.photo == null) { "secondary-opening-photos-separate" }
        val inputDigest = secondaryOpeningInputDigest(catalog, openingPieces, priceRupees, buyingPriceRupees, allowSimilar, locationIds)
        dao.secondaryStockRequest(operationId)?.let {
            val row = requireOutgoingStockRequest(operationId, scope, device, member, sessionCurrent)
            check(row.kind == "opening" && row.localInputSha256 == inputDigest && row.authorityEpoch == status.authorityEpoch)
            return@activeTransaction row
        }
        require(UUID.fromString(operationId).toString() == operationId)
        validateCatalog(catalog)
        if (!allowSimilar && dao.productsInCategory(catalog.categoryId).any { LookupNames.key(it.title) == LookupNames.key(catalog.title) })
            throw SimilarProduct(context.getString(R.string.a_similar_product_already_exists_open))
        val locations = dao.locations().associateBy { it.id }
        require(locationIds.all { locations[it]?.retired == false })
        val quantity = parseWhole(context, openingPieces, ProductField.OpeningStock)
        val price = parseWhole(context, priceRupees, ProductField.SellingPrice)
        val cost = parseWhole(context, buyingPriceRupees, ProductField.PurchaseCost)
        require(member.role == ShopRole.Admin || cost == 0L)
        val draft = catalog.independent()
        val definitions = draft.customFields.map { it.row(draft.categoryId, operationId) }
        val options = draft.customFields.flatMap { it.options }.map { OptionRow(it.id, it.definitionId, it.name, LookupNames.key(it.name)) }
        val values = validateAttributes(draft.categoryId, draft.attributes, operationId, customDefinitions = definitions, customOptions = options)
        val fields = Product(operationId, "BP-${operationId.uppercase(Locale.ROOT)}", draft.title.trim(), draft.categoryId,
            draft.description.trim(), price, quantity, attributes = values.associate { it.definitionId to decodeValue(it) },
            modelIds = draft.modelIds, locationIds = locationIds).liveProductFields()
            .put("openingStock", JSONObject().put("quantity", quantity.toString()).put("recordedAtMillis", System.currentTimeMillis().toString()))
        val captured = dao.capturePrimaryCatalog(scope.datasetId, scope.liveEpoch, member.uid, operationId,
            "create-product", operationId, fields, primaryCatalogCustomChanges(draft, operationId))
        val intent = SecondaryStockIntent.Opening(operationId, operationId, canonicalLiveJson(captured),
            cost.takeIf { member.role == ShopRole.Admin })
        captureSecondaryStockRequestInternal(scope, status, device, member, intent, inputDigest, sessionCurrent)
    }

    internal suspend fun recoverSecondaryCatalogOpening(operationId: String, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, catalog: CatalogDraft, openingPieces: String, priceRupees: String, allowSimilar: Boolean,
        locationIds: Set<String>, buyingPriceRupees: String, sessionCurrent: () -> Boolean): SecondaryStockRequestRow? = activeTransaction {
        val row = dao.secondaryStockRequest(operationId) ?: return@activeTransaction null
        val verified = requireOutgoingStockRequest(operationId, row.scope(), device, member, sessionCurrent)
        check(verified.kind == "opening" && verified.localInputSha256 ==
            secondaryOpeningInputDigest(catalog, openingPieces, priceRupees, buyingPriceRupees, allowSimilar, locationIds))
        verified
    }

    internal suspend fun secondaryStockRequest(requestId: String): SecondaryStockRequestRow? =
        activeTransaction { dao.secondaryStockRequest(requestId) }
    internal fun observePrimaryStockNotice(requestId: String, actorUid: String) = dao.observePrimaryStockNotice(requestId, actorUid)

    internal suspend fun pendingActorSecondaryStockRequests(direction: String, scope: PrimaryCheckoutScope,
        epoch: Long, installationId: String, actorUid: String, limit: Int = 20): List<SecondaryStockRequestRow> = activeTransaction {
        require(direction in setOf("outgoing", "incoming") && limit in 1..20)
        check(dao.datasetId() == scope.datasetId)
        dao.pendingActorSecondaryStockRequests(direction, actorUid, installationId, scope.datasetId, scope.liveEpoch,
            epoch, scope.checkoutFence, limit).also { rows -> check(rows.all { it.scope() == scope }) }
    }

    private suspend fun requireOutgoingStockRequest(requestId: String, scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryStockRequestRow {
        check(sessionCurrent() && dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null)
        val row = requireNotNull(dao.secondaryStockRequest(requestId))
        check(row.direction == "outgoing" && row.scope() == scope && row.actorUid == member.uid && row.requesterUid == member.uid &&
            row.installationId == device.publicIdentity.installationId && row.originInstallationId == row.installationId &&
            row.executionPayloadSha256 == null && secondaryPayloadHash(row.payload) == row.payloadSha256)
        val intent = SecondaryStockIntent.read(row.payload)
        check(intent.operationId == row.requestId && intent.productId == row.productId && intent.kind == row.kind && canCaptureStockIntent(member, intent))
        if (intent is SecondaryStockIntent.Opening) check(row.localInputSha256 != null &&
            intent.catalog.datasetId == row.datasetId && intent.catalog.epoch == row.liveEpoch && intent.catalog.actorUid == row.actorUid)
        return row
    }

    /** Mark attempted before sending; a restart replays the exact original bytes. */
    internal suspend fun submitSecondaryStockRequest(requestId: String, client: SecondaryStockRequestClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryStockRequestRow {
        require(client.actorUid == member.uid)
        val sending = activeTransaction {
            val row = requireOutgoingStockRequest(requestId, client.scope, device, member, sessionCurrent)
            if (row.state == "unsent") row.copy(state = "submit-pending").also {
                dao.updateSecondaryStockRequest(it); advanceRevision()
            } else row
        }
        if (sending.state != "submit-pending") return sending
        val reply = client.submitExact(device, sending.authorityEpoch, requestId, sending.kind, sending.payload)
        return settleSecondaryStockReply(requestId, reply, client, device, member, sessionCurrent)
    }

    internal suspend fun refreshSecondaryStockRequest(requestId: String, client: SecondaryStockRequestClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryStockRequestRow {
        require(client.actorUid == member.uid)
        val row = activeTransaction { requireOutgoingStockRequest(requestId, client.scope, device, member, sessionCurrent) }
        if (row.state in setOf("unsent", "submit-pending")) return submitSecondaryStockRequest(requestId, client, device, member, sessionCurrent)
        if (row.state in setOf("cancelled", "rejected", "confirmed")) return row
        return settleSecondaryStockReply(requestId, client.status(device, row.summary()), client, device, member, sessionCurrent)
    }

    internal suspend fun cancelUnsentSecondaryStockRequest(requestId: String, scope: PrimaryCheckoutScope,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryStockRequestRow = activeTransaction {
        val row = requireOutgoingStockRequest(requestId, scope, device, member, sessionCurrent)
        if (row.state == "cancelled") return@activeTransaction row
        check(row.state == "unsent")
        if (!sessionCurrent()) throw CancellationException("Secondary stock request session changed")
        row.copy(state = "cancelled").also { dao.updateSecondaryStockRequest(it); advanceRevision() }
    }

    internal suspend fun cancelSecondaryStockRequest(requestId: String, client: SecondaryStockRequestClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryStockRequestRow {
        require(client.actorUid == member.uid)
        val row = activeTransaction {
            val current = requireOutgoingStockRequest(requestId, client.scope, device, member, sessionCurrent)
            if (current.state == "unsent") current.copy(state = "cancelled").also {
                if (!sessionCurrent()) throw CancellationException("Secondary stock request session changed")
                dao.updateSecondaryStockRequest(it); advanceRevision()
            } else current
        }
        if (row.state == "cancelled") return row
        check(row.state == "pending")
        return settleSecondaryStockReply(requestId, client.cancel(device, row.summary()), client, device, member, sessionCurrent)
    }

    /** Confirmation is durable evidence only. A separate current stock feed
     * owns follower quantities, so delayed confirmation cannot overwrite them. */
    private suspend fun settleSecondaryStockReply(requestId: String, reply: SecondaryStockReply, client: SecondaryStockRequestClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryStockRequestRow = activeTransaction {
        val row = requireOutgoingStockRequest(requestId, client.scope, device, member, sessionCurrent)
        val result = reply.summary
        check(result.requestId == row.requestId && result.kind == row.kind && result.authorityEpoch == row.authorityEpoch &&
            result.payloadSha256 == row.payloadSha256 && reply.rawPayload == null && reply.executionPayloadSha256 == null)
        val confirmation = reply.confirmation
        check((result.state == "confirmed") == (confirmation != null) && (confirmation == null || confirmation.operationId == row.requestId))
        if (row.state in setOf("cancelled", "rejected", "confirmed")) {
            check(result.state == row.state || result.state in setOf("pending", "claimed"))
            if (result.state == row.state) check(row.rejectionReason == result.rejectionReason &&
                row.confirmationSha256 == confirmation?.payloadSha256 && row.confirmationSequence == confirmation?.sequence)
            return@activeTransaction row
        }
        if (row.state == "claimed" && result.state == "pending") return@activeTransaction row
        check(row.state in setOf("submit-pending", "pending", "claimed") && (row.state != "claimed" || result.state != "cancelled"))
        val next = row.copy(state = result.state, rejectionReason = result.rejectionReason,
            confirmationSha256 = confirmation?.payloadSha256, confirmationSequence = confirmation?.sequence)
        if (!sessionCurrent()) throw CancellationException("Secondary stock request session changed")
        if (next != row) { dao.updateSecondaryStockRequest(next); advanceRevision() }
        next
    }

    /**
     * Freeze the exact origin cart before any network call. A response loss
     * never creates a new request or lets this phone independently sell it.
     */
    internal suspend fun captureSecondaryCheckoutRequest(scope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, requestId: String, cartId: String,
        expectedVersion: Long, cashReceived: String, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow = activeTransaction {
        scope.validate()
        check(sessionCurrent() && member.allows(ShopPermission.Checkout) && dao.datasetId() == scope.datasetId)
        check(dao.primaryAuthority() == null && status.state == "active" &&
            status.primaryInstallationId != null && status.primaryInstallationId != device.publicIdentity.installationId)
        val epoch = requireNotNull(status.authorityEpoch).also { require(it > 0) }
        requireStableId(requestId)
        val cart = requireNotNull(dao.cart(cartId))
        check(cart.editVersion == expectedVersion && cart.originDeviceId == dao.localOriginDeviceId())
        check(dao.saleForCart(cartId) == null)
        val cash = parseWhole(context, cashReceived, ProductField.CashReceived)
        val snapshot = SecondaryCheckoutCart(cartId, cart.number, cart.editVersion, cart.originDeviceId, cart.originLabel,
            cart.customer, cart.customerPhone, cart.customerAddress, cash,
            dao.checkoutCartLines(cartId).map { SecondaryCheckoutLine(it.productId, it.quantity, it.quotedPriceRupees) },
            dao.draftNumber(cartId)?.let { SecondaryDraftDisplay(it.day, requireNotNull(it.ordinal)) })
        val payload = snapshot.payload()
        val next = SecondaryCheckoutRequestRow(requestId, cartId, "outgoing", scope.projectId, scope.shopId,
            scope.datasetId, scope.liveEpoch, scope.checkoutFence, epoch, device.publicIdentity.installationId,
            member.uid, member.uid, device.publicIdentity.installationId, payload, secondaryPayloadHash(payload), "unsent")
        val previous = dao.secondaryCheckoutRequest(requestId)
        if (previous != null) {
            check(previous.copy(state = "unsent", rejectionReason = null, receiptSha256 = null, receiptPayload = null, receiptProjectionJson = null, terminalProofJson = null) == next)
            return@activeTransaction previous
        }
        check(!dao.hasFrozenSecondaryCart(cartId)) { "secondary-checkout-pending" }
        if (!sessionCurrent()) throw CancellationException("Secondary request session changed")
        dao.insertSecondaryCheckoutRequest(next)
        advanceRevision()
        next
    }

    internal suspend fun secondaryCheckoutRequest(requestId: String): SecondaryCheckoutRequestRow? =
        activeTransaction { dao.secondaryCheckoutRequest(requestId) }

    internal suspend fun pendingSecondaryCheckoutRequests(direction: String, limit: Int = 20): List<SecondaryCheckoutRequestRow> =
        activeTransaction {
            require(direction in setOf("outgoing", "incoming") && limit in 1..100)
            dao.pendingSecondaryCheckoutRequests(direction, limit)
        }

    private suspend fun requireOutgoingRequest(requestId: String, scope: PrimaryCheckoutScope,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow {
        check(sessionCurrent() && member.allows(ShopPermission.Checkout) && dao.datasetId() == scope.datasetId &&
            dao.primaryAuthority() == null)
        val row = requireNotNull(dao.secondaryCheckoutRequest(requestId))
        check(row.direction == "outgoing" && row.scope() == scope && row.actorUid == member.uid &&
            row.cashierUid == member.uid && row.installationId == device.publicIdentity.installationId &&
            row.originInstallationId == row.installationId && secondaryPayloadHash(row.payload) == row.payloadSha256)
        return row
    }

    /** Mark attempted before sending; crash/retry uses the same immutable bytes. */
    internal suspend fun submitSecondaryCheckoutRequest(requestId: String, client: SecondaryCheckoutClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow {
        require(client.actorUid == member.uid)
        val sending = activeTransaction {
            val row = requireOutgoingRequest(requestId, client.scope, device, member, sessionCurrent)
            if (row.state == "unsent") row.copy(state = "submit-pending").also {
                dao.updateSecondaryCheckoutRequest(it); advanceRevision()
            } else row
        }
        if (sending.state != "submit-pending") return sending
        val reply = client.submit(device, sending.authorityEpoch, requestId, sending.payload)
        val verified = if (reply.summary.state == "confirmed" || reply.summary.rejectionReason == "cart-already-sold")
            client.status(device, reply.summary) else reply
        return settleSecondaryCheckoutReply(requestId, verified, client, device, member, sessionCurrent)
    }

    internal suspend fun pendingHistoricalCheckoutRequests(scope: PrimaryCheckoutScope, epoch: Long,
        installation: String, member: ShopMembership) = activeTransaction {
        check(dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null)
        dao.pendingHistoricalCheckoutRequests(member.uid, installation, scope.projectId, scope.shopId,
            scope.datasetId, scope.liveEpoch, scope.checkoutFence, epoch)
    }

    internal suspend fun pendingHistoricalStockRequests(scope: PrimaryCheckoutScope, epoch: Long,
        installation: String, member: ShopMembership) = activeTransaction {
        check(dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null)
        dao.pendingHistoricalStockRequests(member.uid, installation, scope.projectId, scope.shopId,
            scope.datasetId, scope.liveEpoch, scope.checkoutFence, epoch)
    }

    /** Old-epoch intent cannot be resubmitted or executed under the new writer.
     * Only exact origin status or signed non-admission proof may settle it. */
    internal suspend fun recoverHistoricalCheckoutRequest(requestId: String, epoch: Long, client: SecondaryCheckoutClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, current: () -> Boolean, drainingCurrent: Boolean = false): SecondaryCheckoutRequestRow {
        require(client.actorUid == member.uid)
        val row = activeTransaction { requireOutgoingRequest(requestId, client.scope, device, member, current) }
        check(row.authorityEpoch < epoch || drainingCurrent && row.authorityEpoch == epoch)
        if (row.state == "unsent") return cancelUnsentSecondaryCheckoutRequest(requestId, client.scope, device, member, current)
        if (row.state in setOf("cancelled", "rejected", "confirmed", "applied", "terminal-closed")) return row
        val reply = client.historicalStatus(device, row.summary(), row.payload.takeIf { row.state == "submit-pending" })
        return settleSecondaryCheckoutReply(requestId, reply, client, device, member, current)
    }

    internal suspend fun recoverHistoricalStockRequest(requestId: String, epoch: Long, client: SecondaryStockRequestClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, current: () -> Boolean, drainingCurrent: Boolean = false): SecondaryStockRequestRow {
        require(client.actorUid == member.uid)
        val row = activeTransaction { requireOutgoingStockRequest(requestId, client.scope, device, member, current) }
        check(row.authorityEpoch < epoch || drainingCurrent && row.authorityEpoch == epoch)
        if (row.state == "unsent") return cancelUnsentSecondaryStockRequest(requestId, client.scope, device, member, current)
        if (row.state in setOf("cancelled", "rejected", "confirmed")) return row
        val reply = client.historicalStatus(device, row.summary(), row.payload.takeIf { row.state == "submit-pending" })
        return settleSecondaryStockReply(requestId, reply, client, device, member, current)
    }

    internal suspend fun refreshSecondaryCheckoutRequest(requestId: String, client: SecondaryCheckoutClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow {
        require(client.actorUid == member.uid)
        val row = activeTransaction { requireOutgoingRequest(requestId, client.scope, device, member, sessionCurrent) }
        if (row.state in setOf("unsent", "submit-pending")) return submitSecondaryCheckoutRequest(requestId, client, device, member, sessionCurrent)
        if (row.state in setOf("cancelled", "rejected", "confirmed", "applied", "terminal-closed")) return row
        return settleSecondaryCheckoutReply(requestId, client.status(device, row.summary()), client, device, member, sessionCurrent)
    }

    internal suspend fun cancelUnsentSecondaryCheckoutRequest(requestId: String, scope: PrimaryCheckoutScope,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow = activeTransaction {
        val row = requireOutgoingRequest(requestId, scope, device, member, sessionCurrent)
        check(row.state == "unsent")
        if (!sessionCurrent()) throw CancellationException("Secondary request session changed")
        row.copy(state = "cancelled").also { dao.updateSecondaryCheckoutRequest(it); advanceRevision() }
    }

    internal suspend fun cancelSecondaryCheckoutRequest(requestId: String, client: SecondaryCheckoutClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow {
        require(client.actorUid == member.uid)
        val row = activeTransaction { requireOutgoingRequest(requestId, client.scope, device, member, sessionCurrent) }
        if (row.state == "unsent") return cancelUnsentSecondaryCheckoutRequest(requestId, client.scope, device, member, sessionCurrent)
        if (row.state == "cancelled") return row
        check(row.state in setOf("submit-pending", "pending"))
        return settleSecondaryCheckoutReply(requestId, client.cancel(device, row.summary()), client, device, member, sessionCurrent)
    }

    /** Never downgrade a terminal verified outcome because an earlier reply arrives late. */
    private suspend fun settleSecondaryCheckoutReply(requestId: String, reply: SecondaryCheckoutReply,
        client: SecondaryCheckoutClient, device: PrimaryCheckoutDeviceSigner, member: ShopMembership,
        sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow = activeTransaction {
        val row = requireOutgoingRequest(requestId, client.scope, device, member, sessionCurrent)
        val result = reply.summary
        check(result.requestId == row.requestId && result.cartId == row.cartId && result.authorityEpoch == row.authorityEpoch &&
            result.payloadSha256 == row.payloadSha256)
        if (row.state in setOf("cancelled", "rejected", "confirmed", "applied", "terminal-closed")) {
            check(result.state == row.state || result.state in setOf("pending", "claimed") ||
                row.state == "applied" && result.state == "confirmed" ||
                row.state == "terminal-closed" && result.state == "rejected" && result.rejectionReason == "cart-already-sold")
            if (result.state == "confirmed") check(row.receiptSha256 == result.receiptSha256)
            if (row.terminalProofJson != null && result.state == "rejected") check(result.rejectionReason == "cart-already-sold" &&
                SecondarySoldTerminal.read(JSONObject(row.terminalProofJson), row.cartId) ==
                SecondarySoldTerminal.read(JSONObject(requireNotNull(reply.terminalProofJson)), row.cartId))
            return@activeTransaction row
        }
        if (row.state == "claimed" && result.state == "pending") return@activeTransaction row
        check(row.state in setOf("submit-pending", "pending", "claimed"))
        check(row.state != "claimed" || result.state != "cancelled")
        val receipt = reply.receiptPayload
        if (result.state == "confirmed") {
            check(receipt != null && secondaryPayloadHash(receipt) == result.receiptSha256)
            checkSecondaryReceiptSnapshot(row, receipt)
            SecondaryReceiptProjection.read(JSONObject(requireNotNull(reply.receiptProjectionJson)), row.scope(), row.authorityEpoch, receipt)
        } else check(receipt == null && reply.receiptProjectionJson == null)
        val terminal = reply.terminalProofJson
        if (result.rejectionReason == "cart-already-sold")
            SecondarySoldTerminal.read(JSONObject(requireNotNull(terminal)), row.cartId)
        else check(terminal == null)
        val next = row.copy(state = result.state, rejectionReason = result.rejectionReason,
            receiptSha256 = result.receiptSha256, receiptPayload = receipt, receiptProjectionJson = reply.receiptProjectionJson,
            terminalProofJson = terminal)
        if (!sessionCurrent()) throw CancellationException("Secondary request session changed")
        if (next != row) { dao.updateSecondaryCheckoutRequest(next); advanceRevision() }
        next
    }

    /** The verified receipt must keep the original immutable cashier/cart quote.
     * The receipt is not yet applied to stock; Phase 4D projects it exactly once. */
    private fun checkSecondaryReceiptSnapshot(row: SecondaryCheckoutRequestRow, receipt: String) {
        val cart = SecondaryCheckoutCart.read(row.payload)
        val sale = JSONObject(receipt)
        check(sale.getString("cashierUid") == row.cashierUid && sale.getString("saleId") == cart.cartId &&
            sale.getString("cartId") == cart.cartId && sale.getString("cartNumber") == cart.cartNumber.toString() &&
            sale.getString("originDeviceId") == cart.originDeviceId && sale.getString("originLabel") == cart.originLabel &&
            sale.getString("customer") == cart.customer && sale.optString("customerPhone", "") == cart.customerPhone &&
            sale.getString("cashRupees") == cart.cashRupees.toString())
        val expected = sale.getJSONObject("secondaryRequest")
        check(expected.getString("requestId") == row.requestId && expected.getString("payloadSha256") == row.payloadSha256)
        check(canonicalLiveJson(sale.opt("draftDisplay")) == canonicalLiveJson(cart.draftDisplay?.json()))
        val lines = sale.getJSONArray("lines")
        check(lines.length() == cart.lines.size)
        val byProduct = (0 until lines.length()).associate { index ->
            val line = lines.getJSONObject(index); line.getString("productId") to line
        }
        check(byProduct.size == cart.lines.size && cart.lines.all { line ->
            val actual = byProduct[line.productId]
            actual?.getString("quantity") == line.quantity.toString() &&
                actual.getString("quotedPriceRupees") == line.quotedPriceRupees.toString()
        })
    }

    /** Close an already-sold origin draft only after verified server
     * terminal evidence, without adopting another seller's receipt or stock. */
    internal suspend fun closeSecondaryAlreadySoldCart(requestId: String, scope: PrimaryCheckoutScope,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow =
        activeTransaction {
            val row = requireOutgoingRequest(requestId, scope, device, member, sessionCurrent)
            check(row.state in setOf("rejected", "terminal-closed") && row.rejectionReason == "cart-already-sold" &&
                row.receiptPayload == null && row.receiptSha256 == null && row.receiptProjectionJson == null)
            SecondarySoldTerminal.read(JSONObject(requireNotNull(row.terminalProofJson)), row.cartId)
            if (row.state == "terminal-closed") return@activeTransaction row
            val snapshot = SecondaryCheckoutCart.read(row.payload)
            val cart = dao.cart(row.cartId)
            check(cart == null || (cart.originDeviceId == snapshot.originDeviceId && cart.number == snapshot.cartNumber &&
                cart.editVersion == snapshot.editVersion))
            dao.deleteCart(row.cartId)
            dao.markLiveCartTerminal(row.cartId, Math.addExact(requireNotNull(dao.state()).revision, 1))
            val closed = row.copy(state = "terminal-closed")
            dao.updateSecondaryCheckoutRequest(closed)
            advanceRevision()
            if (!sessionCurrent()) throw CancellationException("Secondary terminal session changed")
            closed
        }

    /** The original cashier explicitly reviewed the unknown outcome and
     * chooses to close this draft WITHOUT a receipt or a stock change.
     * Server's unknown terminal pointer remains immutable. */
    internal suspend fun closeLostReviewedSecondaryCart(requestId: String, scope: PrimaryCheckoutScope,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, reply: SecondaryCheckoutReply,
        current: () -> Boolean): SecondaryCheckoutRequestRow = activeTransaction {
        check(current() && member.allows(ShopPermission.Checkout) && dao.datasetId() == scope.datasetId)
        val row = requireNotNull(dao.secondaryCheckoutRequest(requestId))
        check(row.scope() == scope && row.direction == "outgoing" && row.actorUid == member.uid &&
            row.cashierUid == member.uid && row.installationId == device.publicIdentity.installationId &&
            row.originInstallationId == row.installationId && secondaryPayloadHash(row.payload) == row.payloadSha256 &&
            row.state in setOf("rejected", "terminal-closed") && row.rejectionReason == "primary-lost-review")
        val result = reply.summary
        check(result.requestId == row.requestId && result.cartId == row.cartId && result.authorityEpoch == row.authorityEpoch &&
            result.payloadSha256 == row.payloadSha256 && result.state == "rejected" && result.rejectionReason == "primary-lost-review" &&
            reply.receiptPayload == null && reply.receiptProjectionJson == null && reply.terminalProofJson == null)
        if (row.state == "terminal-closed") return@activeTransaction row
        check(dao.saleForCart(row.cartId) == null)
        val snapshot = SecondaryCheckoutCart.read(row.payload)
        dao.cart(row.cartId)?.let { check(it.originDeviceId == snapshot.originDeviceId && it.number == snapshot.cartNumber &&
            it.editVersion == snapshot.editVersion) }
        dao.deleteCart(row.cartId)
        dao.markLiveCartTerminal(row.cartId, Math.addExact(requireNotNull(dao.state()).revision, 1))
        val closed = row.copy(state = "terminal-closed")
        dao.updateSecondaryCheckoutRequest(closed)
        if (!current()) throw CancellationException("Lost review session changed")
        advanceRevision()
        closed
    }

    /** Store the verified receipt and current stock head in one secondary
     * transaction. Never debit the receipt's quantity from a cached balance. */
    internal suspend fun applyConfirmedSecondaryReceipt(requestId: String, scope: PrimaryCheckoutScope,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, verifiedFollowerEpoch: Long? = null,
        sessionCurrent: () -> Boolean): Sale =
        activeTransaction {
            val row = requireOutgoingRequest(requestId, scope, device, member, sessionCurrent)
            check(row.state in setOf("confirmed", "applied"))
            val receipt = requireNotNull(row.receiptPayload)
            check(secondaryPayloadHash(receipt) == row.receiptSha256)
            checkSecondaryReceiptSnapshot(row, receipt)
            val projection = SecondaryReceiptProjection.read(JSONObject(requireNotNull(row.receiptProjectionJson)),
                scope, row.authorityEpoch, receipt)
            val body = JSONObject(receipt)
            val snapshot = SecondaryCheckoutCart.read(row.payload)
            fun JSONObject.amount(key: String): Long = (get(key) as String).also {
                require(it.matches(Regex("0|[1-9][0-9]*")))
            }.toLong()
            check(body.get("schemaVersion") == 1 && body.getString("kind") == "sale")
            val items = body.getJSONArray("lines")
            val lines = (0 until items.length()).map { index ->
                val line = items.getJSONObject(index)
                val id = line.getString("productId")
                val local = requireNotNull(dao.product(id))
                check(local.sku == line.getString("sku"))
                val quantity = line.amount("quantity")
                val before = line.amount("previousBalance")
                val after = line.amount("resultingBalance")
                check(quantity > 0 && before >= quantity && after == before - quantity &&
                    line.get("movement") == (-quantity).toString())
                SaleLineRow(row.cartId, id, local.sku, line.getString("title"), line.getString("category"),
                    line.getString("description"), line.getString("fitment"), quantity,
                    line.amount("quotedPriceRupees"), before, after, -quantity)
            }
            val total = lines.fold(0L) { sum, line -> Math.addExact(sum, Math.multiplyExact(line.quantity, line.quotedPriceRupees)) }
            val cash = body.amount("cashRupees")
            check(total == body.amount("totalRupees") && cash >= total && cash - total == body.amount("changeRupees"))
            val prior = dao.saleForCart(row.cartId)
            if (row.state == "applied") {
                check(prior != null && prior.id == row.cartId && prior.cashierUid == row.cashierUid &&
                    dao.receiptLines(prior.id).sortedBy { it.productId } == lines.sortedBy { it.productId })
                if (!sessionCurrent()) throw CancellationException("Secondary receipt session changed")
                return@activeTransaction prior.displaySale(dao.receiptLines(prior.id))
            }
            check(prior == null)
            val cart = dao.cart(row.cartId)
            check(cart == null || (cart.originDeviceId == snapshot.originDeviceId && cart.number == snapshot.cartNumber &&
                cart.editVersion == snapshot.editVersion))
            check(!dao.hasOtherOriginCartNumber(snapshot.originDeviceId, snapshot.cartNumber, snapshot.cartId))
            snapshot.draftDisplay?.let {
                val display = DraftNumberRow(row.cartId, snapshot.originDeviceId, it.day, it.ordinal)
                val current = dao.draftNumber(row.cartId)
                check(!dao.hasOtherDraftDisplay(display.origin, display.day, it.ordinal, display.cartId))
                if (current == null) check(dao.importDraftNumber(display) != -1L) else check(current == display)
            }
            val state = requireNotNull(dao.state())
            val sale = SaleRow(row.cartId, row.cartId, snapshot.cartNumber, snapshot.customer, body.amount("recordedAt"),
                Math.addExact(state.revision, 1), total, cash, cash - total, snapshot.originDeviceId, snapshot.originLabel,
                snapshot.customerPhone, row.cashierUid, row.authorityEpoch, projection.sequence)
            dao.insertSale(sale)
            dao.insertSaleLines(lines)
            val projected = if (verifiedFollowerEpoch == null) applyPrimaryStockHeads(scope, row.authorityEpoch, projection.heads)
            else {
                check(verifiedFollowerEpoch > row.authorityEpoch)
                dao.primaryStockProjectionCursor()?.let { check(it.scope() == scope && it.authorityEpoch == verifiedFollowerEpoch) }
                dao.primaryStockSnapshotProgress()?.let { check(it.scope() == scope && it.authorityEpoch == verifiedFollowerEpoch) }
                // A receipt from a retired epoch preserves its original sale,
                // but the rebound absolute projection alone owns today's stock.
                emptyMap()
            }
            recordCompletedContact(sale, snapshot.customerAddress, row.cashierUid)
            dao.deleteCart(row.cartId)
            dao.markLiveCartTerminal(row.cartId, sale.revision)
            dao.updateSecondaryCheckoutRequest(row.copy(state = "applied"))
            reduceOverstockedCarts(projected, primary = true)
            advanceRevision()
            if (!sessionCurrent()) throw CancellationException("Secondary receipt session changed")
            sale.displaySale(lines)
        }

    /** Current absolute balances may be ahead of the returned operation
     * cursor. Never let a delayed page or receipt overwrite a newer head.
     * Deleted products retain their physical stock (restore may re-enable
     * them); archived products must have zero stock. Caller owns transaction. */
    private suspend fun applyPrimaryStockHeads(scope: PrimaryCheckoutScope, epoch: Long,
        heads: List<PrimaryStockProjection>): Map<String, Long> {
        require(heads.size <= 200 && heads.map { it.productId }.distinct().size == heads.size)
        if (heads.isEmpty()) return emptyMap()
        val ids = heads.map { it.productId }
        val products = dao.checkoutProducts(ids).associateBy { it.id }
        val balances = dao.checkoutBalances(ids).associateBy { it.productId }
        val previous = dao.primaryStockProjections(ids).associateBy { it.productId }
        check(products.size == ids.size && balances.size == ids.size)
        val changed = linkedMapOf<String, Long>()
        for (head in heads) {
            check(head.scope == scope && head.authorityEpoch == epoch && head.revision > 0 && head.onHand >= 0)
            val old = previous[head.productId]
            if (old != null) {
                check(old.scope() == scope && old.authorityEpoch == epoch)
                if (old.revision > head.revision) continue
                if (old.revision == head.revision) {
                    check(old.onHand == head.onHand && old.operationId == head.operationId &&
                        balances.getValue(head.productId).quantity == old.onHand)
                    continue
                }
            }
            check(!products.getValue(head.productId).archived || head.onHand == 0L)
            dao.updateBalance(BalanceRow(head.productId, head.onHand))
            dao.putPrimaryStockProjection(PrimaryStockProjectionRow(head.productId, scope.projectId, scope.shopId,
                scope.datasetId, scope.liveEpoch, scope.checkoutFence, epoch, head.revision, head.onHand, head.operationId))
            changed[head.productId] = head.onHand
        }
        return changed
    }

    internal suspend fun requireEmptyPrimarySetup(scope: PrimaryCheckoutScope) = activeTransaction {
        scope.validate()
        check(dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null && !dao.hasNonemptyPrimaryBaseline()) {
            "setup-primary-baseline-not-empty"
        }
    }

    /** Unlike portable restore validation, a server-authorized follower
     * proves stock with complete current heads, not hidden sales history. */
    internal suspend fun requirePrimarySetupStock(scope: PrimaryCheckoutScope, epoch: Long, sequence: Long) = activeTransaction {
        scope.validate()
        check(dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null && epoch > 0L && sequence >= 0L)
        val progress = requireNotNull(dao.primaryStockSnapshotProgress())
        val cursor = requireNotNull(dao.primaryStockProjectionCursor())
        check(progress.finished && progress.scope() == scope && progress.authorityEpoch == epoch &&
            progress.snapshotSequence <= sequence && cursor.scope() == scope && cursor.authorityEpoch == epoch &&
            cursor.sequence == sequence)
        check(!dao.incompletePrimarySetupStock(scope.projectId, scope.shopId, scope.datasetId, scope.liveEpoch,
            scope.checkoutFence, epoch, sequence)) { "setup-primary-stock-incomplete" }
    }

    /** A verified new selected epoch retains the same global stock sequence.
     * Re-fence only our read-only projection, not receipts or shared quantities.
     * Incomplete old snapshots restart without deleting business data. */
    internal suspend fun rebindPrimaryFollower(scope: PrimaryCheckoutScope, status: PrimaryAuthorityStatus,
        member: ShopMembership, current: () -> Boolean) = activeTransaction {
        scope.validate()
        check(current() && dao.primaryAuthority() == null && dao.datasetId() == scope.datasetId)
        val epoch = requireNotNull(status.authorityEpoch)
        val confirmed = requireNotNull(status.lastConfirmedSequence)
        check(epoch > 0 && confirmed >= 0 && (status.state in setOf("active", "draining") || status.state == "preparing" && epoch > 1))
        val snapshot = dao.primaryStockSnapshotProgress()
        val cursor = dao.primaryStockProjectionCursor()
        val history = dao.primaryHistoryCursor()
        snapshot?.let { check(it.scope() == scope && it.authorityEpoch <= epoch && it.snapshotSequence <= confirmed) }
        cursor?.let { check(it.scope() == scope && it.authorityEpoch <= epoch && it.sequence <= confirmed) }
        history?.let { check(it.scope() == scope && it.authorityEpoch <= epoch && it.sequence <= confirmed) }
        val previous = snapshot?.authorityEpoch ?: cursor?.authorityEpoch
        if (previous != null) {
            check(cursor == null || cursor.authorityEpoch == previous)
            if (previous < epoch) {
                check(!dao.invalidPrimaryProjectionFence(scope.projectId, scope.shopId, scope.datasetId, scope.liveEpoch,
                    scope.checkoutFence, previous, confirmed))
                val complete = snapshot?.finished == true && cursor != null &&
                    snapshot.snapshotSequence <= cursor.sequence &&
                    !dao.incompletePrimarySetupStock(scope.projectId, scope.shopId, scope.datasetId, scope.liveEpoch,
                        scope.checkoutFence, previous, confirmed)
                if (complete) {
                    dao.rebindPrimaryProjectionEpoch(previous, epoch)
                    dao.putPrimaryStockSnapshotProgress(requireNotNull(snapshot).copy(authorityEpoch = epoch))
                    dao.putPrimaryStockProjectionCursor(requireNotNull(cursor).copy(authorityEpoch = epoch))
                } else {
                    dao.clearPrimaryProjectionHeads()
                    dao.clearPrimaryProjectionCursor()
                    dao.clearPrimarySnapshotProgress()
                }
            }
        } else {
            // A receipt may have installed a verified head before the first
            // complete snapshot. On replacement, restart only the read-only
            // projection, preserving local business balances and receipts.
            check(!dao.invalidPrimaryProjectionScope(scope.projectId, scope.shopId, scope.datasetId, scope.liveEpoch,
                scope.checkoutFence, epoch, confirmed))
            if (dao.hasOlderPrimaryProjectionHeads(epoch)) {
                dao.clearPrimaryProjectionHeads()
                advanceRevision()
            }
        }
        if (history != null && history.authorityEpoch < epoch) {
            if (history.audienceKey == primaryHistoryAudience(member))
                dao.putPrimaryHistoryCursor(history.copy(authorityEpoch = epoch))
            else dao.clearPrimaryHistoryCursor()
        }
        if (!current()) throw CancellationException("Primary follower rebind session changed")
        if (previous != null && previous < epoch || history != null && history.authorityEpoch < epoch) advanceRevision()
    }

    internal suspend fun primaryStockSnapshotProgress(scope: PrimaryCheckoutScope, epoch: Long): PrimaryStockSnapshotProgressRow? =
        activeTransaction {
            scope.validate(); require(epoch > 0)
            check(dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null)
            dao.primaryStockSnapshotProgress()?.also { check(it.scope() == scope && it.authorityEpoch == epoch) }
        }

    /** Commit one stable-ID snapshot page with progress, and establish the
     * incremental cursor only with the final page. A partial snapshot cannot
     * skip unseen products by switching directly to incremental sync. */
    internal suspend fun applyPrimaryStockSnapshotPage(page: PrimaryStockSnapshotPage,
        sessionCurrent: () -> Boolean): PrimaryStockSnapshotProgressRow = activeTransaction {
        val scope = page.scope
        scope.validate(); require(page.authorityEpoch > 0)
        check(sessionCurrent() && dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null)
        val cursor = dao.primaryStockProjectionCursor()
        val progress = dao.primaryStockSnapshotProgress()
        if (progress != null) {
            check(progress.scope() == scope && progress.authorityEpoch == page.authorityEpoch &&
                progress.snapshotSequence == page.snapshotSequence)
            if (progress.finished) {
                check(cursor != null && cursor.scope() == scope && cursor.authorityEpoch == page.authorityEpoch &&
                    cursor.sequence >= page.snapshotSequence)
                return@activeTransaction progress
            }
            if (page.afterProductId != progress.lastProductId) {
                if (page.nextProductId != null && progress.lastProductId != null &&
                    page.nextProductId <= progress.lastProductId) return@activeTransaction progress
                error("snapshot-page-gap")
            }
        } else {
            check(page.afterProductId == null && page.snapshotSequence == page.lastConfirmedSequence)
        }
        check(cursor == null || (cursor.scope() == scope && cursor.authorityEpoch == page.authorityEpoch &&
            cursor.sequence == 0L))
        check(page.snapshotSequence in 0..page.lastConfirmedSequence && page.heads.size <= 200 &&
            page.heads.all { it.revision <= page.lastConfirmedSequence })
        var previous = page.afterProductId
        for (head in page.heads) {
            check(previous?.let { head.productId > it } ?: true)
            previous = head.productId
        }
        check(page.nextProductId == previous && (page.done || page.heads.isNotEmpty()))
        val changed = applyPrimaryStockHeads(scope, page.authorityEpoch, page.heads)
        val next = PrimaryStockSnapshotProgressRow(projectId = scope.projectId, shopId = scope.shopId,
            datasetId = scope.datasetId, liveEpoch = scope.liveEpoch, checkoutFence = scope.checkoutFence,
            authorityEpoch = page.authorityEpoch, snapshotSequence = page.snapshotSequence,
            lastProductId = page.nextProductId, finished = page.done)
        dao.putPrimaryStockSnapshotProgress(next)
        if (page.done) dao.putPrimaryStockProjectionCursor(PrimaryStockProjectionCursorRow(projectId = scope.projectId,
            shopId = scope.shopId, datasetId = scope.datasetId, liveEpoch = scope.liveEpoch,
            checkoutFence = scope.checkoutFence, authorityEpoch = page.authorityEpoch, sequence = page.snapshotSequence))
        reduceOverstockedCarts(changed, primary = true)
        advanceRevision()
        if (!sessionCurrent()) throw CancellationException("Primary snapshot session changed")
        next
    }

    internal suspend fun primaryProjectionSequence(scope: PrimaryCheckoutScope, epoch: Long): Long = activeTransaction {
        scope.validate(); require(epoch in 1..9_007_199_254_740_991L)
        check(dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null)
        dao.primaryStockSnapshotProgress()?.let { check(it.finished && it.scope() == scope && it.authorityEpoch == epoch) { "snapshot-incomplete" } }
        val cursor = dao.primaryStockProjectionCursor() ?: return@activeTransaction 0L
        check(cursor.scope() == scope && cursor.authorityEpoch == epoch)
        cursor.sequence
    }

    /** Follower-only. A missing catalog product, changed session or invalid
     * head rolls back the entire page and cursor together. Re-fetch a page if
     * there is a gap/overlap; an older fully applied page is a no-op. */
    internal suspend fun applyPrimaryProjectionPage(page: PrimaryProjectionPage, sessionCurrent: () -> Boolean): Long =
        activeTransaction {
            val scope = page.scope
            check(sessionCurrent() && dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null)
            dao.primaryStockSnapshotProgress()?.let { check(it.finished && it.scope() == scope && it.authorityEpoch == page.authorityEpoch) { "snapshot-incomplete" } }
            val cursor = dao.primaryStockProjectionCursor()
            if (cursor != null) check(cursor.scope() == scope && cursor.authorityEpoch == page.authorityEpoch)
            val current = cursor?.sequence ?: 0L
            if (page.nextSequence <= current) return@activeTransaction current
            check(page.afterSequence == current && page.nextSequence > current && page.nextSequence <= page.lastConfirmedSequence)
            check(page.events.size.toLong() == page.nextSequence - page.afterSequence && page.events.size <= 20)
            val lastByProduct = linkedMapOf<String, com.nadim.bikepart.sync.PrimaryProjectionEvent>()
            page.events.forEachIndexed { index, event ->
                check(event.sequence == page.afterSequence + index + 1 && event.productIds.size in 1..200)
                event.productIds.forEach { lastByProduct[it] = event }
            }
            check(page.heads.map { it.productId }.toSet() == lastByProduct.keys && lastByProduct.size <= 200)
            page.heads.forEach { head ->
                val event = lastByProduct.getValue(head.productId)
                check(head.revision in event.sequence..page.lastConfirmedSequence &&
                    (head.revision > event.sequence || head.operationId == event.operationId))
            }
            val changed = applyPrimaryStockHeads(scope, page.authorityEpoch, page.heads)
            dao.putPrimaryStockProjectionCursor(PrimaryStockProjectionCursorRow(projectId = scope.projectId,
                shopId = scope.shopId, datasetId = scope.datasetId, liveEpoch = scope.liveEpoch, checkoutFence = scope.checkoutFence,
                authorityEpoch = page.authorityEpoch, sequence = page.nextSequence))
            reduceOverstockedCarts(changed, primary = true)
            advanceRevision()
            if (!sessionCurrent()) throw CancellationException("Primary projection session changed")
            page.nextSequence
        }

    internal suspend fun primaryHistorySequence(scope: PrimaryCheckoutScope, epoch: Long, member: ShopMembership): Long =
        activeTransaction {
            scope.validate(); require(epoch > 0)
            check(dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null)
            val cursor = dao.primaryHistoryCursor() ?: return@activeTransaction 0L
            check(cursor.scope() == scope && cursor.authorityEpoch == epoch)
            if (cursor.audienceKey == primaryHistoryAudience(member)) cursor.sequence else 0L
        }

    /** History and its cursor commit together. It never updates a current
     * balance or buying price. A frozen origin request must settle through its
     * exact request evidence before history may import that cart. */
    internal suspend fun applyPrimaryHistoryPage(page: PrimaryHistoryPage, member: ShopMembership,
        sessionCurrent: () -> Boolean): Long = activeTransaction {
        val scope = page.scope
        scope.validate()
        val audience = primaryHistoryAudience(member)
        check(sessionCurrent() && dao.datasetId() == scope.datasetId && dao.primaryAuthority() == null &&
            page.authorityEpoch > 0 && page.audienceKey == audience)
        val cursor = dao.primaryHistoryCursor()
        if (cursor != null) check(cursor.scope() == scope && cursor.authorityEpoch == page.authorityEpoch)
        val current = cursor?.sequence?.takeIf { cursor.audienceKey == audience } ?: 0L
        if (page.nextSequence <= current && cursor?.audienceKey == audience) return@activeTransaction current
        check(page.afterSequence == current && page.nextSequence in current..page.lastConfirmedSequence &&
            page.entries.size.toLong() == page.nextSequence - current && page.entries.size <= 20)
        for ((index, event) in page.entries.withIndex()) {
            check(event.sequence == current + index + 1)
            if (event.kind == "catalog" || event.kind == "hidden") {
                check(event.payload == null && event.operationId == null && event.payloadSha256 == null)
                continue
            }
            val id = requireNotNull(event.operationId)
            val payload = requireNotNull(event.payload)
            check(secondaryPayloadHash(payload) == event.payloadSha256)
            val body = JSONObject(payload)
            check(body.get("schemaVersion") == 1 && body.getString("kind") == event.kind)
            fun JSONObject.amount(key: String): Long = (get(key) as String).also {
                require(it.matches(Regex("0|[1-9][0-9]*")))
            }.toLong()
            fun JSONObject.text(key: String): String = get(key) as String
            if (event.kind == "sale") {
                val cashier = body.text("cashierUid")
                check(member.allows(ShopPermission.ReadSales) || (cashier == member.uid && member.allows(ShopPermission.Checkout)))
                check(body.text("saleId") == id && body.text("cartId") == id)
                check(!dao.hasFrozenSecondaryCart(id)) { "primary-history-request-pending" }
                val items = body.getJSONArray("lines")
                check(items.length() in 1..200)
                val lines = (0 until items.length()).map { n ->
                    val item = items.getJSONObject(n)
                    val product = requireNotNull(dao.product(item.text("productId")))
                    val quantity = item.amount("quantity")
                    val before = item.amount("previousBalance")
                    val after = item.amount("resultingBalance")
                    check(product.sku == item.text("sku") && quantity > 0 && before >= quantity &&
                        after == before - quantity && item.text("movement") == (-quantity).toString())
                    SaleLineRow(id, product.id, product.sku, item.text("title"), item.text("category"),
                        item.text("description"), item.text("fitment"), quantity, item.amount("quotedPriceRupees"),
                        before, after, -quantity)
                }
                check(lines.map { it.productId }.distinct().size == lines.size)
                val total = lines.fold(0L) { sum, line -> Math.addExact(sum, Math.multiplyExact(line.quantity, line.quotedPriceRupees)) }
                val cash = body.amount("cashRupees")
                check(total == body.amount("totalRupees") && cash >= total && cash - total == body.amount("changeRupees"))
                val existing = dao.saleForCart(id)
                val revision = existing?.revision ?: Math.addExact(requireNotNull(dao.state()).revision, 1L)
                val origin = body.text("originDeviceId")
                val number = body.amount("cartNumber")
                check(number > 0 && UUID.fromString(origin).toString() == origin &&
                    !dao.hasOtherOriginCartNumber(origin, number, id))
                val sale = SaleRow(id, id, number, body.text("customer"), body.amount("recordedAt"), revision,
                    total, cash, cash - total, origin, body.text("originLabel"),
                    if (body.has("customerPhone")) body.text("customerPhone") else "", cashier, event.authorityEpoch, event.sequence)
                if (body.has("draftDisplay")) {
                    val display = SecondaryDraftDisplay.read(body.getJSONObject("draftDisplay"))
                    val label = DraftNumberRow(id, origin, display.day, display.ordinal)
                    val old = dao.draftNumber(id)
                    check(!dao.hasOtherDraftDisplay(origin, label.day, display.ordinal, id))
                    if (old == null) check(dao.importDraftNumber(label) != -1L) else check(old == label)
                }
                if (existing != null) {
                    check(existing == sale && dao.receiptLines(id).sortedBy { it.productId } == lines.sortedBy { it.productId })
                } else {
                    dao.cart(id)?.let { check(it.originDeviceId == origin && it.number == number) }
                    dao.insertSale(sale)
                    dao.insertSaleLines(lines)
                    dao.deleteCart(id)
                    dao.markLiveCartTerminal(id, revision)
                    advanceRevision()
                }
            } else {
                check(event.kind in setOf("arrival", "correction") && body.text("operationId") == id)
                val product = body.text("productId")
                check(dao.product(product) != null)
                val quantity = body.amount("quantity")
                val before = body.amount("before")
                val after = body.amount("after")
                val recordedAt = body.amount("recordedAt")
                if (event.kind == "arrival") {
                    check(quantity > 0 && Math.addExact(before, quantity) == after)
                    val privateCost = if (body.has("unitCostRupees")) body.amount("unitCostRupees") else null
                    check(privateCost == null || member.role == ShopRole.Admin)
                    val old = dao.arrival(id)
                    val revision = old?.revision ?: Math.addExact(requireNotNull(dao.state()).revision, 1L)
                    val row = ArrivalRow(id, product, quantity, privateCost ?: 0L, before, after, recordedAt,
                        revision, null, event.authorityEpoch, event.sequence, privateCost != null)
                    if (old == null) {
                        dao.insertArrival(row)
                        advanceRevision()
                    } else {
                        check(old.copy(unitCostRupees = row.unitCostRupees, historyCostVerified = row.historyCostVerified) == row)
                        if (privateCost != null) {
                            if (old.historyCostVerified) check(old.unitCostRupees == privateCost)
                            else check(dao.verifyHistoricalArrivalCost(id, privateCost) == 1)
                        }
                    }
                } else {
                    val kind = CorrectionKind.valueOf(body.text("correctionKind"))
                    val reason = body.text("reason")
                    val movement = Math.subtractExact(after, before)
                    check(reason.isNotBlank())
                    when (kind) {
                        CorrectionKind.PhysicalCount -> check(quantity == after)
                        CorrectionKind.Damage, CorrectionKind.Loss -> check(quantity > 0 && movement == -quantity)
                    }
                    val old = dao.correction(id)
                    val row = CorrectionRow(id, product, kind.name, quantity, reason, before, after,
                        movement.takeIf { it != 0L }, recordedAt, old?.revision ?: Math.addExact(requireNotNull(dao.state()).revision, 1L),
                        event.authorityEpoch, event.sequence)
                    if (old == null) { dao.insertCorrection(row); advanceRevision() } else check(old == row)
                }
            }
        }
        dao.putPrimaryHistoryCursor(PrimaryHistoryCursorRow(projectId = scope.projectId, shopId = scope.shopId,
            datasetId = scope.datasetId, liveEpoch = scope.liveEpoch, checkoutFence = scope.checkoutFence,
            authorityEpoch = page.authorityEpoch, audienceKey = audience, sequence = page.nextSequence))
        advanceRevision()
        if (!sessionCurrent()) throw CancellationException("Primary history session changed")
        page.nextSequence
    }

    private suspend fun requireIncomingStockClaim(requestId: String, primary: PrimaryCheckoutContext,
        authority: PrimaryLocalAuthorityRow): SecondaryStockRequestRow {
        val row = requireNotNull(dao.secondaryStockRequest(requestId))
        check(row.direction == "incoming" && row.scope() == primary.scope && row.authorityEpoch == authority.authorityEpoch &&
            row.installationId == authority.installationId && row.actorUid == primary.member.uid &&
            row.originInstallationId != authority.installationId &&
            primary.member.allows(ShopPermission.Checkout))
        val intent = SecondaryStockIntent.read(row.payload)
        requireStockExecution(row.payload, row.payloadSha256, row.executionPayloadSha256, intent)
        check(intent.operationId == row.requestId && intent.productId == row.productId && intent.kind == row.kind && row.localInputSha256 == null)
        if (intent is SecondaryStockIntent.Opening) check(intent.catalog.datasetId == row.datasetId &&
            intent.catalog.epoch == row.liveEpoch && intent.catalog.actorUid == row.requesterUid)
        return row
    }

    private fun requireStockExecution(payload: String, originalHash: String, executionHash: String?, intent: SecondaryStockIntent) {
        check(originalHash.matches(Regex("[a-f0-9]{64}")) && secondaryPayloadHash(payload) == (executionHash ?: originalHash))
        check(intent.privateUnitCost() == null)
        if (executionHash != null) check((intent is SecondaryStockIntent.Arrival || intent is SecondaryStockIntent.Opening) && executionHash != originalHash)
    }

    /** A server claim never changes stock. Persist the exact approved bytes
     * and original requester before execution; lost claim replies can reclaim. */
    internal suspend fun claimSecondaryStockRequest(request: SecondaryStockSummary, client: SecondaryStockRequestClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryStockRequestRow {
        require(client.actorUid == member.uid && member.allows(ShopPermission.Checkout))
        val primary = PrimaryCheckoutContext(client.scope, device, member, sessionCurrent)
        val previous = activeTransaction {
            val authority = requirePrimaryStockAuthority(primary, ShopPermission.Checkout, allowDraining = true)
            check(authority.authorityEpoch == request.authorityEpoch)
            dao.secondaryStockRequest(request.requestId)?.let {
                requireIncomingStockClaim(request.requestId, primary, authority).also { saved ->
                    check(saved.payloadSha256 == request.payloadSha256 && saved.kind == request.kind)
                }
            }
        }
        if (previous != null) return previous
        val claim = client.claim(device, request)
        if (claim.summary.state == "rejected" && claim.summary.rejectionReason == "permission-denied")
            throw com.nadim.bikepart.sync.PrimaryCheckoutFailure("request-permission-revoked")
        return activeTransaction {
            val authority = requirePrimaryStockAuthority(primary, ShopPermission.Checkout, allowDraining = true)
            val intent = requireNotNull(claim.intent)
            val payload = requireNotNull(claim.rawPayload)
            val origin = requireNotNull(claim.originInstallationId)
            requireStockExecution(payload, request.payloadSha256, claim.executionPayloadSha256, intent)
            if (intent is SecondaryStockIntent.Opening) check(intent.catalog.datasetId == client.scope.datasetId &&
                intent.catalog.epoch == client.scope.liveEpoch && intent.catalog.actorUid == claim.requesterUid)
            check(authority.authorityEpoch == claim.summary.authorityEpoch && origin != authority.installationId &&
                claim.summary.payloadSha256 == request.payloadSha256 && intent.kind == request.kind &&
                intent.operationId == request.requestId)
            val next = SecondaryStockRequestRow(request.requestId, intent.kind, intent.productId, "incoming", client.scope.projectId,
                client.scope.shopId, client.scope.datasetId, client.scope.liveEpoch, client.scope.checkoutFence, authority.authorityEpoch,
                authority.installationId, member.uid, requireNotNull(claim.requesterUid), origin, payload, request.payloadSha256, "claimed",
                executionPayloadSha256 = claim.executionPayloadSha256)
            dao.secondaryStockRequest(request.requestId)?.let { existing ->
                check(existing.copy(state = "claimed", rejectionReason = null, confirmationSha256 = null, confirmationSequence = null) == next)
                return@activeTransaction existing
            }
            if (!sessionCurrent()) throw CancellationException("Primary stock claim session changed")
            dao.insertSecondaryStockRequest(next)
            advanceRevision()
            next
        }
    }

    /** The selected primary is the sole stock writer. Commit the movement,
     * signed journal and request state in the same Room transaction. A stale
     * count is a durable rejection, never a restoration of already sold units. */
    internal suspend fun executeClaimedSecondaryStockRequest(requestId: String, scope: PrimaryCheckoutScope,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryStockRequestRow = activeTransaction {
        val row = requireNotNull(dao.secondaryStockRequest(requestId))
        val primary = PrimaryCheckoutContext(scope, device, member, sessionCurrent)
        val authority = requirePrimaryStockAuthority(primary, ShopPermission.Checkout, allowDraining = true)
        requireIncomingStockClaim(requestId, primary, authority)
        if (row.state != "claimed") {
            if (row.state in setOf("local-movement", "confirmed")) {
                val ledger = requireNotNull(dao.primaryLedgerOperation(requestId))
                check(ledger.payloadSha256 == row.confirmationSha256 && ledger.sequence == row.confirmationSequence &&
                    ledger.actorUid == row.actorUid && ledger.acknowledged == (row.state == "confirmed"))
            } else check(row.state in setOf("local-rejected", "rejected") && dao.primaryLedgerOperation(requestId) == null)
            return@activeTransaction row
        }
        suspend fun reject(reason: String): SecondaryStockRequestRow {
            if (!sessionCurrent()) throw CancellationException("Primary stock request session changed")
            return row.copy(state = "local-rejected", rejectionReason = reason).also {
                dao.updateSecondaryStockRequest(it); advanceRevision()
            }
        }
        check(dao.primaryLedgerOperation(requestId) == null && dao.arrival(requestId) == null && dao.correction(requestId) == null &&
            dao.cart(requestId) == null && dao.saleForCart(requestId) == null)
        val intent = SecondaryStockIntent.read(row.payload)
        val product = dao.product(intent.productId)
        if (intent is SecondaryStockIntent.Opening) {
            if (product != null) return@activeTransaction reject("product-unavailable")
            val details = intent.catalog
            val draft = details.draft
            validateCatalog(draft)
            // All exact public data is materialized together; the origin's
            // private cost is available only through the later Admin head.
            dao.insertProduct(ProductRow(intent.productId, "BP-${intent.productId.uppercase(Locale.ROOT)}",
                draft.title, draft.categoryId, draft.description, details.priceRupees, lowStockThreshold = details.lowStockThreshold))
            for (field in draft.customFields) {
                dao.insertAttribute(field.row(draft.categoryId, intent.productId))
                field.options.forEach { dao.insertOption(OptionRow(it.id, field.id, it.name, LookupNames.key(it.name))) }
            }
            val values = validateAttributes(draft.categoryId, draft.attributes, intent.productId)
            dao.insertValues(values.map { it.copy(productId = intent.productId) })
            saveFindingDetails(intent.productId, draft.modelIds, details.locationIds)
            dao.insertBalance(BalanceRow(intent.productId, details.quantity))
            if (details.quantity > 0L) dao.insertOpening(OpeningRow(intent.productId, details.quantity, details.recordedAtMillis, 0L))
            val reference = JSONObject().put("requestId", requestId).put("payloadSha256", row.payloadSha256)
            row.executionPayloadSha256?.let { reference.put("executionPayloadSha256", it) }
            val body = canonicalLiveJson(JSONObject().put("schemaVersion", 1).put("kind", "catalog-stock")
                .put("actorUid", row.requesterUid).put("operationId", requestId).put("catalog", JSONObject(intent.catalogPayload))
                .put("secondaryRequest", reference))
            appendPrimaryJournal(primary, authority, requestId, "catalog-stock", body, intent.productId)
            val ledger = requireNotNull(dao.primaryLedgerOperation(requestId))
            val next = row.copy(state = "local-movement", confirmationSha256 = ledger.payloadSha256, confirmationSequence = ledger.sequence)
            dao.updateSecondaryStockRequest(next)
            advanceRevision()
            if (!sessionCurrent()) throw CancellationException("Primary opening request session changed")
            return@activeTransaction next
        }
        if (intent is SecondaryStockIntent.Lifecycle) {
            if (product == null) return@activeTransaction reject("product-unavailable")
            val changed = when (intent.kind) {
                "archive" -> {
                    if (product.deleted || product.archived) return@activeTransaction reject("product-unavailable")
                    if (dao.checkoutBalances(listOf(product.id)).single().quantity != 0L ||
                        dao.checkoutAffectedCartLines(listOf(product.id)).isNotEmpty()) return@activeTransaction reject("stock-changed")
                    product.copy(archived = true)
                }
                "delete" -> {
                    if (product.deleted) return@activeTransaction reject("product-unavailable")
                    product.copy(deleted = true)
                }
                "restore" -> {
                    if (!product.deleted) return@activeTransaction reject("product-unavailable")
                    product.copy(deleted = false)
                }
                else -> error("Unknown lifecycle")
            }
            dao.updateProduct(changed)
            val kind = if (intent.kind == "archive") "edit" else intent.kind
            val fields = if (intent.kind == "archive") JSONObject().put("archived", true) else JSONObject()
            // The primary assigns the lifecycle execution stamp, but the
            // original authorized requester remains the catalog actor.
            val catalog = dao.capturePrimaryCatalog(scope.datasetId, scope.liveEpoch, row.requesterUid,
                operationId = requestId, kind = kind, productId = product.id, fields = fields)
            val body = canonicalLiveJson(JSONObject().put("schemaVersion", 1).put("kind", "catalog-stock")
                .put("actorUid", row.requesterUid).put("operationId", requestId).put("catalog", catalog)
                .put("secondaryRequest", JSONObject().put("requestId", requestId).put("payloadSha256", row.payloadSha256)))
            appendPrimaryJournal(primary, authority, requestId, "catalog-stock", body, product.id)
            val ledger = requireNotNull(dao.primaryLedgerOperation(requestId))
            val next = row.copy(state = "local-movement", confirmationSha256 = ledger.payloadSha256, confirmationSequence = ledger.sequence)
            dao.updateSecondaryStockRequest(next)
            advanceRevision()
            if (!sessionCurrent()) throw CancellationException("Primary catalog request session changed")
            return@activeTransaction next
        }
        if (product == null || product.deleted || product.archived) return@activeTransaction reject("product-unavailable")
        val balance = dao.checkoutBalances(listOf(intent.productId)).singleOrNull()
            ?: return@activeTransaction reject("product-unavailable")
        val before = balance.quantity
        val after = when (intent) {
            is SecondaryStockIntent.Arrival -> try { Math.addExact(before, intent.quantity) }
                catch (_: ArithmeticException) { return@activeTransaction reject("stock-changed") }
            is SecondaryStockIntent.Lifecycle, is SecondaryStockIntent.Opening -> error("Catalog handled before stock calculation")
            is SecondaryStockIntent.Correction -> {
                if (before != intent.expectedBalance) return@activeTransaction reject("stock-changed")
                if (intent.correctionKind == CorrectionKind.PhysicalCount) intent.quantity else {
                    if (intent.quantity > before) return@activeTransaction reject("insufficient-stock")
                    Math.subtractExact(before, intent.quantity)
                }
            }
        }
        val recorded = System.currentTimeMillis()
        val revision = Math.addExact(requireNotNull(dao.state()).revision, 1L)
        val sequence = Math.addExact(authority.lastLocalSequence, 1L)
        val payload = primaryMovementPayload(intent.kind, row.requesterUid, requestId, intent.productId,
            intent.quantity, before, after, recorded)
            .put("secondaryRequest", JSONObject().put("requestId", requestId).put("payloadSha256", row.payloadSha256).also {
                row.executionPayloadSha256?.let { hash -> it.put("executionPayloadSha256", hash) }
            })
        when (intent) {
            is SecondaryStockIntent.Arrival -> {
                // The original private cost is server-owned. A public executor
                // cannot turn omitted data into a current or historical zero.
                dao.insertArrival(ArrivalRow(requestId, intent.productId, intent.quantity, 0L, before, after, recorded,
                    revision, authorityEpoch = authority.authorityEpoch, authoritySequence = sequence, historyCostVerified = false))
            }
            is SecondaryStockIntent.Lifecycle, is SecondaryStockIntent.Opening -> error("Catalog handled before stock calculation")
            is SecondaryStockIntent.Correction -> {
                val difference = Math.subtractExact(after, before)
                dao.insertCorrection(CorrectionRow(requestId, intent.productId, intent.correctionKind.name, intent.quantity,
                    intent.reason, before, after, difference.takeIf { it != 0L }, recorded, revision, authority.authorityEpoch, sequence))
                payload.put("correctionKind", intent.correctionKind.name).put("reason", intent.reason)
                if (after < before) reduceOverstockedCarts(mapOf(intent.productId to after), true)
            }
        }
        dao.updateBalance(balance.copy(quantity = after))
        appendPrimaryJournal(primary, authority, requestId, intent.kind, payload.toString(), intent.productId)
        val ledger = requireNotNull(dao.primaryLedgerOperation(requestId))
        val next = row.copy(state = "local-movement", confirmationSha256 = ledger.payloadSha256, confirmationSequence = sequence)
        dao.updateSecondaryStockRequest(next)
        advanceRevision()
        if (!sessionCurrent()) throw CancellationException("Primary stock request session changed")
        next
    }

    /** Only a known durable no-movement result can be rejected on the server. */
    internal suspend fun publishPrimaryStockRejection(requestId: String, client: SecondaryStockRequestClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryStockRequestRow {
        require(client.actorUid == member.uid)
        val primary = PrimaryCheckoutContext(client.scope, device, member, sessionCurrent)
        suspend fun load(): SecondaryStockRequestRow {
            val row = requireNotNull(dao.secondaryStockRequest(requestId))
            return requireIncomingStockClaim(requestId, primary, requirePrimaryStockAuthority(primary, ShopPermission.Checkout, allowDraining = true))
        }
        val before = activeTransaction { load() }
        if (before.state == "rejected") return before
        check(before.state == "local-rejected")
        val reason = requireNotNull(before.rejectionReason)
        val response = client.reject(device, before.summary(), reason)
        return activeTransaction {
            val row = load()
            check(response.summary.state == "rejected" && response.summary.rejectionReason == reason &&
                response.summary.payloadSha256 == row.payloadSha256 && dao.primaryLedgerOperation(requestId) == null)
            if (row.state == "rejected") return@activeTransaction row
            check(row == before)
            if (!sessionCurrent()) throw CancellationException("Primary stock request session changed")
            row.copy(state = "rejected").also { dao.updateSecondaryStockRequest(it); advanceRevision() }
        }
    }

    /** Claim is server-owned and durable. A crash before this local insert can
     * reclaim the same request; a crash afterwards reloads this exact snapshot. */
    internal suspend fun claimSecondaryCheckoutRequest(request: SecondaryCheckoutSummary, client: SecondaryCheckoutClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow {
        require(client.actorUid == member.uid)
        val primary = PrimaryCheckoutContext(client.scope, device, member, sessionCurrent)
        activeTransaction { check(requirePrimaryStockAuthority(primary, ShopPermission.Checkout, allowDraining = true).authorityEpoch == request.authorityEpoch) }
        val claim = client.claim(device, request)
        if (claim.summary.state == "rejected" && claim.summary.rejectionReason == "permission-denied")
            throw com.nadim.bikepart.sync.PrimaryCheckoutFailure("request-permission-revoked")
        return activeTransaction {
            val authority = requirePrimaryStockAuthority(primary, ShopPermission.Checkout, allowDraining = true)
            check(authority.authorityEpoch == claim.summary.authorityEpoch)
            val payload = requireNotNull(claim.payload)
            val origin = requireNotNull(claim.originInstallationId)
            check(origin != authority.installationId && secondaryPayloadHash(payload) == request.payloadSha256)
            val next = SecondaryCheckoutRequestRow(request.requestId, request.cartId, "incoming", client.scope.projectId,
                client.scope.shopId, client.scope.datasetId, client.scope.liveEpoch, client.scope.checkoutFence,
                authority.authorityEpoch, authority.installationId, member.uid, requireNotNull(claim.cashierUid),
                origin, payload, request.payloadSha256, "claimed")
            val existing = dao.secondaryCheckoutRequest(request.requestId)
            if (existing != null) {
                check(existing.copy(state = "claimed", rejectionReason = null, receiptSha256 = null, receiptPayload = null, receiptProjectionJson = null, terminalProofJson = null) == next)
                return@activeTransaction existing
            }
            if (!sessionCurrent()) throw CancellationException("Primary claim session changed")
            dao.insertSecondaryCheckoutRequest(next)
            advanceRevision()
            next
        }
    }

    internal suspend fun hasLocalPrimaryAuthority(): Boolean = activeTransaction { dao.primaryAuthority() != null }
    internal suspend fun primaryLocalAuthority(): PrimaryLocalAuthorityRow? = activeTransaction { dao.primaryAuthority() }

    internal fun observePrimaryDrainWork() = kotlinx.coroutines.flow.combine(
        dao.observePendingPrimaryLedgerIds(), dao.observePendingPrimaryRequestStates(), dao.observePendingPrimaryStockRequestStates()) { ledger, requests, stock ->
        ledger to (requests + stock.map { "stock:$it" })
    }

    /** A customer contact derived from a primary local sale cannot publish
     * before the matching signed server receipt is durably acknowledged. */
    internal suspend fun hasUnconfirmedPrimarySale(saleId: String): Boolean = activeTransaction {
        dao.primaryLedgerOperation(saleId)?.let { it.kind == "sale" && !it.acknowledged } == true
    }

    internal suspend fun pendingActorSecondaryCheckoutRequests(direction: String, scope: PrimaryCheckoutScope,
        epoch: Long, installationId: String, actorUid: String, limit: Int = 20): List<SecondaryCheckoutRequestRow> =
        activeTransaction {
            require(direction in setOf("outgoing", "incoming") && limit in 1..20)
            check(dao.datasetId() == scope.datasetId)
            dao.pendingActorSecondaryCheckoutRequests(direction, actorUid, installationId, scope.datasetId,
                scope.liveEpoch, epoch, scope.checkoutFence, limit).also { rows -> check(rows.all { it.scope() == scope }) }
        }


    internal suspend fun pendingPrimaryLedger(limit: Int = 100): List<PrimaryStockLedgerRow> = activeTransaction {
        require(limit in 1..200)
        dao.pendingPrimaryLedger(limit)
    }

    /** Verified drain state is a durable one-way fence. Prior online status
     * or a fresh loss of network can never reopen new local stock mutations. */
    internal suspend fun markLocalPrimaryDraining(scope: PrimaryCheckoutScope, authorityEpoch: Long,
        installationId: String): Boolean = activeTransaction {
        val authority = dao.primaryAuthority() ?: return@activeTransaction false
        if (authority.blocked || authority.scope() != scope || authority.authorityEpoch != authorityEpoch ||
            authority.installationId != installationId) return@activeTransaction false
        check(authority.drainState in setOf("active", "draining", "sealed"))
        if (authority.drainState == "active") {
            dao.putPrimaryAuthority(authority.copy(drainState = "draining"))
            advanceRevision()
        }
        true
    }

    /** The local irreversible seal is persisted before signing the server
     * challenge. Every local claim and committed ledger row must be confirmed. */
    internal suspend fun sealLocalPrimaryAuthority(challenge: com.nadim.bikepart.sync.PrimarySealChallenge,
        current: () -> Boolean): Boolean = activeTransaction {
        challenge.canonicalBytes()
        if (!current()) throw CancellationException("Primary seal session changed")
        val authority = dao.primaryAuthority() ?: return@activeTransaction false
        if (authority.blocked || authority.scope() != challenge.scope || authority.authorityEpoch != challenge.authorityEpoch ||
            authority.installationId != challenge.installationId || authority.lastLocalSequence != challenge.lastConfirmedSequence ||
            authority.lastConfirmedSequence != challenge.lastConfirmedSequence || dao.pendingPrimaryLedger(1).isNotEmpty() ||
            dao.hasUnfinishedPrimaryClaims()) return@activeTransaction false
        if (authority.drainState == "sealed") return@activeTransaction authority.sealedDrainId == challenge.drainId
        if (authority.drainState != "draining") return@activeTransaction false
        dao.putPrimaryAuthority(authority.copy(drainState = "sealed", sealedDrainId = challenge.drainId))
        if (!current()) throw CancellationException("Primary seal session changed")
        advanceRevision()
        true
    }

    /** Persist authoritative denial/retirement without deleting the grant or
     * its undispatched receipts. A stale active result cannot clear this latch;
     * retirement and reconciled replacement are separate workflows.
     */
    internal suspend fun blockLocalPrimaryAuthority(scope: PrimaryCheckoutScope, authorityEpoch: Long): Boolean =
        activeTransaction {
            val authority = dao.primaryAuthority() ?: return@activeTransaction false
            if (authority.scope() != scope || authority.authorityEpoch != authorityEpoch) return@activeTransaction false
            if (!authority.blocked) dao.putPrimaryAuthority(authority.copy(blocked = true))
            true
        }

    /** Invoke only with a verified immutable server result. Gaps and mismatched
     * payload fingerprints never advance the high-water mark or lose pending work.
     */
    internal suspend fun acknowledgePrimaryLedger(scope: PrimaryCheckoutScope, authorityEpoch: Long,
        sequence: Long, operationId: String, payloadSha256: String,
        sessionCurrent: () -> Boolean = { true }): Boolean = activeTransaction {
        if (!sessionCurrent()) throw CancellationException("Primary publication session changed")
        val authority = dao.primaryAuthority() ?: return@activeTransaction false
        if (authority.blocked || authority.drainState == "sealed" || authority.scope() != scope || authority.authorityEpoch != authorityEpoch) return@activeTransaction false
        val row = dao.primaryLedgerOperation(operationId) ?: return@activeTransaction false
        if (row.authorityEpoch != authorityEpoch || row.sequence != sequence ||
            row.installationId != authority.installationId || row.datasetId != scope.datasetId || row.liveEpoch != scope.liveEpoch || row.checkoutFence != scope.checkoutFence ||
            row.payloadSha256 != payloadSha256) return@activeTransaction false
        if (row.acknowledged) return@activeTransaction sequence <= authority.lastConfirmedSequence
        if (sequence != authority.lastConfirmedSequence + 1 || sequence > authority.lastLocalSequence)
            return@activeTransaction false
        if (row.kind == "sale") {
            val sale = JSONObject(row.payload)
            sale.optJSONObject("secondaryRequest")?.let { reference ->
                val request = requireNotNull(dao.secondaryCheckoutRequest(reference.getString("requestId")))
                check(request.direction == "incoming" && request.state == "local-sale" && request.scope() == scope &&
                    request.authorityEpoch == authorityEpoch && request.installationId == authority.installationId &&
                    request.actorUid == row.actorUid && request.cartId == operationId && request.payloadSha256 == reference.getString("payloadSha256") &&
                    request.receiptSha256 == row.payloadSha256 && request.receiptPayload == row.payload)
                dao.updateSecondaryCheckoutRequest(request.copy(state = "applied"))
            }
        }
        if (row.kind in setOf("arrival", "correction", "catalog-stock")) {
            val movement = JSONObject(row.payload)
            val requestKind = if (row.kind == "catalog-stock") movement.getJSONObject("catalog").getString("kind")
                .let { when (it) { "edit" -> "archive"; "create-product" -> "opening"; else -> it } } else row.kind
            movement.optJSONObject("secondaryRequest")?.let { reference ->
                val request = requireNotNull(dao.secondaryStockRequest(reference.getString("requestId")))
                check(request.requestId == operationId && request.direction == "incoming" && request.state == "local-movement" &&
                    request.scope() == scope && request.authorityEpoch == authorityEpoch && request.installationId == authority.installationId &&
                    request.actorUid == row.actorUid && request.requesterUid == movement.getString("actorUid") && request.kind == requestKind &&
                    request.payloadSha256 == reference.getString("payloadSha256") && request.confirmationSha256 == payloadSha256 &&
                    request.confirmationSequence == sequence)
                dao.updateSecondaryStockRequest(request.copy(state = "confirmed"))
            }
        }
        dao.markPrimaryLedgerAcknowledged(operationId)
        dao.putPrimaryAuthority(authority.copy(lastConfirmedSequence = sequence))
        if (!sessionCurrent()) throw CancellationException("Primary publication session changed")
        true
    }

    private data class PrimaryCheckoutContext(
        val scope: PrimaryCheckoutScope, val device: PrimaryCheckoutDeviceSigner,
        val member: ShopMembership, val sessionCurrent: () -> Boolean,
    )

    private suspend fun requirePrimaryStockAuthority(primary: PrimaryCheckoutContext, permission: ShopPermission,
        allowDraining: Boolean = false): PrimaryLocalAuthorityRow {
        check(primary.sessionCurrent() && primary.member.allows(permission))
        val authority = requireNotNull(dao.primaryAuthority())
        check(!authority.blocked && (authority.drainState == "active" || allowDraining && authority.drainState == "draining") &&
            authority.scope() == primary.scope && authority.datasetId == dao.datasetId() &&
            authority.installationId == primary.device.publicIdentity.installationId)
        return authority
    }

    private suspend fun requirePrimaryReplay(primary: PrimaryCheckoutContext, authority: PrimaryLocalAuthorityRow,
        operationId: String, kind: String) {
        val row = requireNotNull(dao.primaryLedgerOperation(operationId))
        check(row.kind == kind && row.actorUid == primary.member.uid && row.authorityEpoch == authority.authorityEpoch &&
            row.installationId == authority.installationId && row.datasetId == authority.datasetId &&
            row.liveEpoch == authority.liveEpoch && row.checkoutFence == authority.checkoutFence && primary.sessionCurrent())
    }

    private fun primaryMovementPayload(kind: String, actorUid: String, operationId: String, productId: String,
        quantity: Long, before: Long, after: Long, recordedAt: Long): JSONObject = JSONObject()
        .put("schemaVersion", 1).put("kind", kind).put("actorUid", actorUid).put("operationId", operationId)
        .put("productId", productId).put("quantity", quantity.toString()).put("before", before.toString())
        .put("after", after.toString()).put("recordedAt", recordedAt.toString())

    private suspend fun appendPrimaryCatalog(primary: PrimaryCheckoutContext, authority: PrimaryLocalAuthorityRow,
        operationId: String, productId: String, kind: String, fields: JSONObject, inputDigest: String? = null,
        extraChanges: List<JSONObject> = emptyList()) {
        val catalog = dao.capturePrimaryCatalog(authority.datasetId, authority.liveEpoch, primary.member.uid,
            operationId, kind, productId, fields, extraChanges)
        val body = canonicalLiveJson(JSONObject().put("schemaVersion", 1).put("kind", "catalog-stock")
            .put("actorUid", primary.member.uid).put("operationId", operationId).put("catalog", catalog))
        appendPrimaryJournal(primary, authority, operationId, "catalog-stock", body, productId, inputDigest)
    }

    private suspend fun appendPrimaryJournal(primary: PrimaryCheckoutContext, authority: PrimaryLocalAuthorityRow,
        operationId: String, kind: String, payload: String, productId: String? = null, localInputSha256: String? = null) {
        val bytes = payload.encodeToByteArray()
        val limit = primaryStockPayloadLimit(kind)
        check(bytes.size in 1..limit)
        val sequence = Math.addExact(authority.lastLocalSequence, 1L)
        val sha256 = LocalBackup.hash(bytes)
        val proof = PrimaryStockProof(primary.scope, authority.authorityEpoch, authority.installationId,
            primary.member.uid, operationId, sequence, sha256)
        val signature = primary.device.signStock(proof)
        dao.insertPrimaryLedger(PrimaryStockLedgerRow(operationId, authority.authorityEpoch, sequence, authority.datasetId,
            authority.liveEpoch, authority.checkoutFence, authority.installationId, primary.member.uid, kind, payload, sha256, signature,
            productId = productId, localInputSha256 = localInputSha256))
        dao.putPrimaryAuthority(authority.copy(lastLocalSequence = sequence))
    }

    /** One stock writer: commit a primary checkout through the existing Room
     * receipt transaction, with an ordered signed publication instead of legacy outbox.
     */
    internal suspend fun checkoutAsPrimary(scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, cartId: String, expectedVersion: Long, cashReceived: String,
        sessionCurrent: () -> Boolean): Sale = checkout(cartId, expectedVersion, cashReceived, null,
        actorUid = member.uid, primary = PrimaryCheckoutContext(scope, device, member, sessionCurrent))

    /** Freshness is decided inside the Room checkout transaction, so a
     * concurrent retry can never trigger a second receipt-share side effect. */
    internal suspend fun checkoutAsPrimaryOutcome(scope: PrimaryCheckoutScope, device: PrimaryCheckoutDeviceSigner,
        member: ShopMembership, cartId: String, expectedVersion: Long, cashReceived: String,
        current: () -> Boolean): com.nadim.bikepart.sync.PrimaryCheckoutOutcome.Confirmed {
        var fresh = false
        val sale = checkout(cartId, expectedVersion, cashReceived, null, actorUid = member.uid,
            primary = PrimaryCheckoutContext(scope, device, member, current), primaryCommitted = { fresh = true })
        return com.nadim.bikepart.sync.PrimaryCheckoutOutcome.Confirmed(sale, fresh)
    }

    private suspend fun requireLegacyStockWriter() {
        check(!primarySharedRuntime && dao.primaryAuthority() == null) { "Primary checkout authority requires the new stock ledger" }
    }

    internal suspend fun installOfflineAllocation(designationId: String, quantities: Map<String, Long>) =
        activeTransaction {
            requireLegacyStockWriter()
            require(designationId.isNotBlank() && quantities.values.all { it >= 0 })
            check(dao.queuedOfflineSales().isEmpty())
            dao.clearOfflineAllocations()
            dao.putOfflineAllocations(quantities.map { (id, quantity) ->
                OfflineAllocationRow(id, designationId, quantity)
            })
        }

    internal suspend fun queuedOfflineSales() = activeTransaction { dao.queuedOfflineSales() }

    internal suspend fun acknowledgeOfflineSale(saleId: String) =
        activeTransaction { dao.acknowledgeOfflineSale(saleId) }

    private data class PreparedCheckout(
        val sale: SaleRow,
        val snapshots: List<SaleLineRow>,
        val allocations: Map<String, OfflineAllocationRow>,
        val cartOriginDeviceId: String,
        val cart: CartRow,
        val lines: List<CartLineRow>,
    )

    /**
     * Build receipt lines from the reviewed cart and its quoted prices. Recheck the version
     * and origin before accepting cash. To keep two phones from selling the same pieces,
     * offline sales use only this phone's allocation and other sales exclude reserved stock.
     */
    private suspend fun prepareCheckout(cartId: String, expectedVersion: Long, cashReceived: String,
        saleId: String, offline: Pair<String, String>?, primary: Boolean = false): PreparedCheckout {
        val cart = requireCurrentCart(cartId, expectedVersion)
        if (cart.originDeviceId.isNotBlank() && cart.originDeviceId != dao.localOriginDeviceId()) {
            throw ForeignCartCheckout(context.getString(R.string.cart_origin_checkout_only))
        }
        val lines = if (primary) dao.checkoutCartLines(cartId) else dao.cartLines().filter { it.cartId == cartId }
        return prepareCheckoutSnapshot(cart, lines, parseWhole(context, cashReceived, ProductField.CashReceived), saleId, offline, primary)
    }

    /** No writes: shared stock/receipt construction for local and verified claimed carts. */
    private suspend fun prepareCheckoutSnapshot(cart: CartRow, lines: List<CartLineRow>, cash: Long,
        saleId: String, offline: Pair<String, String>?, primary: Boolean): PreparedCheckout {
        val cartId = cart.id
        if (primary) require(lines.size <= 200)
        require(lines.isNotEmpty()) { context.getString(R.string.add_products_before_checkout) }
        val total = lines.fold(0L) { sum, line -> Math.addExact(sum, Math.multiplyExact(line.quantity, line.quotedPriceRupees)) }
        if (cash < total) throw ShopValidation(ProductField.CashReceived, context.getString(R.string.cash_received_must_cover_the_whole))
        val ids = lines.map { it.productId }
        val products = (if (primary) dao.checkoutProducts(ids) else dao.products()).associateBy { it.id }
        require(lines.none { products.getValue(it.productId).deleted || primary && products.getValue(it.productId).archived }) {
            context.getString(R.string.product_lifecycle_cart_deleted)
        }
        val balances = (if (primary) dao.checkoutBalances(ids) else dao.balances()).associateBy { it.productId }
        val allocations = if (primary) emptyMap() else dao.offlineAllocations().associateBy { it.productId }
        val shortages = lines.mapNotNull { line ->
            val onHand = balances.getValue(line.productId).quantity
            val allocation = allocations[line.productId]
            val balance = if (primary) onHand else if (offline == null) {
                Math.subtractExact(onHand, allocation?.remaining ?: 0L)
            } else if (allocation?.designationId == offline.first) {
                minOf(onHand, allocation.remaining)
            } else 0L
            if (line.quantity > balance) StockShortage(line.productId, products.getValue(line.productId).title, line.quantity, balance) else null
        }
        if (shortages.isNotEmpty()) {
            val details = shortages.joinToString("\n") {
                context.getString(R.string.requested_available, it.title, indianNumber(it.requested), indianNumber(it.available))
            }
            throw CheckoutShortage(shortages, context.getString(R.string.nno_sale_saved_edit_the_cart, details))
        }
        val categories = (if (primary) dao.checkoutCategories(products.values.map { it.categoryId }.distinct()) else dao.categories()).associateBy { it.id }
        val fitmentRows = if (primary) dao.checkoutFitments(ids) else dao.fitments()
        val models = (if (primary) fitmentRows.map { it.modelId }.distinct().chunked(200).flatMap { dao.checkoutModels(it) } else dao.models()).associateBy { it.id }
        val makes = (if (primary) models.values.map { it.makeId }.distinct().chunked(200).flatMap { dao.checkoutMakes(it) } else dao.makes()).associateBy { it.id }
        val fitments = fitmentRows.groupBy { it.productId }
        val sale = SaleRow(saleId, cartId, cart.number, cart.customer, System.currentTimeMillis(),
            Math.addExact(requireNotNull(dao.state()).revision, 1), total, cash, Math.subtractExact(cash, total),
            customerPhone = cart.customerPhone)
        val snapshots = lines.map { line ->
            val product = products.getValue(line.productId)
            val before = balances.getValue(product.id).quantity
            val fitment = fitments[product.id].orEmpty().map { models.getValue(it.modelId) }
                .map { "${makes.getValue(it.makeId).name} · ${it.name}" }.sorted().joinToString("; ").ifEmpty { context.getString(R.string.finding_unknown_fitment) }
            SaleLineRow(sale.id, product.id, product.sku, product.title, categories.getValue(product.categoryId).name,
                product.description, fitment, line.quantity, line.quotedPriceRupees, before,
                Math.subtractExact(before, line.quantity), Math.negateExact(line.quantity))
        }
        return PreparedCheckout(sale, snapshots, allocations, cart.originDeviceId, cart, lines)
    }

    /**
     * Save the attempt under the cart ID before uploading it. This lets the same
     * cashier resume after a restart without treating an unanswered request as a completed sale.
     */
    internal suspend fun prepareOnlineCheckout(cartId: String, expectedVersion: Long, cashReceived: String,
        actorUid: String): StockSyncOutboxRow = activeTransaction {
        requireLegacyStockWriter()
        val datasetId = requireNotNull(dao.state()).datasetId
        val queue = dao.stockSyncOutbox()
        val pending = queue.find { it.operationId == cartId }
        if (pending != null) {
            require(pending.actorUid == actorUid && pending.datasetId == datasetId &&
                pending.kind == ONLINE_CHECKOUT_ATTEMPT) { context.getString(R.string.online_checkout_pending) }
        }
        val (sale, snapshots, _, cartOriginDeviceId, cart) = prepareCheckout(cartId, expectedVersion, cashReceived, cartId, null)
        val payload = checkoutPayload(sale, snapshots, null, cartOriginDeviceId)
        val products = snapshots.mapTo(mutableSetOf()) { it.productId }
        val previousProducts = pending?.affectedProducts().orEmpty()
        val earlier = queue.takeWhile { it.operationId != cartId }
        val later = queue.drop(earlier.size + 1)
        val newlyAdded = products - previousProducts
        val blockedByEarlier = earlier.any { row ->
            row.datasetId == datasetId && row.affectedProducts().any { it in products }
        }
        val blockedByNewDependency = later.any { row ->
            row.datasetId == datasetId && row.affectedProducts().any { it in newlyAdded }
        }
        require(!blockedByEarlier && !blockedByNewDependency) {
            context.getString(R.string.checkout_wait_for_stock_sync)
        }
        if (pending != null) {
            // A request using an earlier cart may still be settling on the server.
            val removed = previousProducts - products
            if (removed.isNotEmpty()) payload.put("previousProductIds", org.json.JSONArray(removed.sorted()))
            val previousRecordedAt = JSONObject(pending.payload).getLong("recordedAt")
            if (payload.put("recordedAt", previousRecordedAt).toString() == pending.payload) {
                return@activeTransaction pending
            }
            payload.put("recordedAt", sale.recordedAt)
            dao.acknowledgeStockSync(cartId)
        }
        StockSyncOutboxRow(cartId, "__sale__", actorUid, datasetId, ONLINE_CHECKOUT_ATTEMPT,
            payload.toString(), pending?.revision ?: sale.revision,
            customerAddress = cart.customerAddress).also {
            dao.enqueueStockSync(it)
            if (pending == null) advanceRevision()
        }
    }

    /**
     * Commit the receipt and lines, stock deduction and cart completion together in Room.
     * An offline sale must also consume its allocation and queue publication in that transaction.
     * A pending online attempt blocks a new sale because the server may already have committed it.
     */
    private suspend fun checkout(cartId: String, expectedVersion: Long, cashReceived: String,
        offline: Pair<String, String>?, includeExistingReceipt: Boolean = true, actorUid: String? = null,
        primary: PrimaryCheckoutContext? = null, primaryCommitted: (() -> Unit)? = null): Sale = activeTransaction {
        val authority = if (primary == null) { requireLegacyStockWriter(); null }
            else requirePrimaryStockAuthority(primary, ShopPermission.Checkout)
        if (includeExistingReceipt) {
            val existing = if (offline == null) dao.saleForCart(cartId)
                else dao.offlineReceiptForActor(cartId, offline.second, offline.first)
            if (existing != null) {
                if (primary != null) {
                    val row = requireNotNull(dao.primaryLedgerOperation(existing.id))
                    check(row.actorUid == primary.member.uid && row.authorityEpoch == authority?.authorityEpoch &&
                        row.installationId == primary.device.publicIdentity.installationId &&
                        JSONObject(row.payload).optJSONObject("secondaryRequest") == null)
                    check(primary.sessionCurrent())
                }
                return@activeTransaction existing.displaySale(dao.receiptLines(existing.id))
            }
        }
        check(dao.stockSyncOutbox().none { it.operationId == cartId && it.kind == ONLINE_CHECKOUT_ATTEMPT }) {
            context.getString(R.string.online_checkout_pending)
        }
        val prepared = prepareCheckout(cartId, expectedVersion, cashReceived,
            if (primary == null) UUID.randomUUID().toString() else cartId, offline, primary != null)
        if (primary != null) {
            val sale = commitPrimaryPreparedCheckout(prepared, primary, requireNotNull(authority))
            primaryCommitted?.invoke()
            return@activeTransaction sale
        }
        val (sale, snapshots, allocations, cartOriginDeviceId, cart, lines) = prepared
        dao.insertSale(sale)
        dao.insertSaleLines(snapshots)
        if (offline != null) {
            dao.putOfflineAllocations(snapshots.map { line ->
                val allocation = allocations.getValue(line.productId)
                allocation.copy(remaining = allocation.remaining - line.quantity)
            })
            dao.enqueueOfflineSale(OfflineSaleRow(sale.id, offline.first, offline.second, sale.revision))
        }
        snapshots.forEach { dao.updateBalance(BalanceRow(it.productId, it.resultingBalance)) }
        val actor = actorUid ?: offline?.second
        recordCompletedContact(sale, cart.customerAddress, actor)
        actor?.let { actor ->
            enqueueStockSync(sale.id, "__sale__", actor, "sale", sale.revision,
                checkoutPayload(sale, snapshots, offline?.first, cartOriginDeviceId))
        }
        // Removing the open cart is its completion; the unique sale retains its identity forever.
        dao.deleteCart(cartId)
        dao.markLiveCartTerminal(cartId, sale.revision)
        if (actor != null) {
            dao.queueLiveCartEdit(cartId, cart.number, cart.customer, lines, cart.originDeviceId, cart.originLabel,
                cart.editVersion, true, actor, UUID.randomUUID().toString(), groups = setOf("terminal"))
        }
        reduceOverstockedCarts(snapshots.associate { it.productId to it.resultingBalance })
        advanceRevision()
        sale.displaySale(snapshots)
    }

    /** One atomic stock writer for both a local cart and an exact claimed
     * secondary snapshot. Keep original cashier distinct from executor. */
    private suspend fun commitPrimaryPreparedCheckout(prepared: PreparedCheckout, primary: PrimaryCheckoutContext,
        authority: PrimaryLocalAuthorityRow, request: SecondaryCheckoutRequestRow? = null): Sale {
        val (preparedSale, snapshots, _, cartOrigin, cart, _) = prepared
        val sale = preparedSale.copy(originDeviceId = cartOrigin, originLabel = cart.originLabel,
            cashierUid = request?.cashierUid ?: primary.member.uid, authorityEpoch = authority.authorityEpoch,
            authoritySequence = Math.addExact(authority.lastLocalSequence, 1L))
        dao.insertSale(sale)
        dao.insertSaleLines(snapshots)
        snapshots.forEach { dao.updateBalance(BalanceRow(it.productId, it.resultingBalance)) }
        // The secondary queues its own contact after a confirmed receipt. Do
        // not publish its original cashier's request under executor credentials.
        recordCompletedContact(sale, cart.customerAddress, if (request == null) primary.member.uid else null)
        val body = primaryCheckoutPayload(sale, snapshots, cartOrigin, sale.cashierUid)
        request?.let {
            body.put("secondaryRequest", JSONObject().put("requestId", it.requestId).put("payloadSha256", it.payloadSha256))
        }
        val payload = body.toString()
        appendPrimaryJournal(primary, authority, sale.id, "sale", payload)
        if (request != null) {
            checkSecondaryReceiptSnapshot(request, payload)
            dao.updateSecondaryCheckoutRequest(request.copy(state = "local-sale", receiptSha256 = secondaryPayloadHash(payload),
                receiptPayload = payload))
        }
        dao.deleteCart(cart.id)
        dao.markLiveCartTerminal(cart.id, sale.revision)
        reduceOverstockedCarts(snapshots.associate { it.productId to it.resultingBalance }, primary = true)
        advanceRevision()
        if (!primary.sessionCurrent()) throw CancellationException("Primary checkout session changed")
        return sale.displaySale(snapshots)
    }

    private suspend fun requireIncomingClaim(requestId: String, primary: PrimaryCheckoutContext,
        authority: PrimaryLocalAuthorityRow): SecondaryCheckoutRequestRow {
        val row = requireNotNull(dao.secondaryCheckoutRequest(requestId))
        check(row.direction == "incoming" && row.scope() == primary.scope && row.authorityEpoch == authority.authorityEpoch &&
            row.installationId == authority.installationId && row.actorUid == primary.member.uid &&
            row.originInstallationId != authority.installationId && secondaryPayloadHash(row.payload) == row.payloadSha256)
        return row
    }

    /** Only a persisted server claim can authorize a foreign-origin cart. No
     * stock decision happens at claim time. Known rejection is local and durable;
     * unknown exceptions retain the claim for recovery rather than cancel it. */
    internal suspend fun executeClaimedSecondaryCheckout(requestId: String, scope: PrimaryCheckoutScope,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow =
        activeTransaction {
            val primary = PrimaryCheckoutContext(scope, device, member, sessionCurrent)
            val authority = requirePrimaryStockAuthority(primary, ShopPermission.Checkout, allowDraining = true)
            val row = requireIncomingClaim(requestId, primary, authority)
            if (row.state != "claimed") return@activeTransaction row
            suspend fun reject(reason: String): SecondaryCheckoutRequestRow {
                if (!sessionCurrent()) throw CancellationException("Primary request session changed")
                return row.copy(state = "local-rejected", rejectionReason = reason).also {
                    dao.updateSecondaryCheckoutRequest(it); advanceRevision()
                }
            }
            val snapshot = SecondaryCheckoutCart.read(row.payload)
            check(snapshot.cartId == row.cartId)
            val existing = dao.saleForCart(row.cartId)
            if (existing != null) {
                // A local primary checkout or an earlier request already won
                // the cart identity. Do not manufacture a second sale.
                return@activeTransaction reject("cart-already-sold")
            }
            if (snapshot.originDeviceId == dao.localOriginDeviceId() ||
                dao.hasOtherOriginCartNumber(snapshot.originDeviceId, snapshot.cartNumber, snapshot.cartId))
                return@activeTransaction reject("cart-changed")
            val localCart = dao.cart(snapshot.cartId)
            if (localCart != null && (localCart.originDeviceId != snapshot.originDeviceId || localCart.number != snapshot.cartNumber))
                return@activeTransaction reject("cart-changed")
            val display = snapshot.draftDisplay?.let { DraftNumberRow(snapshot.cartId, snapshot.originDeviceId, it.day, it.ordinal) }
            val currentDisplay = dao.draftNumber(snapshot.cartId)
            if (currentDisplay != null && currentDisplay != display) return@activeTransaction reject("cart-changed")
            if (display != null && dao.hasOtherDraftDisplay(display.origin, display.day, requireNotNull(display.ordinal), display.cartId))
                return@activeTransaction reject("cart-changed")
            val ids = snapshot.lines.map { it.productId }
            val products = dao.checkoutProducts(ids)
            if (products.size != ids.size || products.any { it.deleted || it.archived })
                return@activeTransaction reject("product-unavailable")
            val cart = CartRow(snapshot.cartId, snapshot.cartNumber, snapshot.customer, snapshot.editVersion,
                originDeviceId = snapshot.originDeviceId, originLabel = snapshot.originLabel,
                customerPhone = snapshot.customerPhone, customerAddress = snapshot.customerAddress)
            val lines = snapshot.lines.map { CartLineRow(snapshot.cartId, it.productId, it.quantity, it.quotedPriceRupees) }
            val prepared = try {
                prepareCheckoutSnapshot(cart, lines, snapshot.cashRupees, row.cartId, null, primary = true)
            } catch (_: CheckoutShortage) {
                return@activeTransaction reject("insufficient-stock")
            }
            if (display != null && currentDisplay == null) {
                check(dao.importDraftNumber(display) != -1L)
            }
            commitPrimaryPreparedCheckout(prepared, primary, authority, row)
            requireNotNull(dao.secondaryCheckoutRequest(requestId))
        }

    /** Reject only a durable local no-sale result, from the original executor.
     * Any missing reply keeps that result retryable; never skip a ledger sale. */
    internal suspend fun publishPrimaryCheckoutRejection(requestId: String, client: SecondaryCheckoutClient,
        device: PrimaryCheckoutDeviceSigner, member: ShopMembership, sessionCurrent: () -> Boolean): SecondaryCheckoutRequestRow {
        require(client.actorUid == member.uid)
        val primary = PrimaryCheckoutContext(client.scope, device, member, sessionCurrent)
        val before = activeTransaction {
            requireIncomingClaim(requestId, primary, requirePrimaryStockAuthority(primary, ShopPermission.Checkout, allowDraining = true))
        }
        if (before.state == "rejected") return before
        check(before.state == "local-rejected")
        val reason = requireNotNull(before.rejectionReason)
        val response = client.reject(device, before.summary(), reason)
        return activeTransaction {
            val row = requireIncomingClaim(requestId, primary, requirePrimaryStockAuthority(primary, ShopPermission.Checkout, allowDraining = true))
            check(response.summary.rejectionReason == reason && response.summary.payloadSha256 == row.payloadSha256)
            if (row.state == "rejected") return@activeTransaction row
            check(row == before)
            if (!sessionCurrent()) throw CancellationException("Primary request session changed")
            row.copy(state = "rejected").also { dao.updateSecondaryCheckoutRequest(it); advanceRevision() }
        }
    }

    private suspend fun SaleRow.displaySale(lines: List<SaleLineRow>): Sale =
        toSale(lines, dao.draftNumber(cartId)?.ordinal ?: cartNumber)

    /** New signed wire uses exact decimal strings for 64-bit stock and money.
     * Never let JavaScript round large rupee amounts or stock quantities.
     */
    private suspend fun primaryCheckoutPayload(sale: SaleRow, lines: List<SaleLineRow>,
        cartOriginDeviceId: String, cashierUid: String): JSONObject {
        fun bounded(value: String, max: Int) = value.encodeToByteArray().size <= max && '\u0000' !in value
        check(bounded(sale.customer, 512) && bounded(sale.originLabel, 512) && bounded(sale.customerPhone, 128) &&
            lines.all { bounded(it.title, 4096) && bounded(it.category, 4096) &&
                bounded(it.description, 4096) && bounded(it.fitment, 4096) })
        val payload = checkoutPayload(sale, lines, null, cartOriginDeviceId)
        payload.put("schemaVersion", 1).put("kind", "sale").put("cashierUid", cashierUid)
        payload.put("originLabel", sale.originLabel)
        for (key in listOf("cartNumber", "recordedAt", "totalRupees", "cashRupees", "changeRupees")) {
            payload.put(key, payload.getLong(key).toString())
        }
        val encoded = payload.getJSONArray("lines")
        for (i in 0 until encoded.length()) {
            val line = encoded.getJSONObject(i)
            for (key in listOf("quantity", "quotedPriceRupees", "previousBalance", "resultingBalance", "movement")) {
                line.put(key, line.getLong(key).toString())
            }
        }
        return payload
    }

    private suspend fun checkoutPayload(sale: SaleRow, snapshots: List<SaleLineRow>, designationId: String?,
        cartOriginDeviceId: String): JSONObject {
        val salePayload = org.json.JSONObject().put("saleId", sale.id).put("cartId", sale.cartId)
            .put("cartNumber", sale.cartNumber).put("customer", sale.customer).put("recordedAt", sale.recordedAt)
            .put("totalRupees", sale.totalRupees).put("cashRupees", sale.cashRupees)
            .put("changeRupees", sale.changeRupees).put("originDeviceId", cartOriginDeviceId)
            .put("deviceId", dao.localOriginDeviceId())
        dao.draftNumber(sale.cartId)?.let { salePayload.put("draftDisplay", it.receiptLabel()) }
        if (sale.customerPhone.isNotBlank()) salePayload.put("customerPhone", sale.customerPhone)
        if (designationId != null) salePayload.put("designationId", designationId)
        val saleLines = org.json.JSONArray()
        snapshots.forEach { line -> saleLines.put(org.json.JSONObject().put("productId", line.productId)
            .put("sku", line.sku).put("title", line.title).put("category", line.category)
            .put("description", line.description).put("fitment", line.fitment)
            .put("quantity", line.quantity).put("quotedPriceRupees", line.quotedPriceRupees)
            .put("previousBalance", line.previousBalance).put("resultingBalance", line.resultingBalance)
            .put("movement", line.movement)) }
        salePayload.put("lines", saleLines)
        return salePayload
    }

    private suspend fun enqueueStockSync(operationId: String, productId: String, actorUid: String, kind: String,
        revision: Long, payload: org.json.JSONObject) {
        val state = requireNotNull(dao.state())
        dao.enqueueStockSync(StockSyncOutboxRow(operationId, productId, actorUid, state.datasetId, kind,
            payload.toString(), revision))
    }

    /** Local lookup only; the ViewModel admits current checkout-authorized members. */
    internal suspend fun findCustomerContacts(query: String): List<CustomerContact> = activeTransaction {
        val digits = query.filter { it in '0'..'9' }
        if (digits.length !in 3..15) emptyList() else dao.findCustomerContacts(digits).map { it.contact() }
    }

    internal suspend fun customerContactOutbox(): List<CustomerContactOutboxRow> =
        activeTransaction { dao.customerContactOutbox() }

    internal fun observeCustomerContactOutbox() = dao.observeCustomerContactOutbox()

    /** Caller owns the existing completed-sale Room transaction. Draft saves never call this. */
    private suspend fun recordCompletedContact(sale: SaleRow, address: String, actorUid: String?) {
        val phone = normalizeCustomerPhone(sale.customerPhone) ?: return
        val incoming = contactFromSale(phone, sale.customer, address, sale.recordedAt, sale.id)
        val old = dao.customerContact(phone)
        val merged = old?.let { mergeCustomerContact(it, incoming) } ?: incoming
        if (old != merged) dao.putCustomerContact(merged)
        if (!actorUid.isNullOrBlank()) {
            dao.enqueueCustomerContact(CustomerContactOutboxRow(sale.id, requireNotNull(dao.state()).datasetId,
                actorUid, phone, incoming.address))
        }
    }

    internal suspend fun applyCustomerContacts(rows: List<CustomerContactRow>,
        session: com.nadim.bikepart.sync.LiveSyncSession, current: () -> Boolean): Boolean = activeTransaction {
        if (!current() || !session.member.allows(ShopPermission.Checkout) || dao.datasetId() != session.datasetId) return@activeTransaction false
        require(rows.map { it.phone }.distinct().size == rows.size && rows.all(::validCustomerContact)) { "invalid-customer-contacts" }
        var changed = false
        for (incoming in rows) {
            val old = dao.customerContact(incoming.phone)
            val merged = old?.let { mergeCustomerContact(it, incoming) } ?: incoming
            if (old != merged) { dao.putCustomerContact(merged); changed = true }
        }
        if (!current()) throw CancellationException("Customer contact session changed")
        if (changed) advanceRevision()
        true
    }

    internal suspend fun bindCustomerContact(row: CustomerContactOutboxRow, session: com.nadim.bikepart.sync.LiveSyncSession,
        current: () -> Boolean): Boolean = activeTransaction {
        if (!current() || !session.member.allows(ShopPermission.Checkout) || row.actorUid != session.member.uid ||
            row.datasetId != session.datasetId || dao.datasetId() != session.datasetId || row.rejected) return@activeTransaction false
        val stored = dao.customerContactOutbox().singleOrNull { it.saleId == row.saleId } ?: return@activeTransaction false
        if (stored != row) return@activeTransaction false
        if (stored.epoch != null) stored.epoch == session.epoch
        else dao.bindCustomerContact(row.saleId, row.actorUid, row.datasetId, session.epoch) == 1
    }

    internal suspend fun settleCustomerContact(row: CustomerContactOutboxRow, session: com.nadim.bikepart.sync.LiveSyncSession,
        rejected: Boolean, current: () -> Boolean) = activeTransaction {
        if (!current() || !session.member.allows(ShopPermission.Checkout) || row.actorUid != session.member.uid ||
            row.datasetId != session.datasetId || dao.datasetId() != session.datasetId) return@activeTransaction
        if (rejected) dao.rejectCustomerContact(row.saleId, row.actorUid, row.datasetId, session.epoch)
        else dao.acknowledgeCustomerContact(row.saleId, row.actorUid, row.datasetId, session.epoch)
        Unit
    }

    internal suspend fun observeStockSyncOutbox() = dao.observeStockSyncOutbox()
    internal suspend fun datasetId() = activeTransaction { requireNotNull(dao.datasetId()) }

    internal suspend fun workspaceAccessProof(): WorkspaceAccessProofRow? = activeTransaction { dao.workspaceAccessProof() }

    /** Persist only a verified member/identity for this exact open generation. */
    internal suspend fun recordWorkspaceAccessProof(member: ShopMembership, verified: VerifiedShop,
        current: () -> Boolean): Boolean = activeTransaction {
        check(primarySharedRuntime && current())
        check(member.uid.isNotBlank() && member.role != ShopRole.PendingApproval && dao.datasetId() == verified.datasetId)
        val old = dao.workspaceAccessProof()
        if (old != null && (old.identityChanged || old.identity() != verified)) {
            dao.putWorkspaceAccessProof(old.copy(usable = false, identityChanged = true))
            check(current())
            return@activeTransaction false
        }
        dao.putWorkspaceAccessProof(WorkspaceAccessProofRow.verified(member, verified))
        check(current())
        true
    }

    /** Preserve the old identity, but never let a later cold offline start
     * reuse a grant rejected by the server. Conditional member invalidation
     * avoids erasing a newly verified different grant. */
    internal suspend fun invalidateWorkspaceAccessProof(member: ShopMembership? = null, identityChanged: Boolean = false,
        current: () -> Boolean) = activeTransaction {
        if (!primarySharedRuntime || !current()) return@activeTransaction
        val old = dao.workspaceAccessProof() ?: return@activeTransaction
        if (member != null && !old.matches(member)) return@activeTransaction
        if (old.usable || identityChanged && !old.identityChanged) {
            dao.putWorkspaceAccessProof(old.copy(usable = false, identityChanged = old.identityChanged || identityChanged))
            check(current())
        }
    }

    internal suspend fun stockSyncOutbox() = activeTransaction { dao.stockSyncOutbox() }

    /**
     * True only for the untouched fresh-install seed written by `initialize()`:
     * revision 0, no products/carts/sales/stock history/barcode history, and no
     * queued work of any kind. Anything else is real local work that phone setup
     * must never replace silently (#156). `ShopSnapshot` has no `sales` field
     * (receipts live in `sales`/`sale_lines` only), so history is checked via DAO.
     */
    internal suspend fun isUnsetLocalSeed(): Boolean = activeTransaction {
        val state = dao.state() ?: return@activeTransaction true
        val queued = dao.primaryAuthority() != null || dao.primaryActivationPending() != null || dao.pendingPrimaryLedger(1).isNotEmpty() ||
            dao.pendingSecondaryCheckoutRequests("outgoing", 1).isNotEmpty() ||
            dao.pendingSecondaryCheckoutRequests("incoming", 1).isNotEmpty() ||
            dao.customerContactOutbox().isNotEmpty() || dao.stockSyncOutbox().isNotEmpty() ||
            dao.liveSyncOutbox().any { it.state in setOf("pending", "awaiting-result", "awaiting-enrollment") }
        val snapshot = snapshot()
        state.revision == 0L && !queued &&
            snapshot.products.isEmpty() && snapshot.carts.isEmpty() && snapshot.openings.isEmpty() &&
            dao.sales().isEmpty() && dao.customerContacts().isEmpty() &&
            dao.arrivals().isEmpty() && dao.corrections().isEmpty() &&
            dao.barcodeAssignments().isEmpty() && dao.offlineAllocations().isEmpty()
    }

    /**
     * Look for evidence that this phone can reopen offline. Enrollment and checkpoints
     * are device-local and may be absent after activation. Accepted public catalog versions
     * survive the capture, unlike the device metadata, and a fresh seed has none.
     */
    internal suspend fun wasPreviouslySetUp(): Boolean = activeTransaction {
        val dataset = dao.datasetId() ?: return@activeTransaction false
        if (dao.hasLiveSyncEnrollment(dataset)) return@activeTransaction true
        val epoch = dao.liveSyncEnrollmentsForDataset(dataset).firstOrNull()?.epoch
        if (epoch != null) {
            dao.liveSyncCheckpoint(epoch, "public") != null || dao.liveSyncCheckpoint(epoch, "private") != null
        } else if (dao.observePublicCatalogProgress().first().isNotEmpty()) {
            // A public checkpoint proves prior setup applied commits (checkpoint
            // rows are only written by verified apply paths).
            true
        } else {
            // Portable proof (#156): checkpoints/enrollments are device tables
            // and do not survive capture->activate. A shop that came through
            // setup carries accepted live record versions (a business table)
            // for its catalog. A fresh-install seed has none, and a shop with
            // only local (never-synced) work has none either — so this never
            // blesses an unsetup phone, while a setup phone stays Ready offline.
            dao.liveRecordVersions().any { it.audience == "public" }
        }
    }
    internal suspend fun acknowledgeStockSync(operationId: String) = activeTransaction { dao.acknowledgeStockSync(operationId) }

    /**
     * Setup staging only (#156): swaps the auto-minted placeholder datasetId for
     * the server-verified one on a freshly opened staging DB (revision 0, seed
     * only), and clears the install-seed categories/attributes/options so seeded
     * server heads cannot collide on normalizedName uniqueness. Refuses any
     * non-seed shop so it can never relabel real work.
     */
    internal suspend fun retargetDatasetForSetup(datasetId: String) {
        requireStableId(datasetId)
        activeTransaction {
            check(isUnsetLocalSeed() && dao.workspaceAccessProof() == null) { "setup-target-not-seed" }
            dao.deletePristineOptions()
            dao.deletePristineAttributes()
            dao.deletePristineCategories()
            val state = requireNotNull(dao.state())
            dao.putState(state.copy(datasetId = datasetId))
        }
    }

    /** Apply only the migration baseline, without advancing the live edit cursor. */
    internal suspend fun applySetupCatalogBaseline(
        audience: String,
        records: List<com.nadim.bikepart.sync.LiveRecord>,
        session: com.nadim.bikepart.sync.LiveSyncSession,
    ): Unit = activeTransaction {
        require(dao.datasetId() == session.datasetId)
        require(audience in setOf("public", "private"))
        require(audience != "private" || session.member.role == com.nadim.bikepart.sync.ShopRole.Admin)
        require(dao.liveSyncCheckpoint(session.epoch, audience) == null) { "baseline-already-applied" }
        val changed = if (audience == "public") {
            val products = records.filter { it.recordKey.startsWith("products-") && it.fields.length() > 0 }
                .map { it.recordKey.removePrefix("products-") }.toSet()
            dao.applyAcceptedHeadRecords(records.map { 0L to it }, session, products)
        } else {
            val commit = com.nadim.bikepart.sync.LiveCommit(session.datasetId, session.epoch, audience,
                0L, records, "", "")
            dao.applyLiveRecords(commit, session) { reference -> photos.read(reference) != null }
        }
        dao.putLiveSyncCheckpoint(LiveSyncCheckpointRow(session.epoch, audience, 0L))
        if (changed) advanceRevision()
    }

    /** A deterministic stage can be reused only for the exact catalog and
     * authority identity. A missing revision-zero checkpoint is not complete. */
    internal suspend fun requirePrimarySetupStageIdentity(identity: com.nadim.bikepart.sync.PrimarySetupStageIdentity,
        session: com.nadim.bikepart.sync.LiveSyncSession) = activeTransaction {
        check(primarySharedRuntime && dao.datasetId() == identity.scope.datasetId &&
            session.datasetId == identity.scope.datasetId && session.epoch == identity.scope.liveEpoch &&
            identity.audience == primaryHistoryAudience(session.member) && !dao.hasPrimarySetupLocalWrites())
        val public = dao.liveSyncCheckpoint(session.epoch, "public")
        val private = dao.liveSyncCheckpoint(session.epoch, "private")
        check(public == null || public.appliedRevision == identity.publicRevision)
        check(private == null || (public != null && session.member.role == ShopRole.Admin && private.appliedRevision == identity.privateRevision))
        if (session.member.role != ShopRole.Admin) check(!dao.hasPrivateSetupRecords() && dao.productPhotos().isEmpty())
        if (private != null) for (reference in dao.productPhotos().map { PhotoReference(it.sha256, it.sizeBytes) }.distinct()) {
            check(photos.read(reference) != null) { "setup-stage-photo-unverified" }
        }
        dao.primaryStockSnapshotProgress()?.let { check(it.scope() == identity.scope && it.authorityEpoch == identity.authorityEpoch && public != null) }
        dao.primaryStockProjectionCursor()?.let { check(it.scope() == identity.scope && it.authorityEpoch == identity.authorityEpoch && public != null) }
        dao.primaryHistoryCursor()?.let { check(it.scope() == identity.scope && it.authorityEpoch == identity.authorityEpoch &&
            it.audienceKey == identity.audience && public != null) }
    }

    internal suspend fun hasExactSetupCatalogCheckpoint(session: com.nadim.bikepart.sync.LiveSyncSession,
        audience: String, revision: Long): Boolean = activeTransaction {
        check(primarySharedRuntime && dao.datasetId() == session.datasetId && !dao.hasPrimarySetupLocalWrites())
        val saved = dao.liveSyncCheckpoint(session.epoch, audience) ?: return@activeTransaction false
        check(saved.appliedRevision == revision) { "setup-catalog-checkpoint-changed" }
        true
    }

    /** Apply a complete, server-proven catalog in an isolated strict setup.
     * This never writes current stock or grants authority. The separate stock
     * and history proof must complete before the generation can be activated. */
    internal suspend fun applyTrustedPrimarySetupCatalog(proof: com.nadim.bikepart.sync.PrimarySetupCatalogProof,
        current: () -> Boolean) = activeTransaction {
        val session = proof.session
        check(primarySharedRuntime && current() && dao.datasetId() == session.datasetId && !dao.hasPrimarySetupLocalWrites())
        check(proof.revision >= 0L && dao.liveSyncCheckpoint(session.epoch, proof.audience) == null)
        check(proof.records.all { it.revision in 0L..proof.revision } &&
            proof.records.map { it.record.recordKey }.toSet().size == proof.records.size)
        var changed: Boolean
        when (proof.audience) {
            "public" -> {
                check(!dao.hasNonemptyPrimaryBaseline()) { "setup-public-not-pristine" }
                val graph = proof.records.filterNot { it.record.recordKey.startsWith("aliases-") }
                val ordering = listOf("makes", "models", "locations", "categories", "products", "attributes", "options", "templates")
                val products = graph.filter { it.record.recordKey.startsWith("products-") }.mapTo(mutableSetOf()) { it.record.recordKey.substringAfter('-') }
                check(proof.openings.map { it.opening.productId }.toSet() == products && proof.openings.size == products.size)
                changed = dao.applyTrustedSetupHeads(graph.sortedBy { ordering.indexOf(it.record.recordKey.substringBefore('-')) }
                    .map { it.revision to it.record }, session, products, proof.retainedHistory)
                for ((revision, opening) in proof.openings) {
                    if (!current()) throw CancellationException("Primary setup session changed")
                    check(revision in 1L..proof.revision && opening.quantity >= 0L && opening.recordedAtMillis >= 0L)
                    if (opening.quantity > 0L) dao.insertOpening(OpeningRow(opening.productId, opening.quantity, opening.recordedAtMillis))
                    dao.putLiveRecordVersion(LiveRecordVersionRow("public", "openingStock-${opening.productId}",
                        canonicalLiveJson(opening.json()), "{}", false, revision))
                }
                changed = dao.applyTrustedSetupAliasHistory(proof.records.filter { it.record.recordKey.startsWith("aliases-") }, proof.aliases) || changed
            }
            "private" -> {
                check(session.member.role == ShopRole.Admin && dao.liveSyncCheckpoint(session.epoch, "public") != null &&
                    proof.openings.isEmpty() && proof.aliases.isEmpty() && proof.retainedHistory.isEmpty() && !dao.hasPrivateSetupRecords())
                changed = dao.applyTrustedSetupPrivate(proof.records, session) { reference -> photos.read(reference) != null }
            }
            else -> error("setup-catalog-audience")
        }
        if (!current()) throw CancellationException("Primary setup session changed")
        dao.putLiveSyncCheckpoint(LiveSyncCheckpointRow(session.epoch, proof.audience, proof.revision))
        if (changed) advanceRevision()
    }

    /** Patches a staged sale's numbering origin from its verified payload (#156). */
    internal suspend fun retargetSaleOrigin(saleId: String, originDeviceId: String) {
        require(originDeviceId.isNotBlank())
        activeTransaction { dao.retargetSaleOrigin(saleId, originDeviceId) }
    }

    /** Raises the staged cart-number high-water mark (#156). */
    internal suspend fun raiseCartSequence(minimum: Long) = activeTransaction {
        val current = dao.cartSequence()?.lastNumber ?: 0L
        if (minimum > current) dao.putCartSequence(CartSequenceRow(id = 1, lastNumber = minimum))
    }
    internal suspend fun markStockSyncConflict(
        operationId: String,
        conflict: String,
        remoteBalance: Long,
        sessionCurrent: () -> Boolean = { true },
    ) = activeTransaction {
        if (!sessionCurrent()) throw CancellationException("Shop account changed during stock conflict")
        dao.markStockSyncConflict(operationId, conflict, remoteBalance)
        if (!sessionCurrent()) throw CancellationException("Shop account changed during stock conflict")
    }

    /**
     * Apply the shared balance and acknowledge the matching row together. If Room cannot
     * reconcile the balance, keep the row so the next drain can retry the same operation.
     */
    internal suspend fun settleStockMovement(row: StockSyncOutboxRow, quantity: Long, revision: Long,
        sessionCurrent: () -> Boolean): Boolean = activeTransaction {
        val applied = applyConfirmedStock(row.datasetId, row.productId, quantity, revision, row.operationId,
            sessionCurrent = sessionCurrent)
        if (applied) dao.acknowledgeStockSync(row.operationId)
        if (!sessionCurrent()) throw CancellationException("Shop account changed during stock settlement")
        applied
    }
    internal suspend fun retryStockSync(row: StockSyncOutboxRow, reason: String, sessionCurrent: () -> Boolean) = activeTransaction {
        if (!sessionCurrent()) throw CancellationException("Shop account changed during stock recovery")
        dao.retryStockSync(row.operationId, row.actorUid, row.datasetId, reason)
        if (!sessionCurrent()) throw CancellationException("Shop account changed during stock recovery")
    }

    internal suspend fun applyConfirmedStockUpdates(updates: List<ConfirmedStockUpdate>,
        sessionCurrent: () -> Boolean, atomic: Boolean = false) = activeTransaction {
        for (stock in updates) {
            val applied = applyConfirmedStock(stock.datasetId, stock.productId, stock.quantity, stock.revision,
                stock.operationId, stock.allocationDesignationId, stock.allocatedQuantity, sessionCurrent)
            if (!applied && atomic) throw SaleStockNotReady()
        }
        if (!sessionCurrent()) throw CancellationException("Shop membership changed during stock receipt")
    }

    internal suspend fun applyConfirmedStock(datasetId: String, productId: String, quantity: Long, revision: Long,
        operationId: String, allocationDesignationId: String? = null, allocatedQuantity: Long? = null,
        sessionCurrent: () -> Boolean = { true }): Boolean = applyConfirmedStockProjection(datasetId, productId, quantity,
            revision, operationId, allocationDesignationId, allocatedQuantity, sessionCurrent)

    private suspend fun applyConfirmedStockProjection(datasetId: String, productId: String, quantity: Long, revision: Long,
        operationId: String, allocationDesignationId: String?, allocatedQuantity: Long?, sessionCurrent: () -> Boolean,
        advanceVisibleRevision: Boolean = true): Boolean = activeTransaction {
        if (!sessionCurrent() || primarySharedRuntime || dao.primaryAuthority() != null) return@activeTransaction false
        val state = requireNotNull(dao.state())
        val hasAllocation = allocationDesignationId != null || allocatedQuantity != null
        val previousRemote = dao.stockSyncHead(productId)
        if (previousRemote?.datasetId == datasetId && revision < previousRemote.remoteRevision) return@activeTransaction true
        val projectedQuantity = projectPendingStock(datasetId, productId, quantity, operationId)
            ?: return@activeTransaction false
        val pendingAllocationUse = if (hasAllocation && !allocationDesignationId.isNullOrBlank() && allocatedQuantity != null) {
            pendingOfflineAllocationUse(state.datasetId, productId, allocationDesignationId, operationId)
        } else 0L
        val allocation = (allocatedQuantity ?: 0L) - pendingAllocationUse
        if (state.datasetId != datasetId || quantity < 0 || revision < 0 || allocation < 0 ||
            allocation > quantity || allocation > projectedQuantity ||
            (allocation > 0 && allocationDesignationId.isNullOrBlank()) ||
            (hasAllocation && (allocationDesignationId.isNullOrBlank() && allocation > 0))
        ) return@activeTransaction false
        val product = dao.product(productId) ?: return@activeTransaction false
        val previous = dao.balances().singleOrNull { it.productId == productId } ?: return@activeTransaction false
        val currentAllocation = dao.offlineAllocations().singleOrNull { it.productId == productId }
        if (projectedQuantity == previous.quantity && (!hasAllocation ||
            (currentAllocation?.designationId == allocationDesignationId &&
                (currentAllocation?.remaining ?: 0) == allocation))
        ) {
            dao.putStockSyncHead(StockSyncHead(productId, datasetId, revision))
            return@activeTransaction true
        }
        if (product.archived && quantity != 0L) return@activeTransaction false
        val previousCartVersions = dao.carts().associate { it.id to it.editVersion }
        dao.updateBalance(previous.copy(quantity = projectedQuantity))
        if (hasAllocation) {
            if (allocation == 0L) dao.deleteOfflineAllocation(productId)
            else dao.putOfflineAllocation(OfflineAllocationRow(productId, requireNotNull(allocationDesignationId), allocation))
        }
        if (advanceVisibleRevision) advanceRevision()
        dao.putStockSyncHead(StockSyncHead(productId, datasetId, revision))
        projectUnfinishedCarts(previousCartVersions)
        if (!sessionCurrent()) throw CancellationException("Shop membership changed during stock receipt")
        true
    }

    /**
     * Start from confirmed stock and replay queued changes in order so a server update cannot
     * erase local work. Skip the operation already included in the balance. Stop at a conflict
     * for this product because later movements may rely on the disputed quantity.
     */
    private suspend fun projectPendingStock(datasetId: String, productId: String, remoteQuantity: Long,
        exceptOperationId: String): Long? = runCatching {
        var projected = remoteQuantity
        for (row in dao.stockSyncOutbox()) {
            if (row.datasetId != datasetId || row.operationId == exceptOperationId) continue
            if (row.productId == productId && row.conflict != null) break
            val payload = JSONObject(row.payload)
            when (row.kind) {
                "arrival" -> if (row.productId == productId) {
                    projected = Math.addExact(projected, payload.getLong("quantity"))
                }
                "correction" -> if (row.productId == productId) {
                    projected = if (payload.getString("kind") == CorrectionKind.PhysicalCount.name)
                        payload.getLong("after") else Math.subtractExact(projected, payload.getLong("quantity"))
                }
                "sale" -> {
                    val lines = payload.getJSONArray("lines")
                    for (index in 0 until lines.length()) {
                        val line = lines.getJSONObject(index)
                        if (line.getString("productId") == productId) {
                            projected = Math.subtractExact(projected, line.getLong("quantity"))
                        }
                    }
                }
            }
            require(projected >= 0)
        }
        projected
    }.getOrNull()

    private suspend fun pendingOfflineAllocationUse(datasetId: String, productId: String, designationId: String,
        exceptOperationId: String): Long {
        var used = 0L
        for (row in dao.stockSyncOutbox()) {
            if (row.datasetId != datasetId || row.operationId == exceptOperationId || row.kind != "sale") continue
            val payload = JSONObject(row.payload)
            if (payload.optString("designationId") != designationId) continue
            val lines = payload.optJSONArray("lines") ?: continue
            for (index in 0 until lines.length()) {
                val line = lines.optJSONObject(index) ?: continue
                if (line.optString("productId") == productId) {
                    used = Math.addExact(used, line.getLong("quantity"))
                }
            }
        }
        return used
    }

    private suspend fun closeSoldCart(cartId: String, actorUid: String?) {
        val cart = dao.cart(cartId)
        val lines = if (cart != null) dao.cartLines().filter { it.cartId == cartId } else emptyList()
        dao.deleteCart(cartId)
        dao.markLiveCartTerminal(cartId, requireNotNull(dao.state()).revision)
        if (cart != null && actorUid != null) {
            dao.queueLiveCartEdit(cartId, cart.number, cart.customer, lines, cart.originDeviceId, cart.originLabel,
                cart.editVersion, true, actorUid, UUID.randomUUID().toString(), groups = setOf("terminal"))
        }
    }

    /**
     * Import a confirmed receipt and close its cart in one Room transaction. On replay, reuse
     * the sale ID to skip insertion but still finish cart cleanup and any requested stock settlement.
     * Settlement uses confirmed balances and revisions so a retry cannot subtract the quantity twice.
     */
    internal suspend fun applyConfirmedSale(datasetId: String, payloadJson: String,
        remoteLines: Map<String, Map<String, Any>>, sessionCurrent: () -> Boolean = { true },
        settleStock: Boolean = false, acknowledgeQueuedSale: Boolean = false,
        confirmedActorUid: String? = null): Boolean = activeTransaction {
        if (!sessionCurrent() || primarySharedRuntime || dao.primaryAuthority() != null) return@activeTransaction false
        val state = requireNotNull(dao.state())
        if (state.datasetId != datasetId) return@activeTransaction false
        val payload = JSONObject(payloadJson)
        val saleId = payload.getString("saleId")
        val cartId = payload.getString("cartId")
        val onlineAttempt = dao.stockSyncOperation(saleId)?.takeIf { it.kind == ONLINE_CHECKOUT_ATTEMPT }
        if (onlineAttempt != null && (onlineAttempt.datasetId != datasetId || onlineAttempt.actorUid != confirmedActorUid ||
                cartId != saleId || payload.optString("designationId").isNotEmpty())
        ) return@activeTransaction false

        suspend fun recordOnlineCheckout() {
            if (onlineAttempt != null) {
                dao.saleById(saleId)?.let { sale -> recordCompletedContact(sale, onlineAttempt.customerAddress, onlineAttempt.actorUid) }
                dao.insertOnlineCheckoutReceipt(OnlineCheckoutReceiptOwner(saleId, onlineAttempt.actorUid))
                dao.acknowledgeStockSync(saleId)
            }
        }

        suspend fun settleBalances() {
            if (!settleStock) return
            for ((productId, line) in remoteLines) {
                val quantity = requireNotNull(line["resultBalance"] as? Number).toLong()
                val revision = requireNotNull(line["resultRevision"] as? Number).toLong()
                val head = dao.stockSyncHead(productId)
                val alreadyApplied = head?.datasetId == datasetId && head.remoteRevision >= revision
                val designation = (line["allocationDesignationAfter"] as? String).takeUnless { alreadyApplied }
                val allocated = (line["allocatedAfter"] as? Number)?.toLong()?.takeIf { designation != null }
                val applied = applyConfirmedStock(datasetId, productId, quantity, revision, saleId,
                    designation, allocated, sessionCurrent)
                if (!applied) throw SaleStockNotReady()
            }
            if (acknowledgeQueuedSale) {
                dao.acknowledgeOfflineSale(saleId)
                dao.acknowledgeStockSync(saleId)
            }
        }
        if (dao.saleById(saleId) != null) {
            recordOnlineCheckout()
            closeSoldCart(cartId, if (onlineAttempt != null) confirmedActorUid else null)
            settleBalances()
            if (!sessionCurrent()) throw CancellationException("Shop account changed during stock receipt")
            return@activeTransaction true
        }
        val encodedLines = payload.getJSONArray("lines")
        require(encodedLines.length() > 0)
        val products = dao.products().associateBy { it.id }
        val localBalances = dao.balances().associateBy { it.productId }
        val saleLines = buildList {
            for (index in 0 until encodedLines.length()) {
                val item = encodedLines.getJSONObject(index)
                val productId = item.getString("productId")
                val product = products[productId] ?: throw SaleStockNotReady()
                require(item.getString("sku") == product.sku)
                val remote = requireNotNull(remoteLines[productId])
                val before = (remote["beforeBalance"] as? Number)?.toLong() ?: error("Invalid stock receipt")
                val after = (remote["resultBalance"] as? Number)?.toLong() ?: error("Invalid stock receipt")
                require(before >= 0 && after >= 0)
                val quantity = item.getLong("quantity")
                require(quantity > 0 && before >= quantity && after == before - quantity)
                add(SaleLineRow(saleId, productId, item.getString("sku"), item.getString("title"),
                    item.getString("category"), item.getString("description"), item.getString("fitment"),
                    quantity, item.getLong("quotedPriceRupees"), before, after, -quantity))
            }
        }
        require(saleLines.map { it.productId }.toSet() == remoteLines.keys)
        val current = saleLines.associate { line ->
            line.productId to (localBalances[line.productId]?.quantity ?: throw SaleStockNotReady())
        }
        val baselineRevision = Math.addExact(state.revision, 1)
        saleLines.forEach { line ->
            dao.updateBalance(BalanceRow(line.productId, line.previousBalance))
        }
        val saleRevision = Math.addExact(baselineRevision, 1)
        val sale = SaleRow(saleId, cartId, payload.getLong("cartNumber"),
            payload.getString("customer"), payload.getLong("recordedAt"), saleRevision,
            payload.getLong("totalRupees"), payload.getLong("cashRupees"), payload.getLong("changeRupees"),
            customerPhone = payload.opt("customerPhone") as? String ?: "")
        dao.insertSale(sale)
        // Never let foreign metadata allocate numbers in this installation's namespace.
        readDraftNumber(payload, cartId)?.let { label ->
            if (label.origin != dao.localOriginDeviceId()) dao.importDraftNumber(label)
        }
        dao.insertSaleLines(saleLines)
        recordOnlineCheckout()
        closeSoldCart(cartId, if (onlineAttempt != null) confirmedActorUid else null)
        saleLines.forEach { dao.updateBalance(BalanceRow(it.productId, it.resultingBalance)) }
        val settledRevision = Math.addExact(saleRevision, 1)
        saleLines.forEach { line ->
            dao.updateBalance(BalanceRow(line.productId, current.getValue(line.productId)))
        }
        dao.putState(state.copy(revision = settledRevision))
        settleBalances()
        if (!sessionCurrent()) throw CancellationException("Shop membership changed during sale receipt")
        true
    }

    /**
     * Import a movement into Room history once by operation ID. Restore the visible balance
     * after recording its before and after values because newer stock or pending edits may
     * already be visible when this history arrives.
     */
    internal suspend fun applyConfirmedStockOperation(datasetId: String, operationId: String, actorUid: String,
        kind: String, productId: String, payloadJson: String, before: Long, after: Long,
        sessionCurrent: () -> Boolean = { true }): Boolean = activeTransaction {
        if (!sessionCurrent() || primarySharedRuntime || dao.primaryAuthority() != null) return@activeTransaction false
        val state = requireNotNull(dao.state())
        if (state.datasetId != datasetId || before < 0 || after < 0) return@activeTransaction false
        val payload = JSONObject(payloadJson)
        val current = dao.balances().singleOrNull { it.productId == productId } ?: return@activeTransaction false
        val eventRevision: Long
        when (kind) {
            "arrival" -> {
                if (dao.arrival(operationId) != null) return@activeTransaction true
                val quantity = payload.getLong("quantity")
                require(quantity > 0 && after == Math.addExact(before, quantity))
                val cost = payload.optLong("unitCostRupees", 0).also { require(it >= 0) }
                val recordedAt = payload.getLong("recordedAt")
                // The receipt's unit cost is historical. An accepted private
                // product-cost record is the authority for today's buying price,
                // including zero. Preserve the old fallback only when that
                // separate private version has never been accepted on this phone.
                if (payload.has("unitCostRupees") &&
                    dao.liveRecordVersion("private", "productCosts-$productId") == null) {
                    dao.updateProduct(requireNotNull(dao.product(productId)).copy(buyingPriceRupees = cost))
                }
                val baselineRevision = Math.addExact(state.revision, 1)
                eventRevision = Math.addExact(baselineRevision, 1)
                dao.insertArrival(ArrivalRow(operationId, productId, quantity, cost, before, after,
                    recordedAt, eventRevision))
            }
            "correction" -> {
                if (dao.correction(operationId) != null) return@activeTransaction true
                val correctionKind = CorrectionKind.valueOf(payload.getString("kind"))
                val quantity = payload.getLong("quantity")
                val reason = payload.getString("reason")
                val movement = Math.subtractExact(after, before)
                when (correctionKind) {
                    CorrectionKind.PhysicalCount -> require(quantity == after)
                    CorrectionKind.Damage, CorrectionKind.Loss -> require(quantity > 0 && movement == -quantity)
                }
                require(reason.isNotBlank())
                val baselineRevision = Math.addExact(state.revision, 1)
                eventRevision = Math.addExact(baselineRevision, 1)
                dao.insertCorrection(CorrectionRow(operationId, productId, correctionKind.name, quantity,
                    reason, before, after, movement.takeIf { it != 0L }, payload.getLong("recordedAt"), eventRevision))
            }
            else -> return@activeTransaction false
        }
        dao.updateBalance(BalanceRow(productId, before))
        dao.updateBalance(BalanceRow(productId, after))
        val settledRevision = Math.addExact(eventRevision, 1)
        dao.updateBalance(current)
        dao.putState(state.copy(revision = settledRevision))
        if (!sessionCurrent()) throw CancellationException("Shop membership changed during stock history receipt")
        true
    }

    /** All build types use the daily display sequence; cart/receipt identities remain stable. */
    internal suspend fun createSaleDraft(): String = createDailyDraft()

    internal suspend fun createDailyDraft(now: Long = System.currentTimeMillis()): String =
        allocateCart(cartActorUid, draftDay(now))

    suspend fun createCart(actorUid: String? = null): String = allocateCart(actorUid ?: cartActorUid, null)

    private suspend fun allocateCart(actor: String?, day: String?): String = activeTransaction {
        val number = Math.addExact(dao.cartSequence()?.lastNumber ?: 0L, 1L)
        val id = UUID.randomUUID().toString()
        dao.putCartSequence(CartSequenceRow(lastNumber = number))
        dao.insertCart(CartRow(id, number, "", 0))
        val cart = requireNotNull(dao.cart(id))
        if (day != null) dao.insertDraftNumber(DraftNumberRow(id, cart.originDeviceId, day))
        else if (actor != null) dao.queueLiveCartEdit(id, number, "", emptyList(), cart.originDeviceId, cart.originLabel,
            0, false, actor, UUID.randomUUID().toString())
        advanceRevision()
        id
    }.also {
        Timber.d("step=create outcome=accepted")
    }

    /** Compare versions within the transaction; only new lines acquire current prices. */
    suspend fun saveCart(id: String, expectedVersion: Long, customer: String, quantities: Map<String, String>,
        actorUid: String? = null, customerPhone: String? = null, customerAddress: String? = null): Long = activeTransaction {
        val cart = requireCurrentCart(id, expectedVersion)
        val old = dao.cartLines().filter { it.cartId == id }.associateBy { it.productId }
        val products = dao.products().associateBy { it.id }
        val balances = dao.balances().associateBy { it.productId }
        val lines = quantities.mapNotNull { (productId, input) ->
            val product = requireNotNull(products[productId]) { context.getString(R.string.choose_an_existing_stocked_product) }
            val quantity = parseCartQuantity(context, input, productId, allowZero = true)
            if (quantity == 0L) return@mapNotNull null
            // Preserve unavailable lines unchanged while staff remove a different
            // one. They remain unsellable; neither new lines nor quantity edits pass.
            val retained = old[productId]?.quantity == quantity
            require(!product.deleted || retained) { context.getString(R.string.product_lifecycle_cart_deleted) }
            require(!product.archived || retained) { context.getString(R.string.this_product_is_archived_choose_an) }
            if (product.deleted && retained) return@mapNotNull old.getValue(productId)
            val available = balances.getValue(productId).quantity
            if (quantity > available) throw ShopValidation(ProductField.CartQuantity,
                context.resources.getQuantityString(R.plurals.cart_stock_maximum, if (available == 1L) 1 else 2,
                    indianNumber(available)), productId)
            CartLineRow(id, productId, quantity, old[productId]?.quotedPriceRupees ?: product.priceRupees)
        }
        try {
            lines.fold(0L) { total, line -> Math.addExact(total, Math.multiplyExact(line.quantity, line.quotedPriceRupees)) }
        } catch (_: ArithmeticException) {
            throw ShopValidation(ProductField.CartQuantity, context.getString(R.string.cart_total_exceeds_the_supported_whole))
        }
        val label = customer.trim()
        val phone = customerPhone?.trim() ?: cart.customerPhone
        val address = customerAddress?.trim() ?: cart.customerAddress
        require(validCustomerField(label, 80)) { context.getString(R.string.cart_customer_name_error) }
        require(validCustomerField(address, 160)) { context.getString(R.string.cart_customer_address_error) }
        require(phone.isEmpty() || (phone.length <= 40 && phone.any(Char::isDigit) &&
            phone.removePrefix("+").all { it.isDigit() || it in " ()-." })) {
            context.getString(R.string.cart_phone_error)
        }
        val customerChanged = cart.customer != label
        val linesChanged = old.values.toSet() != lines.toSet()
        val changed = customerChanged || linesChanged || phone != cart.customerPhone || address != cart.customerAddress
        val version = if (changed) Math.addExact(cart.editVersion, 1) else cart.editVersion
        if (changed) {
            dao.deleteCartLines(id)
            dao.insertCartLines(lines)
            dao.updateCart(cart.copy(customer = label, customerPhone = phone, customerAddress = address, editVersion = version))
            val actor = actorUid ?: cartActorUid
            val firstSave = dao.commitDraftNumber(id)
            if (actor != null && (firstSave || customerChanged || linesChanged)) dao.queueLiveCartEdit(id, cart.number, label, lines, cart.originDeviceId,
                cart.originLabel, version, false, actor, UUID.randomUUID().toString(),
                firstSave = firstSave, groups = if (firstSave) null else buildSet { if (customerChanged) add("header"); if (linesChanged) add("lines") })
            advanceRevision()
        }
        version
    }.also {
        Timber.d("step=save outcome=accepted")
    }

    suspend fun addCartProduct(id: String, expectedVersion: Long, productId: String, pieces: String,
        actorUid: String? = null) = activeTransaction {
        val cart = requireCurrentCart(id, expectedVersion)
        val amount = parseCartQuantity(context, pieces, productId)
        val lines = dao.cartLines().filter { it.cartId == id }
        val quantities = lines.associate { it.productId to it.quantity.toString() }.toMutableMap()
        requireActiveProduct(productId)
        val current = lines.find { it.productId == productId }?.quantity ?: 0L
        val available = dao.balances().single { it.productId == productId }.quantity
        val remaining = (available - current).coerceAtLeast(0)
        if (amount > remaining) throw ShopValidation(ProductField.CartQuantity,
            context.getString(R.string.cart_stock_remaining, indianNumber(remaining)), productId)
        quantities[productId] = (current + amount).toString()
        saveCart(id, expectedVersion, cart.customer, quantities, actorUid = actorUid ?: cartActorUid)
    }

    private suspend fun reduceOverstockedCarts(balances: Map<String, Long>, primary: Boolean = false): Boolean {
        val affectedProducts = if (primary) balances.keys.chunked(200).flatMap { dao.checkoutProducts(it) } else dao.products()
        val deleted = affectedProducts.filter { it.deleted }.mapTo(hashSetOf()) { it.id }
        val candidateLines = if (primary) balances.keys.chunked(200).flatMap { dao.checkoutAffectedCartLines(it) } else dao.cartLines()
        val affected = candidateLines.filter { line ->
            line.productId !in deleted && balances[line.productId]?.let { line.quantity > it } == true
        }.groupBy { it.cartId }
        var changed = false
        for ((id, lines) in affected) {
            if (dao.hasFrozenSecondaryCart(id)) continue
            val cart = requireNotNull(dao.cart(id))
            val notice = JSONObject(cart.stockReductions)
            for (line in lines) {
                val quantity = balances.getValue(line.productId)
                if (quantity == 0L) dao.deleteCartLine(id, line.productId)
                else dao.updateCartLine(line.copy(quantity = quantity))
                notice.put(line.productId, quantity)
            }
            dao.updateCart(cart.copy(editVersion = Math.addExact(cart.editVersion, 1), stockReductions = notice.toString()))
            changed = true
        }
        return changed
    }

    /**
     * Projects incoming product/stock state onto unfinished carts without creating a local edit.
     * Caller owns the transaction; the previous versions preserve editVersion monotonicity when a
     * remote cart aggregate is accepted immediately before this projection.
     */
    private suspend fun projectUnfinishedCarts(previousVersions: Map<String, Long> = emptyMap()): Boolean {
        val products = dao.products().associateBy { it.id }
        val balances = dao.balances().associateBy { it.productId }
        val carts = dao.carts().associateBy { it.id }
        if (carts.isEmpty()) return false
        val linesByCart = dao.cartLines().groupBy { it.cartId }
        var changed = false
        for ((cartId, cart) in carts) {
            if (dao.hasFrozenSecondaryCart(cartId)) continue
            val lines = linesByCart[cartId].orEmpty()
            var notice: JSONObject? = null
            val projected = lines.mapNotNull { line ->
                val product = products[line.productId] ?: return@mapNotNull line
                val available = balances[line.productId]?.quantity
                val quantity = if (!product.deleted && available != null && line.quantity > available) {
                    notice = (notice ?: JSONObject(cart.stockReductions)).put(line.productId, available)
                    available
                } else line.quantity
                if (quantity == 0L) null
                else line.copy(quantity = quantity, quotedPriceRupees = product.priceRupees)
            }
            if (projected == lines) continue
            try {
                projected.fold(0L) { total, line ->
                    Math.addExact(total, Math.multiplyExact(line.quantity, line.quotedPriceRupees))
                }
            } catch (_: ArithmeticException) {
                throw ShopValidation(ProductField.SellingPrice,
                    context.getString(R.string.selling_price_makes_an_unfinished_cart))
            }
            dao.deleteCartLines(cartId)
            if (projected.isNotEmpty()) dao.insertCartLines(projected)
            val version = Math.addExact(maxOf(cart.editVersion, previousVersions[cartId] ?: cart.editVersion), 1)
            dao.updateCart(cart.copy(editVersion = version,
                stockReductions = notice?.toString() ?: cart.stockReductions))
            changed = true
        }
        return changed
    }

    suspend fun dismissCartStockNotice(id: String, expectedVersion: Long) = activeTransaction {
        val cart = requireCurrentCart(id, expectedVersion)
        if (cart.stockReductions != "{}") {
            dao.updateCart(cart.copy(stockReductions = "{}"))
            advanceRevision()
        }
    }

    suspend fun discardCart(id: String, expectedVersion: Long, actorUid: String? = null) = activeTransaction {
        require(dao.stockSyncOutbox().none { it.operationId == id && it.kind == ONLINE_CHECKOUT_ATTEMPT }) {
            context.getString(R.string.online_checkout_pending)
        }
        val cart = requireCurrentCart(id, expectedVersion)
        val lines = dao.cartLines().filter { it.cartId == id }
        dao.deleteCart(id)
        val preview = dao.removePreview(id) == 1
        if (!preview) dao.markLiveCartTerminal(id, requireNotNull(dao.state()).revision)
        val actor = actorUid ?: cartActorUid
        if (!preview && actor != null) dao.queueLiveCartEdit(id, cart.number, cart.customer, lines, cart.originDeviceId,
            cart.originLabel, cart.editVersion, true, actor, UUID.randomUUID().toString(), groups = setOf("terminal"))
        advanceRevision()
    }.also {
        Timber.d("step=discard outcome=accepted")
    }

    private suspend fun requireCurrentCart(id: String, version: Long): CartRow {
        check(!dao.hasFrozenSecondaryCart(id)) { "secondary-checkout-pending" }
        val cart = dao.cart(id) ?: throw StaleCart(context.getString(R.string.this_cart_changed_reload_the_saved))
        if (cart.editVersion != version) throw StaleCart(context.getString(R.string.this_cart_changed_reload_the_saved))
        return cart
    }

    suspend fun setSellingPrice(id: String, rupees: String) = activeTransaction {
        val price = parseWhole(context, rupees, ProductField.SellingPrice)
        val product = requireActiveProduct(id)
        if (product.priceRupees != price) {
            repriceUnfinishedCarts(product, price)
            dao.updateProduct(product.copy(priceRupees = price))
            advanceRevision()
        }
    }

    private suspend fun repriceUnfinishedCarts(product: ProductRow, price: Long) {
        if (product.priceRupees != price) repriceUnfinishedCarts(mapOf(product.id to price))
    }

    private suspend fun repriceUnfinishedCarts(prices: Map<String, Long>): Boolean {
        if (prices.isEmpty()) return false
        val changedLines = dao.cartLines().filter { line ->
            prices[line.productId]?.let { it != line.quotedPriceRupees } == true &&
                !dao.hasFrozenSecondaryCart(line.cartId)
        }
        if (changedLines.isEmpty()) return false
        val affected = dao.cartLines().groupBy { it.cartId }
            .filterValues { cart -> cart.any { line -> line in changedLines } }
        try {
            affected.values.forEach { cart ->
                cart.fold(0L) { total, line ->
                    val linePrice = prices[line.productId] ?: line.quotedPriceRupees
                    Math.addExact(total, Math.multiplyExact(line.quantity, linePrice))
                }
            }
        } catch (_: ArithmeticException) {
            throw ShopValidation(ProductField.SellingPrice, context.getString(R.string.selling_price_makes_an_unfinished_cart))
        }
        changedLines.forEach { line -> dao.updateCartLine(line.copy(quotedPriceRupees = prices.getValue(line.productId))) }
        val carts = dao.carts().associateBy { it.id }
        affected.keys.forEach { cartId ->
            val cart = carts.getValue(cartId)
            dao.updateCart(cart.copy(editVersion = Math.addExact(cart.editVersion, 1)))
        }
        return true
    }

    internal fun observeArrivalHistory(productId: String, before: StockHistoryCursor? = null) =
        dao.observeArrivalPage(productId, before?.revision, before?.operationId, STOCK_HISTORY_PAGE_SIZE + 1)
            .map { rows ->
                checkActive()
                rows.toStockHistoryPage({ StockHistoryCursor(it.revision, it.operationId) }, ArrivalRow::toArrival)
            }

    internal fun observeCorrectionHistory(productId: String, before: StockHistoryCursor? = null) =
        dao.observeCorrectionPage(productId, before?.revision, before?.operationId, STOCK_HISTORY_PAGE_SIZE + 1)
            .map { rows ->
                checkActive()
                rows.toStockHistoryPage({ StockHistoryCursor(it.revision, it.operationId) }, CorrectionRow::toCorrection)
            }

    internal suspend fun correctionHistory(productId: String): List<StockCorrection> =
        activeTransaction { dao.correctionsForProduct(productId).map { it.toCorrection() } }

    suspend fun openingHistory(id: String): List<OpeningStock> = dao.openings(id).map { OpeningStock(it.quantity, it.recordedAt, it.buyingPriceRupees) }

    private suspend fun requireActiveProduct(id: String): ProductRow {
        val product = requireNotNull(dao.product(id)) { context.getString(R.string.choose_an_existing_stocked_product) }
        require(!product.deleted) { context.getString(R.string.product_lifecycle_read_only) }
        require(!product.archived) { context.getString(R.string.this_product_is_archived_choose_an) }
        return product
    }

    private suspend fun validateProduct(title: String, categoryId: String, existingId: String? = null) {
        if (title.isBlank()) throw ShopValidation(ProductField.Title, context.getString(R.string.enter_a_product_title))
        if (dao.categories().none { it.id == categoryId && (!it.deleted || existingId?.let { id -> dao.product(id)?.categoryId } == categoryId) })
            throw ShopValidation(ProductField.Category, context.getString(R.string.choose_a_category))
    }

    private suspend fun advanceRevision() {
        val state = requireNotNull(dao.state())
        dao.putState(state.copy(revision = Math.addExact(state.revision, 1)))
    }

    override fun close() = database.close()

    companion object {
        // Shared runtime is a property of the opened session, not the existence
        // of a local primary grant. The Debug demo opts into a separate local shop.
        suspend fun open(context: Context, name: String = "shop.db", primarySharedRuntime: Boolean = BuildConfig.PRIMARY_CHECKOUT_RUNTIME): Shop {
            val storage = ShopStorage(context.applicationContext, name)
            return storage.exclusive {
                val generation = storage.active
                val database = openDatabase(context, storage.database(generation))
                Shop(database, ProductPhotos(storage.photos(generation), context), storage.backups(generation), storage.drive(generation),
                    context.applicationContext, storage, generation, primarySharedRuntime).also {
                    try {
                        it.initialize()
                        ManagedRestoreStaging.cleanAbandoned(context, it.managedRestoreStagingDirectory())
                    } catch (error: Throwable) { database.close(); throw error }
                }
            }
        }
        internal fun openDatabase(context: Context, name: String): ShopDatabase =
            Room.databaseBuilder(context.applicationContext, ShopDatabase::class.java, name)
                .build()

        internal fun staged(context: Context, database: ShopDatabase, directory: java.io.File) =
            Shop(database, ProductPhotos(java.io.File(directory, "blobs"), context), directory, directory, context)
    }
}

internal class SaleStockNotReady : IllegalStateException()

class SimilarProduct(message: String) : IllegalArgumentException(message)

private fun parseCartQuantity(context: Context, value: String, productId: String, allowZero: Boolean = false): Long {
    val quantity = try { parseWhole(context, value, ProductField.CartQuantity) } catch (_: ShopValidation) { null }
    if (quantity == null || (!allowZero && quantity == 0L)) throw ShopValidation(ProductField.CartQuantity, context.getString(if (allowZero) R.string.cart_quantity_nonnegative else R.string.cart_quantity_must_be_a_positive), productId)
    return quantity
}

internal fun parseWhole(context: Context, value: String, field: ProductField): Long {
    val text = value.trim()
    if (!text.matches(Regex("[0-9]+"))) throw ShopValidation(field, context.getString(R.string.must_be_a_nonnegative_whole_number, context.getString(field.label)))
    return text.toLongOrNull() ?: throw ShopValidation(field, context.getString(R.string.exceeds_the_supported_whole_number_limit, context.getString(field.label)))
}

fun indianNumber(value: Long): String {
    val digits = value.toString()
    if (digits.length <= 3) return digits
    val prefix = digits.dropLast(3)
    val groups = prefix.reversed().chunked(2).joinToString(",").reversed()
    return "$groups,${digits.takeLast(3)}"
}

private fun decodeValue(row: AttributeValueRow): AttributeValue = when {
    row.textValue != null -> AttributeValue.Text(row.textValue)
    row.decimalValue != null -> AttributeValue.Decimal(row.decimalValue)
    else -> {
        val array = org.json.JSONArray(requireNotNull(row.choiceIds))
        AttributeValue.Choices((0 until array.length()).map { array.getString(it) }.toSet())
    }
}

/** Report only after Room returns. A matching replay did not deduct or add stock again. */
internal enum class StockWrite(private val step: String) {
    Arrival("arrival"), Correction("correction");

    fun report(changed: Boolean) {
        val outcome = if (changed) "committed" else "replayed"
        Timber.d("step=$step outcome=$outcome")
    }
}
