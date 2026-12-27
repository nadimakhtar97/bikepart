package com.nadim.bikepart.ui.components

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.nadim.bikepart.shop.MAX_PHOTO_BYTES
import com.nadim.bikepart.shop.MAX_PRODUCT_PHOTOS
import com.nadim.bikepart.ui.products.CAMERA_DRAFT_DIRECTORY
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/** New copies only; never remove the original picker source or an existing camera file. */
internal data class CameraGalleryCopies(val uriMap: Map<String, String>, val files: List<File>)

/**
 * The photo picker grants are transient. Before another external camera activity
 * can kill this process, stream selected external images to bounded, private
 * draft files (original bytes, generic .img extension). Do not take or retain
 * a persistent URI grant. An unsuccessful batch leaves existing selections alone.
 */
internal suspend fun stageCameraGalleryCopies(
    context: Context,
    selected: List<String>,
    open: (Uri) -> InputStream? = context.contentResolver::openInputStream,
): CameraGalleryCopies? {
    val files = mutableListOf<File>()
    var transferred = false
    return try {
        val copies = withContext(Dispatchers.IO) {
            val distinct = selected.distinct()
            require(distinct.size <= MAX_PRODUCT_PHOTOS)
            val directory = File(context.filesDir, CAMERA_DRAFT_DIRECTORY).apply {
                check(isDirectory || mkdirs())
            }
            val mapped = linkedMapOf<String, String>()
            var aggregate = 0L
            val buffer = ByteArray(64 * 1024)
            for (value in distinct) {
                currentCoroutineContext().ensureActive()
                val uri = Uri.parse(value)
                val existing = cameraDraftFile(context, uri)
                if (existing != null) {
                    require(existing.isFile && existing.length() in 1..MAX_PHOTO_BYTES)
                    aggregate += existing.length()
                } else {
                    require(uri.scheme == "content")
                    val file = File.createTempFile("gallery_", ".img", directory)
                    files.add(file)
                    var size = 0L
                    requireNotNull(open(uri)).use { input ->
                        file.outputStream().use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                size += read
                                require(size <= MAX_PHOTO_BYTES && aggregate + size <= MAX_PRODUCT_PHOTOS * MAX_PHOTO_BYTES)
                                output.write(buffer, 0, read)
                            }
                            require(size > 0)
                            output.fd.sync()
                        }
                    }
                    aggregate += size
                    mapped[value] = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file).toString()
                }
                require(aggregate <= MAX_PRODUCT_PHOTOS * MAX_PHOTO_BYTES)
            }
            CameraGalleryCopies(mapped, files.toList())
        }
        transferred = true
        copies
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } finally {
        if (!transferred) withContext(NonCancellable + Dispatchers.IO) { files.forEach { it.delete() } }
    }
}
