package com.nadim.bikepart.ui.products

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.nadim.bikepart.shop.DraftPhoto
import com.nadim.bikepart.shop.MAX_PRODUCT_PHOTOS
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.ProductPhotoDraft
import com.nadim.bikepart.shop.decodeCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal const val CAMERA_DRAFT_DIRECTORY = "product-camera-drafts"
private const val CAMERA_JOURNAL_MAX_BYTES = 256 * 1024
private const val CAMERA_JOURNAL_LIFETIME = 24L * 60 * 60 * 1000
private val captureName = Regex("capture_[a-zA-Z0-9_-]+\\.jpg")
private val galleryCopyName = Regex("gallery_[a-zA-Z0-9_-]+\\.img")
internal fun isOwnedProductDraftName(name: String) = captureName.matches(name) || galleryCopyName.matches(name)
private val cameraProcessToken = UUID.randomUUID().toString()
private val claimedCaptures = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<String, String>>()

/** Only fields entered by the current form, not the shop or product database, are persisted. */
internal data class CameraFormState(
    val catalog: String,
    val quantity: String,
    val price: String,
    val buyingPrice: String,
    val initialPrice: String?,
    val assigned: Boolean,
    val distinct: Boolean,
    val mappings: Map<String, String>,
    val locations: Set<String>,
    val photoUris: List<String>,
    val photoRemoved: Boolean,
    val editDraft: ProductPhotoDraft?,
) {
    /** Preserve order and frozen edit references; only replace selected URI identities. */
    fun withGalleryCopies(copies: Map<String, String>) = copy(
        photoUris = photoUris.map { copies[it] ?: it },
        editDraft = editDraft?.copy(items = editDraft.items.map { item ->
            item.uri?.let { uri -> DraftPhoto(uri = copies[uri] ?: uri) } ?: item
        }),
    )
}

internal data class CameraRecoveryDraft(
    val workspace: String,
    val mode: ProductFormMode,
    val productId: String,
    val templateId: String?,
    val initialCatalog: String?,
    val form: CameraFormState,
    val pendingName: String?,
    val replacing: Int?,
    val savedAt: Long,
    val process: String,
)

/** The record is installation-local, atomically committed before the external camera opens.
 * It contains no image bytes and is excluded from both Android backup and shop backup. */
internal class CameraRecoveryStore(
    journal: File,
    private val images: File,
    val process: String = cameraProcessToken,
    private val authority: String? = null,
) {
    constructor(context: Context) : this(
        File(context.noBackupFilesDir, "product-camera-recovery.json"),
        File(context.filesDir, CAMERA_DRAFT_DIRECTORY),
        authority = "${context.packageName}.fileprovider",
    )

    private val file = AtomicFile(journal)

    fun captureFile(name: String): File? = name.takeIf(captureName::matches)?.let { File(images, it) }

    fun write(draft: CameraRecoveryDraft): Boolean {
        val bytes = runCatching {
            require(draft.workspace.isNotBlank() && draft.process == process && draft.savedAt >= 0)
            require(draft.pendingName == null || captureFile(draft.pendingName) != null)
            require(draft.form.photoUris.size <= MAX_PRODUCT_PHOTOS && draft.replacing?.let { it >= 0 } != false)
            encodeDraft(draft).toString().toByteArray(Charsets.UTF_8).also { require(it.size <= CAMERA_JOURNAL_MAX_BYTES) }
        }.getOrNull() ?: return false
        var stream: java.io.FileOutputStream? = null
        return try {
            stream = file.startWrite()
            stream.write(bytes)
            file.finishWrite(stream)
            true
        } catch (_: Exception) {
            stream?.let(file::failWrite)
            false
        }
    }

    /** Read only after the caller establishes a Ready, matching authorized workspace. */
    fun forRestart(workspace: String, now: Long): CameraRecoveryDraft? {
        val draft = read() ?: return null
        if (draft.workspace != workspace || draft.savedAt > now || now - draft.savedAt > CAMERA_JOURNAL_LIFETIME) {
            discard()
            return null
        }
        return draft.takeIf {
            it.process != process && it.pendingName != null && (process to it.pendingName) !in claimedCaptures
        }
    }

    /** Claim only for this process. AtomicFile preserves the old journal if the
     * disk write fails, so a later process can still recover the same capture. */
    fun claim(draft: CameraRecoveryDraft) {
        draft.pendingName?.let { claimedCaptures.add(process to it) }
        write(draft.copy(process = process))
    }

    fun discardIfForeign(workspace: String?, denied: Boolean, now: Long = System.currentTimeMillis()) {
        val draft = read() ?: return
        if (denied || workspace != null && workspace != draft.workspace ||
            draft.savedAt > now || now - draft.savedAt > CAMERA_JOURNAL_LIFETIME) discard()
    }

    /** End this recovery record. The caller may keep selected files for an active Save. */
    fun clear(keepPhotos: Boolean = false) {
        val draft = read()
        file.delete()
        if (!keepPhotos && draft != null) {
            draft.pendingName?.let(::captureFile)?.delete()
            (draft.form.photoUris + draft.form.editDraft?.items.orEmpty().mapNotNull { it.uri })
                .mapNotNull(::ownedCapture).distinct().forEach { it.delete() }
        }
    }

    fun discard() = clear()

    private fun ownedCapture(value: String): File? {
        val uri = Uri.parse(value)
        if (authority == null || uri.scheme != "content" || uri.authority != authority) return null
        val path = uri.pathSegments
        return if (path.size == 2 && path.first() == CAMERA_DRAFT_DIRECTORY && isOwnedProductDraftName(path.last()))
            File(images, path.last()) else null
    }

    private fun read(): CameraRecoveryDraft? = try {
        val bytes = file.openRead().use { it.readNBytes(CAMERA_JOURNAL_MAX_BYTES + 1) }
        require(bytes.size <= CAMERA_JOURNAL_MAX_BYTES)
        decodeDraft(JSONObject(String(bytes, Charsets.UTF_8))).also {
            require(it.savedAt >= 0 && (it.pendingName == null || captureFile(it.pendingName) != null))
            require(it.form.photoUris.size <= MAX_PRODUCT_PHOTOS)
            require(it.form.editDraft?.items?.size?.let { size -> size <= MAX_PRODUCT_PHOTOS } != false)
            require(it.replacing == null || it.form.editDraft?.items?.indices?.contains(it.replacing) == true)
        }
    } catch (_: java.io.FileNotFoundException) {
        null
    } catch (_: Exception) {
        file.delete()
        null
    }
}

