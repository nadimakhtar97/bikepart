package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.ShopStorage
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xmlpull.v1.XmlPullParser

/** Validate packaged Android rules against the real activated-generation path,
 * not just the default database domain. No backup transport or real data. */
class ActivatedShopBackupRulesTest {
    @Test fun activatedDatabaseAndJournalFallUnderExcludedFileTree() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = ShopStorage(context, "synthetic-backup-rule-check")
        val database = File(storage.database("synthetic-generation"))
        val relative = database.relativeTo(context.filesDir).invariantSeparatorsPath
        val journal = database.parentFile!!.parentFile!!.resolve("active.json")
            .relativeTo(context.filesDir).invariantSeparatorsPath
        val targets = listOf(relative, relative + "-wal", relative + "-shm", journal)
        assertExcluded(context, targets)
    }

    @Test fun actualPrivateArchiveAndInitialBlobPathsFallUnderExcludedFileTree() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = ShopStorage(context, "synthetic-backup-rule-check")
        val targets = listOf(
            storage.backups(null).resolve("synthetic.zip"),
            storage.backups("synthetic-generation").resolve("synthetic.zip"),
            storage.backups(null).resolve("synthetic.partial"),
            storage.backups(null).resolve("synthetic.pins.json"),
            storage.photos(null).resolve("synthetic-blob"),
        ).map { it.relativeTo(context.filesDir).invariantSeparatorsPath }
        assertExcluded(context, targets)
    }

    private fun assertExcluded(context: Context, targets: List<String>) {
        fun excludes(resource: Int, mode: String?, path: String): Boolean {
            context.resources.getXml(resource).use { parser ->
                var inMode = mode == null
                while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == XmlPullParser.START_TAG) {
                        if (parser.name == mode) inMode = true
                        if (inMode && parser.name == "exclude" && parser.getAttributeValue(null, "domain") == "file") {
                            val excluded = parser.getAttributeValue(null, "path").trimEnd('/')
                            if (path == excluded || path.startsWith("$excluded/")) return true
                        }
                    } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == mode) inMode = false
                    parser.next()
                }
            }
            return false
        }
        for (path in targets) {
            assertTrue("Legacy file domain must cover $path", excludes(R.xml.backup_rules, null, path))
            for (mode in listOf("cloud-backup", "device-transfer")) {
                assertTrue("$mode file domain must cover $path", excludes(R.xml.data_extraction_rules, mode, path))
            }
        }
    }
}
