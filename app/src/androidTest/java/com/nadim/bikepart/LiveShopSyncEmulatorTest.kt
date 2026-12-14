package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.sync.LiveRecordWire
import com.nadim.bikepart.sync.ActiveShopProtocol
import com.nadim.bikepart.sync.LiveShopSync
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Emulator-only tracer; does not enroll a dataset or activate production sync. */
class LiveShopSyncEmulatorTest {
    @Test fun verifierAcceptsOnlyServerVerifiedMatchingProtocolAndMembership() = runBlocking {
        withProtocolFixture { auth, remote, session, _ ->
            val verifier = ActiveShopProtocol(remote, auth)
            assertTrue("Matching server marker and active membership must be accepted", verifier.verify(session) { true })
        }
    }

    @Test fun verifierRejectsChangedMalformedAndUnsupportedMarkers() = runBlocking {
        withProtocolFixture { auth, remote, session, root ->
            val verifier = ActiveShopProtocol(remote, auth)
            assertTrue(verifier.verify(session) { true })
            val invalid = listOf(
                marker(session).put("datasetId", UUID.randomUUID().toString()),
                marker(session).put("epoch", UUID.randomUUID().toString()),
                marker(session).put("schemaVersion", 3),
                marker(session).put("schemaVersion", 2.0),
                marker(session).put("minimumClientProtocol", 3),
                marker(session).put("state", "preparing"),
                marker(session).put("state", "blocked"),
                marker(session).apply { remove("epoch") },
            )
            for (body in invalid) {
                seed("$root/sync/live", body)
                assertFalse("Unsupported or mismatched marker must fail closed", verifier.verify(session) { true })
            }
            seed("$root/sync/live", marker(session))
            assertTrue(verifier.verify(session) { true })
        }
    }

    @Test fun verifierRejectsChangedMembershipAndStaleAccountOrGeneration() = runBlocking {
        withProtocolFixture { auth, remote, session, root ->
            val verifier = ActiveShopProtocol(remote, auth)
            assertTrue(verifier.verify(session) { true })
            for (body in listOf(
                JSONObject().put("active", false).put("role", "staff").put("permissions", JSONArray()),
                JSONObject().put("active", true).put("role", "admin").put("permissions", JSONArray()),
                JSONObject().put("active", true).put("role", "staff").put("permissions", JSONArray(listOf("readSales"))),
                JSONObject().put("active", "true").put("role", "staff").put("permissions", JSONArray()),
            )) {
                seed("$root/members/${session.member.uid}", body)
                assertFalse(verifier.verify(session) { true })
            }
            seed("$root/members/${session.member.uid}", JSONObject().put("active", true).put("role", "staff").put("permissions", JSONArray()))
            assertTrue(verifier.verify(session) { true })
            assertFalse(verifier.verify(session) { false })
            assertFalse(verifier.verify(session.copy(epoch = "not-a-uuid")) { true })
            auth.signOut()
            assertFalse(verifier.verify(session) { true })
        }
    }

    @Test fun verifierCannotAuthorizeFromCachedGrantsWhileOffline() = runBlocking {
        withProtocolFixture { auth, remote, session, root ->
            val verifier = ActiveShopProtocol(remote, auth)
            assertTrue(verifier.verify(session) { true })
            remote.firestore.disableNetwork().awaitResult()
            try {
                suspend fun acceptedWhileDisabled(): Boolean = try { verifier.verify(session) { true } }
                catch (failure: FirebaseFirestoreException) {
                    assertEquals(FirebaseFirestoreException.Code.UNAVAILABLE, failure.code)
                    false
                }
                // Some SDK transaction RPCs still run after disableNetwork. A changed server
                // marker distinguishes those RPCs from a cached successful verification.
                seed("$root/sync/live", marker(session).put("state", "blocked"))
                assertFalse(acceptedWhileDisabled())
                seed("$root/sync/live", marker(session))
                assertFalse("Disabled SDK network must pause verification even if transaction RPCs bypass it", acceptedWhileDisabled())
            } finally { remote.firestore.enableNetwork().awaitResult() }
        }
    }

