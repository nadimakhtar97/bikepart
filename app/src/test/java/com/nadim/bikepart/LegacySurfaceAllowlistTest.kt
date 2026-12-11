package com.nadim.bikepart

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class LegacySurfaceAllowlistTest {
    private val repoRoot: File = findRepoRoot()

    private val EXPECTED = setOf("sync/SellingPriceSync.kt")

    @Test fun legacySourceFilesAreGone() {
        val root = File(repoRoot, "app/src/main/java/com/nadim/bikepart")
        val remaining = root.walk().filter { it.isFile }
            .filter { f -> f.relativeTo(root).path.replace('\\', '/') in EXPECTED }
            .toSet()
        assertEquals(emptySet<File>(), remaining)
    }

    private fun findRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return requireNotNull(dir) { "repo root not found" }
    }
}
