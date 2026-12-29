package com.nadim.bikepart.shop


import com.nadim.bikepart.R
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Complete persisted history used by restore, including fields the POS never presents. */
internal data class RestoreHistory(
    val sales: List<SaleRow>,
    val saleLines: List<SaleLineRow>,
    val arrivals: List<ArrivalRow>,
    val corrections: List<CorrectionRow>,
    val barcodeAssignments: List<BarcodeAssignmentRow>,
    val customerContacts: List<CustomerContactRow>,
)

/** A disposable, migrated copy. No operation here can switch the active database or photo root. */
class ValidatedRestore internal constructor(
    internal val directory: File,
    val snapshot: ShopSnapshot,
    internal val history: RestoreHistory,
) : AutoCloseable {
    internal var provenance: JSONObject = ZipFile(File(directory, "capture.zip")).use { zip ->
        JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().readText()).let {
            JSONObject().put("sourceDataset", it.getString("datasetId")).put("sourceCapture", it.getString("captureId"))
                .put("sourceRevision", it.getString("revision")).put("sourceCapturedAt", it.getString("capturedAt"))
        }
    }
    fun readPhoto(reference: PhotoReference): ByteArray? = File(directory, "blobs/${reference.sha256}")
        .takeIf { it.isFile }?.readBytes()?.takeIf { it.size.toLong() == reference.sizeBytes && LocalBackup.hash(it) == reference.sha256 }
    override fun close() { directory.deleteRecursively() }
}

internal object RestoreValidation {
    suspend fun readHistory(dao: ShopDao): RestoreHistory = RestoreHistory(
        sales = dao.sales(),
        saleLines = dao.saleLines(),
        arrivals = dao.arrivals(),
        corrections = dao.corrections(),
        barcodeAssignments = dao.barcodeAssignments(),
        customerContacts = dao.customerContacts(),
    )