    @Test fun publicCommitUpdatesExistingRoomProduct() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        fun port(name: String): Int = requireNotNull(arguments.getString(name)?.toIntOrNull()
            ?.takeIf { it in 1..65535 }) { "Required emulator instrumentation argument: $name" }
        val authPort = port("liveAuthPort")
        val firestorePort = port("liveFirestorePort")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = UUID.randomUUID().toString()
        val databaseName = "live-transport-$fixture.db"
        val project = "demo-bikepart-permissions"
        val host = "127.0.0.1"
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
            .setApiKey("local-emulator-api-key").setProjectId(project)
            .setApplicationId("1:123456789:android:123456789").build(), "live-transport-$fixture")
        val store = FirebaseFirestore.getInstance(app).apply { useEmulator(host, firestorePort) }
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, authPort) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val remote = store.collection("shops").document(fixture)
                val root = "http://$host:$firestorePort/v1/projects/$project/databases/(default)/documents/shops/$fixture"
                seed("$root/members/$uid", JSONObject().put("active", true).put("role", "staff")
                    .put("permissions", JSONArray()))
                // A real server read establishes fixture membership; no cached claims are trusted.
                val membership = remote.collection("members").document(uid).get(Source.SERVER).awaitResult()
                assertFalse(membership.metadata.isFromCache)
                assertFalse(membership.metadata.hasPendingWrites())
                assertEquals(true, membership.getBoolean("active"))
                assertEquals("staff", membership.getString("role"))
                assertEquals(emptyList<String>(), membership.get("permissions"))
                Shop.open(context, databaseName).use { shop ->
                    val categoryId = shop.snapshot().categories.first().id
                    shop.createProduct("Synthetic transport pad", categoryId, "Local description", "7", "120")
                    val before = shop.snapshot()
                    val product = before.products.single()
                    val session = LiveSyncSession(before.datasetId, UUID.randomUUID().toString(),
                        ShopMembership(uid, ShopRole.Staff, emptySet()))
                    seed("$root/sync/live", JSONObject().put("schemaVersion", 2)
                        .put("datasetId", session.datasetId).put("epoch", session.epoch)
                        .put("state", "active").put("minimumClientProtocol", 2))
                    val marker = remote.collection("sync").document("live").get(Source.SERVER).awaitResult()
                    assertFalse(marker.metadata.isFromCache)
                    assertEquals(session.datasetId, marker.getString("datasetId"))
                    assertEquals(session.epoch, marker.getString("epoch"))
                    val payload = commit(session, product)
                    // Validate fixture independently so a malformed commit is not mistaken for RED.
                    assertEquals(1L, LiveRecordWire.read(payload.toString()).revision)
                    seed("$root/liveGenerations/${session.epoch}/publicCommits/1", payload)
                    val accepted = remote.collection("liveGenerations").document(session.epoch)
                        .collection("publicCommits").document("1").get(Source.SERVER).awaitResult()
                    assertTrue("Accepted commit must be readable by the synthetic staff member", accepted.exists())
                    assertFalse(accepted.metadata.isFromCache)
                    assertEquals(payload.getString("digest"), accepted.getString("digest"))
                    var current = true
                    val listener = launch { LiveShopSync(remote, auth).listen(shop, session) { current } }
                    try {
                        val observed = withTimeoutOrNull(10_000) {
                            shop.snapshots.first { it.products.singleOrNull()?.title == "Accepted console title" }
                        }
                        assertNotNull("Server-accepted public commit must update the existing Room product", observed)
                        val after = requireNotNull(observed)
                        val updated = after.products.single()
                        assertEquals("Accepted description", updated.description)
                        assertEquals(product.id, updated.id)
                        assertEquals(product.sku, updated.sku)
                        assertEquals(7L, updated.quantity)
                        assertEquals(before.datasetId, after.datasetId)
                        assertEquals(before.revision + 1, after.revision)
                    } finally {
                        current = false
                        listener.cancelAndJoin()
                    }
                }
            }
        } finally {
            try { store.terminate().awaitResult() } finally {
                app.delete()
                context.deleteDatabase(databaseName)
            }
        }
    }

    /**
     * Seed a synthetic Staff membership and matching live marker so each test can vary one
     * condition used by the verifier. This bypasses real enrollment. Compiling the test APK
     * or skipping the device run exercises neither the verifier nor the emulator rules.
     */
    private suspend fun withProtocolFixture(action: suspend (FirebaseAuth, com.google.firebase.firestore.DocumentReference,
        LiveSyncSession, String) -> Unit) {
        val arguments = InstrumentationRegistry.getArguments()
        fun port(name: String) = requireNotNull(arguments.getString(name)?.toIntOrNull()?.takeIf { it in 1..65535 }) {
            "Required emulator instrumentation argument: $name"
        }
        val authPort = port("liveAuthPort")
        val firestorePort = port("liveFirestorePort")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val id = UUID.randomUUID().toString()
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId("demo-bikepart-permissions").setApplicationId("1:123456789:android:123456789").build(), "live-protocol-$id")
        val store = FirebaseFirestore.getInstance(app).apply { useEmulator("127.0.0.1", firestorePort) }
        try {
            withTimeout(60_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", authPort) }
                val uid = requireNotNull(auth.signInAnonymously().awaitResult().user).uid
                val remote = store.collection("shops").document(id)
                val root = "http://127.0.0.1:$firestorePort/v1/projects/demo-bikepart-permissions/databases/(default)/documents/shops/$id"
                val session = LiveSyncSession(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                    ShopMembership(uid, ShopRole.Staff, emptySet()))
                seed("$root/members/$uid", JSONObject().put("active", true).put("role", "staff").put("permissions", JSONArray()))
                seed("$root/sync/live", marker(session))
                action(auth, remote, session, root)
            }
        } finally {
            try { store.terminate().awaitResult() } finally { app.delete() }
        }
    }

    private fun marker(session: LiveSyncSession) = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
        .put("epoch", session.epoch).put("state", "active").put("minimumClientProtocol", 2)

    private inner class TransportFixture(val auth: FirebaseAuth, val remote: DocumentReference,
        val shop: Shop, val session: LiveSyncSession, val root: String, val product: Product) {
        suspend fun publish(revision: Long, title: String) {
            val body = commit(session, product, revision, title)
            assertEquals(revision, LiveRecordWire.read(body.toString()).revision)
            seed("$root/liveGenerations/${session.epoch}/publicCommits/${revision.toString().padStart(16, '0')}", body)
        }
        suspend fun awaitTitle(title: String) = withTimeout(10_000) {
            shop.snapshots.first { it.products.singleOrNull()?.title == title }
        }
    }

    private suspend fun withTransportFixture(action: suspend TransportFixture.() -> Unit) {
        withProtocolFixture { auth, remote, prototype, root ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            val name = "live-listener-${UUID.randomUUID()}.db"
            try {
                Shop.open(context, name).use { shop ->
                    shop.createProduct("Synthetic listener pad", shop.snapshot().categories.first().id, "Local", "7", "120")
                    val snapshot = shop.snapshot()
                    val session = prototype.copy(datasetId = snapshot.datasetId)
                    seed("$root/sync/live", marker(session))
                    TransportFixture(auth, remote, shop, session, root, snapshot.products.single()).action()
                }
            } finally { context.deleteDatabase(name) }
        }
    }

    @Test fun listenerStopsCleanlyWhenMembershipIsRevoked() = runBlocking {
        withTransportFixture {
            publish(1, "Before revocation")
            coroutineScope {
                val listener = launch { LiveShopSync(remote, auth).listen(shop, session) { true } }
                try {
                    awaitTitle("Before revocation")
                    seed("$root/members/${session.member.uid}", JSONObject().put("active", false)
                        .put("role", "staff").put("permissions", JSONArray()))
                    withTimeout(10_000) { listener.join() }
                    assertFalse("Revocation should stop normally, not cancel the owner", listener.isCancelled)
                    publish(2, "After revocation")
                    assertEquals("Before revocation", shop.snapshot().products.single().title)
                } finally { listener.cancelAndJoin() }
            }
        }
    }

    @Test fun listenerStopsWhenEpochOrAccountChanges() = runBlocking {
        for (change in listOf("epoch", "account", "generation")) withTransportFixture {
            publish(1, "Before $change change")
            coroutineScope {
                var current = true
                val listener = launch { LiveShopSync(remote, auth).listen(shop, session) { current } }
                try {
                    awaitTitle("Before $change change")
                    when (change) {
                        "epoch" -> seed("$root/sync/live", marker(session).put("epoch", UUID.randomUUID().toString()))
                        "account" -> auth.signOut()
                        else -> { current = false; publish(2, "Late generation callback") }
                    }
                    withTimeout(10_000) { listener.join() }
                    publish(3, "After $change change")
                    assertEquals("Before $change change", shop.snapshot().products.single().title)
                } finally { listener.cancelAndJoin() }
            }
        }
    }

    @Test fun signOutRestoreAndPermissionChangeCancelOldCallbacks() = runBlocking {
        for (change in listOf("sign-out", "restore", "permission")) withTransportFixture {
            publish(1, "Before $change")
            coroutineScope {
                var repositoryIdentity = 1
                var accessRevision = 1L
                var storageGeneration = 1L
                fun current() = repositoryIdentity == 1 && accessRevision == 1L && storageGeneration == 1L
                val listener = launch {
                    LiveShopSync(remote, auth).listen(shop, session.datasetId, session.member, ::current)
                }
                try {
                    awaitTitle("Before $change")
                    when (change) {
                        "sign-out" -> auth.signOut()
                        "restore" -> { repositoryIdentity++; storageGeneration++ }
                        else -> accessRevision++
                    }
                    if (change != "sign-out") publish(2, "Late $change callback")
                    withTimeout(10_000) { listener.join() }
                    assertEquals("Before $change", shop.snapshot().products.single().title)
                } finally { listener.cancelAndJoin() }
            }
        }
    }

    @Test fun cancellationPreventsLateWritesAndRestartUsesDurableCursor() = runBlocking {
        withTransportFixture {
            publish(1, "Before cancellation")
            coroutineScope {
                val first = launch { LiveShopSync(remote, auth).listen(shop, session) { true } }
                awaitTitle("Before cancellation")
                first.cancelAndJoin()
                val applied = shop.snapshot()
                publish(2, "After restart")
                assertEquals(applied, shop.snapshot())
                val second = launch { LiveShopSync(remote, auth).listen(shop, session) { true } }
                try {
                    awaitTitle("After restart")
                    assertEquals(2L, shop.liveSyncAppliedRevision(session))
                    assertEquals(applied.revision + 1, shop.snapshot().revision)
                } finally { second.cancelAndJoin() }
            }
        }
    }

    @Test fun listenerFailureReconnectsWithoutOpeningSyncScreen() = runBlocking {
        withTransportFixture {
            publish(1, "Before offline")
            coroutineScope {
                val currentRegistrations = AtomicInteger()
                val peakRegistrations = AtomicInteger()
                val injectedFailures = AtomicInteger()
                val failureInjected = AtomicBoolean()
                val receiver = LiveShopSync(remote, auth, { active ->
                    currentRegistrations.set(active)
                    peakRegistrations.updateAndGet { previous -> maxOf(previous, active) }
                }) { onListenerError ->
                    if (failureInjected.compareAndSet(false, true)) {
                        injectedFailures.incrementAndGet()
                        onListenerError(FirebaseFirestoreException("Synthetic transient listener failure", FirebaseFirestoreException.Code.UNAVAILABLE))
                    }
                }
                val listener = launch { receiver.listen(shop, session) { true } }
                try {
                    awaitTitle("Before offline")
                    withTimeout(10_000) {
                        while (injectedFailures.get() < 1 || currentRegistrations.get() != 3) delay(25)
                    }
                    publish(2, "After reconnect")
                    awaitTitle("After reconnect")
                    assertTrue(listener.isActive)
                    assertEquals("Transient listener failure must traverse the retry path", 1, injectedFailures.get())
                    assertEquals("Staff recovery must not duplicate its three active listener registrations", 3, peakRegistrations.get())
                } finally {
                    listener.cancelAndJoin()
                }
                assertEquals("Cancellation removes every registration", 0, currentRegistrations.get())
                assertEquals("Cancellation does not alter the observed peak", 3, peakRegistrations.get())
            }
        }
    }

    @Test fun catchUpAdvancesBeyondFirstBoundedPage() = runBlocking {
        withTransportFixture {
            for (revision in 1L..51L) publish(revision, "Accepted $revision")
            coroutineScope {
                val listener = launch { LiveShopSync(remote, auth).listen(shop, session) { true } }
                try {
                    awaitTitle("Accepted 51")
                    assertEquals(51L, shop.liveSyncAppliedRevision(session))
                    assertEquals(7L, shop.snapshot().products.single().quantity)
                } finally { listener.cancelAndJoin() }
            }
        }
    }

    @Test fun wrongRoomDatasetIsNotAdopted() = runBlocking {
        withTransportFixture {
            val before = shop.snapshot()
            val other = session.copy(datasetId = UUID.randomUUID().toString())
            seed("$root/sync/live", marker(other))
            withTimeout(10_000) { LiveShopSync(remote, auth).listen(shop, other) { true } }
            assertEquals(before, shop.snapshot())
            assertNull(shop.liveSyncAppliedRevision(other))
        }
    }

    @Test fun malformedAcceptedCommitFailsClosedWithoutAdvancingRoom() = runBlocking {
        withTransportFixture {
            val before = shop.snapshot()
            val malformed = commit(session, product)
            malformed.getJSONArray("chunks").getJSONObject(0).getJSONArray("changes").getJSONObject(0)
                .getJSONObject("fields").put("priceRupees", 90) // Must be a decimal string, not a numeric coercion.
            malformed.remove("digest")
            malformed.put("digest", LocalBackup.hash(canonicalLiveJson(malformed).toByteArray(Charsets.UTF_8)))
            seed("$root/liveGenerations/${session.epoch}/publicCommits/0000000000000001", malformed)
            coroutineScope {
                val result = async {
                    runCatching { LiveShopSync(remote, auth).listen(shop, session) { true } }
                }
                val failure = withTimeout(10_000) { result.await().exceptionOrNull() }
                assertTrue("Malformed business data must be surfaced, not retried/acknowledged", failure is IllegalArgumentException)
            }
            assertEquals(before, shop.snapshot())
            assertEquals(0L, shop.liveSyncAppliedRevision(session))
        }
    }

    private fun commit(session: LiveSyncSession, product: Product, revision: Long = 1, title: String = "Accepted console title"): JSONObject {
        val operation = UUID.randomUUID().toString()
        val fields = JSONObject().put("sku", product.sku).put("title", title)
            .put("description", "Accepted description").put("priceRupees", product.priceRupees.toString())
            .put("threshold", JSONObject.NULL).put("archived", false)
            .put("categoryAttributes", JSONObject().put("categoryId", product.categoryId).put("attributes", JSONObject()))
        val stamps = JSONObject()
        fields.keys().forEach { field -> stamps.put(field, JSONObject().put("editedAtMillis", (100L + revision).toString())
            .put("counter", "0").put("actorId", "synthetic-console").put("operationId", operation)) }
        val dependencies = JSONArray(listOf("categories-${product.categoryId}"))
        val change = JSONObject().put("recordKey", "products-${product.id}").put("fields", fields)
            .put("stamps", stamps).put("deleted", false).put("dependencies", dependencies)
        val payload = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
            .put("epoch", session.epoch).put("audience", "public").put("revision", revision)
            .put("operationId", operation).put("complete", true).put("dependencies", dependencies)
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(listOf(change))))))
        return payload.put("digest", LocalBackup.hash(canonicalLiveJson(payload).toByteArray(Charsets.UTF_8)))
    }

    private suspend fun seed(url: String, document: JSONObject) = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            val fields = JSONObject()
            document.keys().forEach { key -> fields.put(key, firestoreValue(document.get(key))) }
            val body = JSONObject().put("fields", fields).toString().toByteArray(Charsets.UTF_8)
            connection.outputStream.use { it.write(body) }
            assertEquals("Emulator Admin seed failed", 200, connection.responseCode)
        } finally { connection.disconnect() }
    }

    private fun firestoreValue(value: Any): JSONObject = when (value) {
        JSONObject.NULL -> JSONObject().put("nullValue", JSONObject.NULL)
        is String -> JSONObject().put("stringValue", value)
        is Boolean -> JSONObject().put("booleanValue", value)
        is Int, is Long -> JSONObject().put("integerValue", value.toString())
        is Double -> JSONObject().put("doubleValue", value)
        is JSONArray -> JSONObject().put("arrayValue", JSONObject().put("values",
            JSONArray((0 until value.length()).map { firestoreValue(value.get(it)) })))
        is JSONObject -> {
            val fields = JSONObject()
            value.keys().forEach { key -> fields.put(key, firestoreValue(value.get(key))) }
            JSONObject().put("mapValue", JSONObject().put("fields", fields))
        }
        else -> error("Unsupported synthetic Firestore value")
    }
}
