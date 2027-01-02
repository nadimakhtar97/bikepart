package com.nadim.bikepart.ui.components

import com.nadim.bikepart.diagnostics.DiagnosticEvent
import com.nadim.bikepart.diagnostics.diagnosticEvents
import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.MAX_PHOTO_BYTES
import com.nadim.bikepart.shop.MAX_PRODUCT_PHOTOS
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.ProductPhotoDraft
import com.nadim.bikepart.ui.theme.ShopSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import com.nadim.bikepart.ui.products.isOwnedProductDraftName
import java.io.File
import java.nio.ByteBuffer
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource

private const val DraftCameraFolder = "product-camera-drafts"
private const val DraftCameraLifetimeMillis = 24L * 60L * 60L * 1000L

/** Identify only files created by this flow, never gallery or imported product images. */
internal fun cameraDraftFile(context: Context, uri: Uri): File? {
    if (uri.scheme != "content" || uri.authority != "${context.packageName}.fileprovider") return null
    val segments = uri.pathSegments
    if (segments.size != 2 || segments[0] != DraftCameraFolder) return null
    val name = segments[1]
    if (!isOwnedProductDraftName(name)) return null
    return File(File(context.filesDir, DraftCameraFolder), name)
}

internal fun deleteSavedCameraDraft(context: Context, uri: Uri) {
    cameraDraftFile(context, uri)?.delete()
}

/** Expire abandoned captures without deleting any path held by the current draft. */
internal fun expiredCameraDraftFiles(directory: File, protectedPaths: Set<String>, now: Long): List<File> =
    directory.listFiles()?.filter {
        it.isFile && isOwnedProductDraftName(it.name) &&
            it.absolutePath !in protectedPaths && it.lastModified() < now - DraftCameraLifetimeMillis
    }.orEmpty()



internal typealias PhotoLoader = suspend (PhotoReference) -> ByteArray?

/** Null for legacy flows. Managed cache arrivals retry only an unavailable
 * visible preview, never decode an already-loaded bitmap on every shop edit. */
internal val LocalManagedPhotoCacheRevision = compositionLocalOf<Long?> { null }
internal val LocalManagedPhotoMetadataReady = compositionLocalOf { true }

/**
 * Completed app-owned capture and recovery-copy files are already private and readable.
 * Check the same encoded-byte limit and decode directly from disk rather than allocating
 * a complete compressed ByteArray for every visible thumbnail. Unowned picker URIs
 * retain the bounded stream path (providers may not expose reliable file lengths).
 */
private fun selectedPhotoSource(context: Context, uri: Uri): ImageDecoder.Source? {
    val draft = cameraDraftFile(context, uri)
    if (draft != null) {
        val file = draft.canonicalFile
        if (file.parentFile != draft.parentFile?.canonicalFile || file.name != draft.name ||
            !file.isFile || file.length() !in 1..MAX_PHOTO_BYTES
        ) return null
        return ImageDecoder.createSource(file)
    }
    return context.contentResolver.openInputStream(uri)?.use { input ->
        input.readNBytes(MAX_PHOTO_BYTES.toInt() + 1).takeIf { it.size <= MAX_PHOTO_BYTES }
    }?.let { ImageDecoder.createSource(ByteBuffer.wrap(it)) }
}

/** Empty-photo placeholder glyph size (icon-button spec glyph scale). */
private val PhotoPlaceholderIconSize = 32.dp

/** Single-photo preview height cap; width follows the photo aspect ratio. */
private val PhotoPreviewMaxHeight = 160.dp

/** Draft strip thumbnail edge. */
private val DraftPhotoThumbnailSize = 104.dp

