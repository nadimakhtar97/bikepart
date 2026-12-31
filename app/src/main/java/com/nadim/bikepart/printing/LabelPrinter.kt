package com.nadim.bikepart.printing


import com.nadim.bikepart.R
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import javax.inject.Inject

/** External USB boundary: one call submits exactly one label, with no retries. */
fun interface CopyTransport { fun send(bytes: ByteArray) }

interface PrintJournal {
    fun pending(): String?
    fun record(description: String)
    fun clear()
}

data class PrintResult(@param:androidx.annotation.StringRes val messageRes: Int, val copiesSent: Long = 0)

/** Compare the complete persisted value, including its random batch ID. Legacy descriptions
 * remain pending as-is. New records never reuse the identity of a legacy description. */
@ConsistentCopyVisibility
data class PendingPrint internal constructor(private val record: String) {
    val description: String = if (record.startsWith("BP-LABEL-1|")) record.substringAfter('\n') else record
    override fun toString() = "PendingPrint"
}

/** Only a provably fresh directory means no pending output. AtomicFile can attempt recovery
 * during openRead, so capture all traces before opening and fail closed on an incomplete restore. */
internal fun readPrintRecord(base: File, open: () -> String): String? {
    val backup = File(base.path + ".bak")
    val staging = File(base.path + ".new")
    fun absent(file: File) = Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
    if (absent(base) && absent(backup) && absent(staging)) return null
    if (!absent(backup) && !absent(base)) throw IOException("Ambiguous print journal")
    val record = open()
    if (record.isBlank() || !base.isFile || !absent(backup) || !absent(staging)) {
        throw IOException("Incomplete print journal")
    }
    return record
}

/** This device-local journal is independent of shop stock, revisions and cash checkout. */
class LabelPrinter @Inject constructor(private val journal: PrintJournal) {
    companion object { private val active = java.util.concurrent.atomic.AtomicBoolean(false) }
    fun pending(): PendingPrint? = journal.pending()?.let(::PendingPrint)

    /** A stale screen must not acknowledge output that replaced the batch it displayed. */
    @Synchronized fun inspected(reviewed: PendingPrint) {
        check(active.compareAndSet(false, true))
        try {
            check(pending() == reviewed)
            journal.clear()
            check(journal.pending() == null)
        } finally { active.set(false) }
    }

    @Synchronized fun send(description: String, copies: Long, artwork: ByteArray,
        transport: CopyTransport, cancelled: () -> Boolean): PrintResult {
        require(validLabelCopies(copies))
        if (!active.compareAndSet(false, true)) return PrintResult(R.string.another_label_send_is_stopping_wait)
        try {
            if (journal.pending() != null) return PrintResult(R.string.inspect_previous_output_before_printing_again)
            if (cancelled()) return PrintResult(R.string.cancelled_before_sending)
            // Persist before the first byte: process death must never imply safe automatic replay.
            val record = "BP-LABEL-1|${UUID.randomUUID()}\n$description"
            journal.record(record)
            check(journal.pending() == record)
            var sent = 0L
            try {
                while (sent < copies && !cancelled()) {
                    transport.send(artwork)
                    sent++
                }
            } catch (_: IOException) {
                return PrintResult(R.string.usb_transport_failed_after_copies_sent, sent)
            } catch (_: SecurityException) {
                return PrintResult(R.string.usb_access_was_lost_output_may, sent)
            }
            return if (sent < copies) PrintResult(R.string.cancelled_after_copies_sent_already_sent, sent)
            else PrintResult(R.string.copies_sent_over_usb_physical_output, sent)
        } finally { active.set(false) }
    }
}
