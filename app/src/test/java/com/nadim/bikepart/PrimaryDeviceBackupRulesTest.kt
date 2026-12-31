package com.nadim.bikepart

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class PrimaryDeviceBackupRulesTest {
    @Test fun allSystemBackupModesExcludeInstallationLocalSharedPreferences() {
        val factory = DocumentBuilderFactory.newInstance()
        fun checkDomain(root: Element, mode: String) {
            val entries = root.getElementsByTagName("exclude")
            assertTrue("$mode must exclude SDK auth session and installation preferences", (0 until entries.length).any { i ->
                val element = entries.item(i) as Element
                element.getAttribute("domain") == "sharedpref" && element.getAttribute("path") == "."
            })
        }
        checkDomain(factory.newDocumentBuilder().parse(File("src/main/res/xml/backup_rules.xml")).documentElement, "legacy")
        val current = factory.newDocumentBuilder().parse(File("src/main/res/xml/data_extraction_rules.xml"))
        for (mode in listOf("cloud-backup", "device-transfer")) {
            checkDomain(current.getElementsByTagName(mode).item(0) as Element, mode)
        }
    }

    @Test fun allSystemBackupModesExcludePrivateLocalArchivesAndProductBlobs() {
        val factory = DocumentBuilderFactory.newInstance()
        fun checkDirectories(root: Element, mode: String) {
            val entries = root.getElementsByTagName("exclude")
            for (directory in listOf("local-backups/", "product-photos/")) {
                assertTrue("$mode must exclude private $directory", (0 until entries.length).any { i ->
                    val entry = entries.item(i) as Element
                    entry.getAttribute("domain") == "file" && entry.getAttribute("path") == directory
                })
            }
        }
        checkDirectories(factory.newDocumentBuilder().parse(File("src/main/res/xml/backup_rules.xml")).documentElement, "legacy")
        val current = factory.newDocumentBuilder().parse(File("src/main/res/xml/data_extraction_rules.xml"))
        for (mode in listOf("cloud-backup", "device-transfer")) {
            checkDirectories(current.getElementsByTagName(mode).item(0) as Element, mode)
        }
    }

    @Test fun allSystemBackupModesExcludeRawRoomAuthorityAndJournal() {
        val factory = DocumentBuilderFactory.newInstance()
        fun hasExclusion(root: Element, domain: String, path: String): Boolean {
            val entries = root.getElementsByTagName("exclude")
            return (0 until entries.length).any { i ->
                val element = entries.item(i) as Element
                element.getAttribute("domain") == domain && element.getAttribute("path") == path
            }
        }
        val legacy = factory.newDocumentBuilder().parse(File("src/main/res/xml/backup_rules.xml"))
        assertTrue("Legacy Android backup must exclude the raw database", hasExclusion(legacy.documentElement, "database", "."))
        assertTrue("Legacy Android backup must exclude activated shop files", hasExclusion(legacy.documentElement, "file", "shop-activations/"))
        val current = factory.newDocumentBuilder().parse(File("src/main/res/xml/data_extraction_rules.xml"))
        for (mode in listOf("cloud-backup", "device-transfer")) {
            val element = current.getElementsByTagName(mode).item(0) as Element
            assertTrue("$mode must exclude raw Room authority and journal", hasExclusion(element, "database", "."))
            assertTrue("$mode must exclude restored-generation DB, journal and recovery tree", hasExclusion(element, "file", "shop-activations/"))
        }
    }
}
