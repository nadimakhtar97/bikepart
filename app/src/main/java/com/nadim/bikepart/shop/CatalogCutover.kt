package com.nadim.bikepart.shop

import com.nadim.bikepart.sync.RoomCatalogWire

/** Trusted authorization to join a previously populated Room database to the selected seed. */
internal data class CatalogCutoverReceipt(val secondaryDatasetId: String, val secondaryRevision: Long)

internal const val CUTOVER_LOCAL_RECORDS = "unmatched cutover records"
internal const val CUTOVER_LABEL_NAMESPACE = "cutover-label"

internal fun ItemQr.Identity.cutoverBarcode() = "$datasetId/$kind/$id"

internal fun ShopSnapshot.cutoverLabels() =
    products.map { ItemQr.Identity(datasetId, "product", it.id) to BarcodeTarget(BarcodeTargetKind.Product, it.id) } +
        templates.map { ItemQr.Identity(datasetId, "template", it.id) to BarcodeTarget(BarcodeTargetKind.Template, it.id) }

/** Distinct lookups can share a display name across two independent databases. Keep the local
 * lookup, its references and its readable name, with the ID appended only when names collide. */
internal suspend fun ShopDao.preserveCutoverLookups(local: ShopSnapshot, seed: ConfirmedCatalog) {
    preserveLookupNames(
        categories(), seed.categories, CategoryRow::id, Category::id, CategoryRow::name, Category::name,
        { "" }, { "" },
    ) { row, name -> updateCategory(row.copy(name = name, normalizedName = LookupNames.key(name))) }
    preserveLookupNames(
        suppliers(), seed.suppliers, SupplierRow::id, Supplier::id, SupplierRow::name, Supplier::name,
        { "" }, { "" },
    ) { row, name -> updateSupplier(row.copy(name = name, normalizedName = LookupNames.key(name))) }
    preserveLookupNames(
        makes(), seed.makes, MakeRow::id, MotorcycleMake::id, MakeRow::name, MotorcycleMake::name, { "" }, { "" },
    ) { row, name -> updateMake(row.copy(name = name, normalizedName = LookupNames.key(name))) }
    preserveLookupNames(
        models(), seed.models, ModelRow::id, MotorcycleModel::id, ModelRow::name, MotorcycleModel::name,
        ModelRow::makeId, MotorcycleModel::makeId,
    ) { row, name -> updateModel(row.copy(name = name, normalizedName = LookupNames.key(name))) }
    preserveLookupNames(
        locations(), seed.locations, LocationRow::id, StorageLocation::id, LocationRow::name, StorageLocation::name,
        { "" }, { "" },
    ) { row, name -> updateLocation(row.copy(name = name, normalizedName = LookupNames.key(name))) }
    preserveLookupNames(
        attributes(), seed.attributes, AttributeRow::id, CategoryAttribute::id, AttributeRow::name, CategoryAttribute::name,
        AttributeRow::ownerKey, { it.productId?.let { id -> "product:$id" } ?: "category:${it.categoryId}" },
    ) { row, name -> updateAttribute(row.copy(name = name, normalizedName = LookupNames.key(name))) }
    preserveLookupNames(
        options(), seed.options, OptionRow::id, AttributeOption::id, OptionRow::name, AttributeOption::name,
        OptionRow::definitionId, AttributeOption::definitionId,
    ) { row, name -> updateOption(row.copy(name = name, normalizedName = LookupNames.key(name))) }

    if (local.datasetId == seed.datasetId) return
    var revision = requireNotNull(state()).revision
    for ((identity, target) in local.cutoverLabels()) {
        val code = identity.cutoverBarcode()
        revision = Math.addExact(revision, 1)
        putBarcodeAlias(BarcodeAliasRow(CUTOVER_LABEL_NAMESPACE, code, target.kind.name, target.id, revision))
        insertBarcodeAssignment(BarcodeAssignmentRow(revision, CUTOVER_LABEL_NAMESPACE, code, null, null,
            target.kind.name, target.id, System.currentTimeMillis()))
    }
    putState(requireNotNull(state()).copy(datasetId = seed.datasetId, revision = revision))
}

private suspend fun <Local, Remote> preserveLookupNames(
    rows: List<Local>,
    confirmed: List<Remote>,
    localId: (Local) -> String,
    remoteId: (Remote) -> String,
    localName: (Local) -> String,
    remoteName: (Remote) -> String,
    localScope: (Local) -> String,
    remoteScope: (Remote) -> String,
    rename: suspend (Local, String) -> Unit,
) {
    val incoming = confirmed.associate { (remoteScope(it) to LookupNames.key(remoteName(it))) to remoteId(it) }
    val used = rows.map { localScope(it) to LookupNames.key(localName(it)) }.toMutableSet().apply { addAll(incoming.keys) }
    for (row in rows) {
        val scope = localScope(row)
        val collision = incoming[scope to LookupNames.key(localName(row))] ?: continue
        if (collision == localId(row)) continue
        var candidate = "${localName(row)} (${localId(row)})"
        while (!used.add(scope to LookupNames.key(candidate))) candidate += " (local)"
        rename(row, candidate)
    }
}

internal fun retainedCutoverEdits(local: ShopSnapshot, seed: ConfirmedCatalog): List<CatalogRecordEdit> {
    val confirmed = RoomCatalogWire.rows(seed)
    return RoomCatalogWire.rows(ConfirmedCatalog.fromSnapshot(local, seed.sequence))
        .filterKeys { it !in confirmed }
        .map { (key, record) -> CatalogRecordEdit(key, null, record) }
}
