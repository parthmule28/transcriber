package com.parthmule.transcriber.storage

import java.io.File
import java.util.UUID

/**
 * Temporary files handed to other apps through FileProvider. Each export gets its own folder, so
 * a later share never changes a file another app was already given. Old exports are removed so
 * readable transcript copies do not pile up.
 */
class ExportCache(private val dir: File) {
    fun write(fileName: String, content: String, nowMillis: Long): File {
        dir.listFiles()?.forEach { export ->
            if (nowMillis - export.lastModified() > MAX_AGE_MILLIS) export.deleteRecursively()
        }
        val exportDir = File(dir, UUID.randomUUID().toString()).apply { mkdirs() }
        return File(exportDir, fileName).apply { writeText(content, Charsets.UTF_8) }
    }

    fun clear() {
        dir.deleteRecursively()
    }

    private companion object {
        const val MAX_AGE_MILLIS = 60 * 60 * 1000L
    }
}