@Composable
internal fun ProductPhoto(
    reference: PhotoReference?, load: PhotoLoader, modifier: Modifier = Modifier,
    selectedUri: String? = null, decodeSize: Int = 512, onImageSize: ((Int, Int) -> Unit)? = null
) {
    val context = LocalContext.current
    val cacheRevision by rememberUpdatedState(LocalManagedPhotoCacheRevision.current)
    val currentLoader by rememberUpdatedState(load)
    // produceState restarts the loader on key changes but remembers its old value.
    // Scope the bitmap state to the actual photo so a changed reference cannot
    // display another image while the new one is unavailable or still decoding.
    val bitmap by key(reference, selectedUri, decodeSize, cacheRevision != null) {
        produceState<ImageBitmap?>(null) {
            suspend fun decode(): ImageBitmap? = try {
                withContext(Dispatchers.IO) {
                    val source = if (selectedUri != null) selectedPhotoSource(context, selectedUri.toUri())
                        else reference?.let { currentLoader(it) }?.let { ImageDecoder.createSource(ByteBuffer.wrap(it)) }
                    source?.let {
                        ImageDecoder.decodeBitmap(it) { decoder, info, _ ->
                            val largest = maxOf(info.size.width, info.size.height)
                            decoder.setTargetSampleSize(((largest.toLong() + decodeSize - 1) / decodeSize).toInt().coerceAtLeast(1))
                        }.asImageBitmap()
                    }
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
            val initialRevision = cacheRevision
            value = decode()
            if (value == null && selectedUri == null && reference != null && initialRevision != null) {
                snapshotFlow { cacheRevision }.collect { revision ->
                    if (value == null && revision != null && revision != initialRevision) value = decode()
                }
            }
        }
    }
    val reportSize by rememberUpdatedState(onImageSize)
    LaunchedEffect(bitmap) { bitmap?.let { reportSize?.invoke(it.width, it.height) } }
    Surface(modifier = modifier, shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        val image = bitmap
        if (image != null) Image(image, stringResource(R.string.product_photo), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_stock),
                contentDescription = if (reference == null && selectedUri == null) {
                    stringResource(if (LocalManagedPhotoMetadataReady.current) R.string.no_product_photo else R.string.managed_photos_loading)
                } else stringResource(R.string.photo_unavailable),
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(PhotoPlaceholderIconSize))
        }
    }
}

