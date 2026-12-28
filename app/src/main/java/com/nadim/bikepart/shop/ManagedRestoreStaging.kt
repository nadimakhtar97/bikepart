package com.nadim.bikepart.shop

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

internal data class ManagedRestorePreview(val productCount: Int, val revision: Long)

/**
 * A managed restore preview owns only a unique, app-private scratch directory.
 * The process-wide gate prevents a reopen/sweep racing an active download or
 * validation. No durable backup draft, live database or product cache is here.
 */
internal object ManagedRestoreStaging {
    private val gate = Mutex()

    private fun root(context: Context, parent: File): File {
        val drive = File(context.noBackupFilesDir, "drive").canonicalFile
        val canonical = parent.canonicalFile
        require(parent.name == "managed-restore-staging" && canonical == File(requireNotNull(parent.parentFile).canonicalFile, parent.name) &&
            canonical.toPath().startsWith(drive.toPath()) && canonical != drive)
        return canonical
    }

    private fun owned(parent: File, candidate: File): Boolean =
        candidate.parentFile == parent && runCatching { UUID.fromString(candidate.name).toString() == candidate.name }.getOrDefault(false) &&
            candidate.canonicalFile == candidate.absoluteFile && candidate.isDirectory

    private fun remove(parent: File, directory: File) {
        if (!directory.exists()) return
        check(owned(parent, directory))
        // No FOLLOW_LINKS: even an unexpected nested symlink is removed as a
        // link, never traversed into another directory.
        Files.walkFileTree(directory.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file); return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir); return FileVisitResult.CONTINUE
            }
        })
    }

    private fun sweep(parent: File) {
        parent.listFiles().orEmpty().forEach { candidate ->
            try {
                if (owned(parent, candidate)) remove(parent, candidate)
            } catch (_: Exception) {
                Timber.w("step=managed_restore_cleanup outcome=failed reason=local_io")
            }
        }
    }

    /** Reclaim process-death leftovers on a shop reopen. An active restore is
     * always responsible for its own cleanup, so never wait on or delete it. */
    suspend fun cleanAbandoned(context: Context, parent: File) = withContext(Dispatchers.IO) {
        if (!gate.tryLock()) return@withContext
        try {
            if (parent.exists()) sweep(root(context, parent))
        } catch (_: Exception) {
            Timber.w("step=managed_restore_cleanup outcome=failed reason=local_io")
        } finally { gate.unlock() }
    }

    /** Consume material before leaving the scope, even on failure, cancellation
     * or changed membership. A result must not depend on retained local files. */
    suspend fun <T> withDirectory(context: Context, parent: File, block: suspend (File) -> T): T = gate.withLock {
        withContext(Dispatchers.IO) {
            val safe = root(context, parent)
            check(safe.isDirectory || safe.mkdirs())
            sweep(safe)
            val directory = File(safe, UUID.randomUUID().toString()).apply { check(mkdir()) }
            var failure: Throwable? = null
            try { block(directory) }
            catch (error: Throwable) { failure = error; throw error }
            finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    try { remove(safe, directory) }
                    catch (error: Exception) {
                        Timber.w("step=managed_restore_cleanup outcome=failed reason=local_io")
                        if (failure == null) throw error
                        failure?.addSuppressed(error)
                    }
                }
            }
        }
    }
}
