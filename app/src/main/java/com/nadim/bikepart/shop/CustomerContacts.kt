package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Checkout-only lookup DTO. Not part of the general catalog snapshot. */
data class CustomerContact(val phone: String, val name: String, val address: String)

/** Kept in Room and portable backups. Optional fields have independent sale-evidence stamps. */
@Entity(tableName = "customer_contacts")
internal data class CustomerContactRow(
    @PrimaryKey val phone: String,
    val name: String, val address: String,
    val nameAt: Long, val nameSaleId: String,
    val addressAt: Long, val addressSaleId: String,
) {
    fun contact() = CustomerContact(phone, name, address)
}

/** Device-only publication journal created by a completed sale, never by a draft. */
@Entity(tableName = "customer_contact_outbox", indices = [Index(value = ["datasetId", "actorUid"])])
internal data class CustomerContactOutboxRow(
    @PrimaryKey val saleId: String,
    val datasetId: String,
    val actorUid: String,
    val phone: String,
    val address: String,
    val epoch: String? = null,
    val rejected: Boolean = false,
)

/** Bare ten-digit Indian mobiles are accepted; all other countries require explicit +country code. */
internal fun normalizeCustomerPhone(raw: String): String? {
    val input = raw.trim()
    if (input.length !in 8..40 || !input.matches(Regex("\\+?[0-9 ()-]+"))) return null
    val digits = input.filter { it in '0'..'9' }
    if (input.startsWith('+')) {
        if (!digits.matches(Regex("[1-9][0-9]{7,14}"))) return null
        if (digits.startsWith("91") && !digits.matches(Regex("91[6-9][0-9]{9}"))) return null
        return digits
    }
    return digits.takeIf { it.matches(Regex("[6-9][0-9]{9}")) }?.let { "91$it" }
}

internal fun validCustomerField(raw: String, max: Int): Boolean =
    raw.length <= max && raw.indices.none { i ->
        val c = raw[i]
        c.isISOControl() || c == '\u2028' || c == '\u2029' ||
            (c.isHighSurrogate() && raw.getOrNull(i + 1)?.isLowSurrogate() != true) ||
            (c.isLowSurrogate() && raw.getOrNull(i - 1)?.isHighSurrogate() != true)
    }

private fun customerField(raw: String, max: Int): String =
    raw.trim().takeIf { validCustomerField(it, max) }.orEmpty()

internal fun contactFromSale(phone: String, name: String, address: String, time: Long, saleId: String): CustomerContactRow {
    require(time >= 0 && saleId.isNotBlank())
    val validName = customerField(name, 80)
    val validAddress = customerField(address, 160)
    return CustomerContactRow(phone, validName, validAddress,
        if (validName.isNotBlank()) time else -1, if (validName.isNotBlank()) saleId else "",
        if (validAddress.isNotBlank()) time else -1, if (validAddress.isNotBlank()) saleId else "")
}

private fun newer(at: Long, id: String, oldAt: Long, oldId: String) =
    at > oldAt || at == oldAt && id > oldId

/** Nonblank fields merge independently, deterministically, under the same sale evidence as Functions. */
internal fun mergeCustomerContact(old: CustomerContactRow, incoming: CustomerContactRow): CustomerContactRow {
    require(old.phone == incoming.phone)
    val takeName = incoming.name.isNotBlank() && newer(incoming.nameAt, incoming.nameSaleId, old.nameAt, old.nameSaleId)
    val takeAddress = incoming.address.isNotBlank() && newer(incoming.addressAt, incoming.addressSaleId, old.addressAt, old.addressSaleId)
    return old.copy(
        name = if (takeName) incoming.name else old.name,
        nameAt = if (takeName) incoming.nameAt else old.nameAt,
        nameSaleId = if (takeName) incoming.nameSaleId else old.nameSaleId,
        address = if (takeAddress) incoming.address else old.address,
        addressAt = if (takeAddress) incoming.addressAt else old.addressAt,
        addressSaleId = if (takeAddress) incoming.addressSaleId else old.addressSaleId,
    )
}

internal fun validCustomerContact(row: CustomerContactRow): Boolean {
    fun valid(value: String, time: Long, id: String, max: Int) =
        value == value.trim() && validCustomerField(value, max) &&
            (if (value.isEmpty()) time == -1L && id.isEmpty()
            else time >= 0L && runCatching { java.util.UUID.fromString(id).toString() == id }.getOrDefault(false))
    return normalizeCustomerPhone("+${row.phone}") == row.phone &&
        valid(row.name, row.nameAt, row.nameSaleId, 80) &&
        valid(row.address, row.addressAt, row.addressSaleId, 160)
}