@Composable
internal fun PhotoField(reference: PhotoReference?, uri: String?, removed: Boolean, busy: Boolean,
    load: PhotoLoader, select: (List<String>) -> Unit, remove: () -> Unit,
    multipleUris: List<String>?, removeSelected: (String) -> Unit,
    editDraft: ProductPhotoDraft? = null, updateDraft: (ProductPhotoDraft) -> Unit = {},
    recoveredCaptureName: String? = null,
    recoveredReplacement: Int? = null,
    persistCameraDraft: ((String?, Int?, Map<String, String>) -> Boolean)? = null,
    onPreparingCamera: (Boolean) -> Unit = {},
    compactForm: Boolean = false,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var replacing by rememberSaveable { mutableStateOf(recoveredReplacement) }
    var viewing by rememberSaveable { mutableStateOf<Int?>(null) }
    var selectionError by remember { mutableStateOf<String?>(null) }
    var preparingCamera by remember { mutableStateOf(false) }
    val photoBusy = busy || preparingCamera
    val captureScope = rememberCoroutineScope()
    val currentSelected by rememberUpdatedState((listOfNotNull(uri) + multipleUris.orEmpty() +
        editDraft?.items.orEmpty().mapNotNull { it.uri }).distinct())
    val currentBusy by rememberUpdatedState(busy)
    val currentPersist by rememberUpdatedState(persistCameraDraft)
    val preparingChanged by rememberUpdatedState(onPreparingCamera)
    fun accept(selected: List<String>) {
        val index = replacing
        replacing = null
        if (editDraft == null) select(selected)
        else if (index != null) updateDraft(editDraft.replace(index, selected.single()))
        else {
            val next = editDraft.add(selected)
            if (next.items.size > MAX_PRODUCT_PHOTOS) {
                selectionError = resources.getString(R.string.photos_limit, MAX_PRODUCT_PHOTOS)
            } else updateDraft(next)
        }
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { selected -> selected?.let { accept(listOf(it.toString())) } }
    val multiplePicker = rememberLauncherForActivityResult(PickMultipleVisualMedia()) { selected ->
        if (selected.isNotEmpty()) accept(selected.map(Uri::toString))
    }
    var pendingCameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var showSourceDialog by remember { mutableStateOf(false) }

    val cameraLauncher = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        val path = pendingCameraPath ?: return@rememberLauncherForActivityResult
        pendingCameraPath = null
        val file = File(path).takeIf {
            it.parentFile == File(context.filesDir, DraftCameraFolder) &&
                it.name.matches(Regex("capture_[a-zA-Z0-9_-]+\\.jpg"))
        } ?: return@rememberLauncherForActivityResult
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK) {
            diagnosticEvents.record(DiagnosticEvent.CAMERA_CANCELLED)
            file.delete()
            replacing = null
            currentPersist?.invoke(null, null, emptyMap())
            return@rememberLauncherForActivityResult
        }

        val selectedUri = try {
            when {
                file.isFile && file.length() > 200 ->
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

                data?.data != null -> data.data
                else -> {
                    @Suppress("DEPRECATION")
                    val bitmap = data?.extras?.get("data") as? Bitmap
                    if (bitmap != null) {
                        val saved = file.outputStream().use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                        }
                        if (saved && file.isFile && file.length() > 200) {
                            FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                        } else null
                    } else null
                }
            }
        } catch (_: Exception) {
            null
        }

        if (selectedUri != null) {
            diagnosticEvents.record(DiagnosticEvent.CAMERA_RECEIVED)
            selectionError = null
            timber.log.Timber.d("step=product_camera outcome=received")
            accept(listOf(selectedUri.toString()))
        } else {
            diagnosticEvents.record(DiagnosticEvent.CAMERA_EMPTY_RESULT)
            file.delete()
            replacing = null
            timber.log.Timber.w("step=product_camera outcome=failed reason=empty_result")
            selectionError = resources.getString(R.string.camera_recovery_empty)
        }
        currentPersist?.invoke(null, null, emptyMap())
    }

    fun launchCamera() {
        if (currentBusy || preparingCamera || pendingCameraPath != null) return
        val selected = currentSelected
        val replacement = replacing
        val requiresJournal = currentPersist != null
        preparingCamera = true
        preparingChanged(true)
        captureScope.launch {
            var copies: CameraGalleryCopies? = null
            var adopted = false
            try {
                selectionError = null
                if (requiresJournal) {
                    copies = stageCameraGalleryCopies(context, selected)
                    if (copies == null) {
                        selectionError = resources.getString(R.string.camera_recovery_gallery_failed)
                        return@launch
                    }
                    if (currentSelected != selected || replacing != replacement || currentBusy) return@launch
                }
                val directory = File(context.filesDir, DraftCameraFolder).apply { mkdirs() }
                val protectedPaths = selected.mapNotNull { cameraDraftFile(context, it.toUri())?.absolutePath }.toMutableSet()
                copies?.files?.mapTo(protectedPaths) { it.absolutePath }
                expiredCameraDraftFiles(directory, protectedPaths, System.currentTimeMillis()).forEach { it.delete() }
                val file = File.createTempFile("capture_", ".jpg", directory)
                pendingCameraPath = file.absolutePath

                // Commit the raw form with owned, readable prior images before
                // exposing the pending output to the external camera.
                if (requiresJournal && currentPersist?.invoke(file.name, replacement, copies?.uriMap.orEmpty()) != true) {
                    file.delete()
                    pendingCameraPath = null
                    selectionError = resources.getString(R.string.camera_recovery_write_failed)
                    return@launch
                }
                adopted = true
                val contentUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(MediaStore.EXTRA_OUTPUT, contentUri)
                    clipData = ClipData.newRawUri("photo", contentUri)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                cameraLauncher.launch(intent)
                diagnosticEvents.record(DiagnosticEvent.CAMERA_LAUNCHED)
                timber.log.Timber.d("step=product_camera outcome=launched")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                pendingCameraPath?.let { File(it).delete() }
                pendingCameraPath = null
                replacing = null
                if (adopted) currentPersist?.invoke(null, null, emptyMap())
                diagnosticEvents.record(DiagnosticEvent.CAMERA_LAUNCH_FAILED)
                timber.log.Timber.w("step=product_camera outcome=failed reason=launch_error")
                selectionError = resources.getString(R.string.could_not_open_camera, e.localizedMessage ?: resources.getString(R.string.unknown_error))
            } finally {
                if (!adopted) copies?.files?.forEach { it.delete() }
                preparingCamera = false
                preparingChanged(false)
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (granted) {
            launchCamera()
        } else {
            diagnosticEvents.record(DiagnosticEvent.CAMERA_PERMISSION_DENIED)
            selectionError = resources.getString(R.string.camera_permission_is_required_to_take)
        }
    }

    // A cold process cannot infer RESULT_OK from an output file. Offer the
    // candidate explicitly, instead of automatically adding a canceled photo.
    var recoveryName by rememberSaveable { mutableStateOf(recoveredCaptureName) }
    val recoveredFile = recoveryName?.let { name ->
        if (name.matches(Regex("capture_[a-zA-Z0-9_-]+\\.jpg")))
            File(File(context.filesDir, DraftCameraFolder), name) else null
    }
    val recoveredUri by produceState<Uri?>(null, recoveredFile) {
        value = withContext(Dispatchers.IO) {
            recoveredFile?.takeIf { file ->
                file.isFile && file.length() in 201..MAX_PHOTO_BYTES &&
                    BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                        BitmapFactory.decodeFile(file.absolutePath, this)
                    }.let { it.outWidth > 0 && it.outHeight > 0 }
            }?.let { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
        }
    }
    if (recoveryName != null) {
        fun finishRecovery(use: Boolean) {
            val candidate = recoveredUri
            if (use && candidate != null) accept(listOf(candidate.toString()))
            else { recoveredFile?.delete(); replacing = null }
            recoveryName = null
            currentPersist?.invoke(null, null, emptyMap())
        }
        AlertDialog(
            onDismissRequest = { finishRecovery(false) },
            title = { Text(stringResource(R.string.camera_recovery_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    Text(stringResource(R.string.camera_recovery_message))
                    recoveredUri?.let { candidate ->
                        ProductPhoto(null, load, Modifier.size(160.dp), selectedUri = candidate.toString())
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { finishRecovery(true) }, enabled = recoveredUri != null) {
                    Text(stringResource(R.string.camera_recovery_use))
                }
            },
            dismissButton = {
                TextButton(onClick = { finishRecovery(false) }) {
                    Text(stringResource(R.string.camera_recovery_discard))
                }
            },
        )
    }

    val multiple = multipleUris != null
    val addLabel = stringResource(R.string.photos_add)
    fun chooseGallery() {
        showSourceDialog = false
        val request = PickVisualMediaRequest(PickVisualMedia.ImageOnly)
        if (multiple && replacing == null) multiplePicker.launch(request) else picker.launch(request)
    }
    fun requestCamera() {
        showSourceDialog = false
        val hasPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (hasPermission) launchCamera() else permissionLauncher.launch(Manifest.permission.CAMERA)
    }
    ShopSection(stringResource(if (multiple) R.string.photos_section else R.string.photo_section)) {
        if (preparingCamera) Text(stringResource(R.string.camera_recovery_preparing),
            style = MaterialTheme.typography.bodySmall)
        val hasPhoto = uri != null || (!removed && reference != null)
        val description = stringResource(R.string.photo_description)
        if (multipleUris != null) {
            val inheritedPhoto = reference.takeUnless { removed }
            val hasMultiple = if (editDraft != null) editDraft.items.isNotEmpty() else inheritedPhoto != null || multipleUris.isNotEmpty()
            val canAdd = !photoBusy && (editDraft == null || editDraft.items.size < MAX_PRODUCT_PHOTOS)
            val previews: @Composable (Modifier) -> Unit = { modifier ->
                LazyRow(modifier, horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    if (editDraft != null) {
                        itemsIndexed(editDraft.items) { index, item ->
                            DraftPhotoPreview(item.reference, item.uri, index + 1, load, photoBusy,
                                view = { viewing = index }, replace = { replacing = index; showSourceDialog = true },
                                remove = { updateDraft(editDraft.remove(index)) }, compact = compactForm)
                        }
                    } else {
                        if (inheritedPhoto != null) item { DraftPhotoPreview(inheritedPhoto, null, 1, load, photoBusy, compact = compactForm, remove = remove) }
                        itemsIndexed(multipleUris, key = { _, selected -> selected }) { index, selected ->
                            val number = index + if (inheritedPhoto == null) 1 else 2
                            DraftPhotoPreview(null, selected, number, load, photoBusy, compact = compactForm) { removeSelected(selected) }
                        }
                    }
                }
            }
            if (compactForm) {
                // Keep the Add control outside the horizontal preview scroller so it is always reachable.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (hasMultiple) previews(Modifier.weight(1f))
                    else if (editDraft != null) ProductPhoto(null, load, Modifier.size(ShopSpacing.touchTarget))
                    ShopSecondaryButton(enabled = canAdd, onClick = { replacing = null; showSourceDialog = true },
                        modifier = (if (hasMultiple) Modifier.width(DraftPhotoThumbnailSize)
                            else if (editDraft != null) Modifier.weight(1f) else Modifier.fillMaxWidth())
                            .heightIn(min = DraftPhotoThumbnailSize), shape = MaterialTheme.shapes.medium) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(painterResource(R.drawable.ic_add), contentDescription = null)
                            Text(addLabel, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
                // Direct source shortcuts use exactly the same picker and camera journal path as the Add dialog.
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    TextButton(enabled = canAdd, onClick = { replacing = null; requestCamera() },
                        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) {
                        Icon(painterResource(R.drawable.ic_photo_camera), null, Modifier.size(20.dp))
                        Text(stringResource(R.string.photo_take), Modifier.padding(start = ShopSpacing.small))
                    }
                    TextButton(enabled = canAdd, onClick = { replacing = null; chooseGallery() },
                        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) {
                        Icon(painterResource(R.drawable.ic_photo_gallery), null, Modifier.size(20.dp))
                        Text(stringResource(R.string.photo_choose_gallery), Modifier.padding(start = ShopSpacing.small))
                    }
                }
                Text(stringResource(if (editDraft == null) R.string.photos_create_description else R.string.photos_edit_description),
                    style = MaterialTheme.typography.bodySmall)
            } else {
                if (hasMultiple) previews(Modifier) else if (editDraft != null) ProductPhoto(null, load, Modifier.size(ShopSpacing.touchTarget))
                Text(stringResource(R.string.photos_description), style = MaterialTheme.typography.bodyMedium)
                ShopSecondaryButton(enabled = canAdd, onClick = { replacing = null; showSourceDialog = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget)) { Text(addLabel) }
            }
            if (editDraft != null) viewing?.let { start ->
                ProductPhotoViewer(editDraft.items, start, load, close = { viewing = null }, delete = { index ->
                    if (!photoBusy) {
                        val next = editDraft.remove(index)
                        viewing = if (next.items.isEmpty()) null else minOf(index, next.items.lastIndex)
                        updateDraft(next)
                    }
                })
            }
        } else if (hasPhoto) {
            val replaceLabel = stringResource(R.string.photo_replace)
            val photoShape = MaterialTheme.shapes.small
            // Shrink the frame to the photo's aspect ratio so the surface never shows beside it.
            var photoAspect by remember(uri, reference, removed) { mutableStateOf<Float?>(null) }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val ratio = photoAspect
                val previewHeight = if (ratio == null) PhotoPreviewMaxHeight else minOf(PhotoPreviewMaxHeight, maxWidth / ratio)
                val previewWidth =
                    if (ratio == null) maxWidth else minOf(maxWidth, previewHeight * ratio)
                Box(Modifier
                    .size(previewWidth, previewHeight)
                    .align(Alignment.Center)) {
                    ProductPhoto(
                        if (removed) null else reference, load,
                        Modifier
                            .fillMaxSize()
                            .clip(photoShape)
                            .clickable(
                                enabled = !photoBusy,
                                onClickLabel = replaceLabel
                            ) { showSourceDialog = true },
                        uri, onImageSize = { width, height ->
                            if (width > 0 && height > 0) photoAspect = width.toFloat() / height
                        })
                    // Filled icon button with scheme roles replaces the hand-colored
                    // black/white scrim; round shape is the spec default for filled.
                    FilledIconButton(
                        onClick = remove, enabled = !photoBusy,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.inverseSurface,
                            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                            disabledContainerColor = MaterialTheme.colorScheme.inverseSurface,
                            disabledContentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        ),
                        shape = CircleShape,
                        modifier = Modifier.align(Alignment.TopEnd).padding(ShopSpacing.small)
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            contentDescription = stringResource(R.string.photo_remove),
                        )
                    }
                }
            }
            Text(description, style = MaterialTheme.typography.bodyMedium)
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ProductPhoto(null, load, Modifier.size(ShopSpacing.touchTarget))
                Text(
                    description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }
            ShopSecondaryButton(
                enabled = !photoBusy, onClick = { showSourceDialog = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = ShopSpacing.touchTarget)
            ) {
                Text(stringResource(R.string.photo_choose))
            }
        }
        ErrorSnackbar(selectionError)
    }

    if (showSourceDialog) {
        // Dialog actions live in the button slots as trailing-aligned
        // TextButtons (confirm closest to the trailing edge, dismiss never
        // disabled) per the M3 dialog spec — not full-width buttons in text.
        AlertDialog(
            onDismissRequest = { showSourceDialog = false },
            title = {
                Text(when {
                    replacing != null -> stringResource(R.string.photo_replace)
                    multiple -> addLabel
                    uri != null || (!removed && reference != null) -> stringResource(R.string.photo_replace)
                    else -> stringResource(R.string.photo_choose)
                })
            },
            confirmButton = {
                TextButton(
                    enabled = !photoBusy,
                    onClick = ::chooseGallery,
                ) {
                    Text(stringResource(R.string.photo_choose_gallery))
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    TextButton(
                        enabled = !photoBusy,
                        onClick = ::requestCamera,
                    ) {
                        Text(stringResource(R.string.photo_take))
                    }
                    TextButton(onClick = { showSourceDialog = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
        )
    }
}

@Composable
private fun DraftPhotoPreview(
    reference: PhotoReference?,
    uri: String?,
    number: Int,
    load: PhotoLoader,
    busy: Boolean,
    view: (() -> Unit)? = null,
    replace: (() -> Unit)? = null,
    compact: Boolean = false,
    remove: () -> Unit,
) {
    Box(Modifier.size(DraftPhotoThumbnailSize)) {
        val preview = Modifier.fillMaxSize()
        ProductPhoto(reference, load, if (view == null) preview else preview.viewPhoto(number - 1) { view() }, selectedUri = uri)
        if (replace != null) {
            if (compact) IconButton(onClick = replace, enabled = !busy,
                modifier = Modifier.align(Alignment.BottomStart).size(ShopSpacing.touchTarget)) {
                Surface(Modifier.size(28.dp), shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.photos_replace, number),
                            tint = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.size(18.dp))
                    }
                }
            } else FilledIconButton(
                onClick = replace, enabled = !busy,
                modifier = Modifier.align(Alignment.BottomStart).size(ShopSpacing.touchTarget),
            ) {
                Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.photos_replace, number))
            }
        }
        if (compact) IconButton(onClick = remove, enabled = !busy,
            modifier = Modifier.align(Alignment.TopEnd).size(ShopSpacing.touchTarget)) {
            Surface(Modifier.size(28.dp), shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.photos_remove, number),
                        tint = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.size(18.dp))
                }
            }
        } else FilledIconButton(
            onClick = remove,
            enabled = !busy,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                disabledContainerColor = MaterialTheme.colorScheme.inverseSurface,
                disabledContentColor = MaterialTheme.colorScheme.inverseOnSurface,
            ),
            shape = CircleShape,
            modifier = Modifier.align(Alignment.TopEnd).size(ShopSpacing.touchTarget),
        ) {
            Icon(
                painterResource(R.drawable.ic_close),
                contentDescription = stringResource(R.string.photos_remove, number),
            )
        }
    }
}
