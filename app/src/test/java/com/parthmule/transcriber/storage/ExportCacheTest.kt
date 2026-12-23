package com.parthmule.transcriber.storage

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun write_createsDirectoryAndReplacesPreviousExport() {
        cache.write("Call.txt", "a much longer first version", nowMillis = System.currentTimeMillis())
        val file = cache.write("Call.txt", "नमस्ते", nowMillis = System.currentTimeMillis())

        assertEquals(File(dir, "Call.txt"), file)
        assertEquals("नमस्ते", file.readText(Charsets.UTF_8))
    }

    @Test
    fun write_removesExportsOlderThanAnHour() {
        val now = System.currentTimeMillis()
        val old = cache.write("Old.txt", "old", now).apply { setLastModified(now - 61 * 60_000L) }
        val recent = cache.write("Recent.txt", "recent", now).apply { setLastModified(now - 59 * 60_000L) }

        cache.write("New.txt", "new", now)

        assertFalse(old.exists())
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
