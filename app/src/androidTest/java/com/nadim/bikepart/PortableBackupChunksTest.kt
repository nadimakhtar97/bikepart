package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.sync.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PortableBackupChunksTest {
    @Test fun uploadResumesExactOffsetAndNeverSendsOversizedOrWrongHash(): Unit = runBlocking {
        val bytes = ByteArray(PORTABLE_BACKUP_CHUNK_BYTES * 2 + 123) { (it % 251).toByte() }
        val reference = PortableBackupReference(LocalBackup.hash(bytes), bytes.size.toLong())
        val offsets = mutableListOf<Long>()
        uploadPortableChunks(reference, PORTABLE_BACKUP_CHUNK_BYTES.toLong(), { true }, { bytes.inputStream() }) { chunk ->
            offsets += chunk.offset; assertTrue(chunk.bytes.size <= PORTABLE_BACKUP_CHUNK_BYTES)
            assertArrayEquals(bytes.copyOfRange(chunk.offset.toInt(), chunk.offset.toInt() + chunk.bytes.size), chunk.bytes)
            chunk.offset + chunk.bytes.size
        }
        assertEquals(listOf(PORTABLE_BACKUP_CHUNK_BYTES.toLong(), PORTABLE_BACKUP_CHUNK_BYTES * 2L), offsets)
        assertNotNull(runCatching { uploadPortableChunks(reference, 0, { true }, { ByteArray(bytes.size).inputStream() }) { error("must validate before send") } }.exceptionOrNull())
    }
    @Test fun downloadPublishesOnlyExactFullDigestAndRemovesFailedPartial(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "portable-chunks-" + UUID.randomUUID()).apply { mkdirs() }
        val bytes = ByteArray(PORTABLE_BACKUP_CHUNK_BYTES + 23) { (it % 127).toByte() }
        val reference = PortableBackupReference(LocalBackup.hash(bytes), bytes.size.toLong())
        try {
            val target = File(directory, "verified")
            val restored = downloadPortableObject(reference, target, { true }) { offset ->
                val chunk = bytes.copyOfRange(offset.toInt(), minOf(bytes.size, offset.toInt() + PORTABLE_BACKUP_CHUNK_BYTES))
                PortableBackupChunk(offset, chunk, LocalBackup.hash(chunk))
            }
            assertArrayEquals(bytes, restored.readBytes())
            val bad = File(directory, "bad")
            assertNotNull(runCatching { downloadPortableObject(reference, bad, { true }) { offset ->
                val chunk = ByteArray(minOf(PORTABLE_BACKUP_CHUNK_BYTES.toLong(), reference.sizeBytes - offset).toInt())
                PortableBackupChunk(offset, chunk, LocalBackup.hash(chunk))
            } }.exceptionOrNull())
            assertFalse(bad.exists()); assertTrue(directory.listFiles().orEmpty().none { it.extension == "partial" })
        } finally { directory.deleteRecursively() }
    }
}
