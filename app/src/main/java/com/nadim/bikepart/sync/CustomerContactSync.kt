package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.CustomerContactRow
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.validCustomerContact
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate

/** Independent checkout-private stream. Never publishes a receipt, stock operation, or catalog field. */
internal class CustomerContactSync(private val remoteShop: DocumentReference, auth: FirebaseAuth) {
    private val protocol = ActiveShopProtocol(remoteShop, auth)
    private fun generation(session: LiveSyncSession) =
        remoteShop.collection("liveGenerations").document(session.epoch)

    private suspend fun authorized(session: LiveSyncSession, current: () -> Boolean) =
        session.member.allows(ShopPermission.Checkout) && protocol.verify(session, current)

    private fun decode(doc: DocumentSnapshot, session: LiveSyncSession): CustomerContactRow {
        val data = requireNotNull(doc.data)
        require(data.keys == setOf("datasetId", "phone", "name", "address", "nameAt", "nameSaleId", "addressAt", "addressSaleId"))
        val phone = requireNotNull(doc.getString("phone"))
        require(data["datasetId"] == session.datasetId && doc.id == LocalBackup.hash(phone.toByteArray()))
        return CustomerContactRow(phone, requireNotNull(doc.getString("name")), requireNotNull(doc.getString("address")),
            requireNotNull(doc.getLong("nameAt")), requireNotNull(doc.getString("nameSaleId")),
            requireNotNull(doc.getLong("addressAt")), requireNotNull(doc.getString("addressSaleId")))
            .also { require(validCustomerContact(it)) { "invalid-customer-contact" } }
    }

    suspend fun read(session: LiveSyncSession, current: () -> Boolean): List<CustomerContactRow>? {
        if (!authorized(session, current)) return null
        val snapshot = generation(session).collection("customerContacts").get(Source.SERVER).awaitResult()
        if (snapshot.metadata.isFromCache || snapshot.metadata.hasPendingWrites() || !authorized(session, current)) return null
        return snapshot.documents.map { decode(it, session) }
    }

    suspend fun listen(shop: Shop, datasetId: String, member: ShopMembership, current: () -> Boolean) {
        if (!member.allows(ShopPermission.Checkout)) return
        val session = protocol.currentSession(datasetId, member, current) ?: return
        callbackFlow {
            val registration = generation(session).collection("customerContacts")
                .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                    if (error != null) close(error)
                    else if (snapshot != null && !snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites())
                        trySend(snapshot)
                }
            awaitClose { registration.remove() }
        }.conflate().collect { snapshot ->
            if (authorized(session, current)) shop.applyCustomerContacts(snapshot.documents.map { decode(it, session) }, session, current)
        }
    }

    /** Device journal already committed with the sale; no contact publication before its receipt. */
    suspend fun drain(shop: Shop, session: LiveSyncSession, current: () -> Boolean): Boolean {
        if (!authorized(session, current)) return false
        val base = generation(session)
        var pending = false
        for (row in shop.customerContactOutbox()) {
            if (row.rejected || row.actorUid != session.member.uid || row.datasetId != session.datasetId) continue
            if (row.epoch != null && row.epoch != session.epoch) continue
            if (shop.hasUnconfirmedPrimarySale(row.saleId) || shop.stockSyncOutbox().any { it.operationId == row.saleId }) {
                pending = true
                continue
            }
            if (!authorized(session, current) || !shop.bindCustomerContact(row, session, current)) return pending
            val expected = mapOf("datasetId" to row.datasetId, "epoch" to session.epoch, "actorUid" to row.actorUid,
                "saleId" to row.saleId, "phone" to row.phone, "address" to row.address)
            val request = base.collection("customerContactRequests").document(row.saleId)
            val existing = request.get(Source.SERVER).awaitResult()
            if (existing.metadata.isFromCache || existing.metadata.hasPendingWrites() || !authorized(session, current)) return true
            if (!existing.exists()) request.set(expected).awaitResult()
            else if (existing.data != expected) {
                shop.settleCustomerContact(row, session, true, current)
                continue
            }
            val result = base.collection("customerContactResults").document(row.saleId).get(Source.SERVER).awaitResult()
            if (!result.liveServerConfirmed()) { pending = true; continue }
            if (!authorized(session, current)) return true
            val valid = result.getString("datasetId") == row.datasetId && result.getString("epoch") == session.epoch &&
                result.getString("actorUid") == row.actorUid && result.getString("saleId") == row.saleId
            val status = result.getString("status")
            if (!valid || status !in setOf("applied", "rejected")) { pending = true; continue }
            shop.settleCustomerContact(row, session, status == "rejected", current)
        }
        return pending
    }
}
