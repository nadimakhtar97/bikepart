package com.nadim.bikepart.shop

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "categories", indices = [Index(value = ["normalizedName"], unique = true)])
internal data class CategoryRow(@PrimaryKey val id: String, val name: String, val normalizedName: String, val position: Int, @ColumnInfo(defaultValue = "0") val deleted: Boolean = false)

@Entity(tableName = "products", foreignKeys = [ForeignKey(entity = CategoryRow::class, parentColumns = ["id"], childColumns = ["categoryId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("categoryId"), Index(value = ["sku"], unique = true)])
internal data class ProductRow(@PrimaryKey val id: String, val sku: String, val title: String, val categoryId: String, val description: String, val priceRupees: Long, val lowStockThreshold: Long? = null, @ColumnInfo(defaultValue = "0") val archived: Boolean = false, @ColumnInfo(defaultValue = "0") val buyingPriceRupees: Long = 0, @ColumnInfo(defaultValue = "0") val deleted: Boolean = false)

@Entity(tableName = "balances", foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)])
internal data class BalanceRow(@PrimaryKey val productId: String, val quantity: Long)

// Zero opening stock has a balance but no invented movement.
@Entity(tableName = "opening_stock", foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)])
internal data class OpeningRow(@PrimaryKey val productId: String, val quantity: Long, val recordedAt: Long, @ColumnInfo(defaultValue = "0") val buyingPriceRupees: Long = 0)

@Entity(tableName = "shop_state")
internal data class StateRow(@PrimaryKey val id: Int = 1, val datasetId: String, val revision: Long = 0, val appearance: String = "System", @ColumnInfo(defaultValue = "1") val normalizerVersion: Int = LookupNames.VERSION, @ColumnInfo(defaultValue = "'Package'") val labelMedia: String = "Package", @ColumnInfo(defaultValue = "1") val labelCopies: Long = 1)

@Entity(tableName = "category_attributes", foreignKeys = [ForeignKey(entity = CategoryRow::class, parentColumns = ["id"], childColumns = ["categoryId"], onDelete = ForeignKey.RESTRICT), ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("categoryId"), Index("productId"), Index(value = ["ownerKey", "normalizedName"], unique = true)])
internal data class AttributeRow(@PrimaryKey val id: String, val categoryId: String, val name: String, val normalizedName: String, val type: String, val required: Boolean, val unit: String, val productId: String? = null, @ColumnInfo(defaultValue = "''") val ownerKey: String = "category:$categoryId", @ColumnInfo(defaultValue = "0") val retired: Boolean = false)

@Entity(tableName = "attribute_options", foreignKeys = [ForeignKey(entity = AttributeRow::class, parentColumns = ["id"], childColumns = ["definitionId"], onDelete = ForeignKey.RESTRICT)], indices = [Index(value = ["definitionId", "normalizedName"], unique = true)])
internal data class OptionRow(@PrimaryKey val id: String, val definitionId: String, val name: String, val normalizedName: String, @ColumnInfo(defaultValue = "0") val retired: Boolean = false)

