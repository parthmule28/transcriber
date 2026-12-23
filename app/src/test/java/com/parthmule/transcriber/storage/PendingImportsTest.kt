package com.parthmule.transcriber.storage

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PendingImportsTest {
    private val root = Files.createTempDirectory("imports_").toFile()
    private val destination = File(root, "pending/job.audio")

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun copy_returnsTheWholeFile() {
        val copied = copyImportedAudio(destination) { ByteArrayInputStream("audio".toByteArray()) }
        assertEquals(destination, copied)
        assertEquals("audio", destination.readText())
    }

    @Test
    fun failedCopy_leavesNoPartialFile() {
        val failing = object : InputStream() {
            private var served = 0
            override fun read(): Int = if (served++ < 20_000) 1 else throw IOException("source went away")
        }

        assertNull(copyImportedAudio(destination) { failing })
        assertFalse(destination.exists())
    }

    @Test
    fun emptyOrUnopenableSource_isRejected() {
        assertNull(copyImportedAudio(destination) { ByteArrayInputStream(ByteArray(0)) })
        assertNull(copyImportedAudio(destination) { null })
        assertNull(copyImportedAudio(destination) { throw SecurityException("no access") })
        assertFalse(destination.exists())
    }
}
