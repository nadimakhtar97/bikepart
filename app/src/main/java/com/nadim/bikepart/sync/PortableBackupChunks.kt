package com.nadim.bikepart.sync

import android.system.Os
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.MAX_MANAGED_BUSINESS_SNAPSHOT_BYTES
import com.nadim.bikepart.shop.syncDirectory
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val PORTABLE_BACKUP_CHUNK_BYTES = 64 * 1024
internal data class PortableBackupReference(val sha256: String, val sizeBytes: Long) {
    init { require(sha256.matches(Regex("[0-9a-f]{64}")) && sizeBytes in 1..MAX_MANAGED_BUSINESS_SNAPSHOT_BYTES) }
}
internal data class PortableBackupChunk(val offset: Long, val bytes: ByteArray, val sha256: String)
private fun validOffset(offset: Long, size: Long): Boolean = offset in 0..size && (offset == size || offset % PORTABLE_BACKUP_CHUNK_BYTES == 0L)
private fun chunkSize(offset: Long, size: Long) = minOf(PORTABLE_BACKUP_CHUNK_BYTES.toLong(), size - offset).toInt()

/** Bounded app producer. A durable server upload ID is chosen by beginCapture/
 * beginPhoto before this function. On lost reply, re-read acknowledged offset
 * and reopen the same immutable source; never create a replacement identity. */
internal suspend fun uploadPortableChunks(reference: PortableBackupReference, startOffset: Long, current: () -> Boolean,
    openSource: suspend () -> InputStream, send: suspend (PortableBackupChunk) -> Long) = withContext(Dispatchers.IO) {
    require(validOffset(startOffset, reference.sizeBytes) && current())
    // Verify source independently before sending any bytes, even on resume.
    val digest = MessageDigest.getInstance("SHA-256")
    var count = 0L
    openSource().use { input ->
        val buffer = ByteArray(PORTABLE_BACKUP_CHUNK_BYTES)
        while (true) {
            currentCoroutineContext().ensureActive(); check(current()); val read = input.read(buffer)
            if (read < 0) break
            count += read; require(count <= reference.sizeBytes); digest.update(buffer, 0, read)
        }
    }
    require(count == reference.sizeBytes && digest.digest().joinToString("") { "%02x".format(it) } == reference.sha256)
    var offset = startOffset
    openSource().use { input ->
        suspend fun skipExactly(amount: Long) {
            var remaining = amount
            val buffer = ByteArray(PORTABLE_BACKUP_CHUNK_BYTES)
            while (remaining > 0) {
                currentCoroutineContext().ensureActive(); check(current())
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                require(read > 0); remaining -= read
            }
        }
        skipExactly(offset)
        while (offset < reference.sizeBytes) {
            currentCoroutineContext().ensureActive(); check(current())
            val expected = chunkSize(offset, reference.sizeBytes)
            val bytes = input.readNBytes(expected); require(bytes.size == expected)
            val acknowledged = send(PortableBackupChunk(offset, bytes, LocalBackup.hash(bytes)))
            check(current())
            require(validOffset(acknowledged, reference.sizeBytes) && acknowledged >= offset + expected)
            // A concurrent retry may already have committed further exact chunks.
            skipExactly(acknowledged - offset - expected)
            offset = acknowledged
        }
        require(input.read() == -1)
    }
}

/** Isolated restore object writer: check every returned range and final full
 * digest before atomically naming it complete. Existing provider locators and
 * credentials never enter this API. Only our partial file is removed on fail. */
internal suspend fun downloadPortableObject(reference: PortableBackupReference, destination: File, current: () -> Boolean,
    read: suspend (offset: Long) -> PortableBackupChunk): File = withContext(Dispatchers.IO) {
    check(current()); require(!destination.exists() && destination.parentFile?.isDirectory == true)
    val partial = File.createTempFile("portable-object-", ".partial", destination.parentFile)
    try {
        var offset = 0L
        val digest = MessageDigest.getInstance("SHA-256")
        FileOutputStream(partial).use { output ->
            while (offset < reference.sizeBytes) {
                currentCoroutineContext().ensureActive(); check(current())
                val chunk = read(offset); check(current())
                require(chunk.offset == offset && chunk.bytes.size == chunkSize(offset, reference.sizeBytes) &&
                    LocalBackup.hash(chunk.bytes) == chunk.sha256)
                digest.update(chunk.bytes); output.write(chunk.bytes); offset += chunk.bytes.size
            }
            output.fd.sync()
        }
        require(digest.digest().joinToString("") { "%02x".format(it) } == reference.sha256)
        check(current()); Os.rename(partial.path, destination.path); syncDirectory(requireNotNull(destination.parentFile)); destination
    } finally { partial.delete() }
}