@Entity(tableName = "attribute_values", primaryKeys = ["productId", "definitionId", "historyId"], foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT), ForeignKey(entity = AttributeRow::class, parentColumns = ["id"], childColumns = ["definitionId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("definitionId")])
internal data class AttributeValueRow(val productId: String, val definitionId: String, val textValue: String?, val decimalValue: String?, val choiceIds: String?, @ColumnInfo(defaultValue = "''") val historyId: String = "")

@Entity(tableName = "motorcycle_makes", indices = [Index(value = ["normalizedName"], unique = true)])
internal data class MakeRow(@PrimaryKey val id: String, val name: String, val normalizedName: String, val retired: Boolean = false)

@Entity(tableName = "motorcycle_models", foreignKeys = [ForeignKey(entity = MakeRow::class, parentColumns = ["id"], childColumns = ["makeId"], onDelete = ForeignKey.RESTRICT)], indices = [Index(value = ["makeId", "normalizedName"], unique = true)])
internal data class ModelRow(@PrimaryKey val id: String, val makeId: String, val name: String, val normalizedName: String, val retired: Boolean = false)

@Entity(tableName = "storage_locations", indices = [Index(value = ["normalizedName"], unique = true)])
internal data class LocationRow(@PrimaryKey val id: String, val name: String, val normalizedName: String, val retired: Boolean = false)

@Entity(tableName = "product_fitments", primaryKeys = ["productId", "modelId"], foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT), ForeignKey(entity = ModelRow::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("modelId")])
internal data class FitmentRow(val productId: String, val modelId: String)

@Entity(tableName = "product_locations", primaryKeys = ["productId", "locationId"], foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT), ForeignKey(entity = LocationRow::class, parentColumns = ["id"], childColumns = ["locationId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("locationId")])
internal data class ProductLocationRow(val productId: String, val locationId: String)

@Entity(tableName = "product_photos", primaryKeys = ["productId", "position"], foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)])
internal data class ProductPhotoRow(val productId: String, val sha256: String, val sizeBytes: Long, val position: Int = 0)

@Entity(tableName = "product_templates", foreignKeys = [ForeignKey(entity = CategoryRow::class, parentColumns = ["id"], childColumns = ["categoryId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("categoryId")])
internal data class TemplateRow(@PrimaryKey val id: String, val categoryId: String, val catalog: String, val retired: Boolean = false)

// A count with no difference retains an audit row and has no movement.
@Entity(tableName = "stock_corrections", foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("productId")])
internal data class CorrectionRow(@PrimaryKey val operationId: String, val productId: String, val kind: String, val quantity: Long, val reason: String, val previousBalance: Long, val resultingBalance: Long, val movement: Long?, val recordedAt: Long, val revision: Long, @ColumnInfo(defaultValue = "0") val authorityEpoch: Long = 0, @ColumnInfo(defaultValue = "0") val authoritySequence: Long = 0)

@Entity(tableName = "carts", indices = [Index(value = ["originDeviceId", "number"], unique = true)])
internal data class CartRow(@PrimaryKey val id: String, val number: Long, val customer: String, val editVersion: Long,
    @ColumnInfo(defaultValue = "'{}'") val stockReductions: String = "{}",
    @ColumnInfo(defaultValue = "''") val originDeviceId: String = "",
    @ColumnInfo(defaultValue = "''") val originLabel: String = "",
    @ColumnInfo(defaultValue = "''") val customerPhone: String = "",
    @ColumnInfo(defaultValue = "''") val customerAddress: String = "")

@Entity(tableName = "cart_lines", primaryKeys = ["cartId", "productId"], foreignKeys = [ForeignKey(entity = CartRow::class, parentColumns = ["id"], childColumns = ["cartId"], onDelete = ForeignKey.CASCADE), ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("productId")])
internal data class CartLineRow(val cartId: String, val productId: String, val quantity: Long, val quotedPriceRupees: Long)

// The high-water mark validates cart numbers retained in carts and receipts.
@Entity(tableName = "cart_sequence")
internal data class CartSequenceRow(@PrimaryKey val id: Int = 1, val lastNumber: Long)

@Entity(tableName = "sales", indices = [Index(value = ["cartId"], unique = true)])
internal data class SaleRow(@PrimaryKey val id: String, val cartId: String, val cartNumber: Long,
    val customer: String, val recordedAt: Long, val revision: Long, val totalRupees: Long,
    val cashRupees: Long, val changeRupees: Long,
    @ColumnInfo(defaultValue = "''") val originDeviceId: String = "",
    @ColumnInfo(defaultValue = "''") val originLabel: String = "",
    @ColumnInfo(defaultValue = "''") val customerPhone: String = "",
    @ColumnInfo(defaultValue = "''") val cashierUid: String = "",
    @ColumnInfo(defaultValue = "0") val authorityEpoch: Long = 0,
    @ColumnInfo(defaultValue = "0") val authoritySequence: Long = 0)

// Receipt snapshots and their stock movements have no update/delete API.
@Entity(tableName = "sale_lines", primaryKeys = ["saleId", "productId"], foreignKeys = [ForeignKey(entity = SaleRow::class, parentColumns = ["id"], childColumns = ["saleId"], onDelete = ForeignKey.RESTRICT), ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("productId")])
internal data class SaleLineRow(val saleId: String, val productId: String, val sku: String, val title: String,
    val category: String, val description: String, val fitment: String, val quantity: Long,
    val quotedPriceRupees: Long, val previousBalance: Long, val resultingBalance: Long, val movement: Long)

@Entity(tableName = "offline_allocations")
internal data class OfflineAllocationRow(
    @PrimaryKey val productId: String,
    val designationId: String,
    val remaining: Long,
)

@Entity(tableName = "offline_sale_queue")
internal data class OfflineSaleRow(
    @PrimaryKey val saleId: String,
    val designationId: String,
    val actorUid: String,
    val revision: Long,
)

// Read-only projections and filters must resolve the same label. Never update sales.cartNumber.
private const val SALE_DISPLAY_NUMBER =
    "COALESCE((SELECT ordinal FROM draft_numbers WHERE draft_numbers.cartId = sales.cartId), sales.cartNumber)"

private const val SALES_FILTER = """
    (:from IS NULL OR recordedAt >= :from) AND (:before IS NULL OR recordedAt < :before)
    AND (:pattern IS NULL OR id GLOB :pattern OR customer GLOB :pattern
         OR (:prefix || $SALE_DISPLAY_NUMBER || :suffix) GLOB :pattern)
"""

private const val DASHBOARD_SCOPE = "r.datasetId = :datasetId AND r.liveEpoch = :liveEpoch AND r.installationId = :installationId"
private const val DASHBOARD_INCOMING = """r.direction = 'incoming' AND r.authorityEpoch = :primaryEpoch
    AND r.checkoutFence = :primaryFence AND r.projectId = :primaryProject AND r.shopId = :primaryShop"""
private const val CHECKOUT_DASHBOARD = DASHBOARD_SCOPE + """ AND ((r.direction = 'outgoing' AND r.actorUid = :actorUid
    AND r.cashierUid = :actorUid AND r.originInstallationId = :installationId) OR (""" + DASHBOARD_INCOMING + "))"
private const val STOCK_DASHBOARD = DASHBOARD_SCOPE + """ AND r.kind IN ('arrival','correction','archive','delete','restore','opening') AND
    ((r.direction = 'outgoing' AND r.actorUid = :actorUid AND r.requesterUid = :actorUid AND r.originInstallationId = :installationId
    AND ((r.kind = 'arrival' AND :canReceive) OR (r.kind = 'correction' AND :canCorrect) OR
         (r.kind IN ('archive','delete','opening') AND :canEdit) OR (r.kind = 'restore' AND :canRestore))) OR (""" + DASHBOARD_INCOMING + "))"

@Dao
internal interface ShopDao {
    @Query("SELECT * FROM customer_contacts ORDER BY phone")
    suspend fun customerContacts(): List<CustomerContactRow>
    @Query("SELECT * FROM customer_contacts WHERE phone = :phone")
    suspend fun customerContact(phone: String): CustomerContactRow?
    @Query("SELECT * FROM customer_contacts WHERE phone LIKE '%' || :digits || '%' ORDER BY CASE WHEN phone = :digits THEN 0 WHEN phone LIKE :digits || '%' THEN 1 ELSE 2 END, phone LIMIT 8")
    suspend fun findCustomerContacts(digits: String): List<CustomerContactRow>
    @Upsert suspend fun putCustomerContact(row: CustomerContactRow)
    @Query("SELECT * FROM customer_contact_outbox ORDER BY saleId")
    suspend fun customerContactOutbox(): List<CustomerContactOutboxRow>
    @Query("SELECT * FROM customer_contact_outbox WHERE rejected = 0 ORDER BY saleId")
    fun observeCustomerContactOutbox(): Flow<List<CustomerContactOutboxRow>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun enqueueCustomerContact(row: CustomerContactOutboxRow)
    @Query("UPDATE customer_contact_outbox SET epoch = :epoch WHERE saleId = :saleId AND epoch IS NULL AND actorUid = :actorUid AND datasetId = :datasetId")
    suspend fun bindCustomerContact(saleId: String, actorUid: String, datasetId: String, epoch: String): Int
    @Query("DELETE FROM customer_contact_outbox WHERE saleId = :saleId AND actorUid = :actorUid AND datasetId = :datasetId AND epoch = :epoch")
    suspend fun acknowledgeCustomerContact(saleId: String, actorUid: String, datasetId: String, epoch: String): Int
    @Query("UPDATE customer_contact_outbox SET rejected = 1 WHERE saleId = :saleId AND actorUid = :actorUid AND datasetId = :datasetId AND epoch = :epoch")
    suspend fun rejectCustomerContact(saleId: String, actorUid: String, datasetId: String, epoch: String): Int

    @Insert suspend fun insertDraftNumber(row: DraftNumberRow)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun importDraftNumber(row: DraftNumberRow): Long

    @Query("SELECT * FROM draft_numbers WHERE cartId = :id")
    suspend fun draftNumber(id: String): DraftNumberRow?

    @Query("SELECT MAX(ordinal) FROM draft_numbers WHERE origin = :origin AND day = :day")
    suspend fun lastDraftNumber(origin: String, day: String): Long?

    @Query("UPDATE draft_numbers SET ordinal = :ordinal WHERE cartId = :id AND ordinal IS NULL")
    suspend fun assignDraftNumber(id: String, ordinal: Long): Int

    @Query("DELETE FROM draft_numbers WHERE cartId = :id AND ordinal IS NULL")
    suspend fun removePreview(id: String): Int

    @Query("""SELECT d.cartId, d.origin, d.day, COALESCE(d.ordinal,
        (SELECT COALESCE(MAX(n.ordinal), 0) + 1 FROM draft_numbers n
         WHERE n.origin = d.origin AND n.day = d.day)) AS ordinal
        FROM carts c JOIN draft_numbers d ON d.cartId = c.id""")
    suspend fun activeDraftNumbers(): List<DraftNumberRow>

    @Query("SELECT * FROM live_sync_enrollments WHERE datasetId = :datasetId AND actorUid = :actorUid")
    suspend fun liveSyncEnrollment(datasetId: String, actorUid: String): LiveSyncEnrollmentRow?
    @Query("SELECT EXISTS (SELECT 1 FROM live_sync_enrollments WHERE datasetId = :datasetId)")
    suspend fun hasLiveSyncEnrollment(datasetId: String): Boolean
    @Query("SELECT * FROM live_sync_enrollments WHERE datasetId = :datasetId")
    suspend fun liveSyncEnrollmentsForDataset(datasetId: String): List<LiveSyncEnrollmentRow>
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLiveSyncEnrollment(row: LiveSyncEnrollmentRow)
    @Query("SELECT * FROM live_sync_outbox WHERE operationId = :operationId")
    suspend fun liveSyncOperation(operationId: String): LiveSyncOutboxRow?
    @Query("UPDATE live_sync_outbox SET epoch = :epoch, state = 'pending' WHERE operationId = :operationId AND actorUid = :actorUid AND datasetId = :datasetId AND payloadDigest = :expectedDigest AND epoch IS NULL AND state = 'awaiting-enrollment'")
    suspend fun bindLiveSync(operationId: String, actorUid: String, datasetId: String, epoch: String, expectedDigest: String): Int
    @Query("UPDATE live_sync_outbox SET state = :state, errorCode = :errorCode WHERE operationId = :operationId AND payloadDigest = :payloadDigest")
    suspend fun markLiveSyncState(operationId: String, payloadDigest: String, state: String, errorCode: String?): Int
    @Query("SELECT * FROM live_sync_outbox ORDER BY editedAtMillis, counter, operationId")
    suspend fun liveSyncOutbox(): List<LiveSyncOutboxRow>
    @Query("SELECT * FROM live_sync_outbox ORDER BY editedAtMillis, counter, operationId")
    fun observeLiveSyncOutbox(): Flow<List<LiveSyncOutboxRow>>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun enqueueLiveSync(row: LiveSyncOutboxRow)
    @Query("DELETE FROM live_sync_outbox WHERE operationId = :operationId AND payloadDigest = :payloadDigest")
    suspend fun acknowledgeLiveSync(operationId: String, payloadDigest: String): Int
    @Query("SELECT * FROM live_sync_clock WHERE id = 1") suspend fun liveSyncClock(): LiveSyncClockRow?
    @Upsert suspend fun putLiveSyncClock(row: LiveSyncClockRow)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun initializeLiveSyncClock(row: LiveSyncClockRow)
    @Query("SELECT * FROM live_record_versions ORDER BY audience, recordKey")
    suspend fun liveRecordVersions(): List<LiveRecordVersionRow>
    @Query("SELECT * FROM live_record_versions WHERE audience = :audience AND recordKey = :recordKey")
    suspend fun liveRecordVersion(audience: String, recordKey: String): LiveRecordVersionRow?
    @Upsert suspend fun putLiveRecordVersion(row: LiveRecordVersionRow)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertLiveSyncInbox(row: LiveSyncInboxRow)
    @Query("SELECT * FROM live_sync_inbox ORDER BY epoch, audience, revision, chunkId")
    suspend fun liveSyncInbox(): List<LiveSyncInboxRow>
    @Query("DELETE FROM live_sync_inbox WHERE epoch = :epoch AND audience = :audience AND revision = :revision")
    suspend fun deleteLiveSyncInbox(epoch: String, audience: String, revision: Long)
    @Query("SELECT * FROM live_sync_checkpoints WHERE epoch = :epoch AND audience = :audience")
    suspend fun liveSyncCheckpoint(epoch: String, audience: String): LiveSyncCheckpointRow?
    @Upsert suspend fun putLiveSyncCheckpoint(row: LiveSyncCheckpointRow)
    @Query("SELECT * FROM live_sync_errors ORDER BY observedAtMillis, id")
    fun observeLiveSyncErrors(): Flow<List<LiveSyncErrorRow>>
    @Query("SELECT * FROM live_sync_errors WHERE id = :id")
    suspend fun liveSyncError(id: String): LiveSyncErrorRow?
    @Upsert suspend fun putLiveSyncError(row: LiveSyncErrorRow)
    @Query("UPDATE live_sync_errors SET retryState = 'resolved' WHERE id = :id AND retryState = 'waiting'")
    suspend fun resolveLiveSyncError(id: String)

    @androidx.room.Transaction
    suspend fun localOriginDeviceId(): String {
        initializeLiveSyncClock(LiveSyncClockRow(deviceId = java.util.UUID.randomUUID().toString()))
        return requireNotNull(liveSyncClock()).deviceId.also { require(it.isNotBlank()) }
    }
    @Query("SELECT * FROM live_sync_checkpoints WHERE audience = 'public'")
    fun observePublicCatalogProgress(): kotlinx.coroutines.flow.Flow<List<LiveSyncCheckpointRow>>
    @Query("DELETE FROM attribute_options") suspend fun deletePristineOptions()
    @Query("DELETE FROM category_attributes") suspend fun deletePristineAttributes()
    @Query("DELETE FROM categories") suspend fun deletePristineCategories()


    @Query("SELECT * FROM products WHERE categoryId = :categoryId") suspend fun productsInCategory(categoryId: String): List<ProductRow>
    @Query("SELECT * FROM products WHERE id = :id") suspend fun product(id: String): ProductRow?
    @Query("SELECT * FROM products WHERE id IN (:ids)") suspend fun checkoutProducts(ids: List<String>): List<ProductRow>
    @Query("SELECT * FROM balances WHERE productId IN (:ids)") suspend fun checkoutBalances(ids: List<String>): List<BalanceRow>
    @Query("SELECT * FROM categories WHERE id IN (:ids)") suspend fun checkoutCategories(ids: List<String>): List<CategoryRow>
    @Query("SELECT * FROM product_fitments WHERE productId IN (:ids)") suspend fun checkoutFitments(ids: List<String>): List<FitmentRow>
    @Query("SELECT * FROM motorcycle_models WHERE id IN (:ids)") suspend fun checkoutModels(ids: List<String>): List<ModelRow>
    @Query("SELECT * FROM motorcycle_makes WHERE id IN (:ids)") suspend fun checkoutMakes(ids: List<String>): List<MakeRow>
    @Query("SELECT * FROM cart_lines WHERE cartId = :id ORDER BY productId") suspend fun checkoutCartLines(id: String): List<CartLineRow>
    @Query("SELECT * FROM cart_lines WHERE productId IN (:ids)") suspend fun checkoutAffectedCartLines(ids: List<String>): List<CartLineRow>

    @Query("SELECT modelId FROM product_fitments WHERE productId = :id ORDER BY modelId")
    suspend fun productModelIds(id: String): List<String>
    @Query("SELECT locationId FROM product_locations WHERE productId = :id ORDER BY locationId")
    suspend fun productLocationIds(id: String): List<String>
    @Query("SELECT * FROM attribute_values WHERE productId = :id ORDER BY definitionId, historyId")
    suspend fun catalogValues(id: String): List<AttributeValueRow>
    @Query("SELECT SUM(quantity) FROM opening_stock WHERE productId = :id")
    suspend fun catalogOpeningStock(id: String): Long?
    @Query("""SELECT EXISTS(SELECT 1 FROM products) OR EXISTS(SELECT 1 FROM balances)
        OR EXISTS(SELECT 1 FROM sales) OR EXISTS(SELECT 1 FROM opening_stock)
        OR EXISTS(SELECT 1 FROM stock_arrivals) OR EXISTS(SELECT 1 FROM stock_corrections)
        OR EXISTS(SELECT 1 FROM carts) OR EXISTS(SELECT 1 FROM stock_sync_outbox)
        OR EXISTS(SELECT 1 FROM stock_sync_heads) OR EXISTS(SELECT 1 FROM online_checkout_receipts)
        OR EXISTS(SELECT 1 FROM offline_allocations) OR EXISTS(SELECT 1 FROM offline_sale_queue)
        OR EXISTS(SELECT 1 FROM primary_stock_ledger) OR EXISTS(SELECT 1 FROM secondary_checkout_requests) OR EXISTS(SELECT 1 FROM secondary_stock_requests) OR EXISTS(SELECT 1 FROM primary_stock_projection) OR EXISTS(SELECT 1 FROM primary_stock_projection_cursor) OR EXISTS(SELECT 1 FROM primary_stock_snapshot_progress) OR EXISTS(SELECT 1 FROM primary_history_cursor)""")
    suspend fun hasNonemptyPrimaryBaseline(): Boolean
    @Query("""SELECT EXISTS(SELECT 1 FROM primary_local_authority) OR EXISTS(SELECT 1 FROM primary_activation_pending)
        OR EXISTS(SELECT 1 FROM primary_stock_ledger) OR EXISTS(SELECT 1 FROM secondary_checkout_requests)
        OR EXISTS(SELECT 1 FROM secondary_stock_requests) OR EXISTS(SELECT 1 FROM workspace_access_proof)
        OR EXISTS(SELECT 1 FROM carts) OR EXISTS(SELECT 1 FROM stock_sync_outbox)
        OR EXISTS(SELECT 1 FROM offline_allocations) OR EXISTS(SELECT 1 FROM offline_sale_queue)
        OR EXISTS(SELECT 1 FROM online_checkout_receipts) OR EXISTS(SELECT 1 FROM customer_contact_outbox)
        OR EXISTS(SELECT 1 FROM live_sync_outbox) OR EXISTS(SELECT 1 FROM live_sync_enrollments)""")
    suspend fun hasPrimarySetupLocalWrites(): Boolean
    @Query("SELECT EXISTS(SELECT 1 FROM live_record_versions WHERE audience = 'private')")
    suspend fun hasPrivateSetupRecords(): Boolean

    @Query("""SELECT EXISTS(SELECT 1 FROM secondary_checkout_requests WHERE direction = 'incoming' AND state NOT IN ('applied','rejected'))
        OR EXISTS(SELECT 1 FROM secondary_stock_requests WHERE direction = 'incoming' AND state NOT IN ('confirmed','rejected'))""")
    suspend fun hasUnfinishedPrimaryClaims(): Boolean

    @Query("""SELECT EXISTS(SELECT 1 FROM primary_stock_ledger) OR EXISTS(SELECT 1 FROM stock_sync_outbox)
        OR EXISTS(SELECT 1 FROM offline_allocations) OR EXISTS(SELECT 1 FROM offline_sale_queue)
        OR EXISTS(SELECT 1 FROM online_checkout_receipts) OR EXISTS(SELECT 1 FROM customer_contact_outbox)
        OR EXISTS(SELECT 1 FROM live_sync_outbox WHERE state IN ('awaiting-enrollment','pending','awaiting-result','rejected-awaiting-apply'))
        OR EXISTS(SELECT 1 FROM secondary_checkout_requests WHERE state NOT IN ('applied','rejected','cancelled','terminal-closed')
            OR (direction = 'outgoing' AND state = 'rejected' AND rejectionReason = 'cart-already-sold'))
        OR EXISTS(SELECT 1 FROM secondary_stock_requests WHERE state NOT IN ('confirmed','rejected','cancelled'))""")
    suspend fun hasUnresolvedPrimaryReplacementWork(): Boolean

    @Query("SELECT * FROM primary_activation_pending WHERE id = 1")
    suspend fun primaryActivationPending(): PrimaryActivationPendingRow?
    @Upsert suspend fun putPrimaryActivationPending(row: PrimaryActivationPendingRow)
    @Query("DELETE FROM primary_activation_pending")
    suspend fun clearPrimaryActivationPending()

    @Query("SELECT * FROM primary_local_authority WHERE id = 1")
    suspend fun primaryAuthority(): PrimaryLocalAuthorityRow?
    @Upsert suspend fun putPrimaryAuthority(row: PrimaryLocalAuthorityRow)
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPrimaryLedger(row: PrimaryStockLedgerRow)
    @Query("SELECT * FROM primary_stock_ledger WHERE operationId = :operationId")
    suspend fun primaryLedgerOperation(operationId: String): PrimaryStockLedgerRow?
    @Query("SELECT * FROM primary_stock_ledger WHERE kind = 'catalog-stock' AND productId = :productId ORDER BY sequence")
    suspend fun primaryCatalogRows(productId: String): List<PrimaryStockLedgerRow>
    @Query("SELECT * FROM primary_stock_ledger WHERE acknowledged = 0 ORDER BY sequence LIMIT :limit")
    suspend fun pendingPrimaryLedger(limit: Int): List<PrimaryStockLedgerRow>
    @Query("SELECT operationId FROM primary_stock_ledger WHERE acknowledged = 0 ORDER BY sequence LIMIT 200")
    fun observePendingPrimaryLedgerIds(): Flow<List<String>>
    @Query("UPDATE primary_stock_ledger SET acknowledged = 1 WHERE operationId = :operationId")
    suspend fun markPrimaryLedgerAcknowledged(operationId: String)

    // One indexed join proves full coverage without materializing a 50k-row
    // catalog or issuing one read per product. Extra heads also fail closed.
    @Query("""SELECT EXISTS(SELECT 1 FROM products p
        LEFT JOIN balances b ON b.productId = p.id
        LEFT JOIN primary_stock_projection h ON h.productId = p.id
        WHERE b.productId IS NULL OR h.productId IS NULL OR b.quantity != h.onHand
          OR h.projectId != :project OR h.shopId != :shop OR h.datasetId != :dataset
          OR h.liveEpoch != :epoch OR h.checkoutFence != :fence OR h.authorityEpoch != :authorityEpoch
          OR h.revision < 1 OR h.revision > :sequence OR h.onHand < 0 OR (p.archived = 1 AND h.onHand != 0))
        OR EXISTS(SELECT 1 FROM primary_stock_projection h LEFT JOIN products p ON p.id = h.productId WHERE p.id IS NULL)""")
    suspend fun incompletePrimarySetupStock(project: String, shop: String, dataset: String, epoch: String,
        fence: Long, authorityEpoch: Long, sequence: Long): Boolean

    @Query("""SELECT EXISTS(SELECT 1 FROM primary_stock_projection WHERE projectId != :project OR shopId != :shop
        OR datasetId != :dataset OR liveEpoch != :epoch OR checkoutFence != :fence OR authorityEpoch != :oldEpoch
        OR revision < 1 OR revision > :confirmed OR onHand < 0)""")
    suspend fun invalidPrimaryProjectionFence(project: String, shop: String, dataset: String, epoch: String,
        fence: Long, oldEpoch: Long, confirmed: Long): Boolean
    @Query("""SELECT EXISTS(SELECT 1 FROM primary_stock_projection WHERE projectId != :project OR shopId != :shop
        OR datasetId != :dataset OR liveEpoch != :epoch OR checkoutFence != :fence OR authorityEpoch < 1
        OR authorityEpoch > :maxEpoch OR revision < 1 OR revision > :confirmed OR onHand < 0)""")
    suspend fun invalidPrimaryProjectionScope(project: String, shop: String, dataset: String, epoch: String,
        fence: Long, maxEpoch: Long, confirmed: Long): Boolean
    @Query("SELECT EXISTS(SELECT 1 FROM primary_stock_projection WHERE authorityEpoch < :epoch)")
    suspend fun hasOlderPrimaryProjectionHeads(epoch: Long): Boolean
    @Query("UPDATE primary_stock_projection SET authorityEpoch = :nextEpoch WHERE authorityEpoch = :oldEpoch")
    suspend fun rebindPrimaryProjectionEpoch(oldEpoch: Long, nextEpoch: Long)
    @Query("DELETE FROM primary_stock_projection")
    suspend fun clearPrimaryProjectionHeads()
    @Query("DELETE FROM primary_stock_projection_cursor")
    suspend fun clearPrimaryProjectionCursor()
    @Query("DELETE FROM primary_stock_snapshot_progress")
    suspend fun clearPrimarySnapshotProgress()
    @Query("DELETE FROM primary_history_cursor")
    suspend fun clearPrimaryHistoryCursor()

    @Query("SELECT * FROM primary_stock_projection WHERE productId IN (:ids)")
    suspend fun primaryStockProjections(ids: List<String>): List<PrimaryStockProjectionRow>
    @Upsert suspend fun putPrimaryStockProjection(row: PrimaryStockProjectionRow)
    @Query("SELECT * FROM primary_stock_projection_cursor WHERE id = 1")
    suspend fun primaryStockProjectionCursor(): PrimaryStockProjectionCursorRow?
    @Upsert suspend fun putPrimaryStockProjectionCursor(row: PrimaryStockProjectionCursorRow)
    @Query("SELECT * FROM primary_stock_snapshot_progress WHERE id = 1")
    suspend fun primaryStockSnapshotProgress(): PrimaryStockSnapshotProgressRow?
    @Upsert suspend fun putPrimaryStockSnapshotProgress(row: PrimaryStockSnapshotProgressRow)
    @Query("SELECT * FROM primary_history_cursor WHERE id = 1")
    suspend fun primaryHistoryCursor(): PrimaryHistoryCursorRow?
    @Upsert suspend fun putPrimaryHistoryCursor(row: PrimaryHistoryCursorRow)
    @Query("SELECT * FROM workspace_access_proof WHERE id = 1")
    suspend fun workspaceAccessProof(): WorkspaceAccessProofRow?
    @Upsert suspend fun putWorkspaceAccessProof(row: WorkspaceAccessProofRow)

    @Query("SELECT 'checkout' AS kind, r.direction, r.state, COUNT(*) AS count FROM secondary_checkout_requests r WHERE " +
        CHECKOUT_DASHBOARD + " GROUP BY r.direction, r.state")
    suspend fun checkoutDashboardCounts(actorUid: String, installationId: String, datasetId: String, liveEpoch: String,
        primaryEpoch: Long?, primaryFence: Long?, primaryProject: String?, primaryShop: String?): List<com.nadim.bikepart.sync.PrimaryRequestCount>
    @Query("""SELECT r.requestId, r.cartId AS subjectId, 'checkout' AS kind, r.direction, r.state, r.rejectionReason,
        COALESCE((SELECT number FROM carts WHERE id = r.cartId), (SELECT cartNumber FROM sales WHERE cartId = r.cartId LIMIT 1)) AS cartNumber,
        NULL AS productTitle FROM secondary_checkout_requests r WHERE r.direction = :direction AND """ + CHECKOUT_DASHBOARD +
        " ORDER BY r.rowid DESC LIMIT 20")
    suspend fun checkoutDashboardRecent(actorUid: String, installationId: String, datasetId: String, liveEpoch: String,
        primaryEpoch: Long?, primaryFence: Long?, primaryProject: String?, primaryShop: String?, direction: String): List<com.nadim.bikepart.sync.PrimaryRequestDashboardItem>
    @Query("SELECT r.kind, r.direction, r.state, COUNT(*) AS count FROM secondary_stock_requests r WHERE " +
        STOCK_DASHBOARD + " GROUP BY r.kind, r.direction, r.state")
    suspend fun stockDashboardCounts(actorUid: String, installationId: String, datasetId: String, liveEpoch: String,
        primaryEpoch: Long?, primaryFence: Long?, primaryProject: String?, primaryShop: String?, canReceive: Boolean,
        canCorrect: Boolean, canEdit: Boolean, canRestore: Boolean): List<com.nadim.bikepart.sync.PrimaryRequestCount>
    @Query("""SELECT r.requestId, r.productId AS subjectId, r.kind, r.direction, r.state, r.rejectionReason,
        NULL AS cartNumber, (SELECT title FROM products WHERE id = r.productId) AS productTitle
        FROM secondary_stock_requests r WHERE r.direction = :direction AND """ + STOCK_DASHBOARD + " ORDER BY r.rowid DESC LIMIT 20")
    suspend fun stockDashboardRecent(actorUid: String, installationId: String, datasetId: String, liveEpoch: String,
        primaryEpoch: Long?, primaryFence: Long?, primaryProject: String?, primaryShop: String?, canReceive: Boolean,
        canCorrect: Boolean, canEdit: Boolean, canRestore: Boolean, direction: String): List<com.nadim.bikepart.sync.PrimaryRequestDashboardItem>

    @Query("SELECT * FROM secondary_checkout_requests WHERE requestId = :requestId")
    suspend fun secondaryCheckoutRequest(requestId: String): SecondaryCheckoutRequestRow?
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSecondaryCheckoutRequest(row: SecondaryCheckoutRequestRow)
    @Update suspend fun updateSecondaryCheckoutRequest(row: SecondaryCheckoutRequestRow)
    @Query("""SELECT EXISTS(SELECT 1 FROM secondary_checkout_requests WHERE cartId = :cartId AND direction = 'outgoing'
        AND (state IN ('unsent','submit-pending','pending','claimed','confirmed') OR (state = 'rejected' AND rejectionReason IN ('cart-already-sold','primary-lost-review'))))""")
    suspend fun hasFrozenSecondaryCart(cartId: String): Boolean
    @Query("""SELECT * FROM secondary_checkout_requests WHERE cartId = :cartId AND direction = 'outgoing'
        AND actorUid = :actorUid AND (state IN ('unsent','submit-pending','pending','claimed','confirmed')
        OR (state = 'rejected' AND rejectionReason IN ('cart-already-sold','primary-lost-review'))) LIMIT 1""")
    suspend fun pendingPrimaryCheckoutForCart(cartId: String, actorUid: String): SecondaryCheckoutRequestRow?
    @Query("""SELECT requestId, cartId, state, rejectionReason FROM secondary_checkout_requests
        WHERE cartId = :cartId AND direction = 'outgoing' AND actorUid = :actorUid
        AND datasetId = (SELECT datasetId FROM shop_state WHERE id = 1)
        ORDER BY rowid DESC LIMIT 1""")
    fun observePrimaryCheckoutNotice(cartId: String, actorUid: String): Flow<com.nadim.bikepart.sync.PrimaryCheckoutNotice?>
    @Query("""SELECT * FROM secondary_checkout_requests WHERE direction = :direction AND (state IN
        ('unsent','submit-pending','pending','claimed','local-sale','local-rejected','confirmed') OR (state = 'rejected' AND rejectionReason = 'cart-already-sold'))
        ORDER BY requestId LIMIT :limit""")
    suspend fun pendingSecondaryCheckoutRequests(direction: String, limit: Int): List<SecondaryCheckoutRequestRow>
    @Query("""SELECT requestId || ':' || state FROM secondary_checkout_requests WHERE state IN
        ('unsent','submit-pending','pending','claimed','local-sale','local-rejected','confirmed')
        OR (state = 'rejected' AND rejectionReason = 'cart-already-sold') ORDER BY requestId LIMIT 200""")
    fun observePendingPrimaryRequestStates(): Flow<List<String>>
    @Query("""SELECT * FROM secondary_checkout_requests WHERE direction = :direction AND actorUid = :actorUid
        AND installationId = :installationId AND datasetId = :datasetId AND liveEpoch = :liveEpoch
        AND authorityEpoch = :epoch AND checkoutFence = :fence AND (state IN
        ('unsent','submit-pending','pending','claimed','local-sale','local-rejected','confirmed') OR (state = 'rejected' AND rejectionReason = 'cart-already-sold'))
        ORDER BY requestId LIMIT :limit""")
    suspend fun pendingActorSecondaryCheckoutRequests(direction: String, actorUid: String, installationId: String,
        datasetId: String, liveEpoch: String, epoch: Long, fence: Long, limit: Int): List<SecondaryCheckoutRequestRow>

    @Query("""SELECT * FROM secondary_checkout_requests WHERE direction = 'outgoing' AND actorUid = :actorUid
        AND installationId = :installationId AND projectId = :project AND shopId = :shop
        AND datasetId = :dataset AND liveEpoch = :liveEpoch AND checkoutFence = :fence AND authorityEpoch < :epoch
        AND (state IN ('unsent','submit-pending','pending','claimed','confirmed') OR (state = 'rejected' AND rejectionReason = 'cart-already-sold'))
        ORDER BY requestId LIMIT 20""")
    suspend fun pendingHistoricalCheckoutRequests(actorUid: String, installationId: String, project: String, shop: String,
        dataset: String, liveEpoch: String, fence: Long, epoch: Long): List<SecondaryCheckoutRequestRow>
    @Query("""SELECT * FROM secondary_stock_requests WHERE direction = 'outgoing' AND actorUid = :actorUid
        AND installationId = :installationId AND projectId = :project AND shopId = :shop
        AND datasetId = :dataset AND liveEpoch = :liveEpoch AND checkoutFence = :fence AND authorityEpoch < :epoch
        AND state IN ('unsent','submit-pending','pending','claimed') ORDER BY requestId LIMIT 20""")
    suspend fun pendingHistoricalStockRequests(actorUid: String, installationId: String, project: String, shop: String,
        dataset: String, liveEpoch: String, fence: Long, epoch: Long): List<SecondaryStockRequestRow>

    @Query("SELECT * FROM secondary_stock_requests WHERE requestId = :requestId")
    suspend fun secondaryStockRequest(requestId: String): SecondaryStockRequestRow?
    @Query("""SELECT requestId, productId, kind, state, rejectionReason FROM secondary_stock_requests
        WHERE requestId = :requestId AND direction = 'outgoing' AND actorUid = :actorUid
        AND datasetId = (SELECT datasetId FROM shop_state WHERE id = 1)""")
    fun observePrimaryStockNotice(requestId: String, actorUid: String): Flow<com.nadim.bikepart.sync.PrimaryStockNotice?>
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSecondaryStockRequest(row: SecondaryStockRequestRow)
    @Update suspend fun updateSecondaryStockRequest(row: SecondaryStockRequestRow)
    @Query("""SELECT * FROM secondary_stock_requests WHERE direction = :direction AND actorUid = :actorUid
        AND installationId = :installationId AND datasetId = :datasetId AND liveEpoch = :liveEpoch
        AND authorityEpoch = :epoch AND checkoutFence = :fence
        AND state IN ('unsent','submit-pending','pending','claimed','local-movement','local-rejected')
        ORDER BY requestId LIMIT :limit""")
    suspend fun pendingActorSecondaryStockRequests(direction: String, actorUid: String, installationId: String,
        datasetId: String, liveEpoch: String, epoch: Long, fence: Long, limit: Int): List<SecondaryStockRequestRow>
    @Query("""SELECT requestId || ':' || state FROM secondary_stock_requests WHERE state IN
        ('unsent','submit-pending','pending','claimed','local-movement','local-rejected') ORDER BY requestId""")
    fun observePendingPrimaryStockRequestStates(): Flow<List<String>>

    @Query("SELECT * FROM offline_allocations") suspend fun offlineAllocations(): List<OfflineAllocationRow>
    @Query("DELETE FROM offline_allocations") suspend fun clearOfflineAllocations()
    @Query("DELETE FROM offline_allocations WHERE productId = :productId") suspend fun deleteOfflineAllocation(productId: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putOfflineAllocations(rows: List<OfflineAllocationRow>)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putOfflineAllocation(row: OfflineAllocationRow)
    @Insert suspend fun enqueueOfflineSale(row: OfflineSaleRow)
    @Query("SELECT * FROM offline_sale_queue ORDER BY revision")
    suspend fun queuedOfflineSales(): List<OfflineSaleRow>
    @Query("DELETE FROM offline_sale_queue WHERE saleId = :saleId")
    suspend fun acknowledgeOfflineSale(saleId: String)

    @Query("SELECT * FROM stock_sync_outbox ORDER BY revision, kind != '$ONLINE_CHECKOUT_ATTEMPT', operationId")
    fun observeStockSyncOutbox(): Flow<List<StockSyncOutboxRow>>
    @Query("SELECT * FROM stock_sync_outbox ORDER BY revision, kind != '$ONLINE_CHECKOUT_ATTEMPT', operationId")
    suspend fun stockSyncOutbox(): List<StockSyncOutboxRow>
    @Query("SELECT * FROM stock_sync_outbox WHERE operationId = :operationId")
    suspend fun stockSyncOperation(operationId: String): StockSyncOutboxRow?
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun enqueueStockSync(row: StockSyncOutboxRow)
    @Query("DELETE FROM stock_sync_outbox WHERE operationId = :operationId")
    suspend fun acknowledgeStockSync(operationId: String)
    @Query("UPDATE stock_sync_outbox SET conflict = :conflict, remoteBalance = :remoteBalance WHERE operationId = :operationId")
    suspend fun markStockSyncConflict(operationId: String, conflict: String, remoteBalance: Long)
    @Query("""
        UPDATE stock_sync_outbox SET conflict = NULL, remoteBalance = NULL
        WHERE operationId = :operationId AND actorUid = :actorUid AND datasetId = :datasetId AND conflict = :reason
    """)
    suspend fun retryStockSync(operationId: String, actorUid: String, datasetId: String, reason: String)
    @Query("SELECT * FROM stock_sync_heads WHERE productId = :productId")
    suspend fun stockSyncHead(productId: String): StockSyncHead?
    @Query("SELECT productId FROM stock_sync_heads WHERE datasetId = :datasetId")
    suspend fun stockSyncProducts(datasetId: String): List<String>
    @Upsert suspend fun putStockSyncHead(row: StockSyncHead)

    @Query("SELECT * FROM stock_arrivals ORDER BY revision") suspend fun arrivals(): List<ArrivalRow>
    @Query("""
        SELECT * FROM stock_arrivals WHERE productId = :productId
        AND (:revision IS NULL OR revision < :revision OR (revision = :revision AND operationId < :operationId))
        ORDER BY revision DESC, operationId DESC LIMIT :limit
    """)
    fun observeArrivalPage(productId: String, revision: Long?, operationId: String?, limit: Int): Flow<List<ArrivalRow>>
    @Query("SELECT * FROM stock_arrivals WHERE operationId = :id") suspend fun arrival(id: String): ArrivalRow?
    @Insert suspend fun insertArrival(row: ArrivalRow)
    @Query("UPDATE stock_arrivals SET unitCostRupees = :cost, historyCostVerified = 1 WHERE operationId = :id AND historyCostVerified = 0")
    suspend fun verifyHistoricalArrivalCost(id: String, cost: Long): Int
    @Query("SELECT * FROM sales ORDER BY revision DESC") suspend fun sales(): List<SaleRow>
    @Query("""SELECT EXISTS(SELECT 1 FROM carts WHERE originDeviceId = :origin AND number = :number AND id != :cartId)
        OR EXISTS(SELECT 1 FROM sales WHERE originDeviceId = :origin AND cartNumber = :number AND cartId != :cartId)""")
    suspend fun hasOtherOriginCartNumber(origin: String, number: Long, cartId: String): Boolean
    @Query("""SELECT EXISTS(SELECT 1 FROM draft_numbers WHERE origin = :origin AND day = :day
        AND ordinal = :ordinal AND cartId != :cartId)""")
    suspend fun hasOtherDraftDisplay(origin: String, day: String, ordinal: Long, cartId: String): Boolean
    @Query("SELECT * FROM sales WHERE cartId = :cartId") suspend fun saleForCart(cartId: String): SaleRow?
    @Query("""
        SELECT sales.* FROM sales JOIN offline_sale_queue ON sales.id = offline_sale_queue.saleId
        WHERE sales.cartId = :cartId AND offline_sale_queue.actorUid = :actorUid
            AND offline_sale_queue.designationId = :designationId
    """)
    suspend fun offlineReceiptForActor(cartId: String, actorUid: String, designationId: String): SaleRow?
    @Insert suspend fun insertOnlineCheckoutReceipt(owner: OnlineCheckoutReceiptOwner)
    @Query("""
        SELECT sales.* FROM sales JOIN online_checkout_receipts ON sales.id = online_checkout_receipts.saleId
        WHERE sales.id = :cartId AND sales.cartId = :cartId AND online_checkout_receipts.actorUid = :actorUid
    """)
    suspend fun onlineReceiptForActor(cartId: String, actorUid: String): SaleRow?
    @Query("SELECT * FROM sales WHERE id = :id") suspend fun saleById(id: String): SaleRow?
    @Query("SELECT * FROM sale_lines ORDER BY saleId, productId") suspend fun saleLines(): List<SaleLineRow>
    @Query("SELECT * FROM sale_lines WHERE saleId = :id ORDER BY productId")
    suspend fun receiptLines(id: String): List<SaleLineRow>

    @Query("""
        SELECT id, cartId, $SALE_DISPLAY_NUMBER AS cartNumber, customer, recordedAt, totalRupees,
               (SELECT COUNT(*) FROM sale_lines WHERE saleId = sales.id) AS lineCount
        FROM sales ORDER BY recordedAt DESC, revision DESC, id LIMIT 3
    """)
    fun recentSales(): Flow<List<SaleListEntry>>

    @Query("""
        SELECT sales.id, $SALE_DISPLAY_NUMBER AS cartNumber, sales.recordedAt,
               sale_lines.quantity, sale_lines.previousBalance, sale_lines.resultingBalance
        FROM sale_lines JOIN sales ON sales.id = sale_lines.saleId
        WHERE sale_lines.productId = :productId
        ORDER BY sales.revision DESC, sales.id LIMIT :limit OFFSET :offset
    """)
    suspend fun productSaleWindow(productId: String, limit: Int, offset: Long): List<ProductSaleEntry>

    @Query("""
        SELECT id, cartId, $SALE_DISPLAY_NUMBER AS cartNumber, customer, recordedAt, totalRupees,
               (SELECT COUNT(*) FROM sale_lines WHERE saleId = sales.id) AS lineCount
        FROM sales WHERE
    """ + SALES_FILTER + """
        AND (:afterAt IS NULL OR recordedAt < :afterAt OR (recordedAt = :afterAt AND id > :afterId))
        AND (:throughAt IS NULL OR recordedAt > :throughAt OR (recordedAt = :throughAt AND id <= :throughId))
        ORDER BY recordedAt DESC, id LIMIT :limit
    """)
    suspend fun saleWindow(
        from: Long?, before: Long?, pattern: String?, prefix: String, suffix: String,
        afterAt: Long?, afterId: String?, throughAt: Long?, throughId: String?, limit: Int,
    ): List<SaleListEntry>

    @Query("SELECT COUNT(*) FROM sales WHERE " + SALES_FILTER)
    suspend fun matchingSaleCount(from: Long?, before: Long?, pattern: String?, prefix: String, suffix: String): Long

    @Query("""
        SELECT totalRupees, COUNT(*) AS receiptCount FROM sales WHERE
    """ + SALES_FILTER + """
        AND (:afterAmount IS NULL OR totalRupees > :afterAmount)
        GROUP BY totalRupees ORDER BY totalRupees LIMIT :limit
    """)
    suspend fun saleAmounts(
        from: Long, before: Long, pattern: String?, prefix: String, suffix: String,
        afterAmount: Long?, limit: Int,
    ): List<SaleAmountCount>
    // Reports aggregates. Money is summed in Kotlin (BigInteger) from grouped rows;
    // SQL SUM over quantity*price is never trusted with money.
    @Query("""
        SELECT sale_lines.productId AS productId, sale_lines.title AS title,
               sale_lines.category AS category, sale_lines.quotedPriceRupees AS quotedPriceRupees,
               SUM(sale_lines.quantity) AS units, MAX(sales.recordedAt) AS latestAt
        FROM sale_lines JOIN sales ON sales.id = sale_lines.saleId
        WHERE sales.recordedAt >= :from AND sales.recordedAt < :before
        GROUP BY sale_lines.productId, sale_lines.title, sale_lines.category, sale_lines.quotedPriceRupees
    """)
    suspend fun reportProductGroups(from: Long, before: Long): List<ReportProductGroup>

    @Query("""
        SELECT sale_lines.category AS category, sale_lines.quotedPriceRupees AS quotedPriceRupees,
               SUM(sale_lines.quantity) AS units
        FROM sale_lines JOIN sales ON sales.id = sale_lines.saleId
        WHERE sales.recordedAt >= :from AND sales.recordedAt < :before
        GROUP BY sale_lines.category, sale_lines.quotedPriceRupees
    """)
    suspend fun reportCategoryGroups(from: Long, before: Long): List<ReportCategoryGroup>

    @Query("""
        SELECT COALESCE(SUM(sale_lines.quantity), 0) FROM sale_lines
        JOIN sales ON sales.id = sale_lines.saleId
        WHERE sales.recordedAt >= :from AND sales.recordedAt < :before
    """)
    suspend fun reportUnitsSold(from: Long, before: Long): Long

    @Query("SELECT MIN(recordedAt) FROM sales")
    suspend fun reportEarliestSaleAt(): Long?

    @Query("""
        SELECT productId, SUM(quantity) AS pieces FROM stock_arrivals
        WHERE recordedAt >= :from AND recordedAt < :before GROUP BY productId
    """)
    suspend fun reportArrivals(from: Long, before: Long): List<ReportMovementCount>

    @Query("""
        SELECT productId, SUM(COALESCE(movement, 0)) AS pieces, COUNT(*) AS events FROM stock_corrections
        WHERE recordedAt >= :from AND recordedAt < :before GROUP BY productId
    """)
    suspend fun reportCorrections(from: Long, before: Long): List<ReportCorrectionCount>

    @Query("""
        SELECT sale_lines.productId AS productId, SUM(sale_lines.quantity) AS pieces
        FROM sale_lines JOIN sales ON sales.id = sale_lines.saleId
        WHERE sales.recordedAt >= :from AND sales.recordedAt < :before GROUP BY sale_lines.productId
    """)
    suspend fun reportSoldByProduct(from: Long, before: Long): List<ReportMovementCount>

    @Insert suspend fun insertSaleRow(row: SaleRow)
    @androidx.room.Transaction
    suspend fun insertSale(row: SaleRow) {
        val cart = cart(row.cartId)
        insertSaleRow(if (row.originDeviceId.isBlank()) row.copy(
            originDeviceId = cart?.originDeviceId?.takeIf { it.isNotBlank() } ?: localOriginDeviceId(),
            originLabel = cart?.originLabel ?: "This phone",
        ) else row)
    }
    @Insert suspend fun insertSaleLines(rows: List<SaleLineRow>)
    @Query("SELECT * FROM carts ORDER BY number DESC") suspend fun carts(): List<CartRow>
    @Query("SELECT * FROM carts WHERE id = :id") suspend fun cart(id: String): CartRow?
    @Update suspend fun updateCartLine(row: CartLineRow)
    @Query("DELETE FROM cart_lines WHERE cartId = :cartId AND productId = :productId")
    suspend fun deleteCartLine(cartId: String, productId: String)
    @Query("SELECT * FROM cart_lines ORDER BY cartId, productId") suspend fun cartLines(): List<CartLineRow>
    @Query("UPDATE cart_lines SET quotedPriceRupees = :price WHERE productId = :productId") suspend fun repriceCartLines(productId: String, price: Long)
    @Query("SELECT * FROM cart_sequence WHERE id = 1") suspend fun cartSequence(): CartSequenceRow?
    @Query("UPDATE sales SET originDeviceId = :originDeviceId WHERE id = :saleId")
    suspend fun retargetSaleOrigin(saleId: String, originDeviceId: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putCartSequence(row: CartSequenceRow)
    @Insert suspend fun insertCartRow(row: CartRow)
    @androidx.room.Transaction
    suspend fun insertCart(row: CartRow) {
        insertCartRow(if (row.originDeviceId.isBlank()) row.copy(originDeviceId = localOriginDeviceId(), originLabel = "This phone") else row)
    }
    @Update suspend fun updateCart(row: CartRow)
    @Query("DELETE FROM carts WHERE id = :id") suspend fun deleteCart(id: String)
    @Query("DELETE FROM cart_lines WHERE cartId = :id") suspend fun deleteCartLines(id: String)
    @Insert suspend fun insertCartLines(rows: List<CartLineRow>)
    @Query("SELECT * FROM stock_corrections ORDER BY revision") suspend fun corrections(): List<CorrectionRow>
    @Query("""
        SELECT * FROM stock_corrections WHERE productId = :productId
        AND (:revision IS NULL OR revision < :revision OR (revision = :revision AND operationId < :operationId))
        ORDER BY revision DESC, operationId DESC LIMIT :limit
    """)
    fun observeCorrectionPage(productId: String, revision: Long?, operationId: String?, limit: Int): Flow<List<CorrectionRow>>
    @Query("SELECT * FROM stock_corrections WHERE productId = :productId ORDER BY revision, operationId")
    suspend fun correctionsForProduct(productId: String): List<CorrectionRow>
    @Query("SELECT * FROM stock_corrections WHERE operationId = :id") suspend fun correction(id: String): CorrectionRow?
    @Insert suspend fun insertCorrection(row: CorrectionRow)
    @Update suspend fun updateBalance(row: BalanceRow)
    @Query("SELECT * FROM product_templates ORDER BY id") suspend fun templates(): List<TemplateRow>
    @Insert suspend fun insertTemplate(row: TemplateRow)
    @Update suspend fun updateTemplate(row: TemplateRow)
    @Query("SELECT * FROM product_photos ORDER BY productId, position") suspend fun productPhotos(): List<ProductPhotoRow>
    @Query("SELECT * FROM product_photos WHERE productId = :id ORDER BY position") suspend fun photosForProduct(id: String): List<ProductPhotoRow>
    @Query("DELETE FROM product_photos WHERE productId = :id") suspend fun deleteAllProductPhotos(id: String)
    @Query("SELECT * FROM product_photo_sync WHERE productId = :id") suspend fun photoSyncRow(id: String): ProductPhotoSyncRow?
    @Query("SELECT * FROM product_photo_sync") suspend fun photoSyncRows(): List<ProductPhotoSyncRow>
    @Query("SELECT * FROM product_photo_sync") fun observePhotoSyncRows(): kotlinx.coroutines.flow.Flow<List<ProductPhotoSyncRow>>
    @Upsert suspend fun putPhotoSyncRow(row: ProductPhotoSyncRow)
    @Query("SELECT * FROM managed_photo_state WHERE id = 1") suspend fun managedPhotoState(): ManagedPhotoStateRow?
    @Upsert suspend fun putManagedPhotoState(row: ManagedPhotoStateRow)
    @Query("SELECT * FROM managed_photo_pending WHERE productId = :id") suspend fun managedPhotoPending(id: String): ManagedPhotoPendingRow?
    @Query("SELECT * FROM managed_photo_pending") suspend fun managedPhotoPendingRows(): List<ManagedPhotoPendingRow>
    @Query("SELECT * FROM managed_photo_pending") fun observeManagedPhotoPending(): kotlinx.coroutines.flow.Flow<List<ManagedPhotoPendingRow>>
    @Upsert suspend fun putManagedPhotoPending(row: ManagedPhotoPendingRow)
    @Query("DELETE FROM managed_photo_pending WHERE productId = :id") suspend fun deleteManagedPhotoPending(id: String)
    @Query("SELECT * FROM managed_photo_accepted WHERE productId = :id") suspend fun managedPhotoAccepted(id: String): ManagedPhotoAcceptedRow?
    @Query("SELECT * FROM managed_photo_accepted") suspend fun managedPhotoAcceptedRows(): List<ManagedPhotoAcceptedRow>
    @Upsert suspend fun putManagedPhotoAccepted(row: ManagedPhotoAcceptedRow)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putPhoto(row: ProductPhotoRow)
    @Query("DELETE FROM product_photos WHERE productId = :id AND position = (SELECT MIN(position) FROM product_photos WHERE productId = :id)") suspend fun deletePhoto(id: String)
    @Query("SELECT * FROM motorcycle_makes ORDER BY name, id") suspend fun makes(): List<MakeRow>
    @Query("SELECT * FROM motorcycle_models ORDER BY name, id") suspend fun models(): List<ModelRow>
    @Query("SELECT * FROM storage_locations ORDER BY name, id") suspend fun locations(): List<LocationRow>
    @Query("SELECT * FROM product_fitments ORDER BY productId, modelId") suspend fun fitments(): List<FitmentRow>
    @Query("SELECT * FROM product_locations ORDER BY productId, locationId") suspend fun productLocations(): List<ProductLocationRow>
    @Insert suspend fun insertMake(row: MakeRow)
    @Insert suspend fun insertModel(row: ModelRow)
    @Insert suspend fun insertLocation(row: LocationRow)
    @Update suspend fun updateMake(row: MakeRow)
    @Update suspend fun updateModel(row: ModelRow)
    @Update suspend fun updateLocation(row: LocationRow)
    @Insert suspend fun insertFitments(rows: List<FitmentRow>)
    @Insert suspend fun insertLocations(rows: List<ProductLocationRow>)
    @Query("DELETE FROM product_fitments WHERE productId = :id") suspend fun deleteFitments(id: String)
    @Query("DELETE FROM product_locations WHERE productId = :id") suspend fun deleteLocations(id: String)
    @Query("SELECT * FROM category_attributes ORDER BY name, id") suspend fun attributes(): List<AttributeRow>
    @Query("SELECT * FROM attribute_options ORDER BY name, id") suspend fun options(): List<OptionRow>
    @Query("SELECT * FROM attribute_values ORDER BY productId, definitionId, historyId") suspend fun values(): List<AttributeValueRow>
    @Update suspend fun updateAttribute(row: AttributeRow)
    @Update suspend fun updateOption(row: OptionRow)
    @Insert suspend fun insertAttribute(row: AttributeRow)
    @Insert suspend fun insertOption(row: OptionRow)
    @Insert suspend fun insertValues(rows: List<AttributeValueRow>)
    @Query("DELETE FROM attribute_values WHERE productId = :id") suspend fun deleteValues(id: String)
    @Query("SELECT * FROM barcode_aliases ORDER BY namespace, code") suspend fun barcodeAliases(): List<BarcodeAliasRow>
    @Query("SELECT * FROM barcode_assignments ORDER BY revision") suspend fun barcodeAssignments(): List<BarcodeAssignmentRow>
    @Query("""
        SELECT * FROM barcode_assignments
        WHERE namespace = :namespace COLLATE BINARY AND code = :code COLLATE BINARY AND revision > :after
        ORDER BY revision LIMIT :limit
    """)
    fun observeBarcodeAssignments(namespace: String, code: String, after: Long, limit: Int): Flow<List<BarcodeAssignmentRow>>
    @Upsert suspend fun putBarcodeAlias(row: BarcodeAliasRow)
    @Insert suspend fun insertBarcodeAssignment(row: BarcodeAssignmentRow)
    @Query("SELECT * FROM categories ORDER BY position, name") suspend fun categories(): List<CategoryRow>
    @Query("SELECT * FROM products ORDER BY title, id") suspend fun products(): List<ProductRow>
    @Query("SELECT * FROM balances") suspend fun balances(): List<BalanceRow>
    @Query("SELECT * FROM opening_stock") suspend fun allOpenings(): List<OpeningRow>
    @Query("SELECT * FROM opening_stock WHERE productId = :id") suspend fun openings(id: String): List<OpeningRow>
    @Query("SELECT * FROM shop_state WHERE id = 1") suspend fun state(): StateRow?
    @Query("SELECT datasetId FROM shop_state WHERE id = 1") suspend fun datasetId(): String?
    @Query("SELECT revision FROM shop_state WHERE id = 1") fun revisions(): Flow<Long>
    @Insert suspend fun insertCategory(row: CategoryRow)
    @Update suspend fun updateCategory(row: CategoryRow)
    @Insert suspend fun insertProduct(row: ProductRow)
    @Update suspend fun updateProduct(row: ProductRow)
    @Insert suspend fun insertBalance(row: BalanceRow)
    @Insert suspend fun insertOpening(row: OpeningRow)
    @Query("UPDATE opening_stock SET buyingPriceRupees = :buyingPrice WHERE productId = :id")
    suspend fun applyVerifiedOpeningCost(id: String, buyingPrice: Long): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putState(row: StateRow)
    @Query("SELECT * FROM member_profiles WHERE uid = :uid") suspend fun memberProfile(uid: String): MemberProfileRow?
    @Query("SELECT * FROM member_profiles WHERE uid = :uid") fun observeMemberProfile(uid: String): Flow<MemberProfileRow?>
    @Upsert suspend fun putMemberProfile(row: MemberProfileRow)
    @Query("SELECT * FROM member_profiles ORDER BY uid") suspend fun allMemberProfiles(): List<MemberProfileRow>
}

@Entity(tableName = "online_checkout_receipts", foreignKeys = [ForeignKey(
    entity = SaleRow::class, parentColumns = ["id"], childColumns = ["saleId"], onDelete = ForeignKey.CASCADE,
)])
internal data class OnlineCheckoutReceiptOwner(@PrimaryKey val saleId: String, val actorUid: String)



@Entity(tableName = "member_profiles")
internal data class MemberProfileRow(
    @PrimaryKey val uid: String,
    val displayName: String,
    val phone: String,
    val email: String,
    val role: String,
    val active: Boolean,
    val permissions: String = "",
    val updatedAtMillis: Long,
)

// Fail-closed: an unrecognized stored role maps to PendingApproval, never to a wider role.
internal fun MemberProfileRow.toShopMember(): ShopMember = ShopMember(
    uid = uid, active = active,
    role = ShopRole.entries.firstOrNull { it.wireName == role } ?: ShopRole.PendingApproval,
    permissions = ShopPermission.entries.filterTo(mutableSetOf()) { it.wireName in permissions.split(",") },
    displayName = displayName, phone = phone, email = email,
)

internal fun ShopMember.toMemberProfileRow(updatedAtMillis: Long): MemberProfileRow = MemberProfileRow(
    uid = uid,
    displayName = displayName.orEmpty(),
    phone = phone.orEmpty(),
    email = email.orEmpty(),
    role = role.wireName,
    active = active,
    permissions = permissions.joinToString(",") { it.wireName },
    updatedAtMillis = updatedAtMillis,
)

internal const val SHOP_SCHEMA_VERSION = 1

@Database(entities = [DraftNumberRow::class, CategoryRow::class, ProductRow::class, BalanceRow::class, OpeningRow::class, StateRow::class, AttributeRow::class, OptionRow::class, AttributeValueRow::class, MakeRow::class, ModelRow::class, LocationRow::class, FitmentRow::class, ProductLocationRow::class, ProductPhotoRow::class, TemplateRow::class, CorrectionRow::class, CartRow::class, CartLineRow::class, CartSequenceRow::class, SaleRow::class, SaleLineRow::class, ArrivalRow::class, BarcodeAliasRow::class, BarcodeAssignmentRow::class, OfflineAllocationRow::class, OfflineSaleRow::class, PrimaryLocalAuthorityRow::class, PrimaryActivationPendingRow::class, PrimaryStockLedgerRow::class, SecondaryCheckoutRequestRow::class, SecondaryStockRequestRow::class, PrimaryStockProjectionRow::class, PrimaryStockProjectionCursorRow::class, PrimaryStockSnapshotProgressRow::class, PrimaryHistoryCursorRow::class, WorkspaceAccessProofRow::class, ProductPhotoSyncRow::class, ManagedPhotoStateRow::class, ManagedPhotoPendingRow::class, ManagedPhotoAcceptedRow::class, StockSyncOutboxRow::class, StockSyncHead::class, OnlineCheckoutReceiptOwner::class, LiveSyncOutboxRow::class, LiveRecordVersionRow::class, LiveSyncInboxRow::class, LiveSyncCheckpointRow::class, LiveSyncClockRow::class, LiveSyncErrorRow::class, LiveSyncEnrollmentRow::class, MemberProfileRow::class, CustomerContactRow::class, CustomerContactOutboxRow::class], version = SHOP_SCHEMA_VERSION, exportSchema = true)
internal abstract class ShopDatabase : RoomDatabase() { abstract fun dao(): ShopDao }

@Entity(tableName = "barcode_aliases", primaryKeys = ["namespace", "code"])
internal data class BarcodeAliasRow(val namespace: String, val code: String, val kind: String, val targetId: String, val revision: Long)

// Append-only assignment history, including the initial link. Targets retain stable identities.
@Entity(tableName = "barcode_assignments", indices = [Index("namespace", "code", "revision")])
internal data class BarcodeAssignmentRow(@PrimaryKey val revision: Long, val namespace: String, val code: String,
    val previousKind: String?, val previousTargetId: String?, val kind: String, val targetId: String, val recordedAt: Long)

@Entity(tableName = "stock_arrivals", foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("productId")])
internal data class ArrivalRow(@PrimaryKey val operationId: String, val productId: String, val quantity: Long,
    val unitCostRupees: Long, val previousBalance: Long, val resultingBalance: Long,
    val recordedAt: Long, val revision: Long, val requestedSellingPriceRupees: Long? = null,
    @ColumnInfo(defaultValue = "0") val authorityEpoch: Long = 0,
    @ColumnInfo(defaultValue = "0") val authoritySequence: Long = 0,
    @ColumnInfo(defaultValue = "1") val historyCostVerified: Boolean = true)
