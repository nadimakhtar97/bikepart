package com.nadim.bikepart

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xmlpull.v1.XmlPullParser

class SystemBackupDenyAllPackagedTest {
    @Test fun installedApkOptOutAndRulesCoverAllRawDomains() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        val domains = setOf("root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref")
        fun excluded(resource: Int, mode: String?): Set<String> {
            val result = mutableSetOf<String>()
            context.resources.getXml(resource).use { parser ->
                var inMode = mode == null
                while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == XmlPullParser.START_TAG) {
                        if (parser.name == mode) inMode = true
                        if (inMode && parser.name == "include") error("Raw backup include in $mode")
                        if (inMode && parser.name == "exclude" && parser.getAttributeValue(null, "path") == ".")
                            result += parser.getAttributeValue(null, "domain")
                    } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == mode) inMode = false
                    parser.next()
                }
            }
            return result
        }
        assertTrue(excluded(R.xml.backup_rules, null).containsAll(domains))
        for (mode in listOf("cloud-backup", "device-transfer"))
            assertTrue("$mode must exclude all domains", excluded(R.xml.data_extraction_rules, mode).containsAll(domains))
    }
}
