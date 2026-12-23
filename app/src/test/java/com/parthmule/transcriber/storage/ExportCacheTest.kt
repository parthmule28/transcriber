package com.parthmule.transcriber.storage

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportCacheTest {
    private val root = Files.createTempDirectory("exports_").toFile()
    private val dir = File(root, "exports")
    private val cache = ExportCache(dir)

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun write_keepsTheFileNameAndText() {
        val file = cache.write("Call.txt", "नमस्ते", nowMillis = System.currentTimeMillis())

        assertEquals("Call.txt", file.name)
        assertEquals("नमस्ते", file.readText(Charsets.UTF_8))
        assertTrue("inside the FileProvider folder", file.startsWith(dir))
    }

    @Test
    fun write_neverReplacesAnEarlierShareWithTheSameName() {
        val now = System.currentTimeMillis()
        val first = cache.write("Call.txt", "for Mom", now)
        val second = cache.write("Call.txt", "for work", now)

        assertNotEquals(first, second)
        assertEquals("for Mom", first.readText())
        assertEquals("for work", second.readText())
    }

    @Test
    fun write_removesExportsOlderThanAnHour() {
        val now = System.currentTimeMillis()
        val old = cache.write("Old.txt", "old", now)
        val recent = cache.write("Recent.txt", "recent", now)
        old.parentFile!!.setLastModified(now - 61 * 60_000L)
        recent.parentFile!!.setLastModified(now - 59 * 60_000L)
        val fromOlderVersion = File(dir, "Loose.txt").apply {
            writeText("old")
            setLastModified(now - 61 * 60_000L)
        }

        cache.write("New.txt", "new", now)

        assertFalse(old.parentFile!!.exists())
        assertFalse(fromOlderVersion.exists())
        assertTrue(recent.exists())
    }

    @Test
    fun clear_removesEverythingAndAllowsLaterExports() {
        cache.write("Call.txt", "secret", System.currentTimeMillis())
        cache.clear()
        assertFalse(dir.exists())
        cache.clear()
        assertTrue(cache.write("Call.txt", "again", System.currentTimeMillis()).exists())
    }
}
