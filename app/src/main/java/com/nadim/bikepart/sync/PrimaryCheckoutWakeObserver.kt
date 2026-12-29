package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.MetadataChanges
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** A verified document change is only a wake hint. No stock, role or
 * authority is accepted from this listener. Reconnect with the same token
 * must still wake local recovery; cached values never authorize a pass. */
internal class PrimaryCheckoutWakeObserver(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
    private val actorUid: String,
) {
    fun observe(current: () -> Boolean): Flow<Unit> = callbackFlow {
        val actor = auth.currentUser?.takeIf { it.uid == actorUid && current() }
        if (actor == null) { close(); return@callbackFlow }
        var verified = false
        var lastToken: String? = null
        val registration = remoteShop.collection("primaryCheckoutSignals").document("current")
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, failure ->
                if (auth.currentUser !== actor || !current()) {
                    close()
                } else if (failure != null) {
                    close(failure)
                } else if (snapshot == null || snapshot.metadata.isFromCache || snapshot.metadata.hasPendingWrites()) {
                    verified = false
                } else {
                    val token = snapshot.get("token") as? String
                    if (!verified || token != lastToken) trySend(Unit)
                    verified = true
                    lastToken = token
                }
            }
        awaitClose { registration.remove() }
    }.conflate()
}
