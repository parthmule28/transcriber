package com.parthmule.transcriber.config

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/** Guards settings that keep recordings and the API key on this phone. */
class ManifestSecurityTest {
    private val allData = setOf("root", "file", "database", "sharedpref", "external")

    private fun parse(path: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main", path)).documentElement

    private fun Element.children(tag: String): List<Element> =
        getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    private fun Element.excludedDomains(): Set<String> {
        assertEquals("nothing may be included", 0, children("include").size)
        return children("exclude").onEach { assertEquals(".", it.getAttribute("path")) }
            .map { it.getAttribute("domain") }.toSet()
    }

    @Test
    fun manifest_disablesBackupAndPointsToTheRules() {
        val application = parse("AndroidManifest.xml").children("application").single()
        assertEquals("false", application.getAttribute("android:allowBackup"))
        assertEquals("@xml/data_extraction_rules", application.getAttribute("android:dataExtractionRules"))
        assertEquals("@xml/backup_rules", application.getAttribute("android:fullBackupContent"))
        assertEquals("@xml/network_security_config", application.getAttribute("android:networkSecurityConfig"))
    }

    @Test
    fun backupAndDeviceTransfer_excludeEverything() {
        val rules = parse("res/xml/data_extraction_rules.xml")
        assertEquals(allData, rules.children("cloud-backup").single().excludedDomains())
        assertEquals(allData, rules.children("device-transfer").single().excludedDomains())
        assertEquals(allData, parse("res/xml/backup_rules.xml").excludedDomains())
    }

    @Test
    fun network_refusesCleartext() {
        val config = parse("res/xml/network_security_config.xml")
        assertEquals("false", config.children("base-config").single().getAttribute("cleartextTrafficPermitted"))
        assertEquals("no exceptions", 0, config.children("domain-config").size)
    }
}
