package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.ManagedRestoreStaging
import com.nadim.bikepart.shop.Shop
import java.io.File
import java.util.UUID
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ManagedRestoreStagingLifecycleTest {
    @Test fun reopeningReclaimsOnlyAbandonedUuidScratchAndNeverAnActiveTransfer(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "managed-preview-lifecycle-${UUID.randomUUID()}.db"
        var root: File? = null
        try {
            Shop.open(context, name).use { shop ->
                val parent = shop.managedRestoreStagingDirectory(); root = parent
                val abandoned = File(parent, UUID.randomUUID().toString()).apply { mkdirs() }
                File(abandoned, "business-subset.zip").writeText("synthetic")
                val unrelated = File(parent.parentFile, "managed-subsets").apply { mkdirs() }
                val draft = File(unrelated, "synthetic-draft.keep").apply { writeText("must remain") }
                val topLink = File(parent, UUID.randomUUID().toString())
                Files.createSymbolicLink(topLink.toPath(), unrelated.toPath())
                Files.createSymbolicLink(File(abandoned, "nested-link").toPath(), unrelated.toPath())
                val unknown = File(parent, "unrelated").apply { mkdirs() }
                File(unknown, "keep").writeText("must remain")
                Shop.open(context, name).use {
                    assertFalse(abandoned.exists()); assertTrue(draft.exists()); assertTrue(unknown.exists())
                    assertTrue(Files.isSymbolicLink(topLink.toPath()))
                }
                Files.delete(topLink.toPath())
                val ready = CompletableDeferred<File>()
                val transfer = launch {
                    ManagedRestoreStaging.withDirectory(context, parent) { directory ->
                        File(directory, "active.zip").writeText("synthetic")
                        ready.complete(directory); awaitCancellation()
                    }
                }
                val active = ready.await()
                Shop.open(context, name).use { assertTrue(File(active, "active.zip").exists()) }
                transfer.cancelAndJoin()
                assertFalse(active.exists())
                assertTrue(draft.exists()); assertTrue(unknown.exists())
                draft.delete()
            }
        } finally { root?.deleteRecursively(); context.deleteDatabase(name) }
    }

    @Test fun failureAndSessionChangeReleaseOnlyOwnedScratch(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "managed-preview-failure-${UUID.randomUUID()}.db"
        var root: File? = null
        try {
            Shop.open(context, name).use { shop ->
                val parent = shop.managedRestoreStagingDirectory(); root = parent
                assertNotNull(runCatching {
                    ManagedRestoreStaging.withDirectory(context, parent) { directory ->
                        File(directory, "archive.zip").writeText("synthetic")
                        error("session changed")
                    }
                }.exceptionOrNull())
                assertTrue(parent.listFiles().orEmpty().isEmpty())
            }
        } finally { root?.deleteRecursively(); context.deleteDatabase(name) }
    }
}
