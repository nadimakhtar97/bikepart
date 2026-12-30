package com.nadim.bikepart

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class PrimaryDeviceBackupRulesTest {
    @Test fun allSystemBackupModesExcludeRawRoomAuthorityAndJournal() {
        val factory = DocumentBuilderFactory.newInstance()
        fun hasDatabaseExclusion(root: Element): Boolean {
            val entries = root.getElementsByTagName("exclude")
            return (0 until entries.length).any { i ->
                val element = entries.item(i) as Element
                element.getAttribute("domain") == "database" && element.getAttribute("path") == "."
            }
        }
        val legacy = factory.newDocumentBuilder().parse(File("src/main/res/xml/backup_rules.xml"))
        assertTrue("Legacy Android backup must exclude the raw database", hasDatabaseExclusion(legacy.documentElement))
        val current = factory.newDocumentBuilder().parse(File("src/main/res/xml/data_extraction_rules.xml"))
        for (mode in listOf("cloud-backup", "device-transfer")) {
            val element = current.getElementsByTagName(mode).item(0) as Element
            assertTrue("$mode must exclude raw Room authority and journal", hasDatabaseExclusion(element))
        }
    }
}
