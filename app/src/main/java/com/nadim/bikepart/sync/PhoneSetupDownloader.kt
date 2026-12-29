package com.nadim.bikepart.sync

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.CartSequenceRow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.readDraftNumber
import com.nadim.bikepart.shop.receiptLabel
import timber.log.Timber
import com.nadim.bikepart.shop.StateRow
import com.nadim.bikepart.shop.canonicalLiveJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.nadim.bikepart.shop.ShopStorage
import org.json.JSONObject

/** Outcome of a setup attempt. Failure never activates anything. */
internal sealed interface SetupResult {
    data object Ready : SetupResult
    data class Failed(val failure: SetupFailure, val detail: String = "") : SetupResult
}

/**
 * Builds the initial Room shop from the signed-in member's readable records. Setup
 * excludes unfinished carts because downloading the catalog does not transfer checkout
 * authority from another phone. Ongoing changes belong to live sync.
 */
internal class PhoneSetupDownloader(
    private val context: Context,
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
    private val reader: VerifiedShopReader = VerifiedShopReader(remoteShop, auth),
    private val protocol: ActiveShopProtocol = ActiveShopProtocol(remoteShop, auth),
    private val stagingPhotoCache: (suspend (Shop, LiveSyncSession, List<LiveRecord>, () -> Boolean) -> SetupFailure?)? = null,
    private val primaryProjectionFactory: (suspend (VerifiedShop, ShopMembership, () -> Boolean) -> PrimaryFreshSetupProjection?)? = null,
) {
    private fun current(uid: String, sessionCurrent: () -> Boolean) =
        sessionCurrent() && auth.currentUser?.uid == uid

    /**
     * Stage the configured shop separately so an interrupted download can be retried without
     * replacing local data. Strict setup owns a durable exact-grant stage and
     * proves stock independently of hidden history.
     */
    suspend fun setup(
        target: Shop,
        member: ShopMembership,
        sessionCurrent: () -> Boolean,
        stagedShopFactory: suspend (datasetId: String) -> Shop,
        expected: VerifiedShop,
        onStage: (SetupStage) -> Unit = {},
        onReadFailure: (SetupReadReason) -> Unit = {},
        validateAndActivate: suspend (staged: Shop, verified: VerifiedShop) -> Unit,
    ): SetupResult {
        val uid = member.uid
        fun ok() = current(uid, sessionCurrent)

        // (a) Verify approved account + configured shop before touching anything.
        onStage(SetupStage.Verification)
        val verified = try {
            reader.verifiedShop(member) { ok() }
        } catch (e: FirebaseFirestoreException) {
            return SetupResult.Failed(setupFailureFor(e), e.code.name)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return SetupResult.Failed(SetupFailure.LoadFailed, "verify-failed")
        } ?: return SetupResult.Failed(SetupFailure.NoShopAccess, "unverified")
        if (!ok() || expected != verified) {
            return SetupResult.Failed(SetupFailure.SessionChanged, "after-verify")
        }

        val session = LiveSyncSession(verified.datasetId, verified.epoch, member)
        val isAdmin = member.role == ShopRole.Admin
        val primary = if (primaryProjectionFactory != null) {
            try {
                primaryProjectionFactory.invoke(verified, member, ::ok)
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseFirestoreException) {
                return SetupResult.Failed(setupFailureFor(e), "primary-setup-proof:" + e.code.name)
            } catch (_: Exception) {
                return SetupResult.Failed(SetupFailure.LoadFailed, "primary-setup-proof-failed")
            } ?: return SetupResult.Failed(SetupFailure.NotReady, "primary-setup-proof-missing")
        } else return SetupResult.Failed(SetupFailure.NotReady, "primary-setup-proof-missing")
        suspend fun catalogRevision(): Long? = protocol.primarySetupCatalogBaseline(session, ::ok)

        // Head revision under the verified marker. 0 with activation evidence is a
        // legitimate seeded shop (stockBaseline accepts it); null is not-ready.
        onStage(SetupStage.Baseline)
        val publicTarget = try {
            catalogRevision()
        } catch (e: FirebaseFirestoreException) {
            return SetupResult.Failed(setupFailureFor(e), "baseline:" + e.code.name)
        } ?: return SetupResult.Failed(SetupFailure.NotReady, "no-baseline")
        if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "after-baseline")

        // Fetch everything first (no staged writes until the feed is complete).
        val base = remoteShop.collection("liveGenerations").document(verified.epoch)
        val privateTarget = if (isAdmin) {
            onStage(SetupStage.PrivateRevision)
            readAudienceRevision(base, "private", onReadFailure)
                ?: return SetupResult.Failed(SetupFailure.LoadFailed, "private-revision")
        } else 0L
        return setupPrimary(target, member, verified, session, primary, base,
            publicTarget, privateTarget, ::ok, sessionCurrent, onStage, onReadFailure)
    }

    /** The strict fresh setup does not replay each catalog edit into the
     * complete Room graph. Stage each audience once after its complete proof. */
    private suspend fun setupPrimary(target: Shop, member: ShopMembership, verified: VerifiedShop,
        session: LiveSyncSession, primary: PrimaryFreshSetupProjection, base: DocumentReference,
        publicTarget: Long, privateTarget: Long, ok: () -> Boolean, sessionCurrent: () -> Boolean,
        onStage: (SetupStage) -> Unit, onReadFailure: (SetupReadReason) -> Unit): SetupResult {
        val identity = try { primary.stageIdentity(publicTarget, privateTarget, ok) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { return SetupResult.Failed(SetupFailure.NotReady, "primary-setup-identity") }
        val name = identity.name()
        return primaryStageLocks.computeIfAbsent(name) { Mutex() }.withLock {
            if (!ok()) return@withLock SetupResult.Failed(SetupFailure.SessionChanged, "before-stage")
            discardObsoletePrimaryStages(name)
            setupPrimaryInStage(target, member, verified, session, primary, base, identity, ok, sessionCurrent, onStage, onReadFailure)
        }
    }

    private suspend fun setupPrimaryInStage(target: Shop, member: ShopMembership, verified: VerifiedShop,
        session: LiveSyncSession, primary: PrimaryFreshSetupProjection, base: DocumentReference,
        identity: PrimarySetupStageIdentity, ok: () -> Boolean, sessionCurrent: () -> Boolean,
        onStage: (SetupStage) -> Unit, onReadFailure: (SetupReadReason) -> Unit): SetupResult {
        val isAdmin = member.role == ShopRole.Admin
        val publicTarget = identity.publicRevision
        val privateTarget = identity.privateRevision
        onStage(SetupStage.Staging)
        val storage = ShopStorage(context, identity.name())
        if (storage.active != null) return SetupResult.Failed(SetupFailure.LoadFailed, "setup-stage-selected")
        val staged = try { Shop.open(context, identity.name(), primarySharedRuntime = true) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            discardPrimaryStage(storage)
            return SetupResult.Failed(SetupFailure.LoadFailed, "setup-stage-open")
        }
        var discard = false
        var activated = false
        try {
            // New blank stage receives its verified dataset once; an existing
            // stage keeps the exact durable catalog and stock/history cursors.
            try {
                if (staged.datasetId() != identity.scope.datasetId) staged.retargetDatasetForSetup(identity.scope.datasetId)
                staged.requirePrimarySetupStageIdentity(identity, session)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                discard = true
                return SetupResult.Failed(SetupFailure.LoadFailed, "setup-stage-invalid")
            }
            readAndApplyPrimaryCatalog(staged, base, "public", publicTarget, verified, session, ok, sessionCurrent,
                onStage, onReadFailure)?.let { return it }
            if (isAdmin) readAndApplyPrimaryCatalog(staged, base, "private", privateTarget, verified, session, ok,
                sessionCurrent, onStage, onReadFailure)?.let { return it }
            if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "after-catalog")
            onStage(SetupStage.StockBalances)
            val proof = primary.load(staged, identity, ok)
            if (member.allows(ShopPermission.Checkout)) {
                val contacts = CustomerContactSync(remoteShop, auth).read(session, ok)
                    ?: return SetupResult.Failed(SetupFailure.LoadFailed, "customer-contacts")
                if (!staged.applyCustomerContacts(contacts, session, ok))
                    return SetupResult.Failed(SetupFailure.SessionChanged, "customer-contacts")
            }
            if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "before-primary-activation")
            onStage(SetupStage.StagedValidation)
            target.activateTrustedPrimarySetup(staged, proof, member, publicTarget, privateTarget,
                verifyImmediatelyBeforeFlip = {
                    onStage(SetupStage.Recheck)
                    check(ok() && reader.verifiedShop(member, ok) == verified) { "setup-session-changed" }
                    check(protocol.primarySetupCatalogBaseline(session, ok) == publicTarget && (!isAdmin ||
                        readAudienceRevision(base, "private") == privateTarget)) { "catalog-changed-during-setup" }
                    primary.recheck(staged, proof, ok)
                    check(ok()) { "setup-session-changed" }
                    onStage(SetupStage.Activation)
                })
            activated = true
            return SetupResult.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            return SetupResult.Failed(setupFailureFor(e), "fetch:" + e.code.name)
        } catch (e: Exception) {
            return SetupResult.Failed(SetupFailure.LoadFailed, e.message ?: e.javaClass.simpleName)
        } finally {
            staged.close()
            if (activated || discard) discardPrimaryStage(storage)
            if (activated) discardObsoletePrimaryStages(identity.name())
        }
    }

    private suspend fun readAndApplyPrimaryCatalog(staged: Shop, base: DocumentReference, audience: String, revision: Long,
        verified: VerifiedShop, session: LiveSyncSession, ok: () -> Boolean, sessionCurrent: () -> Boolean,
        onStage: (SetupStage) -> Unit, onReadFailure: (SetupReadReason) -> Unit): SetupResult.Failed? {
        val public = audience == "public"
        if (staged.hasExactSetupCatalogCheckpoint(session, audience, revision)) {
            Timber.d("step=primary_setup_catalog outcome=resumed")
            return null
        }
        val evidence = PrimarySetupCatalogEvidence(session, audience, revision)
        onStage(if (public) SetupStage.PublicCommits else SetupStage.PrivateCommits)
        readCommits(base, audience, revision, verified, session.member.uid, sessionCurrent, evidence::accept)
            ?: return SetupResult.Failed(SetupFailure.LoadFailed, "$audience-commits")
        onStage(if (public) SetupStage.PublicHeads else SetupStage.PrivateHeads)
        readHeads(base, audience, session.member.uid, sessionCurrent, onReadFailure, evidence::acceptHead)
            ?: return SetupResult.Failed(SetupFailure.LoadFailed, "$audience-heads")
        val proof = evidence.finish()
        if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "before-catalog")
        onStage(if (public) SetupStage.PublicApply else SetupStage.PrivateApply)
        if (!public) {
            val photoFailure = stagingPhotoCache?.invoke(staged, session, proof.records.map { it.record }, ok)
            if (photoFailure != null) return SetupResult.Failed(photoFailure, "private-photo-preflight")
        }
        staged.applyTrustedPrimarySetupCatalog(proof, ok)
        if (staged.liveSyncAppliedRevision(session, audience) != revision)
            return SetupResult.Failed(SetupFailure.LoadFailed, "$audience-apply-incomplete")
        return null
    }

    private fun discardPrimaryStage(storage: ShopStorage) {
        runCatching { storage.discardPrimarySetupStage() }.onFailure {
            Timber.w("step=primary_setup_stage outcome=cleanup_failed")
        }
    }

    private fun discardObsoletePrimaryStages(keep: String) {
        for (name in context.databaseList().filter { it != keep && PrimarySetupStageIdentity.ownedName.matches(it) }) {
            val lock = primaryStageLocks.computeIfAbsent(name) { Mutex() }
            if (!lock.tryLock()) continue
            try { discardPrimaryStage(ShopStorage(context, name)) }
            finally { lock.unlock() }
        }
    }

    private companion object {
        val primaryStageLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    }

    /** Production staging factory: fresh Room DB file whose state carries the verified dataset. */
    suspend fun productionStagedShop(datasetId: String): Shop {
        val name = "phone-setup-stage-${java.util.UUID.randomUUID()}.db"
        val shop = Shop.open(context, name, primarySharedRuntime = true)
        // initialize() minted a random placeholder dataset; swap it for the verified
        // identity before any apply (stageLiveCommit/applyConfirmed* require equality).
        shop.retargetDatasetForSetup(datasetId)
        return shop
    }


    /** An absent document is the valid seeded revision zero. Only an existing document
     * can be missing its revision field. Preserve liveHeadRevision's validation and throws. */
    private suspend fun readAudienceRevision(
        base: DocumentReference,
        audience: String,
        rejected: (SetupReadReason) -> Unit = {},
    ): Long? {
        val document = try {
            base.collection("head").document(audience).get(Source.SERVER).awaitResult()
        } catch (error: FirebaseFirestoreException) {
            rejected(error.setupReadReason())
            return null
        }
        return try {
            liveHeadRevision(document).also { if (it == null) rejected(SetupReadReason.Unverified) }
        } catch (invalid: IllegalArgumentException) {
            rejected(if (document.contains("revision")) SetupReadReason.Malformed else SetupReadReason.Missing)
            throw invalid
        }
    }

    /**
     * Migrated products may have no creation commit. Keep untouched records and start edited
     * ones at their first accepted version so later dependencies are introduced in order.
     * Leave products created by live commits to replay so their opening stock is applied once.
     */
    /** Reads `${audience}Heads` (member-readable for public; Admin-only private). */
    private suspend fun readHeads(
        base: DocumentReference, audience: String,
        uid: String, sessionCurrent: () -> Boolean,
        rejected: (SetupReadReason) -> Unit, consume: ((SetupCatalogHead) -> Unit)? = null,
    ): List<SetupCatalogHead>? {
        fun reject(reason: SetupReadReason): Nothing? {
            rejected(reason)
            return null
        }
        if (!current(uid, sessionCurrent)) return reject(SetupReadReason.SessionChanged)
        val collection = base.collection("${audience}Heads")
        val out = mutableListOf<SetupCatalogHead>()
        var lastId: String? = null
        while (true) {
            if (!current(uid, sessionCurrent)) return reject(SetupReadReason.SessionChanged)
            val ordered = collection.orderBy(com.google.firebase.firestore.FieldPath.documentId()).limit(200)
            val query = lastId?.let { ordered.startAfter(it) } ?: ordered
            val snap = try {
                query.get(Source.SERVER).awaitResult()
            } catch (e: FirebaseFirestoreException) {
                rejected(e.setupReadReason())
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED || e.isRetryableOutboxError()) return null
                throw e
            }
            for (doc in snap.documents) {
                if (lastId?.let { doc.id <= it } == true) return reject(SetupReadReason.InvalidKey)
                lastId = doc.id
                if (!current(uid, sessionCurrent)) return reject(SetupReadReason.SessionChanged)
                val record = try {
                    readHeadRecord(doc, rejected)
                } catch (_: Exception) {
                    return null
                } ?: return null
                val kind = record.recordKey.substringBefore('-')
                val privateRecord = kind == "productCosts" || kind == "openingCosts" || kind == "productPhotos"
                if (kind == "carts" || privateRecord != (audience == "private")) {
                    return reject(SetupReadReason.WrongAudience)
                }
                val seeded = doc.get("recordedAtMillis") is Long || doc.getBoolean("legacyUnversioned") == true
                val head = SetupCatalogHead(record, seeded)
                if (consume == null) out += head else consume(head)
            }
            if (snap.documents.size < 200) break
        }
        return out
    }

    /**
     * The accepted catalog wire format stores metadata in public fields and encodes integers
     * as Firestore numbers. Check duplicate identities before removing their stamps.
     * Never infer missing business fields or convert arbitrary numeric values.
     */
    private fun normalizeMigrationFields(change: JSONObject, head: JSONObject, unversioned: Boolean) {
        val fields = change.getJSONObject("fields")
        val stamps = change.getJSONObject("stamps")
        val key = change.getString("recordKey")
        if (unversioned) {
            require(!head.has("recordedAtMillis") && stamps.length() == 0 && change.get("deleted") == false)
        }
        if (fields.has("id")) {
            require(fields.remove("id") == key.substringAfter('-'))
            if (!unversioned) stamps.getJSONObject("id").liveStamp()
            stamps.remove("id")
            if (unversioned) normalizeExportedCatalogFields(key.substringBefore('-'), fields)
        }
        if (fields.has("recordedAtMillis")) {
            val time = fields.remove("recordedAtMillis")
            require(if (unversioned) time == JSONObject.NULL else time == head.get("recordedAtMillis"))
            if (!unversioned) stamps.getJSONObject("recordedAtMillis").liveStamp()
            stamps.remove("recordedAtMillis")
        }
        for (name in listOf("position", "priceRupees", "threshold", "buyingPrice")) {
            val value = fields.opt(name)
            if (value is Long) fields.put(name, value.toString())
        }
    }

    /**
     * Some unversioned heads contain the original export inside the active generation.
     * Accept only complete source shapes so mixed fields cannot overwrite live values.
     * LiveRecordWire still validates the converted record before any Room writes.
     */
    private fun normalizeExportedCatalogFields(kind: String, fields: JSONObject) {
        when (kind) {
            "attributes" -> if (fields.has("category")) {
                fields.liveShape(setOf("category", "product", "name", "type", "required", "unit", "retired"))
                fields.put("owner", JSONObject().put("categoryId", fields.remove("category"))
                    .put("productId", fields.remove("product")))
            }
            "options" -> if (fields.has("definition")) {
                fields.liveShape(setOf("definition", "name", "retired"))
                fields.put("definitionId", fields.remove("definition"))
            }
            "models" -> if (fields.has("make")) {
                fields.liveShape(setOf("make", "name", "retired"))
                fields.put("makeId", fields.remove("make"))
            }
            "products" -> if (fields.has("details")) {
                fields.liveShape(setOf("sku", "price", "priceVersion", "priceOperationId", "details",
                    "locations", "threshold", "archived"))
                // The export's price revision is not a live edit stamp or a stock operation.
                val version = fields.remove("priceVersion")
                val operation = fields.remove("priceOperationId")
                require(version is Long && version >= 0 && operation is String)
                val price = fields.remove("price")
                require(price is Long)
                fields.put("priceRupees", price.toString())
                val encoded = fields.remove("details")
                require(encoded is String)
                val details = JSONObject(encoded)
                details.liveShape(setOf("version", "title", "description", "category", "fields",
                    "values", "history", "models"))
                // Product definitions belong to separate attribute heads. Never drop embedded ones.
                require(details.get("version") == 1 && details.getJSONArray("fields").length() == 0)
                val history = details.getJSONArray("history")
                for (index in 0 until history.length()) {
                    val item = history.getJSONObject(index)
                    item.liveShape(setOf("id", "definition", "value"))
                    item.put("definitionId", item.remove("definition"))
                }
                fields.put("title", details.get("title")).put("description", details.get("description"))
                    .put("fitments", details.getJSONArray("models"))
                    .put("categoryAttributes", JSONObject().put("categoryId", details.get("category"))
                        .put("attributes", details.getJSONObject("values"))
                        .put("historicalAttributes", history))
            }
        }
    }

    private fun readHeadRecord(document: DocumentSnapshot, rejected: (SetupReadReason) -> Unit): LiveRecord? {
        if (!document.liveServerConfirmed()) {
            rejected(SetupReadReason.Unverified)
            return null
        }
        val recordKey = document.get("recordKey") as? String
        if (recordKey == null || recordKey != document.id) {
            rejected(SetupReadReason.InvalidKey)
            return null
        }
        val json = JSONObject(requireNotNull(document.data))
        return try {
            val change = JSONObject().put("recordKey", recordKey)
            for (name in listOf("fields", "stamps", "deleted", "dependencies")) {
                change.put(name, json.get(name))
            }
            val unversioned = json.opt("legacyUnversioned") == true
            if (unversioned || json.opt("recordedAtMillis") is Long) {
                normalizeMigrationFields(change, json, unversioned)
            }
            LiveRecordWire.readRecord(change, allowUnversioned = unversioned)
        } catch (invalid: Exception) {
            // Reuse the wire validator only on failure to separate invalid identities
            // from other malformed fields without inspecting exception messages.
            val reason = try {
                requireLiveRecordKey(recordKey)
                when (invalid) {
                    is IllegalArgumentException, is org.json.JSONException -> SetupReadReason.InvalidWire
                    else -> SetupReadReason.Unknown
                }
            } catch (_: IllegalArgumentException) {
                SetupReadReason.InvalidKey
            }
            rejected(reason)
            null
        }
    }

    /** Reads every commit through the pinned audience revision, without gaps. */
    private suspend fun readCommits(
        base: DocumentReference, audience: String, target: Long,
        verified: VerifiedShop, uid: String, sessionCurrent: () -> Boolean,
        consume: ((LiveCommit) -> Unit)? = null,
    ): List<LiveCommit>? {
        val col = base.collection("${audience}Commits")
        val out = mutableListOf<LiveCommit>()
        var cursor = 0L
        while (cursor < target) {
            if (!current(uid, sessionCurrent)) return null
            val query = col.whereGreaterThan("revision", cursor)
                .whereLessThanOrEqualTo("revision", target).orderBy("revision").limit(50)
            val snap = try {
                query.get(Source.SERVER).awaitResult()
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                    e.isRetryableOutboxError()) return null
                throw e
            }
            if (snap.documents.isEmpty()) break
            for (doc in snap.documents) {
                if (!current(uid, sessionCurrent)) return null
                val payload = JSONObject(requireNotNull(doc.data)).toString()
                val commit = try {
                    LiveRecordWire.read(payload)
                } catch (_: Exception) {
                    return null
                }
                if (doc.id.toLongOrNull() != commit.revision || commit.audience != audience ||
                    commit.datasetId != verified.datasetId || commit.epoch != verified.epoch) return null
                if (commit.revision != cursor + 1 || commit.revision > target) return null
                if (consume == null) out += commit else consume(commit)
                cursor = commit.revision
            }
            if (snap.documents.size < 50) break
        }
        return out.takeIf { cursor == target }
    }

}

internal fun setupFailureFor(e: FirebaseFirestoreException): SetupFailure = when (e.code) {
    FirebaseFirestoreException.Code.PERMISSION_DENIED,
    FirebaseFirestoreException.Code.UNAUTHENTICATED,
    FirebaseFirestoreException.Code.NOT_FOUND -> SetupFailure.NoShopAccess
    FirebaseFirestoreException.Code.UNAVAILABLE,
    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
    FirebaseFirestoreException.Code.INTERNAL -> SetupFailure.Offline
    else -> SetupFailure.LoadFailed
}
