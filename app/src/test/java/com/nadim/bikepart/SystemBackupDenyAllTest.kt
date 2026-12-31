package com.nadim.bikepart

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class SystemBackupDenyAllTest {
    private val factory = DocumentBuilderFactory.newInstance()
    private val domains = setOf("root", "file", "database", "sharedpref", "external",
        "device_root", "device_file", "device_database", "device_sharedpref")

    @Test fun everyRawSystemBackupDomainIsExcludedInLegacyCloudAndDeviceTransfer() {
        fun check(root: Element, mode: String) {
            val elements = root.getElementsByTagName("exclude")
            val entire = (0 until elements.length).map { elements.item(it) as Element }
                .filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }.toSet()
            assertTrue("$mode missing whole-domain exclusions: ${domains - entire}", entire.containsAll(domains))
            assertEquals("$mode must not include any raw file", 0, root.getElementsByTagName("include").length)
        }
        check(factory.newDocumentBuilder().parse(File("src/main/res/xml/backup_rules.xml")).documentElement, "legacy")
        val current = factory.newDocumentBuilder().parse(File("src/main/res/xml/data_extraction_rules.xml"))
        for (mode in listOf("cloud-backup", "device-transfer")) {
            check(current.getElementsByTagName(mode).item(0) as Element, mode)
        }
    }

    @Test fun manifestOptsOutOfAutomatedSystemBackup() {
        val manifest = factory.newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val application = manifest.getElementsByTagName("application").item(0) as Element
        assertEquals("false", application.getAttribute("android:allowBackup"))
    }
}