    /**
     * Rebuild the backup in isolation using the app's trusted schema. A valid archive
     * can still contain inconsistent history, so check the staged data and capture identity
     * before offering a preview. Failure discards staging and leaves the active shop alone.
     */
    suspend fun prepare(context: Context, archive: File, parent: File, beforeOpen: suspend () -> Unit = {}): ValidatedRestore = withContext(Dispatchers.IO) {
        val directory = File(parent, UUID.randomUUID().toString())
        check(directory.mkdirs()) { context.getString(R.string.could_not_create_isolated_restore_staging) }
        try {
            // Retain our own input; never extract remote paths or execute backup-provided DDL.
            val copy = File(directory, "capture.zip")
            archive.copyTo(copy)
            val blobs = File(directory, "blobs").apply { mkdirs() }
            val contents = LocalBackup.readForRestore(context, copy, blobs)
            val schema = ZipFile(copy).use { zip -> JSONObject(zip.getInputStream(zip.getEntry("schema.json")).bufferedReader(Charsets.UTF_8).readText()) }
            val version = schema.getInt("roomVersion")
            require(version == SHOP_SCHEMA_VERSION) {
                context.getString(R.string.unsupported_shop_schema_version_update_the, version.toString())
            }
            val trusted = context.assets.open("com.nadim.bikepart.shop.ShopDatabase/$version.json").bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            require(schema.getString("roomIdentity") == trusted.getString("identityHash")) { context.getString(R.string.shop_schema_identity_does_not_match, version.toString()) }
            val entities = trusted.getJSONArray("entities")
            // Device-local authority (including enrollment) is never accepted from an archive.
            val expectedNames = (0 until entities.length()).map { entities.getJSONObject(it).getString("tableName") }.toSet() - LocalBackup.deviceTables
            require(contents.tables.keys == expectedNames) { context.getString(R.string.missing_or_unexpected_shop_tables) }
            val path = File(directory, "shop.db")
            SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
                // Foreign keys are checked after all rows, allowing arbitrary table order.
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val name = entity.getString("tableName")
                    db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", name))
                    val indices = entity.optJSONArray("indices") ?: org.json.JSONArray()
                    for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", name))
                }
                db.beginTransaction()
                try {
                    for (i in 0 until entities.length()) {
                        val entity = entities.getJSONObject(i)
                        val name = entity.getString("tableName")
                        if (name in LocalBackup.deviceTables) continue
                        val table = contents.tables.getValue(name)
                        val fields = entity.getJSONArray("fields")
                        val columns = (0 until fields.length()).associate { j -> fields.getJSONObject(j).let { it.getString("columnName") to it } }
                        require(table.columns.size == columns.size && table.columns.toSet() == columns.keys) { "$name: unexpected columns." }
                        val metadata = schema.getJSONArray("tables").let { array -> (0 until array.length()).map { array.getJSONObject(it) }.single { it.getString("name") == name } }
                        val declared = metadata.getJSONArray("columns")
                        require(declared.length() == columns.size) { "$name: column metadata is incomplete." }
                        val primary = entity.getJSONObject("primaryKey").getJSONArray("columnNames")
                        val primaryKeys = (0 until primary.length()).map { primary.getString(it) }
                        for (j in 0 until declared.length()) {
                            val column = declared.getJSONObject(j)
                            val field = columns.getValue(column.getString("name"))
                            require(column.getString("type") == field.getString("affinity") && (column.getInt("notNull") == 1) == field.optBoolean("notNull")) { "$name: column type/nullability mismatch." }
                            require(column.getInt("primaryKey") == primaryKeys.indexOf(column.getString("name")) + 1) { "$name: primary key metadata mismatch." }
                        }
                        val declaredKeys = metadata.getJSONArray("foreignKeys").let { keys -> (0 until keys.length()).map { j -> keys.getJSONObject(j).let { listOf(it.getString("table"), it.getString("from"), it.getString("to")) } } }
                        val trustedKeys = db.rawQuery("PRAGMA foreign_key_list(`$name`)", null).use { cursor -> buildList { while (cursor.moveToNext()) add(listOf(cursor.getString(2), cursor.getString(3), cursor.getString(4))) } }
                        require(declaredKeys.size == trustedKeys.size && declaredKeys.toSet() == trustedKeys.toSet()) { "$name: foreign key metadata mismatch." }
                        table.records.forEach { row ->
                            val values = ContentValues()
                            row.forEach { (column, value) ->
                                val field = columns.getValue(column)
                                require(value != null || !field.optBoolean("notNull")) { "$name.$column: required value is null." }
                                when {
                                    value == null -> values.putNull(column)
                                    field.getString("affinity") == "INTEGER" -> {
                                        require(value.matches(Regex("-?(0|[1-9][0-9]*)")) && value.toLongOrNull() != null) { "$name.$column: invalid whole number or money." }
                                        values.put(column, value.toLong())
                                    }
                                    else -> values.put(column, value)
                                }
                            }
                            try { db.insertOrThrow(name, null, values) }
                            catch (error: android.database.SQLException) { throw IllegalArgumentException("$name: duplicate identity, scoped name or invalid row.", error) }
                        }
                    }
                    db.rawQuery("PRAGMA foreign_key_check", null).use { require(!it.moveToFirst()) { context.getString(R.string.restore_contains_an_invalid_relationship) } }
                    db.version = version
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            // Room opens and validates the isolated copy against the current schema.
            beforeOpen()
            val database = Shop.openDatabase(context, path.absolutePath)
            try {
                database.openHelper.writableDatabase.query("PRAGMA integrity_check").use { require(it.moveToFirst() && it.getString(0) == "ok") { context.getString(R.string.staged_database_integrity_check_failed) } }
                val history = readHistory(database.dao())
                validate(context, database, history, schema.optString("numberingOriginDeviceId").takeUnless { it.isBlank() || it == "null" })
                val snapshot = Shop.staged(context, database, directory).snapshot()
                require(snapshot.datasetId == contents.datasetId && snapshot.revision == contents.revision) { context.getString(R.string.staged_migration_changed_the_capture_identity) }
                ValidatedRestore(directory, snapshot, history)
            } finally {
                try {
                    if (database.isOpen) database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                        check(it.moveToFirst() && it.getInt(0) == 0) { context.getString(R.string.could_not_finish_the_staged_database) }
                    }
                } finally { database.close() }
            }
        } catch (cancelled: CancellationException) { directory.deleteRecursively(); throw cancelled }
        catch (error: Exception) {
            directory.deleteRecursively()
            throw IllegalArgumentException(context.getString(R.string.restore_validation_failed_current_shop_data, (if (error is InvalidDecimal) context.getString(R.string.enter_a_plain_decimal_with_up) else error.message) ?: context.getString(R.string.damaged_or_unsupported_contents)), error)
        }
    }

    private suspend fun validate(context: Context, database: ShopDatabase, history: RestoreHistory, numberingOrigin: String?) {
        val dao = database.dao()
        val state = requireNotNull(dao.state()) { context.getString(R.string.missing_shop_settings) }
        val tables = LocalBackup.businessTables.associateWith { name ->
            database.openHelper.writableDatabase.query("SELECT * FROM `$name`").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.columnNames.indices.associate { cursor.columnNames[it] to if (cursor.isNull(it)) null else cursor.getString(it) }) }
            }
        }
        require(tables.getValue("shop_state").size == 1 && state.id == 1 && state.revision >= 0 &&
            tables.getValue("shop_state").single()["normalizerVersion"] == LookupNames.VERSION.toString()) { context.getString(R.string.invalid_shop_settings_or_normalizer_version) }
        uuid(context, state.datasetId)
        Appearance.valueOf(state.appearance); LabelMedia.valueOf(state.labelMedia)
        require(state.labelCopies > 0) { context.getString(R.string.invalid_label_copies) }
        tables.forEach { (name, rows) -> rows.forEach { row ->
            listOf("id", "productId", "categoryId", "definitionId", "makeId", "modelId", "locationId", "saleId", "cartId").filter { it in row }.forEach { key ->
                row[key]?.let { if (name !in setOf("shop_state", "cart_sequence")) uuid(context, it) }
            }
            listOf("archived", "retired", "required", "deleted", "tombstone").filter { it in row }.forEach { require(row[it] in setOf("0", "1")) { "$name: invalid boolean." } }
            // Category keys may retain existing normalized values used by synced catalog records.
            row["normalizedName"]?.let { require(it.isNotBlank() && (name == "categories" || it == LookupNames.key(requireNotNull(row["name"])))) { "$name: invalid normalized name." } }
            row["revision"]?.toLong()?.let { require(it in 1..state.revision || name == "shop_state" && it == 0L) { "$name: invalid revision." } }
            row["operationId"]?.let { require(it.isNotBlank()) { "$name: empty operation identity." } }
        } }
        dao.liveRecordVersions().forEach { evidence ->
            require(evidence.audience in setOf("public", "private", "cart") && evidence.recordKey.isNotBlank() && evidence.acceptedRevision >= 0)
            JSONObject(evidence.payloadJson)
            JSONObject(evidence.groupStampsJson)
            if (evidence.recordKey.startsWith("openingCosts-")) {
                require(evidence.audience == "private" && !evidence.tombstone)
                val fields = JSONObject(evidence.payloadJson)
                com.nadim.bikepart.sync.validateLiveFields(evidence.recordKey, fields, complete = true)
                val productId = evidence.recordKey.removePrefix("openingCosts-")
                val opening = requireNotNull(dao.openings(productId).singleOrNull())
                val accepted = requireNotNull(dao.liveRecordVersion("public", "openingStock-$productId"))
                val original = JSONObject(accepted.payloadJson)
                require(!accepted.tombstone && opening.quantity > 0 &&
                    original.getString("operationId") == fields.getString("openingOperationId") &&
                    original.getString("quantity").toLong() == opening.quantity &&
                    original.getString("recordedAtMillis").toLong() == opening.recordedAt &&
                    fields.getString("buyingPrice").toLong() == opening.buyingPriceRupees) {
                    "opening-cost-restore-mismatch"
                }
            }
        }
        require(history.customerContacts.all(::validCustomerContact)) { "invalid-customer-contacts" }
        require(dao.carts().all { validCustomerField(it.customerAddress, 160) }) { "invalid-customer-address" }
        val products = dao.products().associateBy { it.id }
        require(tables.getValue("categories").all { requireNotNull(it["position"]).toLong() in 0..Int.MAX_VALUE.toLong() }) { context.getString(R.string.category_position_exceeds_the_supported_whole) }
        require(dao.categories().all { it.name.isNotBlank() && it.position >= 0 }) { context.getString(R.string.invalid_category_name_or_position) }
        val balances = dao.balances().associate { it.productId to it.quantity }
        require(balances.keys == products.keys && balances.values.all { it >= 0 }) { context.getString(R.string.every_product_needs_one_nonnegative_balance) }
        products.values.forEach { product ->
            require(product.sku == "BP-${product.id.uppercase(java.util.Locale.ROOT)}" && product.title.isNotBlank() && product.priceRupees >= 0 && product.buyingPriceRupees >= 0 && product.lowStockThreshold?.let { it >= 0 } != false) { context.getString(R.string.invalid_product_identity_title_price_or) }
        }
        val attributes = dao.attributes().associateBy { it.id }
        val options = dao.options()
        attributes.values.forEach { field ->
            AttributeType.valueOf(field.type)
            require(field.ownerKey == (field.productId?.let { "product:$it" } ?: "category:${field.categoryId}")) { context.getString(R.string.invalid_field_ownership) }
        }
        options.forEach { require(AttributeType.valueOf(attributes.getValue(it.definitionId).type).isChoice) { context.getString(R.string.options_require_a_choice_field) } }
        dao.values().forEach { value ->
            val field = attributes.getValue(value.definitionId)
            require(field.productId?.let { it == value.productId } ?: (value.historyId.isNotEmpty() || field.categoryId == products.getValue(value.productId).categoryId)) { context.getString(R.string.field_is_outside_the_product_s) }
            if (value.historyId.isNotEmpty()) uuid(context, value.historyId)
            require(listOf(value.textValue, value.decimalValue, value.choiceIds).count { it != null } == 1) { context.getString(R.string.field_must_contain_exactly_one_typed) }
            validateValue(context, AttributeType.valueOf(field.type), when {
                value.textValue != null -> AttributeValue.Text(value.textValue)
                value.decimalValue != null -> AttributeValue.Decimal(value.decimalValue)
                else -> {
                    val ids = org.json.JSONArray(value.choiceIds)
                    val list = (0 until ids.length()).map { ids.getString(it) }
                    require(list.size == list.toSet().size) { context.getString(R.string.repeated_choice_identity) }
                    AttributeValue.Choices(list.toSet())
                }
            }, options.filter { it.definitionId == field.id }.map { it.id }.toSet())
        }
        val models = dao.models().map { it.id }.toSet()
        dao.templates().forEach { template ->
            validateCatalogEncoding(context, template.catalog)
            val draft = decodeCatalog(template.catalog)
            draft.requireDistinctCustomIdentities()
            require(draft.categoryId == template.categoryId && draft.title.isNotBlank() && draft.modelIds.all { it in models }) { context.getString(R.string.invalid_template_category_title_or_fitment) }
            require(draft.customFields.map { it.id }.distinct().size == draft.customFields.size && draft.customFields.map { LookupNames.key(it.name) }.distinct().size == draft.customFields.size) { context.getString(R.string.duplicate_template_fields) }
            draft.customFields.forEach { field ->
                uuid(context, field.id); require(field.id !in attributes && field.name.isNotBlank())
                require(field.options.map { it.id }.distinct().size == field.options.size && field.options.map { LookupNames.key(it.name) }.distinct().size == field.options.size) { context.getString(R.string.duplicate_template_options) }
                require(field.type.isChoice || field.options.isEmpty())
                field.options.forEach { uuid(context, it.id); require(it.name.isNotBlank()) }
            }
            fun value(id: String, value: AttributeValue, historical: Boolean) {
                val custom = draft.customFields.find { it.id == id }
                val shared = attributes[id]
                require(custom != null || shared != null && shared.productId == null && (historical || shared.categoryId == draft.categoryId)) { context.getString(R.string.invalid_template_field_relationship) }
                validateValue(context, custom?.type ?: AttributeType.valueOf(shared!!.type), value,
                    custom?.options?.map { it.id }?.toSet() ?: options.filter { it.definitionId == id }.map { it.id }.toSet())
            }
            draft.attributes.forEach { (id, entered) -> value(id, entered, false) }
            require(draft.historicalAttributes.map { it.id }.distinct().size == draft.historicalAttributes.size)
            draft.historicalAttributes.forEach { uuid(context, it.id); value(it.definitionId, it.value, true) }
        }
        val carts = dao.carts()
        val sales = history.sales
        val cartLines = dao.cartLines()
        val byId = carts.associateBy { it.id }
        tables.getValue("draft_numbers").forEach { row ->
            require(!row["origin"].isNullOrBlank() && validDraftDay(requireNotNull(row["day"])))
            val cart = byId[row["cartId"]]
            val ordinal = row["ordinal"]
            if (ordinal == null) {
                require(cart != null && cart.editVersion == 0L && cart.customer.isBlank() &&
                    cart.customerPhone.isBlank() && cart.customerAddress.isBlank() && cartLines.none { it.cartId == cart.id })
            } else {
                require(ordinal.toLong() in 1 until Long.MAX_VALUE)
            }
            if (cart != null) require(cart.originDeviceId == row["origin"])
        }
        val sequence = dao.cartSequence()
        require(tables.getValue("cart_sequence").size == (if (sequence == null) 0 else 1) &&
            (sequence == null || sequence.id == 1 && sequence.lastNumber in 0..state.revision)) { context.getString(R.string.invalid_cart_sequence) }
        val numbered = carts.map { Triple(it.originDeviceId, it.number, it.id) } +
            sales.map { Triple(it.originDeviceId, it.cartNumber, it.cartId) }
        require(numbered.all { it.first.isNotBlank() && it.second > 0 })
        require(numbered.filter { it.first == numberingOrigin }.all { it.second <= (sequence?.lastNumber ?: 0) }) {
            context.getString(R.string.invalid_or_reused_cart_number)
        }
        require(numbered.map { it.first to it.second }.distinct().size == numbered.size) { context.getString(R.string.invalid_or_reused_cart_number) }
        require(carts.none { cart -> sales.any { it.cartId == cart.id } } && carts.all { it.editVersion in 0..state.revision }) { context.getString(R.string.completed_cart_remains_unfinished_or_has) }
        carts.forEach { cart ->
            require(cart.readStockReductions().keys.all { it in products }) { "Invalid product in cart stock changes." }
            cartLines.filter { it.cartId == cart.id }.fold(0L) { total, line ->
                require(line.quantity > 0 && line.quotedPriceRupees >= 0 && !products.getValue(line.productId).archived) { context.getString(R.string.invalid_unfinished_cart_line) }
                Math.addExact(total, Math.multiplyExact(line.quantity, line.quotedPriceRupees))
            }
        }
        val revisions = mutableSetOf<Long>()
        fun revision(value: Long) { require(value in 1..state.revision && revisions.add(value)) { context.getString(R.string.duplicate_or_invalid_business_event_revision) } }
        data class Movement(val revision: Long, val before: Long, val after: Long, val delta: Long,
            val epoch: Long, val sequence: Long)
        val movements = mutableMapOf<String, MutableList<Movement>>()
        fun movement(id: String, rev: Long, before: Long, after: Long, delta: Long, epoch: Long, sequence: Long) {
            require((epoch == 0L && sequence == 0L) || (epoch > 0L && sequence > 0L))
            require(before >= 0 && after >= 0 && Math.addExact(before, delta) == after) { context.getString(R.string.stock_movement_does_not_reconcile) }
            movements.getOrPut(id) { mutableListOf() }.add(Movement(rev, before, after, delta, epoch, sequence))
        }
        history.arrivals.forEach { row ->
            revision(row.revision)
            require(row.quantity > 0 && row.unitCostRupees >= 0 && row.requestedSellingPriceRupees?.let { it >= 0 } != false) { context.getString(R.string.invalid_stock_arrival_quantity_or_cost) }
            Math.multiplyExact(row.quantity, row.unitCostRupees)
            movement(row.productId, row.revision, row.previousBalance, row.resultingBalance, row.quantity, row.authorityEpoch, row.authoritySequence)
        }
        history.corrections.forEach { row ->
            revision(row.revision)
            require(row.quantity >= 0 && row.reason.isNotBlank()) { context.getString(R.string.invalid_stock_correction) }
            val delta = when (CorrectionKind.valueOf(row.kind)) {
                CorrectionKind.PhysicalCount -> Math.subtractExact(row.quantity, row.previousBalance)
                else -> { require(row.quantity > 0); -row.quantity }
            }
            require(row.movement == delta.takeIf { it != 0L }) { context.getString(R.string.invalid_correction_movement) }
            movement(row.productId, row.revision, row.previousBalance, row.resultingBalance, delta, row.authorityEpoch, row.authoritySequence)
        }
        val saleLines = history.saleLines.groupBy { it.saleId }
        sales.forEach { sale ->
            revision(sale.revision)
            val lines = saleLines[sale.id].orEmpty()
            require(lines.isNotEmpty()) { context.getString(R.string.sale_has_no_receipt_lines) }
            val total = lines.fold(0L) { total, line ->
                require(line.quantity > 0 && line.quotedPriceRupees >= 0 && line.title.isNotBlank() && line.category.isNotBlank() && line.sku == products.getValue(line.productId).sku && line.movement == -line.quantity) { context.getString(R.string.invalid_sale_snapshot_or_movement) }
                movement(line.productId, sale.revision, line.previousBalance, line.resultingBalance, line.movement, sale.authorityEpoch, sale.authoritySequence)
                Math.addExact(total, Math.multiplyExact(line.quantity, line.quotedPriceRupees))
            }
            require(sale.totalRupees == total && sale.cashRupees >= total && sale.changeRupees == Math.subtractExact(sale.cashRupees, total)) { context.getString(R.string.sale_totals_cash_or_change_do) }
        }
        val openings = dao.allOpenings().associateBy { it.productId }
        openings.values.forEach { require(it.quantity > 0 && it.buyingPriceRupees >= 0) { context.getString(R.string.invalid_opening_stock) } }
        products.values.forEach { product ->
            val events = movements[product.id].orEmpty().sortedWith(compareBy<Movement> { it.epoch }
                .thenBy { if (it.epoch == 0L) it.revision else it.sequence })
            var balance = openings[product.id]?.quantity ?: 0L
            events.forEach { event ->
                // A remote-confirmed event whose `before` differs from the replayed
                // balance is a stock reset recorded by the event itself; adopt `before`.
                if (event.before != balance) balance = event.before
                balance = event.after
            }
            require(balance == balances.getValue(product.id) && (!product.archived || balance == 0L)) { context.getString(R.string.saved_stock_balance_differs_from_stock) }
        }
        fun target(kind: String, id: String) {
            require(when (BarcodeTargetKind.valueOf(kind)) { BarcodeTargetKind.Product -> id in products; BarcodeTargetKind.Template -> tables.getValue("product_templates").any { it["id"] == id } }) { context.getString(R.string.invalid_barcode_target) }
        }
        val assignments = history.barcodeAssignments.groupBy { it.namespace to it.code }
        assignments.values.forEach { events ->
            var previous: Pair<String, String>? = null
            events.sortedBy { it.revision }.forEach { event ->
                revision(event.revision); requireExternalBarcode(context, event.namespace, event.code); target(event.kind, event.targetId)
                require((event.previousKind == null) == (event.previousTargetId == null))
                require(previous == event.previousKind?.let { it to requireNotNull(event.previousTargetId) }) { context.getString(R.string.broken_barcode_assignment_history) }
                previous = event.kind to event.targetId
            }
        }
        val aliases = dao.barcodeAliases()
        require(aliases.map { it.namespace to it.code }.toSet() == assignments.keys) { context.getString(R.string.missing_barcode_assignment_history) }
        aliases.forEach { alias ->
            requireExternalBarcode(context, alias.namespace, alias.code); target(alias.kind, alias.targetId)
            val last = assignments.getValue(alias.namespace to alias.code).maxBy { it.revision }
            require(last.revision == alias.revision && last.kind == alias.kind && last.targetId == alias.targetId) { context.getString(R.string.barcode_alias_differs_from_assignment_history) }
        }
    }

    private fun uuid(context: Context, value: String) { require(runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)) { context.getString(R.string.invalid_stable_identity, value) } }
    private fun validateCatalogEncoding(context: Context, payload: String) {
        val json = JSONObject(payload)
        require(json.get("version") == 1) { context.getString(R.string.unsupported_template_version) }
        fun strings(objectValue: JSONObject, vararg keys: String) { keys.forEach { require(objectValue.get(it) is String) { context.getString(R.string.template_must_be_text, it) } } }
        strings(json, "title", "category", "description")
        val models = json.getJSONArray("models")
        require((0 until models.length()).all { models.get(it) is String }) { context.getString(R.string.invalid_template_fitment_identity_type) }
        require((0 until models.length()).map { models.getString(it) }.distinct().size == models.length()) { context.getString(R.string.repeated_template_fitment) }
        fun value(json: JSONObject) {
            val keys = json.keys().asSequence().toSet()
            require(keys.size == 1 && keys.single() in setOf("text", "decimal", "choices")) { context.getString(R.string.template_field_must_contain_exactly_one) }
            if (keys.single() == "choices") {
                val array = json.getJSONArray("choices")
                require((0 until array.length()).all { array.get(it) is String } && (0 until array.length()).map { array.getString(it) }.distinct().size == array.length()) { context.getString(R.string.invalid_template_choice_identities) }
            } else require(json.get(keys.single()) is String) { context.getString(R.string.template_text_and_decimals_must_be) }
        }
        val values = json.getJSONObject("values")
        values.keys().forEach { value(values.getJSONObject(it)) }
        val history = json.optJSONArray("history") ?: org.json.JSONArray()
        for (i in 0 until history.length()) {
            strings(history.getJSONObject(i), "id", "definition")
            value(history.getJSONObject(i).getJSONObject("value"))
        }
        val fields = json.getJSONArray("fields")
        for (i in 0 until fields.length()) {
            val field = fields.getJSONObject(i)
            strings(field, "id", "name", "type", "unit")
            require(field.get("required") is Boolean) { context.getString(R.string.invalid_template_field_boolean) }
            val options = field.getJSONArray("options")
            for (j in 0 until options.length()) strings(options.getJSONObject(j), "id", "name")
        }
        json.optJSONObject("photo")?.let { photo ->
            strings(photo, "hash")
            require(photo.get("size") is Int || photo.get("size") is Long) { context.getString(R.string.invalid_template_photo_size) }
        }
    }
    private fun validateValue(context: Context, type: AttributeType, value: AttributeValue, options: Set<String>) {
        require(when (value) {
            is AttributeValue.Text -> type == AttributeType.Text
            is AttributeValue.Decimal -> { exactDecimal(value.exact); type == AttributeType.Decimal }
            is AttributeValue.Choices -> type.isChoice && value.optionIds.all { it in options } && (type != AttributeType.SingleChoice || value.optionIds.size <= 1)
        }) { context.getString(R.string.invalid_field_type_decimal_or_choice) }
    }
}
