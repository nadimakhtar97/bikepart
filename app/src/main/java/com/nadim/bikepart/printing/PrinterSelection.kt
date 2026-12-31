package com.nadim.bikepart.printing

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal enum class SelectionState { Missing, Selected, Invalid, Newer }

/** One atomic selection per local storage generation and dataset. Never stores a USB grant or a job.
 * Call from IO. A changed definition needs explicit reselection, a newer format blocks downgrade. */
internal class PrinterSelection(directory: File, scope: String) {
    private val key = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private val file = File(directory, "printer-$key")
    private val record = with(PrintProfiles.te244) { "1|$id|$revision" }

    fun read(): SelectionState {
        if (Files.notExists(file.toPath())) return SelectionState.Missing
        val saved = file.inputStream().use { it.readNBytes(256).toString(Charsets.UTF_8) }
        return when {
            saved == record -> SelectionState.Selected
            saved.substringBefore('|').toLongOrNull()?.let { it > 1 } == true -> SelectionState.Newer
            else -> SelectionState.Invalid
        }
    }

    fun select() {
        check(read() != SelectionState.Newer)
        val temp = File.createTempFile("printer-", ".tmp", file.parentFile)
        try {
            FileOutputStream(temp).use {
                it.write(record.toByteArray())
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }
}

/** A UI session must still own the current shop and grant at the IO boundary. */
internal class PrinterSession(private val store: PrinterSelection, val current: () -> Boolean) {
    fun read(): SelectionState {
        check(current())
        return store.read()
    }

    fun select() {
        check(current())
        store.select()
    }
}