private fun encodeDraft(d: CameraRecoveryDraft) = JSONObject().apply {
    put("version", 1); put("workspace", d.workspace); put("mode", d.mode.name)
    put("productId", d.productId); put("templateId", d.templateId); put("initialCatalog", d.initialCatalog)
    put("pending", d.pendingName); put("replacing", d.replacing); put("savedAt", d.savedAt); put("process", d.process)
    put("form", JSONObject().apply {
        val f = d.form
        put("catalog", f.catalog); put("quantity", f.quantity); put("price", f.price)
        put("buyingPrice", f.buyingPrice); put("initialPrice", f.initialPrice)
        put("assigned", f.assigned); put("distinct", f.distinct); put("mappings", JSONObject(f.mappings))
        put("locations", JSONArray(f.locations.toList())); put("uris", JSONArray(f.photoUris))
        put("removed", f.photoRemoved)
        f.editDraft?.let { draft ->
            put("edit", JSONObject().put("original", JSONArray(draft.original.map(::encodeReference)))
                .put("items", JSONArray(draft.items.map { item ->
                    JSONObject().apply { item.reference?.let { put("reference", encodeReference(it)) }; put("uri", item.uri) }
                })))
        }
    })
}

private fun decodeDraft(json: JSONObject): CameraRecoveryDraft {
    require(json.getInt("version") == 1)
    val f = json.getJSONObject("form")
    val catalog = f.getString("catalog")
    decodeCatalog(catalog)
    val mappings = f.getJSONObject("mappings")
    val edit = f.optJSONObject("edit")?.let { draft ->
        ProductPhotoDraft(draft.getJSONArray("original").objects().map(::decodeReference),
            draft.getJSONArray("items").objects().map { item ->
                DraftPhoto(item.optJSONObject("reference")?.let(::decodeReference), item.nullableString("uri"))
            })
    }
    return CameraRecoveryDraft(json.getString("workspace"), ProductFormMode.valueOf(json.getString("mode")),
        json.getString("productId"), json.nullableString("templateId"), json.nullableString("initialCatalog"),
        CameraFormState(catalog, f.getString("quantity"), f.getString("price"), f.getString("buyingPrice"),
            f.nullableString("initialPrice"), f.getBoolean("assigned"), f.getBoolean("distinct"),
            mappings.keys().asSequence().associateWith(mappings::getString), f.getJSONArray("locations").strings().toSet(),
            f.getJSONArray("uris").strings(), f.getBoolean("removed"), edit),
        json.nullableString("pending"), json.optInt("replacing", -1).takeIf { it >= 0 },
        json.getLong("savedAt"), json.getString("process"))
}

private fun encodeReference(reference: PhotoReference) =
    JSONObject().put("sha256", reference.sha256).put("size", reference.sizeBytes)
private fun decodeReference(json: JSONObject) = PhotoReference(json.getString("sha256"), json.getLong("size"))
private fun JSONObject.nullableString(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null
private fun JSONArray.strings() = (0 until length()).map(::getString)
private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
